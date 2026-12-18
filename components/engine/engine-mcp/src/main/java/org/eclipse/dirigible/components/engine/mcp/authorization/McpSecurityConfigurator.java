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

import org.eclipse.dirigible.components.base.http.access.CustomSecurityConfigurator;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.CorsFilter;

/**
 * Puts the OAuth sign-in of assistants into whichever security chain the deployment runs, so every
 * login profile gets it the same way.
 *
 * <p>
 * The resource metadata is answered early in the chain, ahead of the document an OIDC profile
 * answers for every path under the well-known address. The token filter runs after the tenant of
 * the request is known and before the profile's own bearer handling, which would refuse a token it
 * did not issue. The challenge runs right before authorization, when everything the profile accepts
 * has been tried. The token and revocation endpoints are open: the assistant that calls them has
 * nothing but the code or token it presents. The consent page is for a signed-in person, whatever
 * their roles.
 *
 * <p>
 * The filters are created here and are deliberately no beans: a filter bean is also registered with
 * the servlet container, outside the security chain.
 */
@Component
class McpSecurityConfigurator implements CustomSecurityConfigurator {

    private final McpConnections connections;

    private final McpTenants tenants;

    private final PersonRoles roles;

    private final McpDiscoveryGate discovery;

    McpSecurityConfigurator(McpConnections connections, McpTenants tenants, PersonRoles roles, McpDiscoveryGate discovery) {
        this.connections = connections;
        this.tenants = tenants;
        this.roles = roles;
        this.discovery = discovery;
    }

    @Override
    public void configure(HttpSecurity http) throws Exception {
        http.authorizeHttpRequests(authz -> authz.requestMatchers(HttpMethod.POST, McpOAuth.TOKEN, McpOAuth.REVOKE)
                                                 .permitAll()
                                                 .requestMatchers(McpOAuth.CONSENT_PAGE)
                                                 .authenticated())
            .addFilterAfter(new McpResourceMetadataFilter(discovery), CorsFilter.class)
            .addFilterAfter(new McpTokenFilter(connections, tenants, roles, discovery), UsernamePasswordAuthenticationFilter.class)
            .addFilterBefore(new McpChallengeFilter(discovery), AuthorizationFilter.class);
    }
}
