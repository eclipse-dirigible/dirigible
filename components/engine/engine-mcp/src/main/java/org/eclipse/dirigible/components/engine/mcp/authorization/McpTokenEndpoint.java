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

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The token endpoint and the revocation endpoint, which an assistant calls itself. An assistant is
 * a public client - it keeps no secret - so what it proves is that it holds the code it was sent
 * with the code verifier only it knows (PKCE), or the refresh token it was issued.
 *
 * <p>
 * A refusal is answered as the protocol defines it (RFC 6749, 5.2): the reason as a code, and a
 * description the developer of the assistant reads in a log.
 */
@RestController
class McpTokenEndpoint {

    private static final String GRANT_AUTHORIZATION_CODE = "authorization_code";

    private static final String GRANT_REFRESH_TOKEN = "refresh_token";

    private final McpConnections connections;

    private final McpTenants tenants;

    private final PersonRoles roles;

    McpTokenEndpoint(McpConnections connections, McpTenants tenants, PersonRoles roles) {
        this.connections = connections;
        this.tenants = tenants;
        this.roles = roles;
    }

    /**
     * Issues tokens for an authorization code or a refresh token.
     *
     * @param request the request, whose form names the grant
     * @return the tokens, or the refusal
     */
    @PostMapping(path = McpOAuth.TOKEN, consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<Map<String, Object>> token(HttpServletRequest request) {
        McpDiscoveryEndpoint.requireEnabled();
        try {
            McpConnections.Grant grant = grant(request);
            Map<String, Object> tokens = new LinkedHashMap<>();
            tokens.put("access_token", grant.accessToken());
            tokens.put("token_type", "Bearer");
            tokens.put("expires_in", grant.expiresInSeconds());
            tokens.put("refresh_token", grant.refreshToken());
            return notKept(HttpStatus.OK).body(tokens);
        } catch (OAuthRefusal refusal) {
            return refused(refusal);
        }
    }

    /**
     * Ends the connection a token belongs to (RFC 7009). The answer is the same whether or not the
     * token was known.
     *
     * @param request the request, whose form names the token
     * @return 200, or the refusal of a request that names no token or client
     */
    @PostMapping(path = McpOAuth.REVOKE, consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<Map<String, Object>> revoke(HttpServletRequest request) {
        McpDiscoveryEndpoint.requireEnabled();
        try {
            connections.revoke(required(request, "token"), tenants.confinedTo(), required(request, "client_id"));
            return notKept(HttpStatus.OK).build();
        } catch (OAuthRefusal refusal) {
            return refused(refusal);
        }
    }

    private McpConnections.Grant grant(HttpServletRequest request) throws OAuthRefusal {
        String grantType = required(request, "grant_type");
        String clientId = required(request, "client_id");
        String resource = resourceOf(request);
        if (GRANT_AUTHORIZATION_CODE.equals(grantType)) {
            return connections.redeem(required(request, "code"), tenants.confinedTo(), clientId, required(request, "redirect_uri"),
                    required(request, "code_verifier"), resource);
        }
        if (GRANT_REFRESH_TOKEN.equals(grantType)) {
            return connections.renew(required(request, GRANT_REFRESH_TOKEN), tenants.confinedTo(), clientId, resource,
                    access -> roles.of(access, Instant.now())
                                   .isPresent());
        }
        throw new OAuthRefusal(OAuthRefusal.UNSUPPORTED_GRANT_TYPE, "Only authorization_code and refresh_token are offered");
    }

    private static String resourceOf(HttpServletRequest request) throws OAuthRefusal {
        String resource = request.getParameter("resource");
        if (resource == null || resource.isBlank()) {
            return null;
        }
        return McpUrls.canonicalResource(resource)
                      .orElseThrow(() -> new OAuthRefusal(OAuthRefusal.INVALID_TARGET, "The resource is not an absolute URL"));
    }

    private static String required(HttpServletRequest request, String name) throws OAuthRefusal {
        String value = request.getParameter(name);
        if (value == null || value.isBlank()) {
            throw new OAuthRefusal(OAuthRefusal.INVALID_REQUEST, "The request names no " + name);
        }
        return value;
    }

    private static ResponseEntity<Map<String, Object>> refused(OAuthRefusal refusal) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("error", refusal.error());
        error.put("error_description", refusal.description());
        return notKept(HttpStatus.BAD_REQUEST).body(error);
    }

    /** A token, or the reason one was refused, is kept by no cache (RFC 6749, 5.1). */
    private static ResponseEntity.BodyBuilder notKept(HttpStatus status) {
        return ResponseEntity.status(status)
                             .cacheControl(CacheControl.noStore())
                             .header(HttpHeaders.PRAGMA, "no-cache")
                             .contentType(MediaType.APPLICATION_JSON);
    }
}
