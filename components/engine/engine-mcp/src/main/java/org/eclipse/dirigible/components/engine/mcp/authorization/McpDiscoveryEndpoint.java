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
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import jakarta.servlet.http.HttpServletRequest;

/**
 * What an assistant reads of the authorization server before anybody has signed in: where the
 * endpoints of the platform - the server, at the address it was reached at - are, and what it
 * supports (RFC 8414). {@link McpResourceMetadataFilter} answers the document that leads here.
 */
@RestController
class McpDiscoveryEndpoint {

    private static final String S256 = "S256";

    private final McpDiscoveryGate discovery;

    McpDiscoveryEndpoint(McpDiscoveryGate discovery) {
        this.discovery = discovery;
    }

    /**
     * The metadata of the authorization server.
     *
     * @param request the request
     * @return the metadata
     */
    @GetMapping(McpOAuth.AUTHORIZATION_SERVER_METADATA)
    Map<String, Object> authorizationServer(HttpServletRequest request) {
        if (!discovery.answers(request)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        String base = McpUrls.baseOf(request);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("issuer", base);
        metadata.put("authorization_endpoint", base + McpOAuth.AUTHORIZE);
        metadata.put("token_endpoint", base + McpOAuth.TOKEN);
        metadata.put("revocation_endpoint", base + McpOAuth.REVOKE);
        metadata.put("response_types_supported", List.of("code"));
        metadata.put("grant_types_supported", List.of("authorization_code", "refresh_token"));
        metadata.put("code_challenge_methods_supported", List.of(S256));
        metadata.put("token_endpoint_auth_methods_supported", List.of("none"));
        metadata.put("revocation_endpoint_auth_methods_supported", List.of("none"));
        metadata.put("client_id_metadata_document_supported", true);
        metadata.put("authorization_response_iss_parameter_supported", true);
        return metadata;
    }

    /**
     * Answers 404 where the platform is no authorization server: there is nothing here then.
     */
    static void requireEnabled() {
        if (!McpOAuth.enabled()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }
}
