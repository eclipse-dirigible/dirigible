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

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.tenant.TenantTeardownParticipant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Deletes a deprovisioned tenant's imports. Their files are in the tenant's documents and go with
 * them.
 */
@Component
class TenantImportTenantTeardown implements TenantTeardownParticipant {

    private static final Logger LOGGER = LoggerFactory.getLogger(TenantImportTenantTeardown.class);

    /** Beside the exports' rows. */
    static final int ORDER = 361;

    private final TenantImportRepository imports;

    TenantImportTenantTeardown(TenantImportRepository imports) {
        this.imports = imports;
    }

    @Override
    public int order() {
        return ORDER;
    }

    @Override
    public void teardown(String tenantId) {
        long deleted = imports.deleteByTenantId(tenantId);
        LOGGER.info("Deleted [{}] import(s) of tenant [{}].", deleted, LogSanitizer.sanitize(tenantId));
    }

}
