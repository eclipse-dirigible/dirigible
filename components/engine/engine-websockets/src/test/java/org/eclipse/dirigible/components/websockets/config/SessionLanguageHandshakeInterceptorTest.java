/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.websockets.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.HashMap;
import java.util.Map;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.websockets.endpoint.WebsocketController;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.socket.WebSocketHandler;

/**
 * A session records the language its handshake asked for, negotiated against the offered ones
 * (#9692); a handshake naming none records none.
 */
class SessionLanguageHandshakeInterceptorTest {

    private final SessionLanguageHandshakeInterceptor interceptor = new SessionLanguageHandshakeInterceptor();
    private final Map<String, Object> attributes = new HashMap<>();

    @BeforeEach
    void offerTheShippedLanguages() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
    }

    @AfterEach
    void removeTheLanguages() {
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
    }

    @Test
    void aHandshakeInBulgarianRecordsBulgarian() {
        assertTrue(handshake("bg-BG,bg;q=0.9"));
        assertEquals("bg", attributes.get(WebsocketController.SESSION_LANGUAGE_ATTRIBUTE));
    }

    @Test
    void aHandshakeWithoutALanguageRecordsNone() {
        assertTrue(handshake(null));
        assertFalse(attributes.containsKey(WebsocketController.SESSION_LANGUAGE_ATTRIBUTE));
    }

    @Test
    void aHandshakeInALanguageNotOfferedRecordsNone() {
        assertTrue(handshake("de"));
        assertFalse(attributes.containsKey(WebsocketController.SESSION_LANGUAGE_ATTRIBUTE));
    }

    private boolean handshake(String acceptLanguage) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/stomp");
        if (acceptLanguage != null) {
            request.addHeader("Accept-Language", acceptLanguage);
        }
        return interceptor.beforeHandshake(new ServletServerHttpRequest(request), mock(ServerHttpResponse.class),
                mock(WebSocketHandler.class), attributes);
    }
}
