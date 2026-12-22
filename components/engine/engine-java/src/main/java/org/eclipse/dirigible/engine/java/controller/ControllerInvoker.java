/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.engine.java.controller;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.http.request.RequestIds;
import org.eclipse.dirigible.components.base.http.roles.Roles;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.refusal.RefusalBody;
import org.eclipse.dirigible.components.base.refusal.RefusalMessages;
import org.eclipse.dirigible.sdk.db.ConcurrentWriteException;
import org.eclipse.dirigible.sdk.db.ConfirmationRequiredException;
import org.eclipse.dirigible.sdk.db.ConflictException;
import org.eclipse.dirigible.sdk.db.DeleteRestrictionException;
import org.eclipse.dirigible.sdk.db.DuplicateKeyException;
import org.eclipse.dirigible.sdk.db.ValidationException;
import org.eclipse.dirigible.sdk.db.Warning;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.cfg.MapperBuilder;
import tools.jackson.databind.exc.InvalidFormatException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Invokes a matched controller route: enforces {@code @Roles}, binds parameters from the HTTP
 * request, calls the underlying method via reflection, and writes the return value back as the
 * response body.
 */
@Component
public class ControllerInvoker {

    private static final Logger LOGGER = LoggerFactory.getLogger(ControllerInvoker.class);

    /** The field types a JSON number with a fraction is refused for (#8178). */
    private static final Set<Class<?>> WHOLE_NUMBER_TYPES =
            Set.of(Integer.class, int.class, Long.class, long.class, Short.class, short.class, Byte.class, byte.class, BigInteger.class);

    /** A request the controller could not read: the sentences of the platform catalog (#8856). */
    private static final String INVALID_VALUE = "application-core:refusals.request.invalidValue";

    private static final String WHOLE_NUMBER = "application-core:refusals.request.wholeNumber";

    private static final String UNREADABLE = "application-core:refusals.request.unreadable";

    private final ObjectMapper objectMapper;

    /**
     * Translates a refusal for the request; absent in a minimal context, where it reads its default
     * text.
     */
    private final ObjectProvider<RefusalMessages> refusalMessages;

    @Autowired
    public ControllerInvoker(ObjectProvider<ObjectMapper> objectMapperProvider, ObjectProvider<RefusalMessages> refusalMessages) {
        // Prefer the Spring-managed primary ObjectMapper (so users get the platform's Jackson
        // configuration); fall back to a fresh one if no bean is registered — e.g. in minimal test
        // contexts where JacksonAutoConfiguration didn't fire.
        //
        // Work on a copy + ServiceLoader-discover modules so we get JavaTimeModule (jsr310) etc.
        // without mutating the shared Spring bean. Spring Boot 4 / Jackson 3 no longer registers
        // java.time.* handlers by default, so a raw Spring mapper rejects LocalDate / Instant fields
        // with REQUIRE_HANDLERS_FOR_JAVA8_TIMES; this ensures generated entities with audit / date
        // fields bind cleanly from @Body JSON.
        //
        // On top of jsr310, @Body binding accepts near-ISO date/time strings ("2026-08-10 12:30",
        // zoneless T-forms, bare dates) — an inbound webhook receives whatever the external system
        // emits, and a browser can pass a user-typed value through verbatim. Registered AFTER the
        // discovered modules so its per-type deserializers win; see LenientJavaTimeModule.
        // Jackson 3 mappers are immutable: rebuild() gives a builder seeded from the injected mapper
        // (the copy() this used to make), MapperBuilder.findModules() is the ServiceLoader discovery
        // that was findAndRegisterModules(), and the lenient module is added LAST so its per-type
        // deserializers still win.
        //
        // A date is answered as ISO-8601 - an Instant as "2026-10-23T10:41:22.343660Z", a LocalDate
        // as "2026-11-02" - which is what a JSON API is expected to answer, what tells seconds from
        // milliseconds without guessing, and what the generated UI and hand-written endpoints read
        // alike (#8083). WRITE_DATES_AS_TIMESTAMPS is set explicitly, not left to the injected mapper,
        // so the wire format does not follow the platform's shared Jackson configuration.
        // DIRIGIBLE_JAVA_CONTROLLER_DATES_AS_TIMESTAMPS restores the Jackson timestamps (decimal epoch
        // seconds, [y, m, d] arrays) controllers answered before, for clients that read the numbers;
        // binding accepts both shapes either way.
        //
        // A JSON number written with a fraction or an exponent is refused for a whole-number field
        // instead of truncated (#8178): Jackson's default cut 2.9 to 2 and stored it with a 200.
        this.objectMapper = objectMapperProvider.getIfAvailable(ObjectMapper::new)
                                                .rebuild()
                                                .addModules(MapperBuilder.findModules())
                                                .addModule(new LenientJavaTimeModule())
                                                .configure(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS,
                                                        DirigibleConfig.JAVA_CONTROLLER_DATES_AS_TIMESTAMPS.getBooleanValue())
                                                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                                                .build();
        this.refusalMessages = refusalMessages;
    }

