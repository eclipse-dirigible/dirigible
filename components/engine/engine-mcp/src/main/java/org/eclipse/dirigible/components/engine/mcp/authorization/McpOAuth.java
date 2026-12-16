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

import java.time.Duration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;

/**
 * The addresses and settings of the OAuth sign-in of an assistant: where the endpoints of the
 * authorization server role live, how long what it issues is accepted, and whether the role is
 * played at all.
 */
final class McpOAuth {

    /**
     * The MCP endpoint of every application of a tenant together; one segment below it, the endpoint of
     * one application. Each is a protected resource of its own.
     */
    static final String RESOURCE_PATH = "/" + BaseEndpoint.PREFIX_ENDPOINT_SECURED + "mcp";

    /**
     * Where the metadata of a protected resource is published (RFC 9728), the resource's path after it.
     */
    static final String PROTECTED_RESOURCE_METADATA = "/.well-known/oauth-protected-resource";

    /** Where the metadata of the authorization server is published (RFC 8414). */
    static final String AUTHORIZATION_SERVER_METADATA = "/.well-known/oauth-authorization-server";

    private static final String BASE = "/" + BaseEndpoint.PREFIX_ENDPOINT_SECURED + "security/mcp";

    /** The authorization endpoint, which a browser opens. */
    static final String AUTHORIZE = BASE + "/authorize";

    /** What the consent page reads an authorization request from and answers it to. */
    static final String AUTHORIZATION_REQUESTS = AUTHORIZE + "/requests";

    /** The token endpoint, which the assistant calls. */
    static final String TOKEN = BASE + "/token";

    /** The revocation endpoint (RFC 7009), which the assistant calls. */
    static final String REVOKE = BASE + "/revoke";

    /** The connections of the signed-in person. */
    static final String CONNECTIONS = BASE + "/connections";

    /** The page a person allows or denies a connection on. */
    static final String CONSENT_PAGE = "/mcp-consent.html";

    /**
     * How long an authorization code is redeemable: the redirect back to the assistant takes seconds.
     */
    static final Duration CODE_LIFETIME = Duration.ofMinutes(1);

    /** How long a person may take to decide on the consent page. */
    static final Duration REQUEST_LIFETIME = Duration.ofMinutes(10);

    private McpOAuth() {}

    /**
     * Whether the platform answers as the authorization server of its MCP endpoints.
     *
     * @return {@code true} when assistants connect by signing in
     */
    static boolean enabled() {
        return DirigibleConfig.MCP_OAUTH_ENABLED.getBooleanValue();
    }

    /**
     * How long an access token is accepted.
     *
     * @return the lifetime
     */
    static Duration accessTokenLifetime() {
        return Duration.ofMinutes(Math.max(1, DirigibleConfig.MCP_OAUTH_ACCESS_TOKEN_MINUTES.getIntValue()));
    }

    /**
     * How long a refresh token is accepted, counted from the renewal that issued it.
     *
     * @return the lifetime
     */
    static Duration refreshTokenLifetime() {
        return Duration.ofDays(Math.max(1, DirigibleConfig.MCP_OAUTH_REFRESH_TOKEN_DAYS.getIntValue()));
    }

    /**
     * How old the roles last seen for a person may be where they come from the sign-in.
     *
     * @return the age past which a connection stops
     */
    static Duration rolesMaxAge() {
        return Duration.ofHours(Math.max(1, DirigibleConfig.MCP_OAUTH_ROLES_MAX_AGE_HOURS.getIntValue()));
    }

    /**
     * Whether a test serves its client metadata document in-process.
     *
     * @return {@code true} under the test switch
     */
    static boolean loopbackClientsAllowed() {
        return DirigibleConfig.MCP_OAUTH_ALLOW_LOOPBACK_CLIENTS_FOR_TESTS.getBooleanValue();
    }
}
