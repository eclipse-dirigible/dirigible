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

import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.websockets.endpoint.WebsocketController;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

/**
 * Records the tenant a websocket session is opened in.
 *
 * <p>
 * A frame is handled on a pooled thread of the messaging channel, outside any request, so nothing
 * resolves a tenant for it. The handshake is an HTTP request - the websocket upgrade, or the SockJS
 * transport request that creates the session - and runs inside the tenant the platform resolved for
 * it. That tenant is kept in the session's attributes, where {@link WebsocketController} reads it
 * for every frame of the session.
 */
class SessionTenantHandshakeInterceptor implements HandshakeInterceptor {

    private final TenantContext tenantContext;

    SessionTenantHandshakeInterceptor(TenantContext tenantContext) {
        this.tenantContext = tenantContext;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler wsHandler,
            Map<String, Object> attributes) {
        if (tenantContext.isInitialized()) {
            attributes.put(WebsocketController.SESSION_TENANT_ATTRIBUTE, tenantContext.getCurrentTenant());
        }
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler wsHandler, Exception exception) {
        // the tenant is recorded before the handshake; nothing to clean up
    }
}
