/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.users;

import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.dirigible.components.base.http.roles.ApplicationRoles;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.refusal.RefusalMessages;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Answers the tenant users endpoints' failures with a reason a page may react to. A refusal a
 * person reads ({@code 400} / {@code 409}) is the platform's refusal body, its sentence translated
 * by the server (#8856), with the reason beside its key; any other status carries no catalog key,
 * and the page shows its own sentence for it.
 */
@RestControllerAdvice(assignableTypes = {TenantUsersEndpoint.class})
@Conditional(TenantUsersEnabledCondition.class)
class TenantUsersExceptionHandler {

    /** The catalog key of an unreadable request body - the platform's own. */
    private static final String UNREADABLE_KEY = "application-core:refusals.request.unreadable";

    /** The platform's refusal translation. */
    private final RefusalMessages messages;

    /**
     * Instantiates the handler.
     *
     * @param messages the platform's refusal translation
     */
    TenantUsersExceptionHandler(RefusalMessages messages) {
        this.messages = messages;
    }

    /**
     * Renders a failure of these endpoints.
     *
     * @param ex the failure
     * @param request the request it answers
     * @return the body
     */
    @ExceptionHandler(TenantUsersException.class)
    ResponseEntity<?> handleRefusal(TenantUsersException ex, HttpServletRequest request) {
        if (ex.refusal() != null) {
            return refused(ex.refusal(), ex.reason(), request);
        }
        return ResponseEntity.status(ex.status())
                             .body(new TenantUsersRefusal(ex.status()
                                                            .value(),
                                     ex.status()
                                       .getReasonPhrase(),
                                     ex.getMessage(), ex.reason()));
    }

    /**
     * Renders a caller refused by the endpoints' {@code @RolesAllowed} - in the same shape, so a page
     * reads one reason for it. The exception carries nothing the body needs, so the handler takes no
     * parameter.
     *
     * @return the body
     */
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<TenantUsersRefusal> handleAccessDenied() {
        HttpStatus status = HttpStatus.FORBIDDEN;
        return ResponseEntity.status(status)
                             .body(new TenantUsersRefusal(status.value(), status.getReasonPhrase(),
                                     "Only a holder of the [" + ApplicationRoles.OWNER + "] role of this tenant may manage its users",
                                     "NOT_A_TENANT_OWNER"));
    }

    /**
     * Renders a refusal raised by the users registry.
     *
     * @param ex the refusal
     * @return the body
     */
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<TenantUsersRefusal> handleResponseStatus(ResponseStatusException ex) {
        HttpStatus status = HttpStatus.resolve(ex.getStatusCode()
                                                 .value());
        String name = status == null ? "Error" : status.getReasonPhrase();
        return ResponseEntity.status(ex.getStatusCode())
                             .body(new TenantUsersRefusal(ex.getStatusCode()
                                                            .value(),
                                     name, ex.getReason(), name.toUpperCase()
                                                               .replace(' ', '_')));
    }

    /**
     * Refuses a body that is not JSON - a form post above all, which is the CSRF defence.
     *
     * @return 415
     */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<TenantUsersRefusal> handleMediaType() {
        HttpStatus status = HttpStatus.UNSUPPORTED_MEDIA_TYPE;
        return ResponseEntity.status(status)
                             .body(new TenantUsersRefusal(status.value(), status.getReasonPhrase(), "The request body must be JSON",
                                     "UNSUPPORTED_MEDIA_TYPE"));
    }

    /**
     * Refuses a body that is not readable JSON.
     *
     * @param request the request it answers
     * @return 400
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, Object>> handleUnreadable(HttpServletRequest request) {
        return refused(Refusal.badRequest(UNREADABLE_KEY, "The request could not be read."), "BAD_REQUEST", request);
    }

    /**
     * The platform's refusal body in the request's language, with the reason beside its key.
     */
    private ResponseEntity<Map<String, Object>> refused(Refusal refusal, String reason, HttpServletRequest request) {
        Map<String, Object> body = new LinkedHashMap<>(messages.body(refusal, request));
        body.put("reason", reason);
        return ResponseEntity.status(refusal.getStatus())
                             .contentType(MediaType.APPLICATION_JSON)
                             .body(body);
    }
}
