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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.ObjectMapper;

/**
 * Answers the protected resource metadata of an MCP endpoint (RFC 9728): which authorization server
 * issues its tokens - the platform itself, at the address it was reached at.
 *
 * <p>
 * It is a filter and no controller because an OIDC login profile brings a metadata document of its
 * own for every path under the well-known address, from a filter of its chain, and that document
 * names no authorization server. This one answers first, for the MCP endpoints only; every other
 * path, and every path while the platform is no authorization server, is left as it was.
 *
 * <p>
 * The document is public and says nothing about an application: it is the same for an address no
 * application answers at.
 */
final class McpResourceMetadataFilter extends OncePerRequestFilter {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String ROOT = McpOAuth.PROTECTED_RESOURCE_METADATA + McpOAuth.RESOURCE_PATH;

    private final McpDiscoveryGate discovery;

    McpResourceMetadataFilter(McpDiscoveryGate discovery) {
        this.discovery = discovery;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !HttpMethod.GET.matches(request.getMethod()) || !McpChallenge.isAtOrUnder(McpUrls.pathOf(request), ROOT);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!McpOAuth.enabled()) {
            chain.doFilter(request, response);
            return;
        }
        if (!discovery.answers(request)) {
            // the tenant has assistant access off: it has no MCP endpoint to describe
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        String base = McpUrls.baseOf(request);
        String endpoint = McpUrls.pathOf(request)
                                 .substring(McpOAuth.PROTECTED_RESOURCE_METADATA.length());
        Optional<String> resource = McpUrls.canonicalResource(base + endpoint)
                                           .filter(canonical -> McpUrls.isResource(base, canonical));
        if (resource.isEmpty()) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("resource", resource.get());
        metadata.put("authorization_servers", List.of(base));
        metadata.put("bearer_methods_supported", List.of("header"));
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        JSON.writeValue(response.getOutputStream(), metadata);
    }
}
