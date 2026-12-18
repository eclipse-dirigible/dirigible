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
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Tells an assistant that calls an MCP endpoint without a sign-in where its user signs in. It runs
 * once the login profile has authenticated whatever the request carries, and answers only a request
 * that carries nothing: the profile's own answer to it - a redirect to a login page - is of no use
 * to a program. Where the tenant has assistant access off, nothing is said: the tenant has no MCP
 * endpoint.
 */
final class McpChallengeFilter extends OncePerRequestFilter {

    private final McpDiscoveryGate discovery;

    McpChallengeFilter(McpDiscoveryGate discovery) {
        this.discovery = discovery;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !McpChallenge.isForEndpoint(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext()
                                                             .getAuthentication();
        boolean signedIn =
                authentication != null && authentication.isAuthenticated() && !(authentication instanceof AnonymousAuthenticationToken);
        if (signedIn || !discovery.answers(request)) {
            chain.doFilter(request, response);
            return;
        }
        McpChallenge.signInRequired(request, response);
    }
}
