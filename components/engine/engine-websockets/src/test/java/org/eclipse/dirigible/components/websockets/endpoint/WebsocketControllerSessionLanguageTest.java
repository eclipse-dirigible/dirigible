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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.security.Principal;
import java.util.HashMap;
import java.util.Map;

import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.eclipse.dirigible.components.websockets.message.InputMessage;
import org.eclipse.dirigible.components.websockets.service.WebsocketProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageSendingOperations;

/**
 * A frame is handled for the session's user, in the language the session was opened in (#9692), and
 * leaves the pooled thread as it found it - also when the handler throws.
 */
class WebsocketControllerSessionLanguageTest {

    private final Map<String, String> seen = new HashMap<>();

    @AfterEach
    void clearThread() {
        ThreadLanguage.clear();
    }

    @Test
    void aFrameIsHandledForTheSessionsUserInTheSessionsLanguage() throws Exception {
        WebsocketController controller =
                new WebsocketController(recordingProcessor(false), mock(TenantContext.class), mock(SimpMessageSendingOperations.class));

        controller.onMessage("chat", message(), user("anna"), session("bg"));

        assertEquals("anna", seen.get("user"));
        assertEquals("bg", seen.get("language"));
    }

    @Test
    void aSessionWithoutALanguageIsHandledInNoneNotInWhatTheThreadHad() throws Exception {
        WebsocketController controller =
                new WebsocketController(recordingProcessor(false), mock(TenantContext.class), mock(SimpMessageSendingOperations.class));
        ThreadLanguage.set("de");

        controller.onMessage("chat", message(), user("anna"), session(null));

        assertEquals("none", seen.get("language"));
        assertEquals("true", seen.get("boundToNone"));
    }

    @Test
    void theThreadsBindingIsBackAfterTheFrameAlsoWhenTheHandlerThrows() throws Exception {
        ThreadLanguage.set("de");

        new WebsocketController(recordingProcessor(false), mock(TenantContext.class), mock(SimpMessageSendingOperations.class)).onMessage(
                "chat", message(), user("anna"), session("bg"));
        assertEquals("de", ThreadLanguage.get()
                                         .orElse(null));
        assertTrue(OriginatingUser.get()
                                  .isEmpty());

        new WebsocketController(recordingProcessor(true), mock(TenantContext.class), mock(SimpMessageSendingOperations.class)).onMessage(
                "chat", message(), user("anna"), session("bg"));
        assertEquals("bg", seen.get("language"), "the failing handler ran in the session's language");
        assertEquals("de", ThreadLanguage.get()
                                         .orElse(null));
        assertTrue(OriginatingUser.get()
                                  .isEmpty());
    }

    @Test
    void anErrorIsHandledForTheSessionsUserInTheSessionsLanguage() throws Exception {
        WebsocketController controller =
                new WebsocketController(recordingProcessor(false), mock(TenantContext.class), mock(SimpMessageSendingOperations.class));

        controller.handleException("chat", new IllegalStateException("broken frame"), user("anna"), session("bg"));

        assertEquals("anna", seen.get("user"));
        assertEquals("bg", seen.get("language"));
        assertTrue(ThreadLanguage.get()
                                 .isEmpty());
    }

    private WebsocketProcessor recordingProcessor(boolean fails) throws Exception {
        WebsocketProcessor processor = mock(WebsocketProcessor.class);
        when(processor.processEvent(anyString(), any())).thenAnswer(invocation -> {
            seen.put("user", OriginatingUser.get()
                                            .orElse("none"));
            seen.put("language", ThreadLanguage.get()
                                               .orElse("none"));
            seen.put("boundToNone", String.valueOf(ThreadLanguage.isBoundToNone()));
            if (fails) {
                throw new IllegalStateException("the handler failed");
            }
            return "ok";
        });
        return processor;
    }

    private static InputMessage message() {
        InputMessage message = mock(InputMessage.class);
        when(message.getFrom()).thenReturn("anna");
        when(message.getText()).thenReturn("hello");
        return message;
    }

    private static Principal user(String name) {
        return () -> name;
    }

    private static SimpMessageHeaderAccessor session(String language) {
        SimpMessageHeaderAccessor headers = SimpMessageHeaderAccessor.create();
        Map<String, Object> attributes = new HashMap<>();
        if (language != null) {
            attributes.put(WebsocketController.SESSION_LANGUAGE_ATTRIBUTE, language);
        }
        headers.setSessionAttributes(attributes);
        return headers;
    }
}
