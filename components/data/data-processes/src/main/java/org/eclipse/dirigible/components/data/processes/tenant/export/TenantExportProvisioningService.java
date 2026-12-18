/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.export;

import java.util.function.Supplier;

import org.eclipse.dirigible.components.base.tenant.DefaultTenant;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.tenants.domain.TenantStatus;
import org.eclipse.dirigible.components.tenants.provisioning.external.TenantProvisioningApiEnabledCondition;
import org.eclipse.dirigible.components.tenants.service.TenantService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * The exports of a <b>named</b> tenant, for the system that provisions it: the same exports the
 * tenant's owners see, asked for from outside the tenant.
 *
 * <p>
 * The caller is in no tenant, so every operation finds the tenant first and runs in its context -
 * the export's process is started under it and its files are in its CMS. A tenant in any status but
 * {@code DEPROVISIONING} is served: a suspended one is the usual case, since a copy is taken of a
 * tenant nobody can change. The default tenant is not the provisioner's, as everywhere in the
 * tenant-provisioning API.
 */
@Service
@Conditional({TenantProvisioningApiEnabledCondition.class, TenantExportEnabledCondition.class})
class TenantExportProvisioningService {

    private final TenantExportService service;
    private final TenantService tenants;
    private final TenantContext tenantContext;
    private final String defaultTenantId;

    @Autowired
    TenantExportProvisioningService(TenantExportService service, TenantService tenants, TenantContext tenantContext,
            @DefaultTenant Tenant defaultTenant) {
        this(service, tenants, tenantContext, defaultTenant.getId());
    }

    TenantExportProvisioningService(TenantExportService service, TenantService tenants, TenantContext tenantContext,
            String defaultTenantId) {
        this.service = service;
        this.tenants = tenants;
        this.tenantContext = tenantContext;
        this.defaultTenantId = defaultTenantId;
    }

    /**
     * Starts a complete export of the tenant, or answers the one that still runs.
     *
     * @param tenantId the tenant
     * @param requestedBy who asks
     * @return the export
     */
    TenantExportState start(String tenantId, String requestedBy) {
        return inTenant(tenantId, () -> state(service.requestComplete(tenantId, requestedBy)));
    }

    /**
     * One export of the tenant, with its archive's manifest once it has one.
     *
     * @param tenantId the tenant
     * @param exportId the export
     * @return the export
     */
    TenantExportState get(String tenantId, long exportId) {
        return inTenant(tenantId, () -> state(service.find(tenantId, exportId)));
    }

    /**
     * Makes the link the export's archive can be fetched with, once.
     *
     * @param tenantId the tenant
     * @param exportId the export
     * @return the link
     */
    TenantExportService.Link link(String tenantId, long exportId) {
        return inTenant(tenantId, () -> service.link(tenantId, exportId));
    }

    /**
     * Deletes an export of the tenant, with its archive.
     *
     * @param tenantId the tenant
     * @param exportId the export
     */
    void delete(String tenantId, long exportId) {
        inTenant(tenantId, () -> {
            service.delete(tenantId, exportId);
            return null;
        });
    }

    private TenantExportState state(TenantExport export) {
        return TenantExportState.of(export, service.manifest(export)
                                                   .orElse(null));
    }

    private <T> T inTenant(String tenantId, Supplier<T> action) {
        if (defaultTenantId.equals(tenantId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The default tenant [" + tenantId + "] can never be exported through this API");
        }
        TenantStatus status = tenants.findById(tenantId)
                                     .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                                             "There is no tenant with id [" + tenantId + "]"))
                                     .getStatus();
        if (TenantStatus.DEPROVISIONING == status) {
            // its export rows and its CMS are being deleted; an export started now would be left behind
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Tenant [" + tenantId + "] is being deprovisioned");
        }
        return tenantContext.execute(tenantId, action::get);
    }
}
