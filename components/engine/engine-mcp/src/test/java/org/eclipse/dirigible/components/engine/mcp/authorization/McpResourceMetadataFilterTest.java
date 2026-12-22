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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.eclipse.dirigible.commons.config.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * Which requests are answered the metadata of an MCP endpoint, and which are left to whoever
 * answered them before.
 */
class McpResourceMetadataFilterTest {

    private static final String ENABLED = "DIRIGIBLE_MCP_OAUTH_ENABLED";

    private static final String METADATA = "/.well-known/oauth-protected-resource";

    private final McpDiscoveryGate discovery = mock(McpDiscoveryGate.class);

    private final McpResourceMetadataFilter filter = new McpResourceMetadataFilter(discovery);

    @BeforeEach
    void setUp() {
        Configuration.set(ENABLED, "true");
        when(discovery.answers(any())).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        Configuration.set(ENABLED, "false");
    }

    @Test
    void anEndpointNamesThePlatformItWasReachedAtAsItsAuthorizationServer() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(get(METADATA + "/services/mcp/shop"), response, chain);

        assertEquals(200, response.getStatus());
        assertEquals(
                "{\"resource\":\"https://acme.example.com/services/mcp/shop\","
                        + "\"authorization_servers\":[\"https://acme.example.com\"],\"bearer_methods_supported\":[\"header\"]}",
                response.getContentAsString());
        assertTrue(response.getContentType()
                           .startsWith("application/json"));
        assertFalse(passedOn(chain));
    }

    @Test
    void theEndpointOfEveryApplicationTogetherIsAResourceOfItsOwn() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(get(METADATA + "/services/mcp"), response, new MockFilterChain());

        assertEquals(200, response.getStatus());
        assertTrue(response.getContentAsString()
                           .startsWith("{\"resource\":\"https://acme.example.com/services/mcp\","));
    }

    @Test
    void anAddressBelowAnEndpointIsNoResource() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(get(METADATA + "/services/mcp/shop/orders"), response, chain);

        assertEquals(404, response.getStatus());
        assertFalse(passedOn(chain));
    }

    @Test
    void theMetadataOfAnyOtherAddressIsLeftToTheLoginProfile() throws Exception {
        MockFilterChain root = new MockFilterChain();
        MockFilterChain rest = new MockFilterChain();
        MockFilterChain posted = new MockFilterChain();
        MockHttpServletRequest post = get(METADATA + "/services/mcp/shop");
        post.setMethod("POST");

        filter.doFilter(get(METADATA), new MockHttpServletResponse(), root);
        filter.doFilter(get(METADATA + "/services/java/shop"), new MockHttpServletResponse(), rest);
        filter.doFilter(post, new MockHttpServletResponse(), posted);

        assertTrue(passedOn(root));
        assertTrue(passedOn(rest));
        assertTrue(passedOn(posted));
    }

    @Test
    void whileThePlatformIsNoAuthorizationServerNothingChanges() throws Exception {
        Configuration.set(ENABLED, "false");
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(get(METADATA + "/services/mcp/shop"), new MockHttpServletResponse(), chain);

        assertTrue(passedOn(chain));
    }

    @Test
    void aTenantWithAssistantAccessOffHasNoEndpointToDescribe() throws Exception {
        when(discovery.answers(any())).thenReturn(false);
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(get(METADATA + "/services/mcp/shop"), response, chain);

        assertEquals(404, response.getStatus());
        assertEquals("", response.getContentAsString());
        assertFalse(passedOn(chain));
    }

    private static boolean passedOn(MockFilterChain chain) {
        return chain.getRequest() != null;
    }

    private static MockHttpServletRequest get(String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.setScheme("https");
        request.setServerName("acme.example.com");
        request.setServerPort(443);
        return request;
    }
}
