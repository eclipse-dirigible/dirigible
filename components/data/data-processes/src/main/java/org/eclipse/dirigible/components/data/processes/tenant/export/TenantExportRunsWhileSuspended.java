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

import java.util.HashSet;
import java.util.Set;

import org.eclipse.dirigible.components.engine.bpm.flowable.config.RunsWhileTenantSuspended;
import org.flowable.engine.ProcessEngine;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * A complete export goes on while its tenant is suspended: the provisioning system suspends a
 * tenant so that nobody changes it, and then copies it. Its process - {@code export-tenant} and the
 * {@code export-schema} it calls - is therefore left running by the tenant's suspension. An owner's
 * export is not: it is the tenant's own work and stops with the tenant.
 */
@Component
@Conditional(TenantExportEnabledCondition.class)
class TenantExportRunsWhileSuspended implements RunsWhileTenantSuspended {

    private final TenantExportRepository exports;
    private final ProcessEngine processEngine;

    TenantExportRunsWhileSuspended(TenantExportRepository exports, ProcessEngine processEngine) {
        this.exports = exports;
        this.processEngine = processEngine;
    }

    @Override
    public Set<String> processInstanceIds(String tenantId) {
        Set<String> instanceIds = new HashSet<>();
        for (TenantExport export : exports.findByTenantIdOrderByRequestedAtDescIdDesc(tenantId)) {
            if (export.isActive() && export.getProfile() == TenantExportProfile.COMPLETE) {
                // the instance id is saved after the start; a suspension may ask in between (#9877)
                instanceIds.addAll(RunsWhileTenantSuspended.started(processEngine, tenantId, export.getProcessInstanceId(),
                        TenantExportProcess.KEY, String.valueOf(export.getId())));
            }
        }
        return instanceIds;
    }
}
