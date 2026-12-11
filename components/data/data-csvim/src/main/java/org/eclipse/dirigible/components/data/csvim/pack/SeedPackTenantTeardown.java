/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.pack;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.tenant.TenantTeardownParticipant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Deprovisioning: deletes the tenant's choices of optional seed packs. The imported rows are in the
 * tenant's schema, which goes with the tenant.
 */
@Component
class SeedPackTenantTeardown implements TenantTeardownParticipant {

    private static final Logger LOGGER = LoggerFactory.getLogger(SeedPackTenantTeardown.class);

    /** The order of this participant: a row describing the tenant. */
    static final int ORDER = 365;

    private final SeedPackImportRepository imports;

    SeedPackTenantTeardown(SeedPackImportRepository imports) {
        this.imports = imports;
    }

    @Override
    public int order() {
        return ORDER;
    }

    @Override
    public void teardown(String tenantId) {
        long deleted = imports.deleteByTenantId(tenantId);
        LOGGER.info("Deleted [{}] seed pack choice(s) of tenant [{}].", deleted, LogSanitizer.sanitize(tenantId));
    }
}
