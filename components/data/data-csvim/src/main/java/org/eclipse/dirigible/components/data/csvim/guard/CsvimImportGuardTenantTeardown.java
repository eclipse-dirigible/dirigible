/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.guard;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.tenant.TenantTeardownParticipant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Deprovisioning: deletes the tenant's decisions on guarded csvim files. The imported rows are in
 * the tenant's schema, which goes with the tenant.
 */
@Component
class CsvimImportGuardTenantTeardown implements TenantTeardownParticipant {

    private static final Logger LOGGER = LoggerFactory.getLogger(CsvimImportGuardTenantTeardown.class);

    /** The order of this participant: a row describing the tenant, beside the seed pack choices. */
    static final int ORDER = 366;

    private final CsvimImportGuardRepository decisions;

    CsvimImportGuardTenantTeardown(CsvimImportGuardRepository decisions) {
        this.decisions = decisions;
    }

    @Override
    public int order() {
        return ORDER;
    }

    @Override
    public void teardown(String tenantId) {
        long deleted = decisions.deleteByTenantId(tenantId);
        LOGGER.info("Deleted [{}] csvim import decision(s) of tenant [{}].", deleted, LogSanitizer.sanitize(tenantId));
    }
}
