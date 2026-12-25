/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.imp;

import java.util.HashSet;
import java.util.Set;

import org.eclipse.dirigible.components.data.processes.tenant.export.TenantExportEnabledCondition;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.RunsWhileTenantSuspended;
import org.eclipse.dirigible.components.tenants.provisioning.external.TenantProvisioningApiEnabledCondition;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * Keeps a tenant's import running while the tenant is suspended: an import runs for a suspended
 * tenant only, since nothing else may write into a schema that is emptied and loaded.
 */
@Component
@Conditional({TenantProvisioningApiEnabledCondition.class, TenantExportEnabledCondition.class})
class TenantImportRunsWhileSuspended implements RunsWhileTenantSuspended {

    private final TenantImportRepository imports;

    TenantImportRunsWhileSuspended(TenantImportRepository imports) {
        this.imports = imports;
    }

    @Override
    public Set<String> processInstanceIds(String tenantId) {
        Set<String> instanceIds = new HashSet<>();
        for (TenantImport tenantImport : imports.findByTenantIdOrderByIdDesc(tenantId)) {
            if (tenantImport.isActive() && tenantImport.getProcessInstanceId() != null) {
                instanceIds.add(tenantImport.getProcessInstanceId());
            }
        }
        return instanceIds;
    }

}
