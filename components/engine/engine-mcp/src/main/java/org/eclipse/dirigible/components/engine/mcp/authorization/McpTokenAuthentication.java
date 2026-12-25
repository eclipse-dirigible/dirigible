/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.authorization;

import java.util.Collection;
import org.eclipse.dirigible.components.engine.mcp.administration.AssistantAuthentication;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;

/**
 * The caller of an MCP endpoint that presented a token of a connection: the person who allowed the
 * connection, with the roles the person holds in the application at this call. It lives for the one
 * request and is never kept in a session.
 */
final class McpTokenAuthentication extends AbstractAuthenticationToken implements AssistantAuthentication {

    private static final long serialVersionUID = 1L;

    private final String username;

    private final long connectionId;

    private final String clientId;

    private final String clientName;

    McpTokenAuthentication(String username, long connectionId, String clientId, String clientName,
            Collection<? extends GrantedAuthority> authorities) {
        super(authorities);
        this.username = username;
        this.connectionId = connectionId;
        this.clientId = clientId;
        this.clientName = clientName;
        setAuthenticated(true);
    }

    @Override
    public Object getPrincipal() {
        return username;
    }

    @Override
    public Object getCredentials() {
        return "";
    }

    @Override
    public long connectionId() {
        return connectionId;
    }

    @Override
    public String clientId() {
        return clientId;
    }

    @Override
    public String clientName() {
        return clientName;
    }
}
