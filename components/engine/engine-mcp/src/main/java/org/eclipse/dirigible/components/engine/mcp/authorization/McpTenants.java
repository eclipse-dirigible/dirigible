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

import org.eclipse.dirigible.components.base.callable.CallableResultAndException;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.base.tenant.TenantNotFoundException;
import org.eclipse.dirigible.components.base.tenant.TenantResolutionStrategy;
import org.springframework.stereotype.Component;

/**
 * How a connection is kept in its tenant. Where every tenant has a host of its own, a request is in
 * the tenant of its host and a connection of another tenant is unknown there. Where one address
 * serves every tenant and a person selects one after signing in, the address says nothing: the
 * connection carries the tenant it was allowed in, and a call with its token runs there.
 */
@Component
class McpTenants {

    private final TenantContext tenantContext;

    private final boolean oneAddress;

    McpTenants(TenantContext tenantContext) {
        this.tenantContext = tenantContext;
        this.oneAddress = TenantResolutionStrategy.TOKEN_GROUPS == TenantResolutionStrategy.fromConfiguration();
    }

    /**
     * The tenant the current request is in.
     *
     * @return the tenant
     */
    Tenant current() {
        return tenantContext.getCurrentTenant();
    }

    /**
     * The tenant a request without a signed-in person is confined to.
     *
     * @return the id of the tenant its host names, {@code null} where one address serves every tenant
     */
    String confinedTo() {
        return oneAddress ? null : current().getId();
    }

    /**
     * Whether a connection of a tenant may be used through the current request.
     *
     * @param tenantId the connection's tenant
     * @return {@code false} for a suspended tenant and, where every tenant has a host of its own, for
     *         another tenant than the request's
     */
    boolean serves(String tenantId) {
        return !tenantContext.isSuspended(tenantId) && (oneAddress || current().getId()
                                                                               .equals(tenantId));
    }

    /**
     * Runs in a tenant.
     *
     * @param <R> what is answered
     * @param <E> what it may throw
     * @param tenantId the tenant
     * @param callable what runs
     * @return what it answered
     * @throws TenantNotFoundException when this instance does not know the tenant
     * @throws E what it threw
     */
    <R, E extends Throwable> R in(String tenantId, CallableResultAndException<R, E> callable) throws TenantNotFoundException, E {
        if (current().getId()
                     .equals(tenantId)) {
            return callable.call();
        }
        return tenantContext.execute(tenantId, callable);
    }
}