    /**
     * Test-friendly constructor — bypasses Spring's ObjectProvider; refusals read their default text.
     */
    ControllerInvoker(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.refusalMessages = new StaticListableBeanFactory().getBeanProvider(RefusalMessages.class);
    }

    /**
     * Resolve roles + bind params + invoke + serialise the result.
     *
     * <p>
     * Every {@link ResponseStatusException} raised on this path is rendered HERE, with its reason in
     * the JSON body. Generated controllers carry their validation messages in exactly that reason ("The
     * 'Email' does not match the required pattern", "Entry needs at least one line"), so a caller that
     * receives only {@code 400 Bad Request} cannot tell which of a form's rules it broke. The compact
     * {@code {status, error, message}} body written here is this path's own contract; the platform
     * error body carries the reason as well since the {@code include-message} property was repaired
     * (#6994), so this is no longer the only place it survives.
     */
    public void invoke(RouteMatch match, HttpServletRequest request, HttpServletResponse response) {
        try {
            invokeInternal(match, request, response);
        } catch (ConfirmationRequiredException | Refusal | ResponseStatusException answer) {
            write(answer, request, response);
        }
    }

    /**
     * Answers what a hand-written client call threw - a {@code JavaHandler}'s, dispatched outside the
     * controller routes - exactly as a controller method's (#9545): a refusal with its status, key and
     * sentence, logged at DEBUG; anything else a 500 without its text, logged at ERROR with its
     * throwable.
     *
     * @param source what threw, for the log - {@code Java handler [<project>/<class>]}
     * @param failure what it threw
     * @param request the request it answers
     * @param response the response to write
     */
    public void answerFailure(String source, Throwable failure, HttpServletRequest request, HttpServletResponse response) {
        write(answerOf(source, failure), request, response);
    }

