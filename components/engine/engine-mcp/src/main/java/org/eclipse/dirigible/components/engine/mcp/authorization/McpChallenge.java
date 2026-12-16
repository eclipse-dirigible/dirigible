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

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;

/**
 * The answer to a call of an MCP endpoint that carries nothing the endpoint accepts: 401, with the
 * address of the endpoint's protected resource metadata (RFC 9728), from which an assistant learns
 * where its user signs in.
 */
final class McpChallenge {

    private McpChallenge() {}

    /**
     * Whether a request is sent to an MCP endpoint.
     *
     * @param request the request
     * @return {@code true} for the MCP path and under it
     */
    static boolean isForEndpoint(HttpServletRequest request) {
        return isAtOrUnder(McpUrls.pathOf(request), McpOAuth.RESOURCE_PATH);
    }

    /**
     * Whether a path is another one or lies below it.
     *
     * @param path the path
     * @param root the other path, without a trailing slash
     * @return {@code true} when it is; a path that merely starts with the same letters is not
     */
    static boolean isAtOrUnder(String path, String root) {
        return path.equals(root) || path.startsWith(root + "/");
    }

    /**
     * Asks the caller to sign its user in.
     *
     * @param request the request
     * @param response the response
     */
    static void signInRequired(HttpServletRequest request, HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer " + metadataOf(request));
    }

    /**
     * Refuses the token of a call. The answer is the same whatever is wrong with the token - unknown,
     * expired, ended, issued for another application or another tenant - so it tells a caller nothing
     * about tokens it does not own.
     *
     * @param request the request
     * @param response the response
     */
    static void tokenRefused(HttpServletRequest request, HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setHeader(HttpHeaders.WWW_AUTHENTICATE,
                "Bearer error=\"invalid_token\", error_description=\"The access token is not accepted here\", " + metadataOf(request));
    }

    private static String metadataOf(HttpServletRequest request) {
        return "resource_metadata=\"" + McpUrls.baseOf(request) + McpOAuth.PROTECTED_RESOURCE_METADATA + McpUrls.pathOf(request) + "\"";
    }
}
