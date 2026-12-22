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
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.BPMTask;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.TaskExecution;
import org.eclipse.dirigible.components.tenants.provisioning.external.TenantProvisioningApiEnabledCondition;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/** Loads one table of the archive - the process runs it once per table, in the tables' order. */
@Component("LoadTableTask_ImportTenantProcess") // used in the bpmn process
@Conditional({TenantProvisioningApiEnabledCondition.class, TenantExportEnabledCondition.class})
class LoadTableTenantImportTask extends BPMTask {

    private final TenantImportRunner runner;

    LoadTableTenantImportTask(TenantImportRunner runner) {
        this.runner = runner;
    }

    @Override
    protected void execute(TaskExecution execution) {
        long importId = execution.getMandatoryVariable(TenantImportProcess.IMPORT_ID, Long.class);
        runner.load(importId, execution.getMandatoryVariable(TenantImportProcess.TABLE, String.class));
    }

}
