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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import org.eclipse.dirigible.components.base.tenant.TenantProcessCount;
import org.eclipse.dirigible.components.base.tenant.TenantProcessInventory;
import org.eclipse.dirigible.components.tenants.domain.Tenant;
import org.eclipse.dirigible.components.tenants.domain.TenantStatus;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Answers what runs for a named tenant, for the system that is about to deprovision it or to have
 * it copied elsewhere: that system tells a person what ends with the tenant.
 *
 * <p>
 * The numbers are the engines' ({@link TenantProcessInventory}), read at the moment of the call. A
 * tenant has something running only once it is activated, so the inventory is that of a
 * {@code PROVISIONED} or a {@code SUSPENDED} tenant; a suspended tenant's inventory is what it was
 * when it was suspended.
 */
@Service
@Conditional(TenantProvisioningApiEnabledCondition.class)
class TenantInventoryService {

    private static final Set<TenantStatus> RUNNING = Set.of(TenantStatus.PROVISIONED, TenantStatus.SUSPENDED);

    private final TenantRegistrationService registrationService;

    private final List<TenantProcessInventory> inventories;

    TenantInventoryService(TenantRegistrationService registrationService, List<TenantProcessInventory> inventories) {
        this.registrationService = registrationService;
        this.inventories = inventories;
    }

    /**
     * Counts what runs for the tenant.
     *
     * @param tenantId the tenant id
     * @return the inventory
     * @throws ResponseStatusException 404 for an unknown tenant, 409 for one that is not activated or
     *         is being deprovisioned
     */
    TenantInventory inventory(String tenantId) {
        Tenant tenant = registrationService.requireTenant(tenantId);
        if (!RUNNING.contains(tenant.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Tenant [" + tenantId + "] is [" + tenant.getStatus()
                    + "] - only a provisioned or a suspended tenant has an inventory");
        }
        List<TenantProcessCount> byProcess = new ArrayList<>();
        for (TenantProcessInventory inventory : inventories) {
            byProcess.addAll(inventory.count(tenant.getId()));
        }
        byProcess.sort(Comparator.comparing(TenantProcessCount::process));
        return TenantInventory.of(byProcess);
    }
}
