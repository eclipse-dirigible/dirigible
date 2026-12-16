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
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/**
 * The addresses the authorization compares.
 */
class McpUrlsTest {

    @Test
    void thePlatformsAddressLeavesOutThePortOfItsScheme() {
        assertEquals("https://acme.example.com", McpUrls.baseOf(request("https", "Acme.Example.com", 443, "/")));
        assertEquals("http://localhost:8080", McpUrls.baseOf(request("http", "localhost", 8080, "/")));
    }

    @Test
    void theResourceOfARequestIsItsAddressWithoutATrailingSlash() {
        assertEquals("https://acme.example.com/services/mcp/shop",
                McpUrls.resourceOf(request("https", "acme.example.com", 443, "/services/mcp/shop/")));
    }

    @Test
    void aResourceIsComparedInOneSpelling() {
        assertEquals(Optional.of("https://acme.example.com/services/mcp/shop"),
                McpUrls.canonicalResource("HTTPS://Acme.Example.com:443/services/mcp/shop/"));
        assertEquals(Optional.of("http://localhost:8080/services/mcp/shop"),
                McpUrls.canonicalResource("http://localhost:8080/services/mcp/shop"));
    }

    @Test
    void aResourceIsAnAbsoluteAddressWithoutQueryOrFragment() {
        assertTrue(McpUrls.canonicalResource("/services/mcp/shop")
                          .isEmpty());
        assertTrue(McpUrls.canonicalResource("https://acme.example.com/services/mcp/shop#tools")
                          .isEmpty());
        assertTrue(McpUrls.canonicalResource("https://acme.example.com/services/mcp/shop?x=1")
                          .isEmpty());
        assertTrue(McpUrls.canonicalResource("urn:shop")
                          .isEmpty());
        assertTrue(McpUrls.canonicalResource("https://user@acme.example.com/services/mcp/shop")
                          .isEmpty());
    }

    @Test
    void onlyAnMcpEndpointOfThisPlatformNamesAnApplication() {
        String base = "https://acme.example.com";
        assertEquals(Optional.of("shop"), McpUrls.applicationOf(base, base + "/services/mcp/shop"));
        assertTrue(McpUrls.applicationOf(base, base + "/services/java/shop")
                          .isEmpty());
        assertTrue(McpUrls.applicationOf(base, base + "/services/mcp")
                          .isEmpty());
        // the MCP path itself is the endpoint of every application together: a resource, of no one
        // application
        assertTrue(McpUrls.isEveryApplication(base, base + "/services/mcp"));
        assertTrue(McpUrls.isResource(base, base + "/services/mcp"));
        assertTrue(McpUrls.isResource(base, base + "/services/mcp/shop"));
        assertFalse(McpUrls.isEveryApplication(base, base + "/services/mcp/shop"));
        assertFalse(McpUrls.isResource(base, base + "/services/mcpx"));
        assertFalse(McpUrls.isResource(base, "https://other.example.com/services/mcp"));
        assertTrue(McpUrls.applicationOf(base, "https://other.example.com/services/mcp/shop")
                          .isEmpty());
        // an endpoint has one address: nothing below it, and no second spelling of its name
        assertTrue(McpUrls.applicationOf(base, base + "/services/mcp/shop/orders")
                          .isEmpty());
        assertTrue(McpUrls.applicationOf(base, base + "/services/mcp/%73hop")
                          .isEmpty());
        assertTrue(McpUrls.applicationOf(base, base + "/services/mcp/shop;v=1")
                          .isEmpty());
        // a host that merely starts like this one is another host
        assertTrue(McpUrls.applicationOf(base, "https://acme.example.com.evil.test/services/mcp/shop")
                          .isEmpty());
    }

    @Test
    void anAssistantIsAnsweredOverHttpsOrOnThePersonsOwnComputer() {
        assertTrue(McpUrls.isRedirectAddress("https://assistant.example.com/callback"));
        assertTrue(McpUrls.isRedirectAddress("http://127.0.0.1:3000/callback"));
        assertTrue(McpUrls.isRedirectAddress("http://localhost:3000/callback"));
        assertFalse(McpUrls.isRedirectAddress("http://assistant.example.com/callback"));
        assertFalse(McpUrls.isRedirectAddress("https://assistant.example.com/callback#fragment"));
        assertFalse(McpUrls.isRedirectAddress("javascript:alert(1)"));
        assertFalse(McpUrls.isRedirectAddress("custom-scheme://callback"));
    }

    @Test
    void aDeclaredAddressIsMatchedAsWritten() {
        assertTrue(McpUrls.redirectMatches("https://assistant.example.com/callback", "https://assistant.example.com/callback"));
        assertFalse(McpUrls.redirectMatches("https://assistant.example.com/callback", "https://assistant.example.com/callback/other"));
        assertFalse(McpUrls.redirectMatches("https://assistant.example.com/callback", "https://assistant.example.com:8443/callback"));
        assertFalse(McpUrls.redirectMatches("https://assistant.example.com/callback", "https://evil.example.com/callback"));
    }

    @Test
    void aDeclaredLoopbackAddressStandsForEveryPortOfIt() {
        assertTrue(McpUrls.redirectMatches("http://127.0.0.1:3000/callback", "http://127.0.0.1:51234/callback"));
        assertTrue(McpUrls.redirectMatches("http://localhost/callback", "http://localhost:51234/callback"));
        assertFalse(McpUrls.redirectMatches("http://127.0.0.1:3000/callback", "http://127.0.0.1:51234/other"));
        assertFalse(McpUrls.redirectMatches("http://127.0.0.1:3000/callback", "http://localhost:3000/callback"));
        assertFalse(McpUrls.redirectMatches("http://127.0.0.1:3000/callback", "http://evil.example.com:3000/callback"));
    }

    private static MockHttpServletRequest request(String scheme, String host, int port, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setScheme(scheme);
        request.setServerName(host);
        request.setServerPort(port);
        return request;
    }
}
