/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp;

import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The Model Context Protocol endpoints: {@code POST /services/mcp/<project>} for one application
 * and {@code POST /services/mcp} for the group of every application, one JSON-RPC message per
 * request, answered as JSON. An AI assistant lists the tools and calls them here on behalf of the
 * signed-in user. The group adds no tool of its own: it offers each application's tools under
 * {@code <project>__<tool>} and calls them as the application's own endpoint does.
 *
 * <p>
 * The endpoint is a secured one: the security chain has required the sign-in, by whatever the
 * deployment accepts, before a message is read, and the tenant's assistant access has to admit the
 * caller - off, the tenant has no MCP endpoint. It answers POST only, opens no stream and keeps no
 * session.
 *
 * <p>
 * The one public type of the module: the release build's javadoc refuses a module that has none.
 */
@RestController
public class McpEndpoint {

    private static final String GROUP_ENDPOINT = "/" + BaseEndpoint.PREFIX_ENDPOINT_SECURED + "mcp";

    private static final String ENDPOINT = GROUP_ENDPOINT + "/{project}";

    private final McpServer server;

    private final ToolCallGuard guard;

    McpEndpoint(McpServer server, ToolCallGuard guard) {
        this.server = server;
        this.guard = guard;
    }

    /**
     * Answers one message sent to an application.
     *
     * @param project the application
     * @param message the JSON-RPC message
     * @param request the request
     * @param response the response
     * @return the JSON-RPC response, or 202 without a body for a notification
     */
    @PostMapping(ENDPOINT)
    ResponseEntity<String> message(@PathVariable("project") String project, @RequestBody(required = false) byte[] message,
            HttpServletRequest request, HttpServletResponse response) {
        return answered(guard.refusal(request)
                             .orElseGet(() -> server.handle(project, message, request, response)));
    }

    /**
     * Answers one message sent to the group of every application.
     *
     * @param message the JSON-RPC message
     * @param request the request
     * @param response the response
     * @return the JSON-RPC response, or 202 without a body for a notification
     */
    @PostMapping(GROUP_ENDPOINT)
    ResponseEntity<String> groupMessage(@RequestBody(required = false) byte[] message, HttpServletRequest request,
            HttpServletResponse response) {
        return answered(guard.refusal(request)
                             .orElseGet(() -> server.handleGroup(message, request, response)));
    }

    private static ResponseEntity<String> answered(McpAnswer answer) {
        if (answer.body() == null) {
            return ResponseEntity.status(answer.status())
                                 .build();
        }
        return ResponseEntity.status(answer.status())
                             .contentType(MediaType.APPLICATION_JSON)
                             .body(answer.body()
                                         .toString());
    }

}
