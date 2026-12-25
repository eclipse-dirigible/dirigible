/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.websockets.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.dirigible.components.base.callable.CallableResultAndException;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.base.tenant.TenantResult;
import org.eclipse.dirigible.components.websockets.message.InputMessage;
import org.eclipse.dirigible.components.websockets.message.OutputMessage;
import org.eclipse.dirigible.components.websockets.service.WebsocketProcessor;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageSendingOperations;

/**
 * A frame's handler runs in the tenant its session was opened in, the frame's pooled thread is left
 * in the tenant it had, and a frame of a suspended tenant reaches no handler.
 */
class WebsocketControllerSessionTenantTest {

    private final RecordingTenantContext tenantContext = new RecordingTenantContext();
    private final WebsocketProcessor processor = mock(WebsocketProcessor.class);
    private final SimpMessageSendingOperations messaging = mock(SimpMessageSendingOperations.class);
    private final WebsocketController controller = new WebsocketController(processor, tenantContext, messaging);
    private final List<String> handledIn = new ArrayList<>();

    @Test
    void aMessageIsHandledInTheSessionsTenant() throws Exception {
        handlerAnswers(false);

        controller.onMessage("chat", message(), null, session(tenant("acme", false)));

        assertEquals("ok", answered());

        assertEquals(List.of("acme"), handledIn);
        assertNull(tenantContext.current, "the thread is left as it was found");
    }

    @Test
    void framesOfDifferentSessionsOnOneThreadAreHandledEachInItsOwnTenant() throws Exception {
        handlerAnswers(false);

        controller.onMessage("chat", message(), null, session(tenant("acme", false)));
        controller.onMessage("chat", message(), null, session(tenant("default-tenant", true)));
        controller.onMessage("chat", message(), null, session(tenant("globex", false)));

        assertEquals(List.of("acme", "default-tenant", "globex"), handledIn);
    }

    @Test
    void theThreadsTenantIsBackAlsoWhenTheHandlerThrows() throws Exception {
        handlerAnswers(true);
        Tenant before = tenant("of-the-thread", false);
        tenantContext.current = before;

        controller.onMessage("chat", message(), null, session(tenant("acme", false)));

        assertEquals(WebsocketController.PROCESSING_FAILED, answered());

        assertEquals(List.of("acme"), handledIn);
        assertEquals(before, tenantContext.current);
    }

    @Test
    void anErrorIsHandledInTheSessionsTenant() throws Exception {
        handlerAnswers(false);

        controller.handleException("chat", new IllegalStateException("broken frame"), null, session(tenant("acme", false)));

        assertEquals(List.of("acme"), handledIn);
        assertNull(tenantContext.current);
    }

    @Test
    void aFrameOfATenantSuspendedSinceTheHandshakeReachesNoHandler() throws Exception {
        handlerAnswers(false);
        tenantContext.suspended.add("acme");

        controller.onMessage("chat", message(), null, session(tenant("acme", false)));

        assertEquals(WebsocketController.PROCESSING_FAILED, answered());

        verify(processor, never()).processEvent(anyString(), any());
    }

    @Test
    void aSessionOpenedInNoTenantIsHandledInNone() throws Exception {
        handlerAnswers(false);

        controller.onMessage("chat", message(), null, session(null));

        assertEquals(List.of("none"), handledIn);
    }

    /** The text of the one reply the session was sent. */
    private String answered() {
        ArgumentCaptor<Object> reply = ArgumentCaptor.forClass(Object.class);
        verify(messaging).convertAndSendToUser(anyString(), anyString(), reply.capture(), any(Map.class));
        return ((OutputMessage) reply.getValue()).getText();
    }

    private void handlerAnswers(boolean fails) throws Exception {
        when(processor.processEvent(anyString(), any())).thenAnswer(invocation -> {
            handledIn.add(tenantContext.current == null ? "none" : tenantContext.current.getId());
            if (fails) {
                throw new IllegalStateException("the handler failed");
            }
            return "ok";
        });
    }

    private static Tenant tenant(String id, boolean isDefault) {
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(id);
        when(tenant.isDefault()).thenReturn(isDefault);
        return tenant;
    }

    private static InputMessage message() {
        InputMessage message = mock(InputMessage.class);
        when(message.getFrom()).thenReturn("anna");
        when(message.getText()).thenReturn("hello");
        return message;
    }

    private static SimpMessageHeaderAccessor session(Tenant tenant) {
        SimpMessageHeaderAccessor headers = SimpMessageHeaderAccessor.create();
        headers.setSessionId("session-1");
        Map<String, Object> attributes = new HashMap<>();
        if (tenant != null) {
            attributes.put(WebsocketController.SESSION_TENANT_ATTRIBUTE, tenant);
        }
        headers.setSessionAttributes(attributes);
        return headers;
    }

    /** Binds a tenant for the length of a call, as the platform's context does. */
    private static final class RecordingTenantContext implements TenantContext {

        private final Set<String> suspended = new java.util.HashSet<>();
        private Tenant current;

        @Override
        public boolean isNotInitialized() {
            return current == null;
        }

        @Override
        public boolean isInitialized() {
            return current != null;
        }

        @Override
        public Tenant getCurrentTenant() {
            return current;
        }

        @Override
        public <Result, Exc extends Throwable> Result execute(Tenant tenant, CallableResultAndException<Result, Exc> callable) throws Exc {
            Tenant previous = current;
            current = tenant;
            try {
                return callable.call();
            } finally {
                current = previous;
            }
        }

        @Override
        public <Result, Exc extends Throwable> Result execute(String tenantId, CallableResultAndException<Result, Exc> callable) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <Result, Exc extends Throwable> List<TenantResult<Result>> executeForEachTenant(
                CallableResultAndException<Result, Exc> callable) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <Result, Exc extends Throwable> List<TenantResult<Result>> executeForEachMaintainedTenant(
                CallableResultAndException<Result, Exc> callable) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isSuspended(String tenantId) {
            return suspended.contains(tenantId);
        }

        @Override
        public <Result, Exc extends Throwable> Result executeScopedTo(Set<String> tenantIds,
                CallableResultAndException<Result, Exc> callable) {
            throw new UnsupportedOperationException();
        }
    }
}
