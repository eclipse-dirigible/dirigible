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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.refusal.RefusalMessages;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import jakarta.servlet.http.HttpServletRequest;

/**
 * A refusal a person reads is the platform's refusal body with the reason beside its key; any other
 * failure keeps the endpoint's own shape, with no catalog key (#8856).
 */
class TenantUsersExceptionHandlerTest {

    private RefusalMessages messages;
    private HttpServletRequest request;
    private TenantUsersExceptionHandler handler;

    @BeforeEach
    void setUp() {
        messages = mock(RefusalMessages.class);
        request = mock(HttpServletRequest.class);
        handler = new TenantUsersExceptionHandler(messages);
    }

    @Test
    void aRefusalIsThePlatformBodyWithTheReason() {
        Refusal refusal = Refusal.conflict("application-core:refusals.tenantUsers.lastOwner",
                "This person is the only owner of the tenant. Make someone else an owner first.");
        when(messages.body(refusal, request)).thenReturn(Map.of("status", 409, "message",
                "Този човек е единственият собственик на наемателя.", "messageKey", refusal.getMessageKey()));

        ResponseEntity<?> answer = handler.handleRefusal(TenantUsersException.refused("LAST_OWNER", refusal), request);

        assertEquals(HttpStatus.CONFLICT, answer.getStatusCode());
        Map<?, ?> body = assertInstanceOf(Map.class, answer.getBody());
        assertEquals("Този човек е единственият собственик на наемателя.", body.get("message"));
        assertEquals("application-core:refusals.tenantUsers.lastOwner", body.get("messageKey"));
        assertEquals("LAST_OWNER", body.get("reason"));
    }

    @Test
    void aFailureThatIsNotARefusalCarriesNoKey() {
        ResponseEntity<?> answer = handler.handleRefusal(
                new TenantUsersException(HttpStatus.SERVICE_UNAVAILABLE, "PUBLISH_FAILED", "The change could not be sent"), request);

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, answer.getStatusCode());
        TenantUsersRefusal body = assertInstanceOf(TenantUsersRefusal.class, answer.getBody());
        assertEquals("PUBLISH_FAILED", body.reason());
        verifyNoInteractions(messages);
    }

    @Test
    void anUnreadableBodyIsThePlatformsUnreadableRefusal() {
        when(messages.body(argThat(refusal -> refusal.getMessageKey()
                                                     .equals("application-core:refusals.request.unreadable")),
                eq(request))).thenReturn(Map.of("status", 400, "message", "Заявката не можа да бъде прочетена."));

        ResponseEntity<Map<String, Object>> answer = handler.handleUnreadable(request);

        assertEquals(HttpStatus.BAD_REQUEST, answer.getStatusCode());
        assertEquals("Заявката не можа да бъде прочетена.", answer.getBody()
                                                                  .get("message"));
        assertEquals("BAD_REQUEST", answer.getBody()
                                          .get("reason"));
    }
}
