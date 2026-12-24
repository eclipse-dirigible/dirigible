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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;

import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.websockets.endpoint.WebsocketController;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.socket.WebSocketHandler;

/** A session records the tenant its handshake ran in; a handshake in no tenant records none. */
class SessionTenantHandshakeInterceptorTest {

    private final TenantContext tenantContext = mock(TenantContext.class);
    private final SessionTenantHandshakeInterceptor interceptor = new SessionTenantHandshakeInterceptor(tenantContext);
    private final Map<String, Object> attributes = new HashMap<>();

    @Test
    void aHandshakeInATenantRecordsThatTenant() {
        Tenant tenant = mock(Tenant.class);
        when(tenantContext.isInitialized()).thenReturn(true);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);

        assertTrue(handshake());

        assertSame(tenant, attributes.get(WebsocketController.SESSION_TENANT_ATTRIBUTE));
    }

    @Test
    void aHandshakeInNoTenantRecordsNone() {
        when(tenantContext.isInitialized()).thenReturn(false);

        assertTrue(handshake());

        assertFalse(attributes.containsKey(WebsocketController.SESSION_TENANT_ATTRIBUTE));
    }

    private boolean handshake() {
        return interceptor.beforeHandshake(new ServletServerHttpRequest(new MockHttpServletRequest("GET", "/stomp")),
                mock(ServerHttpResponse.class), mock(WebSocketHandler.class), attributes);
    }
}
