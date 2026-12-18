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
import org.eclipse.dirigible.components.base.tenant.TenantUserForgetParticipant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Blanks a forgotten person as the requester of a tenant's imports. */
@Component
class TenantImportForgetParticipant implements TenantUserForgetParticipant {

    private static final Logger LOGGER = LoggerFactory.getLogger(TenantImportForgetParticipant.class);

    private final TenantImportRepository imports;

    TenantImportForgetParticipant(TenantImportRepository imports) {
        this.imports = imports;
    }

    @Override
    public void forget(String tenantId, String email) {
        int changed = imports.clearRequestedBy(tenantId, email);
        LOGGER.info("Blanked the requester of [{}] import(s) of tenant [{}].", changed, LogSanitizer.sanitize(tenantId));
    }

}
