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

import java.util.Optional;
import org.eclipse.dirigible.components.base.tenant.RequestTenantResolver;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.base.tenant.TenantResolutionStrategy;
import org.eclipse.dirigible.components.engine.mcp.administration.McpTenantAccessService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Whether the OAuth discovery of the MCP endpoints answers a request: the platform plays the
 * authorization server, and the tenant the request is for has assistant access on. Where one
 * address serves every tenant, a request names its tenant only once a person has signed in, so the
 * discovery answers while any tenant has access on, and the consent and every call decide for the
 * person's tenant.
 *
 * <p>
 * The resource metadata is answered early in the security chain, before the tenant's scope is
 * opened, so the tenant of such a request is asked of the rules that open it.
 */
@Component
class McpDiscoveryGate {

    private final McpTenantAccessService access;

    private final TenantContext tenantContext;

    private final ObjectProvider<RequestTenantResolver> resolver;

    private final boolean oneAddress;

    McpDiscoveryGate(McpTenantAccessService access, TenantContext tenantContext, ObjectProvider<RequestTenantResolver> resolver) {
        this.access = access;
        this.tenantContext = tenantContext;
        this.resolver = resolver;
        this.oneAddress = TenantResolutionStrategy.TOKEN_GROUPS == TenantResolutionStrategy.fromConfiguration();
    }

    /**
     * Whether the discovery answers a request.
     *
     * @param request the request
     * @return {@code true} when it answers
     */
    boolean answers(HttpServletRequest request) {
        if (!McpOAuth.enabled()) {
            return false;
        }
        if (oneAddress) {
            return access.answersFor(null);
        }
        return tenantOf(request).map(access::isOn)
                                .orElse(false);
    }

    private Optional<String> tenantOf(HttpServletRequest request) {
        if (tenantContext.isInitialized()) {
            return Optional.of(tenantContext.getCurrentTenant()
                                            .getId());
        }
        RequestTenantResolver tenants = resolver.getIfAvailable();
        return tenants == null ? Optional.empty() : tenants.tenantIdOf(request);
    }
}
