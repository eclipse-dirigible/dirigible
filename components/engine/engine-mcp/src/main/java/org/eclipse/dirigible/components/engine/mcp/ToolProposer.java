/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.eclipse.dirigible.components.base.context.AssistantOrigin;
import org.eclipse.dirigible.components.base.i18n.EffectiveLanguage;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.refusal.RefusalMessages;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.mcp.administration.AssistantAuthentication;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCall;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCallLimits;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCallRecord;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCaller;
import org.eclipse.dirigible.components.engine.mcp.administration.McpTenantAccessService;
import org.eclipse.dirigible.components.engine.mcp.proposal.McpProposal;
import org.eclipse.dirigible.components.engine.mcp.proposal.McpProposals;
import org.eclipse.dirigible.components.engine.mcp.proposal.McpProposals.Dismissal;
import org.eclipse.dirigible.engine.java.controller.Route;
import org.eclipse.dirigible.engine.java.controller.RouteMatch;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * What a tool that changes data does instead of changing it. A call stores a proposal - the
 * arguments, exactly as given - and runs nothing. Its person reads it in the application, and only
 * their confirmation there makes the tool's REST call, in process, as the person they are at that
 * moment: the operation's roles, the project's access constraints, the validations and the events
 * are the ones of the same request made by hand.
 *
 * <p>
 * Nothing an assistant sends confirms: no tool reads, changes, confirms or withdraws a proposal, a
 * caller signed in as an assistant finds none here, and a proposal is confirmed as it was stored or
 * not at all.
 */
@Component
class ToolProposer {

    private static final Logger LOGGER = LoggerFactory.getLogger(ToolProposer.class);

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * What the description of every tool that proposes starts with, so that an assistant neither tells
     * its person a change was made nor waits for one.
     */
    static final String NOTICE = "Proposes a change and does not make it: the proposal waits until the person reviews and confirms it"
            + " in the application, signed in there themselves. ";

    /** The page of the platform's application shell a person reviews a proposal on. */
    private static final String REVIEW_PAGE = "/services/web/application/#/proposals/";

    /** What follows a tool's path in the path of the operation that describes its proposals. */
    private static final String REVIEW_SUFFIX = "/review";

    private static final int FIRST_NOT_OK = 300;

    private static final int FIRST_REFUSAL = 400;

    private static final int FIRST_FAILURE = 500;

    private static final int FORBIDDEN = 403;

    /** A write that raised warnings its person has to confirm first: neither made nor refused. */
    private static final int CONFIRMATION_REQUIRED = 428;

    /**
     * How a confirmation is answered.
     *
     * @param status the status the operation answered
     * @param contentType the content type of what it answered
     * @param body what it answered
     * @param refusal why the operation was not reached; {@code null} when it was
     */
    record Answer(int status, String contentType, String body, Refusal refusal) {

        private static Answer refused(Refusal refusal) {
            return new Answer(refusal.getStatus()
                                     .value(),
                    null, "", refusal);
        }
    }

    private final ToolCatalogue catalogue;

    private final ToolCaller caller;

    private final McpProposals proposals;

    private final McpCallRecord record;

    private final McpCallLimits limits;

    private final McpTenantAccessService access;

    private final RefusalMessages messages;

    private final TenantContext tenantContext;

    ToolProposer(ToolCatalogue catalogue, ToolCaller caller, McpProposals proposals, McpCallRecord record, McpCallLimits limits,
            McpTenantAccessService access, RefusalMessages messages, TenantContext tenantContext) {
        this.catalogue = catalogue;
        this.caller = caller;
        this.proposals = proposals;
        this.record = record;
        this.limits = limits;
        this.access = access;
        this.messages = messages;
        this.tenantContext = tenantContext;
    }

