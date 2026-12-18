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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.callable.CallableResultAndException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Where an access token of a connection is accepted, and as whom the call then runs.
 */
class McpTokenFilterTest {

    private static final String ENABLED = "DIRIGIBLE_MCP_OAUTH_ENABLED";

    private static final String TOKEN = "mcpat_token";

    private static final String SHOP = "/services/mcp/shop";

    private final McpConnections connections = mock(McpConnections.class);

    private final McpTenants tenants = mock(McpTenants.class);

    private final PersonRoles roles = mock(PersonRoles.class);

    private final McpDiscoveryGate discovery = mock(McpDiscoveryGate.class);

    private final McpTokenFilter filter = new McpTokenFilter(connections, tenants, roles, discovery);

    private final McpConnections.Access access = new McpConnections.Access(7, "acme", "ada", "https://acme.example.com/services/mcp/shop",
            List.of("reader"), Instant.now(), null, "https://assistant.example.com/client.json", "Assistant");

    @BeforeEach
    void setUp() throws Exception {
        Configuration.set(ENABLED, "true");
        when(connections.verify(TOKEN)).thenReturn(Optional.of(access));
        when(tenants.serves("acme")).thenReturn(true);
        when(tenants.in(eq("acme"), any())).thenAnswer(invocation -> invocation.getArgument(1, CallableResultAndException.class)
                                                                               .call());
        when(roles.of(eq(access), any())).thenReturn(Optional.of(Set.of("reader")));
        when(discovery.answers(any())).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        Configuration.set(ENABLED, "false");
        SecurityContextHolder.clearContext();
    }

    @Test
    void aTokenCallsItsOwnApplicationAsItsPersonWithThePersonsRoles() throws Exception {
        AtomicReference<Authentication> seen = new AtomicReference<>();
        AtomicReference<String> header = new AtomicReference<>("unset");
        FilterChain chain = (request, response) -> {
            seen.set(SecurityContextHolder.getContext()
                                          .getAuthentication());
            header.set(((HttpServletRequest) request).getHeader(HttpHeaders.AUTHORIZATION));
        };
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request(SHOP, "Bearer " + TOKEN), response, chain);

        assertEquals(200, response.getStatus());
        assertNotNull(seen.get());
        assertEquals("ada", seen.get()
                                .getName());
        assertTrue(seen.get()
                       .isAuthenticated());
        assertEquals(List.of("ROLE_reader"), seen.get()
                                                 .getAuthorities()
                                                 .stream()
                                                 .map(GrantedAuthority::getAuthority)
                                                 .toList());
        // the login profile's own bearer handling does not see a token it cannot read
        assertNull(header.get());
        verify(connections).used(access);
        // the person is not left signed in on the thread
        assertNull(SecurityContextHolder.getContext()
                                        .getAuthentication());
    }

    @Test
    void aTokenIsRefusedAtAnotherApplicationsEndpoint() throws Exception {
        assertRefused(request("/services/mcp/payroll", "Bearer " + TOKEN));
        // nor the endpoint of every application together, which is a resource of its own
        assertRefused(request("/services/mcp", "Bearer " + TOKEN));
    }

    @Test
    void aTokenIsRefusedOnAnotherHost() throws Exception {
        MockHttpServletRequest request = request(SHOP, "Bearer " + TOKEN);
        request.setServerName("globex.example.com");

        assertRefused(request);
    }

    @Test
    void aTokenIsRefusedOutsideItsTenant() throws Exception {
        when(tenants.serves("acme")).thenReturn(false);

        assertRefused(request(SHOP, "Bearer " + TOKEN));
    }

    @Test
    void aTokenNobodyKnowsIsRefused() throws Exception {
        when(connections.verify(TOKEN)).thenReturn(Optional.empty());

        assertRefused(request(SHOP, "Bearer " + TOKEN));
    }

    @Test
    void aTokenOfAPersonWhoseRolesAreNoLongerKnownIsRefused() throws Exception {
        when(roles.of(eq(access), any())).thenReturn(Optional.empty());

        assertRefused(request(SHOP, "Bearer " + TOKEN));
    }

    @Test
    void theRestApiDoesNotKnowTheToken() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletRequest request = request("/services/java/shop/gen/api/Orders", "Bearer " + TOKEN);

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        // passed on untouched, to a login profile that reads it as a stranger's token
        assertEquals(request, chain.getRequest());
        assertNull(SecurityContextHolder.getContext()
                                        .getAuthentication());
        verify(connections, never()).verify(anyString());
    }

    @Test
    void aTokenDoesNotReachTheConfirmationOfAProposal() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletRequest request = request("/services/security/mcp/proposals/7/confirm", "Bearer " + TOKEN);
        request.setMethod("POST");

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        // a proposal is confirmed by its person signed in to the application, never by the assistant that
        // made it
        assertEquals(request, chain.getRequest());
        assertNull(SecurityContextHolder.getContext()
                                        .getAuthentication());
        verify(connections, never()).verify(anyString());
    }

    @Test
    void whatIsNoTokenOfThePlatformIsLeftToTheLoginProfile() throws Exception {
        for (String authorization : new String[] {null, "Basic YWRtaW46YWRtaW4=", "Bearer eyJhbGciOiJSUzI1NiJ9.e30.x", "Bearer"}) {
            MockFilterChain chain = new MockFilterChain();
            MockHttpServletRequest request = request(SHOP, authorization);

            filter.doFilter(request, new MockHttpServletResponse(), chain);

            assertEquals(request, chain.getRequest());
        }
        verify(connections, never()).verify(anyString());
    }

    @Test
    void whileTheFeatureIsOffATokenIsNotLookedAt() throws Exception {
        Configuration.set(ENABLED, "false");
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletRequest request = request(SHOP, "Bearer " + TOKEN);

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertEquals(request, chain.getRequest());
        verify(connections, never()).verify(anyString());
    }

    @Test
    void inATenantWhoseAssistantAccessIsOffATokenIsNotLookedAt() throws Exception {
        when(discovery.answers(any())).thenReturn(false);
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockHttpServletRequest request = request(SHOP, "Bearer " + TOKEN);

        filter.doFilter(request, response, chain);

        // left to the login profile, which knows no such token: no sign-in is pointed to
        assertEquals(request, chain.getRequest());
        assertNull(response.getHeader(HttpHeaders.WWW_AUTHENTICATE));
        verify(connections, never()).verify(anyString());
    }

    private void assertRefused(MockHttpServletRequest request) throws Exception {
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, chain);

        assertEquals(401, response.getStatus());
        String challenge = response.getHeader(HttpHeaders.WWW_AUTHENTICATE);
        assertNotNull(challenge);
        assertTrue(challenge.startsWith("Bearer error=\"invalid_token\""), challenge);
        assertTrue(challenge.contains("resource_metadata=\"https://" + request.getServerName() + "/.well-known/oauth-protected-resource"
                + request.getRequestURI() + "\""), challenge);
        assertNull(chain.getRequest());
        assertFalse(response.isCommitted() && response.getContentAsString()
                                                      .contains(TOKEN));
        verify(connections, never()).used(any());
    }

    private static MockHttpServletRequest request(String path, String authorization) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setScheme("https");
        request.setServerName("acme.example.com");
        request.setServerPort(443);
        if (authorization != null) {
            request.addHeader(HttpHeaders.AUTHORIZATION, authorization);
        }
        return request;
    }
}