    /**
     * The answer to what a client call threw: a refusal the platform or the SDK raised is answered as
     * one - a {@link Refusal} as it is, an SDK refusal as the 400 / 409 {@link #writeError} renders
     * with its key - and anything else is a fault.
     */
    private static RuntimeException answerOf(String source, Throwable cause) {
        if (cause instanceof ResponseStatusException || cause instanceof ConfirmationRequiredException) {
            // A soft `severity: warn` check (#7466) is neither a fault nor a refusal: it is answered on its
            // own status.
            return (RuntimeException) cause;
        }
        // The source names a request's path and the message may quote its input: neither is written to
        // the log as it is (log forging).
        String where = LogSanitizer.sanitize(source);
        String reason = LogSanitizer.sanitize(cause.getMessage());
        if (cause instanceof Refusal refusal) {
            // A platform refusal raised in the call's body (#9545), answered like one raised in binding.
            LOGGER.debug("{} was refused: {}", where, reason);
            return refusal;
        }
        if (cause instanceof DuplicateKeyException) {
            // A write that collided with a business key (#8661): well-formed, refused only because
            // another record holds the same key right now - a conflict with current state, answered
            // with the key's authored message, whichever endpoint made the write. Its cause is the
            // driver's violation, which quotes the refused value: it stays out of the log (#9198).
            LOGGER.debug("{} collided with a business key: {}", where, reason);
            return new ResponseStatusException(HttpStatus.CONFLICT, cause.getMessage(), cause);
        }
        if (cause instanceof ConflictException) {
            // A write the record's current state refuses (#8775) - a locked record, a fixed field, a
            // workflow-owned status: well-formed, refused only because of what the record is now.
            LOGGER.debug("{} refused the write in the record's current state: {}", where, reason);
            return new ResponseStatusException(HttpStatus.CONFLICT, cause.getMessage(), cause);
        }
        if (cause instanceof ValidationException) {
            // A client-side domain validation (a generated repository's checks: gate or capacity
            // guard, or hand-written validation) is a user-fixable client error, not a server
            // fault - surface it as 400 with the authored message instead of a 500.
            LOGGER.debug("{} rejected the request: {}", where, reason);
            return new ResponseStatusException(HttpStatus.BAD_REQUEST, cause.getMessage(), cause);
        }
        if (cause instanceof DeleteRestrictionException) {
            // whenTargetDeleted: restrict - the row still exists, the request is well-formed, and the
            // only reason it is refused is other rows that reference it RIGHT NOW - a conflict with
            // current state, not a malformed request.
            LOGGER.debug("{} refused the delete: {}", where, reason);
            return new ResponseStatusException(HttpStatus.CONFLICT, cause.getMessage(), cause);
        }
        if (cause instanceof ConcurrentWriteException) {
            // Another writer changed the same rows while this write was in progress, and the write was
            // rolled back whole - a conflict with current state the caller can repeat, as for a
            // restricted delete, not a server fault (dirigible #7716).
            LOGGER.debug("{} collided with a concurrent write: {}", where, reason, cause);
            return new ResponseStatusException(HttpStatus.CONFLICT, cause.getMessage(), cause);
        }
        // A fault, not a refusal: logged with its stack trace, its text never reaches the body (#8856).
        LOGGER.error("{} threw: {}", where, reason, cause);
        return new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, null, cause);
    }

    /** Writes an answer: a confirmation request, a platform refusal, or a status with its reason. */
    private void write(RuntimeException answer, HttpServletRequest request, HttpServletResponse response) {
        if (answer instanceof ConfirmationRequiredException confirmation) {
            writeConfirmationRequired(response, confirmation);
        } else if (answer instanceof Refusal refusal) {
            RefusalMessages messages = refusalMessages.getIfAvailable();
            writeBody(response, refusal.getStatus()
                                       .value(),
                    messages == null
                            ? RefusalBody.of(refusal.getStatus(), refusal.getMessage(), refusal.getMessageKey(), refusal.getMessageParams(),
                                    refusal.getField())
                            : messages.body(refusal, request));
        } else {
            writeError(response, (ResponseStatusException) answer);
        }
    }

    private void invokeInternal(RouteMatch match, HttpServletRequest request, HttpServletResponse response) {
        Route route = match.route();
        checkRoles(route.roles(), request);

        Object[] args;
        try {
            args = bindParameters(route, match.pathParameters(), request, response);
        } catch (Refusal refusal) {
            // The person reads a sentence from the catalog (#8856); what Jackson or the coercion said -
            // a mistyped JSON field is a deployment problem the developer reads - goes to the log only.
            LOGGER.warn("Bad request binding for [{}#{}], input [{}]", match.entry()
                                                                            .fqn(),
                    route.method()
                         .getName(),
                    refusal.getField(), refusal.getCause());
            throw refusal;
        }

        Method method = route.method();
        method.setAccessible(true);

        Object returnValue;
        try {
            returnValue = method.invoke(match.entry()
                                             .instance(),
                    args);
        } catch (IllegalAccessException e) {
            LOGGER.error("Cannot invoke controller method [{}#{}]: {}", match.entry()
                                                                             .fqn(),
                    method.getName(), e.getMessage(), e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, null, e);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw answerOf("Controller [" + match.entry()
                                                 .fqn()
                    + "#" + method.getName() + "]", cause);
        }

        writeResponse(response, method, returnValue);
    }

    /**
     * Mirrors {@code org.eclipse.dirigible.components.api.security.UserFacade#isInRole} so that
     * controller authorisation behaves the same as the TypeScript {@code @Roles} decorator without
     * pulling the {@code api-security} module (which transitively brings in {@code engine-javascript})
     * into this engine.
     */
    private void checkRoles(List<String> roles, HttpServletRequest request) {
        if (permits(roles, request)) {
            return;
        }
        String current = request.getRemoteUser();
        if (current == null) {
            current = "anonymous";
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Current user [" + current + "] is not in role(s) " + roles + " required for this endpoint");
    }

    /**
     * Whether the caller of the request may invoke the route, by the rule {@link #invoke} refuses with:
     * the route names no role, or the caller holds one of them. A caller that lists the operations
     * offered to a user asks here, so the list and the invocation cannot disagree.
     *
     * @param route the route
     * @param request the request that carries the caller
     * @return {@code true} when an invocation would pass the role check
     */
    public boolean permits(Route route, HttpServletRequest request) {
        return permits(route.roles(), request);
    }

    private static boolean permits(List<String> roles, HttpServletRequest request) {
        if (roles == null || roles.isEmpty()) {
            return true;
        }
        if (Configuration.isAnonymousModeEnabled() || Configuration.isAnonymousUserEnabled()) {
            return true;
        }
        if (request.isUserInRole(Roles.RoleNames.DEVELOPER) || request.isUserInRole(Roles.RoleNames.ADMINISTRATOR)) {
            return true;
        }
        for (String role : roles) {
            if (request.isUserInRole(role)) {
                return true;
            }
        }
        return false;
    }

    private Object[] bindParameters(Route route, Map<String, String> pathParameters, HttpServletRequest request,
            HttpServletResponse response) {
        List<ParamBinding> bindings = route.paramBindings();
        Object[] args = new Object[bindings.size()];
        for (int i = 0; i < bindings.size(); i++) {
            ParamBinding b = bindings.get(i);
            args[i] = bind(b, pathParameters, request, response);
        }
        return args;
    }

    /**
     * The argument of one parameter. A value that does not bind is the person's input refused (#8856):
     * a sentence of the platform catalog about the input it names - never what Jackson or the coercion
     * said, which the caller logs.
     */
    private Object bind(ParamBinding binding, Map<String, String> pathParameters, HttpServletRequest request,
            HttpServletResponse response) {
        switch (binding.kind()) {
            case BODY:
                try {
                    return objectMapper.readValue(request.getInputStream(), objectMapper.constructType(binding.genericType()));
                    // JacksonException as well as IOException: Jackson 3 exceptions are UNCHECKED, so a
                    // malformed body no longer arrives as an IOException and would escape this method
                    // as a 500 instead of the 400 a bad request owes the caller. ControllerInvokerBindingTest
                    // caught exactly that.
                } catch (IOException | JacksonException e) {
                    String field = refusedField(e);
                    if (field == null) {
                        throw Refusal.badRequest(UNREADABLE, "The request could not be read.")
                                     .causedBy(e);
                    }
                    Refusal refusal = isFractionForWholeNumber(e) ? Refusal.badRequest(WHOLE_NUMBER, "Enter a whole number.")
                            : Refusal.badRequest(INVALID_VALUE, "The value entered is not valid.");
                    throw refusal.about(field)
                                 .causedBy(e);
                }
            case PATH: {
                String raw = pathParameters.get(binding.name());
                if (raw == null) {
                    throw invalidValue(binding, new IllegalArgumentException("Missing path parameter [" + binding.name() + "]"));
                }
                try {
                    return TypeCoercer.coerce(raw, binding.targetType());
                } catch (IllegalArgumentException e) {
                    throw invalidValue(binding, e);
                }
            }
            case QUERY: {
                String raw = request.getParameter(binding.name());
                try {
                    return TypeCoercer.coerce(raw, binding.targetType());
                } catch (IllegalArgumentException e) {
                    throw invalidValue(binding, e);
                }
            }
            case CTX_REQUEST:
                return request;
            case CTX_RESPONSE:
                return response;
            case CTX_PARAMS:
                Map<String, String> merged = new HashMap<>(pathParameters);
                request.getParameterMap()
                       .forEach((k, v) -> {
                           if (v != null && v.length > 0) {
                               merged.put(k, v[0]);
                           }
                       });
                return merged;
            default:
                throw new IllegalStateException("Unknown parameter binding kind: " + binding.kind());
        }
    }

    /** A path or query parameter that does not coerce: the parameter's value is refused. */
    private static Refusal invalidValue(ParamBinding binding, IllegalArgumentException cause) {
        return Refusal.badRequest(INVALID_VALUE, "The value entered is not valid.")
                      .about(binding.name())
                      .causedBy(cause);
    }

    /**
     * Whether a body sent a fractional number where a whole number is declared (#8178) - refused, not
     * truncated.
     */
    private static boolean isFractionForWholeNumber(Exception e) {
        return e instanceof InvalidFormatException refused && refused.getValue() instanceof Number
                && WHOLE_NUMBER_TYPES.contains(refused.getTargetType());
    }

    /**
     * The innermost property a body failed to bind at, or {@code null} when the failure names none - a
     * body that is not JSON at all.
     */
    private static String refusedField(Exception e) {
        if (!(e instanceof JacksonException refused)) {
            return null;
        }
        String field = null;
        for (JacksonException.Reference reference : refused.getPath()) {
            if (reference.getPropertyName() != null) {
                field = reference.getPropertyName();
            }
        }
        return field;
    }

    /**
     * Render a failed request as the refusal body with the exception's reason - the sentence of a
     * refusal; a fault carries none.
     */
    private void writeError(HttpServletResponse response, ResponseStatusException e) {
        String messageKey = null;
        Map<String, Object> messageParams = null;
        String field = null;
        if (e.getCause() instanceof ValidationException validation) {
            // A translated check message (#7611): the key and the parameters ride next to the text
            // resolved for the request's language, so a client can render the message again in another;
            // and the property the refusal is about (#8596, #8597), so a form marks that field without
            // reading it out of a sentence that may be in any language.
            messageKey = validation.getMessageKey();
            messageParams = validation.getMessageParams();
            field = validation.getField();
        } else if (e.getCause() instanceof DeleteRestrictionException restriction) {
            // A translated delete refusal (#8569), carried the same way.
            messageKey = restriction.getMessageKey();
            messageParams = restriction.getMessageParams();
        } else if (e.getCause() instanceof ConcurrentWriteException collision) {
            // A write another write collided with (#9539), carried the same way.
            messageKey = collision.getMessageKey();
            messageParams = collision.getMessageParams();
        }
        writeBody(response, e.getStatusCode()
                             .value(),
                RefusalBody.of(e.getStatusCode(), e.getReason(), messageKey, messageParams, field));
    }

    /**
     * Writes an error body - the platform's refusal body (#8856). A committed response is left alone
     * (the controller already wrote something).
     */
    private void writeBody(HttpServletResponse response, int status, Map<String, Object> body) {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        try {
            // Same channel as writeResponse: the output stream, written and flushed here rather than
            // left to the container's commit.
            objectMapper.writeValue(response.getOutputStream(), body);
            response.getOutputStream()
                    .flush();
        } catch (IOException writeFailure) {
            LOGGER.warn("Could not write the error body for status [{}]", status, writeFailure);
        }
    }

    /**
     * Answers a write that raised unconfirmed warnings (#7466) with {@code 428 Precondition Required}:
     * the compact error body plus the {@code warnings} the caller must confirm, each with the
     * {@code code} it echoes back in {@code X-Confirm-Warnings} when it repeats the request.
     */
    private void writeConfirmationRequired(HttpServletResponse response, ConfirmationRequiredException e) {
        if (response.isCommitted()) {
            return;
        }
        int status = HttpStatus.PRECONDITION_REQUIRED.value();
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", status);
        body.put("error", HttpStatus.PRECONDITION_REQUIRED.getReasonPhrase());
        body.put("errorType", "ConfirmationRequired");
        body.put("message", e.getMessage());
        List<Map<String, Object>> warnings = new java.util.ArrayList<>();
        for (Warning warning : e.getWarnings()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("code", warning.code());
            entry.put("message", warning.message());
            if (warning.messageKey() != null) {
                entry.put("messageKey", warning.messageKey());
                entry.put("messageParams", warning.params());
            }
            warnings.add(entry);
        }
        body.put("warnings", warnings);
        RequestIds.current()
                  .ifPresent(requestId -> body.put(RequestIds.MDC_KEY, requestId));
        try {
            objectMapper.writeValue(response.getOutputStream(), body);
            response.getOutputStream()
                    .flush();
        } catch (IOException writeFailure) {
            LOGGER.warn("Could not write the confirmation body: {}", writeFailure.getMessage(), writeFailure);
        }
    }

    private void writeResponse(HttpServletResponse response, Method method, Object returnValue) {
        if (method.getReturnType() == void.class) {
            // The method handled the response itself (or chose to write nothing). If nothing has
            // been committed yet, leave the default 200 OK + empty body in place.
            return;
        }
        if (response.isCommitted()) {
            return;
        }
        if (returnValue == null) {
            response.setStatus(HttpStatus.NO_CONTENT.value());
            return;
        }
        try {
            if (returnValue instanceof CharSequence cs) {
                // Respect a content type the controller set explicitly (e.g. a JSON string returned
                // with sdk.http.Response.setContentType("application/json")); default to text/plain
                // only when the method left it unset.
                if (response.getContentType() == null) {
                    response.setContentType(MediaType.TEXT_PLAIN_VALUE + ";charset=UTF-8");
                }
                byte[] bytes = cs.toString()
                                 .getBytes(StandardCharsets.UTF_8);
                response.setContentLength(bytes.length);
                response.getOutputStream()
                        .write(bytes);
            } else {
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.setCharacterEncoding(StandardCharsets.UTF_8.name());
                objectMapper.writeValue(response.getOutputStream(), returnValue);
            }
        } catch (IOException e) {
            LOGGER.error("Failed to serialise the response of [{}]", method.getName(), e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, null, e);
        }
    }
}
