/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.provisioning.external;

import org.eclipse.dirigible.components.base.tenant.DefaultTenant;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * The default tenant is not the provisioner's.
 *
 * <p>
 * The application creates its default tenant at boot, on its own default data source, and every
 * request that resolves no other tenant lands in it. So none of what this API does to a tenant it
 * provisions - registering it, giving it a data source, activating, suspending or removing it -
 * applies to the default one. Every operation of the API that writes a tenant refuses it here, with
 * a 400 naming the operation.
 */
@Component
@Conditional(TenantProvisioningApiEnabledCondition.class)
class DefaultTenantGuard {

    /** The default tenant's id. */
    private final String defaultTenantId;

    /**
     * Instantiates a new default tenant guard.
     *
     * @param defaultTenant the default tenant
     */
    @Autowired
    DefaultTenantGuard(@DefaultTenant Tenant defaultTenant) {
        this(defaultTenant.getId());
    }

    /**
     * Instantiates a new default tenant guard with a given default tenant id - the seam the tests use.
     *
     * @param defaultTenantId the default tenant's id
     */
    DefaultTenantGuard(String defaultTenantId) {
        this.defaultTenantId = defaultTenantId;
    }

    /**
     * Refuses the operation when it is aimed at the default tenant.
     *
     * @param tenantId the tenant the operation is aimed at
     * @param operation what the operation does to it, completing "The default tenant [id] can never
     *        ...", e.g. "be suspended"
     */
    void rejectDefaultTenant(String tenantId, String operation) {
        if (defaultTenantId.equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The default tenant [" + tenantId + "] can never " + operation);
        }
    }
}
