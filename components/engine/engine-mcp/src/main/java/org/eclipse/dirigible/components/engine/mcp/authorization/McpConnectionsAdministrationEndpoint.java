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
import org.eclipse.dirigible.components.base.http.roles.ApplicationRoles;
import org.eclipse.dirigible.components.base.http.roles.Roles.RoleNames;
import org.eclipse.dirigible.components.engine.mcp.administration.McpAdministration;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The connections of everybody in the tenant the request is in, for the people who administer
 * assistant access there: who allowed which assistant to use which application, and the way to end
 * any of them. Ending takes effect on the assistant's next call.
 */
@RestController
@RolesAllowed({ApplicationRoles.OWNER, RoleNames.ADMINISTRATOR, RoleNames.OPERATOR})
class McpConnectionsAdministrationEndpoint {

    private final McpConnections connections;

    private final McpTenants tenants;

    McpConnectionsAdministrationEndpoint(McpConnections connections, McpTenants tenants) {
        this.connections = connections;
        this.tenants = tenants;
    }

    /**
     * Lists the connections of the tenant.
     *
     * @param person only the connections of this person, matched ignoring case; all when absent
     * @return the connections, the newest first
     */
    @GetMapping(McpAdministration.CONNECTIONS)
    List<Map<String, Object>> list(@RequestParam(name = "person", required = false) String person) {
        return connections.ofTenant(tenants.current()
                                           .getId())
                          .stream()
                          .filter(connection -> person == null || person.isBlank() || connection.username()
                                                                                                .equalsIgnoreCase(person.trim()))
                          .map(McpConnectionsAdministrationEndpoint::shown)
                          .toList();
    }

    /**
     * Ends a connection of the tenant.
     *
     * @param id the connection
     * @param request the request of the administrator
     * @return 204, or 404 when the tenant has no such connection
     */
    @DeleteMapping(McpAdministration.CONNECTIONS + "/{id}")
    ResponseEntity<Void> end(@PathVariable("id") long id, HttpServletRequest request) {
        boolean ended = connections.endInTenant(id, tenants.current()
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
        shown.put("person", connection.username());
        shown.put("clientName", connection.clientName());
        shown.put("clientHost", McpUrls.hostOf(connection.clientId()));
        shown.put("application", applicationOf(connection.resource()));
        shown.put("resource", connection.resource());
        shown.put("createdAt", connection.createdAt()
                                         .toString());
        shown.put("lastUsedAt", connection.lastUsedAt() == null ? null
                : connection.lastUsedAt()
                            .toString());
        return shown;
    }

    /**
     * The application a connection's endpoint serves: the segment after the MCP path, {@code null} for
     * the endpoint of every application.
     */
    private static String applicationOf(String resource) {
        String marker = McpOAuth.RESOURCE_PATH + "/";
        int at = resource.indexOf(marker);
        return at < 0 ? null : resource.substring(at + marker.length());
    }
}
