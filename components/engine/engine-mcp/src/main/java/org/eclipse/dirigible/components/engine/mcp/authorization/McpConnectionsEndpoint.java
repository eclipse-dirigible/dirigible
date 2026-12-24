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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The connections the signed-in person has allowed in the tenant they work in: which assistant uses
 * which application on their behalf, and the way to end one. Ending takes effect on the assistant's
 * next call.
 */
@RestController
class McpConnectionsEndpoint {

    private final McpConnections connections;

    private final McpTenants tenants;

    McpConnectionsEndpoint(McpConnections connections, McpTenants tenants) {
        this.connections = connections;
        this.tenants = tenants;
    }

    /**
     * Lists the person's connections.
     *
     * @param request the request of the signed-in person
     * @return the connections, the newest first
     */
    @GetMapping(McpOAuth.CONNECTIONS)
    List<Map<String, Object>> list(HttpServletRequest request) {
        McpDiscoveryEndpoint.requireEnabled();
        return connections.of(tenants.current()
                                     .getId(),
                request.getRemoteUser())
                          .stream()
                          .map(McpConnectionsEndpoint::shown)
                          .toList();
    }

    /**
     * Ends one of the person's connections.
     *
     * @param id the connection
     * @param request the request of the signed-in person
     * @return 204, or 404 when the person has no such connection
     */
    @DeleteMapping(McpOAuth.CONNECTIONS + "/{id}")
    ResponseEntity<Void> end(@PathVariable("id") long id, HttpServletRequest request) {
        McpDiscoveryEndpoint.requireEnabled();
        boolean ended = connections.end(id, tenants.current()
                                                   .getId(),
                request.getRemoteUser());
        return ended ? ResponseEntity.noContent()
                                     .build()
                : ResponseEntity.notFound()
                                .build();
    }

    private static Map<String, Object> shown(McpConnections.Summary connection) {
        Map<String, Object> shown = new LinkedHashMap<>();
        shown.put("id", connection.id());
        shown.put("clientName", connection.clientName());
        shown.put("clientId", connection.clientId());
        shown.put("resource", connection.resource());
        shown.put("createdAt", connection.createdAt()
                                         .toString());
        shown.put("lastUsedAt", connection.lastUsedAt() == null ? null
                : connection.lastUsedAt()
                            .toString());
        return shown;
    }
}
