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
 * The Model Context Protocol endpoint of an application: {@code POST /services/mcp/<project>}, one
 * JSON-RPC message per request, answered as JSON. An AI assistant lists the application's tools and
 * calls them here on behalf of the signed-in user.
 *
 * <p>
 * The endpoint is a secured one: the security chain has required the sign-in, by whatever the
 * deployment accepts, before a message is read. It answers POST only, opens no stream and keeps no
 * session.
 *
 * <p>
 * The one public type of the module: the release build's javadoc refuses a module that has none.
 */
@RestController
public class McpEndpoint {

    private static final String ENDPOINT = "/" + BaseEndpoint.PREFIX_ENDPOINT_SECURED + "mcp/{project}";

    private final McpServer server;

    McpEndpoint(McpServer server) {
        this.server = server;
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
        McpAnswer answer = server.handle(project, message, request, response);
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
