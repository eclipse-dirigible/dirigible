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
import java.time.Instant;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Optional;
import java.util.Set;
import org.eclipse.dirigible.components.base.tenant.TenantNotFoundException;
import org.eclipse.dirigible.components.base.util.AuthoritiesUtil;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Accepts the access token of a connection at the MCP endpoint it was issued for, and nowhere else.
 *
 * <p>
 * The filter looks only at requests to an MCP endpoint that carry a token of this platform's own
 * making; anything else - a session, a token of the identity provider - passes to the login profile
 * as before. Such a token is accepted when its connection has not ended, the address of the request
 * is the one the connection was allowed for, the request is in the connection's tenant and the
 * person's roles are known. The rest of the request then runs as that person, in that tenant, with
 * the roles the person holds now.
 *
 * <p>
 * Because the token is recognised only here, every other address of the platform treats it as what
 * it is there: nothing. The REST API of the same application answers it as it answers a stranger.
 */
final class McpTokenFilter extends OncePerRequestFilter {

    private static final String BEARER = "bearer ";

    private final McpConnections connections;

    private final McpTenants tenants;

    private final PersonRoles roles;

    private final McpDiscoveryGate discovery;

    McpTokenFilter(McpConnections connections, McpTenants tenants, PersonRoles roles, McpDiscoveryGate discovery) {
        this.connections = connections;
        this.tenants = tenants;
        this.roles = roles;
        this.discovery = discovery;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !McpChallenge.isForEndpoint(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = tokenOf(request);
        // a tenant whose assistant access is off has no sign-in to point a refused token to
        if (token == null || !McpOAuth.enabled() || !discovery.answers(request)) {
            chain.doFilter(request, response);
            return;
        }
        Optional<McpConnections.Access> verified = connections.verify(token)
                                                              .filter(access -> access.resource()
                                                                                      .equals(McpUrls.resourceOf(request))
                                                                      && tenants.serves(access.tenantId()));
        if (verified.isEmpty()) {
            McpChallenge.tokenRefused(request, response);
            return;
        }
        McpConnections.Access access = verified.get();
        Optional<Set<String>> held = roles.of(access, Instant.now());
        if (held.isEmpty()) {
            McpChallenge.tokenRefused(request, response);
            return;
        }
        connections.used(access);
        try {
            tenants.in(access.tenantId(), () -> {
                serve(access, held.get(), request, response, chain);
                return null;
            });
        } catch (TenantNotFoundException e) {
            if (response.isCommitted()) {
                throw e;
            }
            // this instance does not know the connection's tenant: the request was not served
            McpChallenge.tokenRefused(request, response);
        } catch (ServletException | IOException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new ServletException(e);
        }
    }

    private static void serve(McpConnections.Access access, Set<String> held, HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        SecurityContext previous = SecurityContextHolder.getContext();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new McpTokenAuthentication(access.username(), access.connectionId(), access.clientId(),
                access.clientName(), AuthoritiesUtil.toAuthorities(held)));
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(new WithoutAuthorization(request), response);
        } finally {
            SecurityContextHolder.setContext(previous);
        }
    }

    /** The token of a request, when it is one of this platform's own access tokens. */
    private static String tokenOf(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || header.length() <= BEARER.length() || !header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return null;
        }
        String token = header.substring(BEARER.length())
                             .trim();
        return token.startsWith(OpaqueTokens.ACCESS) ? token : null;
    }

    /**
     * The request without its token: the token has been judged here, and the login profile's own bearer
     * handling, further down the chain, would refuse the request for a token it cannot read.
     */
    private static final class WithoutAuthorization extends HttpServletRequestWrapper {

        WithoutAuthorization(HttpServletRequest request) {
            super(request);
        }

        @Override
        public String getHeader(String name) {
            return HttpHeaders.AUTHORIZATION.equalsIgnoreCase(name) ? null : super.getHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return HttpHeaders.AUTHORIZATION.equalsIgnoreCase(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            return Collections.enumeration(Collections.list(super.getHeaderNames())
                                                      .stream()
                                                      .filter(name -> !HttpHeaders.AUTHORIZATION.equalsIgnoreCase(name))
                                                      .toList());
        }
    }
}
