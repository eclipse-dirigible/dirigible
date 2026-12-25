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
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Supplier;
import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.base.i18n.EffectiveLanguage;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.refusal.RefusalMessages;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCall;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCallLimits;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCallRecord;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCaller;
import org.eclipse.dirigible.components.engine.mcp.administration.McpTenantAccessService;
import org.eclipse.dirigible.components.engine.mcp.proposal.McpProposals;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * What stands between an assistant and the tools of a tenant: whether the tenant has assistant
 * access on for the caller, the rate and result-size limits, and the record of every call. Both
 * endpoints, the one of an application and the one of every application, and every sign-in pass
 * here.
 */
@Component
class ToolCallGuard {

    private static final Logger LOGGER = LoggerFactory.getLogger(ToolCallGuard.class);

    private static final String GROUP_PATH = "/" + BaseEndpoint.PREFIX_ENDPOINT_SECURED + "mcp";

    private static final int FORBIDDEN = 403;

    private static final int NOT_FOUND = 404;

    /** The JSON-RPC error of a caller the tenant's assistant access does not admit. */
    private static final int NOT_ADMITTED = -32001;

    private final McpTenantAccessService access;

    private final McpCallLimits limits;

    private final McpCallRecord record;

    private final McpProposals proposals;

    private final RefusalMessages messages;

    private final TenantContext tenantContext;

    private final Clock clock;

    @Autowired
    ToolCallGuard(McpTenantAccessService access, McpCallLimits limits, McpCallRecord record, McpProposals proposals,
            RefusalMessages messages, TenantContext tenantContext) {
        this(access, limits, record, proposals, messages, tenantContext, Clock.systemUTC());
    }

    ToolCallGuard(McpTenantAccessService access, McpCallLimits limits, McpCallRecord record, McpProposals proposals,
            RefusalMessages messages, TenantContext tenantContext, Clock clock) {
        this.access = access;
        this.limits = limits;
        this.record = record;
        this.proposals = proposals;
        this.messages = messages;
        this.tenantContext = tenantContext;
        this.clock = clock;
    }

    /**
     * Refuses a message sent to an MCP endpoint of a tenant whose assistant access does not admit the
     * caller.
     *
     * @param request the request
     * @return the answer of the refusal - 404 without a body where access is off, as if there were no
     *         endpoint, 403 with an error the assistant can explain where the caller holds none of the
     *         roles access is limited to - empty when the message may be answered
     */
    Optional<McpAnswer> refusal(HttpServletRequest request) {
        Authentication authentication = signedIn();
        McpTenantAccessService.Admission admission =
                authentication == null ? McpTenantAccessService.Admission.OFF : access.admission(tenantId(), authentication);
        return switch (admission) {
            case ADMITTED -> Optional.empty();
            case OFF -> Optional.of(new McpAnswer(NOT_FOUND, null));
            case ROLE -> Optional.of(notAdmitted(request));
        };
    }

    /**
     * Makes a tool call within the limits and records it. A call over the rate limit is not made, and
     * the record takes one such refusal of a person a minute, not one per call; a result larger than a
     * result may be is withheld; a call that cannot be recorded has its result withheld too, since what
     * is not on the record must not leave - and the proposal it stored, if any, is removed.
     *
     * @param tool the tool
     * @param request the request the call arrived in
     * @param call what makes the call
     * @return the result handed to the assistant
     */
    ToolResult call(ToolDefinition tool, HttpServletRequest request, Supplier<ToolResult> call) {
        Instant calledAt = clock.instant();
        McpCaller caller = callerOf(request);
        String application = tool.entry()
                                 .project();
        Optional<Refusal> limited = limits.admit(caller.tenantId(), caller.username());
        if (limited.isPresent()) {
            return rateLimited(caller, application, tool.name(), limited.get(), request, calledAt);
        }
        ToolResult result = call.get();
        long bytes = result.text()
                           .getBytes(StandardCharsets.UTF_8).length;
        Optional<Refusal> oversized = limits.refusalOfResult(bytes);
        McpCall.Outcome outcome = oversized.isPresent() ? McpCall.Outcome.TOO_LARGE
                : result.error() ? McpCall.Outcome.ERROR : result.proposalId() != null ? McpCall.Outcome.PROPOSED : McpCall.Outcome.OK;
        try {
            record.record(caller, new McpCallRecord.Call(isGroup(request), application, tool.name(), outcome, bytes,
                    Math.max(0, clock.millis() - calledAt.toEpochMilli()), result.proposalId()), calledAt);
        } catch (RuntimeException e) {
            LOGGER.error("A tool call of an assistant could not be recorded; its result is withheld.", e);
            if (result.proposalId() != null) {
                // what is not on the record does not wait for anybody either
                proposals.discard(result.proposalId());
            }
            return ToolResult.refused(text(Refusal.conflict("application-core:refusals.mcp.notRecorded",
                    "The call could not be recorded, so its result is withheld. Try again later."), request));
        }
        if (oversized.isPresent() && result.proposalId() != null) {
            // the assistant is told the call failed, so nothing of it waits
            proposals.discard(result.proposalId());
        }
        return oversized.map(refusal -> ToolResult.refused(text(refusal, request)))
                        .orElse(result);
    }

