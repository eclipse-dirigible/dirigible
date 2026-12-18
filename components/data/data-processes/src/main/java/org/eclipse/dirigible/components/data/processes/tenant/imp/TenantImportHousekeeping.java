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

import org.eclipse.dirigible.components.data.processes.tenant.export.TenantExportEnabledCondition;
import org.eclipse.dirigible.components.tenants.provisioning.external.TenantProvisioningApiEnabledCondition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Fails the imports whose process gave up on a step or is gone, so that none stays running for
 * ever.
 */
@Component
@Conditional({TenantProvisioningApiEnabledCondition.class, TenantExportEnabledCondition.class})
class TenantImportHousekeeping {

    private static final Logger LOGGER = LoggerFactory.getLogger(TenantImportHousekeeping.class);

    private final TenantImportService service;

    TenantImportHousekeeping(TenantImportService service) {
        this.service = service;
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 30_000)
    void failStuck() {
        try {
            service.failStuck();
        } catch (RuntimeException ex) {
            LOGGER.error("Looking for failed tenant imports failed", ex);
        }
    }

}
