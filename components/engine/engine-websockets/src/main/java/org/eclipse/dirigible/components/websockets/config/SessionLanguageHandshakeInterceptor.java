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

import java.util.Map;

import org.eclipse.dirigible.components.base.i18n.EffectiveLanguage;
import org.eclipse.dirigible.components.websockets.endpoint.WebsocketController;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

/**
 * Records on a STOMP session the language it was opened in (#9692): the handshake's
 * {@code Accept-Language} - the user's Region &amp; Language - negotiated against the offered
 * languages. A frame is not an HTTP request and carries no language of its own, so the handshake is
 * the one place the user's language reaches the server; the attribute travels to every frame of the
 * session, as the origin mark of {@link CrossOriginHandshakeInterceptor} does, and
 * {@link WebsocketController} binds it for the handler. A handshake naming no offered language
 * records none.
 */
class SessionLanguageHandshakeInterceptor implements HandshakeInterceptor {

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler wsHandler,
            Map<String, Object> attributes) {
        if (request instanceof ServletServerHttpRequest servletRequest) {
            EffectiveLanguage.find(servletRequest.getServletRequest())
                             .ifPresent(language -> attributes.put(WebsocketController.SESSION_LANGUAGE_ATTRIBUTE, language));
        }
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler wsHandler, Exception exception) {
        // the language is recorded before the handshake; nothing to clean up
    }
}
