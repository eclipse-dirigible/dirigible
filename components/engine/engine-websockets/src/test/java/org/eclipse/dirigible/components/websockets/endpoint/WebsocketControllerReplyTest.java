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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.security.Principal;
import java.util.Map;

import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.websockets.message.InputMessage;
import org.eclipse.dirigible.components.websockets.message.OutputMessage;
import org.eclipse.dirigible.components.websockets.service.WebsocketProcessor;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageSendingOperations;

/**
 * What the controller answers is addressed to the session the frame came from, by the session's id
 * and never by its user's name: a name is unique within a tenant only, so an answer addressed to it
 * can reach a session of another tenant.
 */
class WebsocketControllerReplyTest {

    private static final String SESSION_ID = "session-of-the-asker";
    private static final Principal ANNA = () -> "anna";

    private final WebsocketProcessor processor = mock(WebsocketProcessor.class);
    private final SimpMessageSendingOperations messaging = mock(SimpMessageSendingOperations.class);
    private final WebsocketController controller = new WebsocketController(processor, mock(TenantContext.class), messaging);

    @Test
    void aReplyIsAddressedToTheAskingSessionNotToTheUsersName() throws Exception {
        when(processor.processEvent(anyString(), any())).thenReturn("ok");

        controller.onMessage("chat", message(), ANNA, session(SESSION_ID));

        ArgumentCaptor<Object> reply = ArgumentCaptor.forClass(Object.class);
        ArgumentCaptor<Map<String, Object>> headers = headersCaptor();
        verify(messaging).convertAndSendToUser(eq(SESSION_ID), eq("/queue/reply/chat"), reply.capture(), headers.capture());
        assertEquals("ok", ((OutputMessage) reply.getValue()).getText());
        assertEquals(SESSION_ID, SimpMessageHeaderAccessor.getSessionId(headers.getValue()));
    }

    @Test
    void aFailureIsAddressedToTheSessionWhoseMessageFailed() {
        controller.handleException("chat", new IllegalStateException("broken frame"), ANNA, session(SESSION_ID));

        ArgumentCaptor<Map<String, Object>> headers = headersCaptor();
        verify(messaging).convertAndSendToUser(eq(SESSION_ID), eq("/queue/errors/chat"), eq(WebsocketController.PROCESSING_FAILED),
                headers.capture());
        assertEquals(SESSION_ID, SimpMessageHeaderAccessor.getSessionId(headers.getValue()));
    }

    @Test
    void aFrameWithoutASessionIsAnsweredToNobody() throws Exception {
        when(processor.processEvent(anyString(), any())).thenReturn("ok");

        controller.onMessage("chat", message(), ANNA, session(null));

        verifyNoInteractions(messaging);
    }

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<Map<String, Object>> headersCaptor() {
        return ArgumentCaptor.forClass(Map.class);
    }

    private static InputMessage message() {
        InputMessage message = mock(InputMessage.class);
        when(message.getFrom()).thenReturn("anna");
        when(message.getText()).thenReturn("hello");
        return message;
    }

    private static SimpMessageHeaderAccessor session(String sessionId) {
        SimpMessageHeaderAccessor headers = SimpMessageHeaderAccessor.create();
        if (sessionId != null) {
            headers.setSessionId(sessionId);
        }
        return headers;
    }
}