    /**
     * Records a call that named no tool the endpoint offers. Such a call counts against the rate limits
     * like any other, so it is recorded only while the limits admit it.
     *
     * @param name the name the call gave
     * @param request the request the call arrived in
     * @return the refusal of a call over the rate limit, empty when the call was counted and recorded
     */
    Optional<ToolResult> unknown(String name, HttpServletRequest request) {
        Instant calledAt = clock.instant();
        McpCaller caller = callerOf(request);
        Optional<Refusal> limited = limits.admit(caller.tenantId(), caller.username());
        if (limited.isPresent()) {
            return Optional.of(rateLimited(caller, null, name, limited.get(), request, calledAt));
        }
        recordQuietly(caller, call(request, null, name, McpCall.Outcome.UNKNOWN_TOOL, 0, calledAt), calledAt);
        return Optional.empty();
    }

    /**
     * Refuses a call over a rate limit. The refused calls are not counted, so the record takes the
     * first of a person within a minute and leaves out the ones that follow: what is refused cannot
     * grow the record.
     */
    private ToolResult rateLimited(McpCaller caller, String application, String tool, Refusal refusal, HttpServletRequest request,
            Instant calledAt) {
        if (limits.recordsRefusal(caller.tenantId(), caller.username())) {
            recordQuietly(caller, call(request, application, tool, McpCall.Outcome.RATE_LIMITED, 0, calledAt), calledAt);
        }
        return ToolResult.refused(text(refusal, request));
    }

    private McpCallRecord.Call call(HttpServletRequest request, String application, String tool, McpCall.Outcome outcome, long bytes,
            Instant calledAt) {
        long duration = Math.max(0, clock.millis() - calledAt.toEpochMilli());
        return new McpCallRecord.Call(isGroup(request), application, tool, outcome, bytes, duration);
    }

    /**
     * Records a call whose result is not handed over anyway: a failure to record it withholds nothing.
     */
    private void recordQuietly(McpCaller caller, McpCallRecord.Call call, Instant calledAt) {
        try {
            record.record(caller, call, calledAt);
        } catch (RuntimeException e) {
            LOGGER.error("A refused tool call of an assistant could not be recorded.", e);
        }
    }

    private McpAnswer notAdmitted(HttpServletRequest request) {
        String message = text(
                Refusal.conflict("application-core:refusals.mcp.roleRequired",
                        "Assistants may be used in this tenant only by people holding one of the roles its administrators chose."),
                request);
        ObjectNode body = JsonNodeFactory.instance.objectNode()
                                                  .put("jsonrpc", "2.0");
        body.putNull("id");
        body.putObject("error")
            .put("code", NOT_ADMITTED)
            .put("message", message);
        return new McpAnswer(FORBIDDEN, body);
    }

    private String text(Refusal refusal, HttpServletRequest request) {
        return messages.message(refusal, Optional.of(EffectiveLanguage.current(request)));
    }

    private McpCaller callerOf(HttpServletRequest request) {
        return McpCaller.of(tenantId(), SecurityContextHolder.getContext()
                                                             .getAuthentication(),
                request);
    }

    private String tenantId() {
        return tenantContext.getCurrentTenant()
                            .getId();
    }

    private static Authentication signedIn() {
        Authentication authentication = SecurityContextHolder.getContext()
                                                             .getAuthentication();
        return authentication != null && authentication.isAuthenticated() && !(authentication instanceof AnonymousAuthenticationToken)
                ? authentication
                : null;
    }

    /**
     * Whether a request was sent to the endpoint of every application.
     *
     * @param request the request
     * @return {@code true} for the group's endpoint
     */
    static boolean isGroup(HttpServletRequest request) {
        String path = request.getRequestURI()
                             .substring(request.getContextPath()
                                               .length());
        return path.equals(GROUP_PATH) || path.equals(GROUP_PATH + "/");
    }
}