    /**
     * Stores the call of a tool that proposes. The operation is not run. The call is refused unless its
     * arguments are the ones the tool declares, the caller holds the operation's roles now and may
     * reach its path, and the application - where it describes its proposals - can describe this one.
     *
     * @param tool the tool
     * @param arguments the arguments of the call, a JSON object; may be {@code null}
     * @param request the request the call arrived in, which carries the caller
     * @param response the response the call is answered on
     * @return that a proposal waits, with its id, or why none was stored
     */
    ToolResult propose(ToolDefinition tool, JsonNode arguments, HttpServletRequest request, HttpServletResponse response) {
        JsonNode given = arguments == null ? JsonNodeFactory.instance.objectNode() : arguments;
        Optional<String> shape = ProposalArguments.refusalOf(ToolSchemas.inputOf(tool.route()), given);
        if (shape.isPresent()) {
            return ToolResult.refused(shape.get());
        }
        if (!caller.permits(tool, request)) {
            return ToolResult.refused("Forbidden: the person holds no role that may make this change.");
        }
        Map<String, String> pathValues = ProposalArguments.pathValues(tool.route(), given);
        if (pathValues.size() < tool.route()
                                    .placeholders()
                                    .size()
                || caller.matchOf(tool, pathValues)
                         .isEmpty()) {
            return ToolResult.refused("The arguments do not name a record this tool can change.");
        }
        Optional<String> constraint = caller.constraintRefusal(request, ToolCaller.restPathOf(tool, pathValues), tool.route()
                                                                                                                     .httpMethod());
        if (constraint.isPresent()) {
            return ToolResult.refused("Forbidden: " + constraint.get());
        }
        String kept = given.toString();
        int bytes = kept.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > McpProposals.maxBytes()) {
            return ToolResult.refused(text(Refusal.conflict("application-core:refusals.mcp.proposalTooLarge",
                    "The proposal is {size} KB, more than the {limit} KB a proposal may carry. Propose less at once.", "size",
                    kibibytes(bytes), "limit", kibibytes(McpProposals.maxBytes())), request));
        }
        McpCaller proposer = McpCaller.of(tenantId(), SecurityContextHolder.getContext()
                                                                           .getAuthentication(),
                request);
        if (proposals.isFull(proposer.tenantId(), proposer.username())) {
            return ToolResult.refused(text(Refusal.conflict("application-core:refusals.mcp.proposalLimit",
                    "{limit} proposals already wait for this person, the most one person may have waiting. They confirm or dismiss some in the application first.",
                    "limit", McpProposals.maxWaiting()), request));
        }
        Optional<ToolResult> described = described(tool, given, request, response);
        if (described.isPresent() && described.get()
                                              .error()) {
            return ToolResult.refused(messageOf(described.get()
                                                         .text()));
        }
        McpProposal stored = proposals.store(proposer, ToolCallGuard.isGroup(request), tool.entry()
                                                                                           .project(),
                ToolDeclarations.nameOf(tool.route()
                                            .method()),
                kept);
        ObjectNode result = JsonNodeFactory.instance.objectNode();
        String reviewUrl = reviewUrl(request, stored.getId());
        result.put("proposalId", stored.getId());
        result.put("status", "proposed");
        result.put("expiresAt", stored.getExpiresAt()
                                      .toString());
        result.put("reviewUrl", reviewUrl);
        result.put("message",
                "Nothing was changed. The change waits as proposal " + stored.getId() + " for " + proposer.username()
                        + " to review and confirm in the application, signed in there: " + reviewUrl + " - it is removed at "
                        + stored.getExpiresAt() + " if it is not confirmed. It cannot be confirmed from here.");
        return new ToolResult(result.toString(), false, stored.getId());
    }

    /**
     * The proposals that wait for the signed-in person in the tenant of the request.
     *
     * @return the proposals, the newest first, each as its person's list shows it; none for a caller
     *         signed in as an assistant
     */
    List<Map<String, Object>> waiting() {
        Authentication person = person();
        if (person == null) {
            return List.of();
        }
        List<Map<String, Object>> waiting = new ArrayList<>();
        for (McpProposal proposal : proposals.waitingOf(tenantId(), person.getName())) {
            waiting.add(summaryOf(proposal, toolOf(proposal)));
        }
        return waiting;
    }

    /**
     * One proposal of the signed-in person as they review it: what it would write, field by field,
     * beside what is there now where the application describes its proposals. The current values are
     * read as the person, by the application's own operation.
     *
     * @param id the proposal
     * @param request the request of the person
     * @param response the response of that request
     * @return the proposal; empty for another person's, another tenant's, an expired one, none, and for
     *         a caller signed in as an assistant
     */
    Optional<Map<String, Object>> review(long id, HttpServletRequest request, HttpServletResponse response) {
        Authentication person = person();
        if (person == null) {
            return Optional.empty();
        }
        Optional<McpProposal> found = proposals.find(id, tenantId(), person.getName())
                                               .filter(proposal -> !proposals.isExpired(proposal));
        if (found.isEmpty()) {
            return Optional.empty();
        }
        McpProposal proposal = found.get();
        Optional<ToolDefinition> tool = toolOf(proposal);
        Map<String, Object> shown = summaryOf(proposal, tool);
        JsonNode arguments = argumentsOf(proposal);
        Set<String> placeholders = tool.map(offered -> Set.copyOf(offered.route()
                                                                         .placeholders()))
                                       .orElse(Set.of());
        JsonNode described = null;
        String describedError = null;
        if (tool.isPresent()) {
            Optional<ToolResult> answered = described(tool.get(), arguments, request, response);
            if (answered.isPresent() && answered.get()
                                                .error()) {
                describedError = messageOf(answered.get()
                                                   .text());
            } else if (answered.isPresent()) {
                described = parsed(answered.get()
                                           .text());
            }
        }
        Map<String, Object> target = new LinkedHashMap<>();
        for (String placeholder : placeholders) {
            target.put(placeholder, arguments.get(placeholder));
        }
        shown.put("subject", described == null ? null : textOf(described.get("subject")));
        shown.put("target", target);
        shown.put("fields", fieldsOf(arguments, placeholders, described));
        shown.put("reviewError", describedError);
        return Optional.of(shown);
    }

    /**
     * Confirms a proposal of the signed-in person: makes the tool's REST call as that person, now. A
     * call the application answers with a success ends the proposal; a refusal - a role the person no
     * longer holds, a record that moved on, a validation - is handed back as the application gave it
     * and the proposal keeps waiting until it expires.
     * <p>
     * That the confirmation is started is committed before the call, since the application commits the
     * change in its own database. A proposal found started is therefore never called again, whether its
     * confirmation still runs or was interrupted: nothing here can tell the two apart, and in both the
     * change may have been made. A failure of the application is no refusal and leaves it so too.
     *
     * @param id the proposal
     * @param request the request of the person
     * @param response the response of that request, which the operation never writes to
     * @return the answer; empty for another person's proposal, another tenant's, none, and for a caller
     *         signed in as an assistant
     */
    Optional<Answer> confirm(long id, HttpServletRequest request, HttpServletResponse response) {
        Authentication person = person();
        if (person == null) {
            return Optional.empty();
        }
        String tenantId = tenantId();
        Optional<McpProposal> found = proposals.find(id, tenantId, person.getName());
        if (found.isEmpty()) {
            return Optional.empty();
        }
        McpProposal proposal = found.get();
        McpCaller confirming = McpCaller.deciding(tenantId, person, request, proposal.proposer());
        long startedAt = System.currentTimeMillis();
        if (proposal.isConfirmationStarted()) {
            return Optional.of(started());
        }
        if (proposals.isExpired(proposal)) {
            return Optional.of(expired());
        }
        Optional<Refusal> refusal = refusalOf(proposal, tenantId, person);
        if (refusal.isPresent()) {
            recorded(confirming, proposal, McpCall.Outcome.REFUSED, 0, startedAt);
            return Optional.of(Answer.refused(refusal.get()));
        }
        ToolDefinition tool = toolOf(proposal).orElseThrow();
        JsonNode arguments = argumentsOf(proposal);
        Map<String, String> pathValues = ProposalArguments.pathValues(tool.route(), arguments);
        RouteMatch match = caller.matchOf(tool, pathValues)
                                 .orElseThrow();
        String restPath = ToolCaller.restPathOf(tool, pathValues);
        HttpMethod method = tool.route()
                                .httpMethod();
        if (caller.constraintRefusal(request, restPath, method)
                  .isPresent()) {
            recorded(confirming, proposal, McpCall.Outcome.REFUSED, 0, startedAt);
            return Optional.of(new Answer(FORBIDDEN, null, "", null));
        }
        byte[] body = ProposalArguments.body(tool.route(), arguments)
                                       .toString()
                                       .getBytes(StandardCharsets.UTF_8);
        if (!proposals.startConfirmation(id)) {
            // decided since it was found: by another confirmation, a dismissal, or its expiry
            return proposals.find(id, tenantId, person.getName())
                            .map(decided -> decided.isConfirmationStarted() ? started() : expired());
        }
        ToolResponse answered;
        try (AssistantOrigin.Binding origin = AssistantOrigin.bind()) {
            answered = caller.serve(match, new ProposedRequest(request, ToolCaller.servletPathOf(restPath), method.name(), body), request,
                    response);
        }
        int status = answered.getStatus();
        String text = answered.text();
        boolean refused = status >= FIRST_REFUSAL && status < FIRST_FAILURE;
        if (status != CONFIRMATION_REQUIRED) {
            McpCall.Outcome outcome =
                    status < FIRST_NOT_OK ? McpCall.Outcome.CONFIRMED : refused ? McpCall.Outcome.REFUSED : McpCall.Outcome.INTERRUPTED;
            recorded(confirming, proposal, outcome, text.getBytes(StandardCharsets.UTF_8).length, startedAt);
        }
        if (status < FIRST_NOT_OK) {
            proposals.confirmed(id);
        } else if (refused) {
            proposals.waitAgain(id);
        }
        return Optional.of(new Answer(status, answered.getContentType(), text, null));
    }

    private static Answer started() {
        return Answer.refused(Refusal.conflict("application-core:refusals.mcp.proposalStarted",
                "This proposal is already being confirmed, or its confirmation was interrupted, so the change may already have been made. Check it in the application, then dismiss the proposal."));
    }

    private static Answer expired() {
        return Answer.refused(Refusal.conflict("application-core:refusals.mcp.proposalExpired",
                "This proposal was not confirmed in time and no longer waits. Ask the assistant to propose it again."));
    }

    /**
     * Dismisses a proposal of the signed-in person: it is removed, and nothing is changed by that.
     *
     * @param id the proposal
     * @param request the request of the person
     * @return what was removed; {@link Dismissal#NONE} for another person's proposal, another tenant's,
     *         none, and for a caller signed in as an assistant
     */
    Dismissal dismiss(long id, HttpServletRequest request) {
        Authentication person = person();
        if (person == null) {
            return Dismissal.NONE;
        }
        String tenantId = tenantId();
        Optional<McpProposal> found = proposals.find(id, tenantId, person.getName());
        if (found.isEmpty()) {
            return Dismissal.NONE;
        }
        McpProposal proposal = found.get();
        Dismissal dismissal = proposals.dismiss(proposal);
        if (dismissal != Dismissal.NONE) {
            recorded(McpCaller.deciding(tenantId, person, request, proposal.proposer()), proposal,
                    dismissal == Dismissal.STARTED ? McpCall.Outcome.INTERRUPTED : McpCall.Outcome.DISMISSED, 0,
                    System.currentTimeMillis());
        }
        return dismissal;
    }

    /**
     * Why a proposal cannot be confirmed as it was stored, before its operation is asked: assistants
     * are no longer admitted for the person in the tenant, the tool is gone or no longer proposes, or
     * the proposal is no longer one the tool takes.
     */
    private Optional<Refusal> refusalOf(McpProposal proposal, String tenantId, Authentication person) {
        if (access.admission(tenantId, person) != McpTenantAccessService.Admission.ADMITTED) {
            return Optional.of(Refusal.conflict("application-core:refusals.mcp.proposalAccessEnded",
                    "Assistants are no longer allowed for you in this tenant, so this proposal cannot be confirmed."));
        }
        Optional<ToolDefinition> tool = toolOf(proposal);
        if (tool.isEmpty()) {
            return Optional.of(Refusal.conflict("application-core:refusals.mcp.proposalToolGone",
                    "The application no longer offers the tool this proposal was made with, so it cannot be confirmed."));
        }
        JsonNode arguments = argumentsOf(proposal);
        Route route = tool.get()
                          .route();
        Map<String, String> pathValues = ProposalArguments.pathValues(route, arguments);
        if (ProposalArguments.refusalOf(ToolSchemas.inputOf(route), arguments)
                             .isPresent()
                || pathValues.size() < route.placeholders()
                                            .size()
                || caller.matchOf(tool.get(), pathValues)
                         .isEmpty()) {
            return Optional.of(Refusal.conflict("application-core:refusals.mcp.proposalToolChanged",
                    "The tool this proposal was made with has changed since, so it cannot be confirmed. Ask the assistant to propose it again."));
        }
        return Optional.empty();
    }

    /**
     * The tool a proposal was made with, as its application offers it now and only while it proposes.
     */
    private Optional<ToolDefinition> toolOf(McpProposal proposal) {
        return catalogue.of(proposal.getApplication())
                        .stream()
                        .filter(tool -> tool.name()
                                            .equals(proposal.getTool())
                                && tool.proposes())
                        .findFirst();
    }

    /**
     * What the application says of a proposal: the answer of the {@code @Get} at the tool's path
     * followed by {@code /review}, called as the caller with the proposal's arguments. Empty for a tool
     * whose controller has no such operation.
     */
    private Optional<ToolResult> described(ToolDefinition tool, JsonNode arguments, HttpServletRequest request,
            HttpServletResponse response) {
        String path = tool.suffix() + REVIEW_SUFFIX;
        for (Route route : tool.entry()
                               .routes()) {
            ToolDefinition describing = new ToolDefinition(tool.name(), tool.title(), tool.description(), tool.entry(), route);
            if (route.httpMethod() == HttpMethod.GET && path.equals(describing.suffix())) {
                ObjectNode parameters = JsonNodeFactory.instance.objectNode();
                for (Map.Entry<String, JsonNode> argument : arguments.properties()) {
                    if (isParameter(argument.getValue())) {
                        parameters.set(argument.getKey(), argument.getValue());
                    }
                }
                return Optional.of(caller.call(describing, parameters, request, response));
            }
        }
        return Optional.empty();
    }

    /** What a query parameter can carry: a text, a number, a boolean, or a list of them. */
    private static boolean isParameter(JsonNode value) {
        if (value.isArray()) {
            for (JsonNode element : value) {
                if (!isScalar(element)) {
                    return false;
                }
            }
            return true;
        }
        return isScalar(value);
    }

    private static boolean isScalar(JsonNode value) {
        return value.isString() || value.isNumber() || value.isBoolean();
    }

    /**
     * The fields a proposal would write, as its person reads them. Where the application described the
     * proposal, its fields come first, in its order and under its labels - those among them the
     * proposal carries a value for - and every other field the proposal carries a value for follows
     * under its own name, so nothing the operation would receive is left out. Where it did not, every
     * such field is shown as the proposal carries it.
     */
    private static List<Map<String, Object>> fieldsOf(JsonNode arguments, Set<String> placeholders, JsonNode described) {
        List<Map<String, Object>> fields = new ArrayList<>();
        Set<String> shown = new LinkedHashSet<>();
        if (described != null) {
            for (JsonNode field : described.path("fields")) {
                String name = textOf(field.get("name"));
                if (name != null && arguments.hasNonNull(name) && !placeholders.contains(name) && shown.add(name)) {
                    fields.add(fieldOf(name, textOf(field.get("label")), field.get("current"), textOf(field.get("currentText")),
                            arguments.get(name), textOf(field.get("proposedText"))));
                }
            }
        }
        for (Map.Entry<String, JsonNode> argument : arguments.properties()) {
            String name = argument.getKey();
            // an argument given as null is not sent to the operation (ProposalArguments.body), so it is not
            // shown
            boolean silent = argument.getValue()
                                     .isNull();
            if (!placeholders.contains(name) && !shown.contains(name) && !silent) {
                fields.add(fieldOf(name, null, null, null, argument.getValue(), null));
            }
        }
        return fields;
    }

    private static Map<String, Object> fieldOf(String name, String label, JsonNode current, String currentText, JsonNode proposed,
            String proposedText) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("name", name);
        field.put("label", label == null || label.isBlank() ? name : label);
        field.put("current", current);
        field.put("currentText", currentText);
        field.put("proposed", proposed);
        field.put("proposedText", proposedText);
        field.put("changed", !same(current, proposed));
        return field;
    }

    private static boolean same(JsonNode current, JsonNode proposed) {
        boolean noCurrent = current == null || current.isNull();
        boolean noProposed = proposed == null || proposed.isNull();
        if (noCurrent || noProposed) {
            return noCurrent && noProposed;
        }
        if (current.isNumber() && proposed.isNumber()) {
            return current.decimalValue()
                          .compareTo(proposed.decimalValue()) == 0;
        }
        return current.equals(proposed);
    }

    private Map<String, Object> summaryOf(McpProposal proposal, Optional<ToolDefinition> tool) {
        Map<String, Object> shown = new LinkedHashMap<>();
        shown.put("id", proposal.getId());
        shown.put("application", proposal.getApplication());
        shown.put("tool", proposal.getTool());
        shown.put("description", tool.map(ToolDefinition::description)
                                     .orElse(null));
        shown.put("available", tool.isPresent());
        shown.put("signIn", proposal.getSignIn()
                                    .name());
        shown.put("clientName", proposal.getClientName());
        shown.put("createdAt", proposal.getCreatedAt()
                                       .toString());
        shown.put("expiresAt", proposal.getExpiresAt()
                                       .toString());
        shown.put("confirmationStartedAt", proposal.isConfirmationStarted() ? proposal.getConfirmationStartedAt()
                                                                                      .toString()
                : null);
        return shown;
    }

    private void recorded(McpCaller decider, McpProposal proposal, McpCall.Outcome outcome, long bytes, long startedAt) {
        if (outcome == McpCall.Outcome.REFUSED && !limits.recordsRefusedConfirmation(proposal.getId())) {
            // a refused proposal keeps waiting: confirming it again and again must not grow the record
            return;
        }
        try {
            record.record(decider, new McpCallRecord.Call(proposal.isGroupEndpoint(), proposal.getApplication(), proposal.getTool(),
                    outcome, bytes, Math.max(0, System.currentTimeMillis() - startedAt), proposal.getId()), Instant.now());
        } catch (RuntimeException e) {
            LOGGER.error("What became of the proposal [{}] of an assistant - {} - could not be recorded.", proposal.getId(), outcome, e);
        }
    }

    /**
     * The sentence of an answer that refused: the {@code message} of the application's refusal body, or
     * the answer itself where it is no such body.
     */
    private static String messageOf(String text) {
        JsonNode body = parsed(text);
        String message = body == null ? null : textOf(body.get("message"));
        return message == null || message.isBlank() ? text : message;
    }

    private static JsonNode argumentsOf(McpProposal proposal) {
        JsonNode arguments = parsed(proposal.getArguments());
        if (arguments == null || !arguments.isObject()) {
            throw new IllegalStateException("The proposal [" + proposal.getId() + "] holds no arguments");
        }
        return arguments;
    }

    private static JsonNode parsed(String text) {
        try {
            return text == null || text.isBlank() ? null : JSON.readTree(text);
        } catch (JacksonException e) {
            return null;
        }
    }

    private static String textOf(JsonNode node) {
        return node == null || node.isNull() ? null : node.asString();
    }

    private static String reviewUrl(HttpServletRequest request, long id) {
        StringBuilder url = new StringBuilder(request.getScheme()).append("://")
                                                                  .append(request.getServerName());
        boolean defaultPort = "http".equals(request.getScheme()) && request.getServerPort() == 80
                || "https".equals(request.getScheme()) && request.getServerPort() == 443;
        if (!defaultPort) {
            url.append(':')
               .append(request.getServerPort());
        }
        return url.append(request.getContextPath())
                  .append(REVIEW_PAGE)
                  .append(id)
                  .toString();
    }

    private static long kibibytes(long bytes) {
        return (bytes + 1023) / 1024;
    }

    private String text(Refusal refusal, HttpServletRequest request) {
        return messages.message(refusal, Optional.of(EffectiveLanguage.current(request)));
    }

    private String tenantId() {
        return tenantContext.getCurrentTenant()
                            .getId();
    }

    /**
     * The signed-in person of the request; {@code null} for nobody, and for an assistant: a token an
     * assistant holds is no person's own request, whatever address it reaches.
     */
    private static Authentication person() {
        Authentication authentication = SecurityContextHolder.getContext()
                                                             .getAuthentication();
        return authentication != null && authentication.isAuthenticated() && !(authentication instanceof AnonymousAuthenticationToken)
                && !(authentication instanceof AssistantAuthentication) ? authentication : null;
    }
}
