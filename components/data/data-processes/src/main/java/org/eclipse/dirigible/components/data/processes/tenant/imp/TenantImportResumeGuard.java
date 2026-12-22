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

import java.util.List;
import java.util.Optional;

import org.eclipse.dirigible.components.base.tenant.TenantResumeGuard;
import org.springframework.stereotype.Component;

/**
 * Keeps a tenant suspended while its data is not one copy: while an import runs, and after one
 * failed that had started to change the tenant. A later import that completes ends it, and so does
 * the tenant's deprovisioning.
 */
@Component
class TenantImportResumeGuard implements TenantResumeGuard {

    private final TenantImportRepository imports;

    TenantImportResumeGuard(TenantImportRepository imports) {
        this.imports = imports;
    }

    @Override
    public Optional<String> refusal(String tenantId) {
        return inTheWay(imports.findByTenantIdOrderByIdDesc(tenantId)).map(TenantImportResumeGuard::reason);
    }

    /**
     * The import because of which a tenant's data must not be used.
     *
     * @param newestFirst the tenant's imports, the newest first
     * @return the import that runs, or the failed one that left the tenant between two copies and that
     *         no later import made good; empty when the tenant's data is one copy
     */
    static Optional<TenantImport> inTheWay(List<TenantImport> newestFirst) {
        for (TenantImport tenantImport : newestFirst) {
            if (tenantImport.isActive() || tenantImport.leftTheTenantBetweenCopies()) {
                return Optional.of(tenantImport);
            }
            if (tenantImport.getStatus() == TenantImportStatus.COMPLETED) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private static String reason(TenantImport tenantImport) {
        if (tenantImport.isActive()) {
            return "import [" + tenantImport.getId() + "] of its data is running";
        }
        return "import [" + tenantImport.getId() + "] of its data failed at [" + tenantImport.getStep()
                + "] and left it between two copies - repeat the import, or deprovision the tenant";
    }

}
