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

import org.eclipse.dirigible.components.data.processes.tenant.export.TenantExportEnabledCondition;
import org.eclipse.dirigible.components.engine.bpm.SystemBpmProcess;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.JsonProcessVariablesBuilder;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService;
import org.eclipse.dirigible.components.tenants.provisioning.external.TenantProvisioningApiEnabledCondition;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.RuntimeService;
import org.flowable.job.api.Job;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * The system process {@code import-tenant}: it replaces the current tenant's data with an archive's
 * and verifies the result, step by step, each step a job of its own that can run again.
 */
@Component
@Conditional({TenantProvisioningApiEnabledCondition.class, TenantExportEnabledCondition.class})
class TenantImportProcess implements SystemBpmProcess {

    /** The process's key. */
    static final String KEY = "import-tenant";

    // caution: these names are used in the BPMN process definition

    /** The import a process instance runs. */
    static final String IMPORT_ID = "tenantImportId";

    /** Whether the process goes on after a step that can end it. */
    static final String PROCEED = "proceed";

    /** The archive's tables, in the order they are loaded. */
    static final String TABLES = "tables";

    /** The table of one round of the load. */
    static final String TABLE = "table";

    /** How many documents were written. */
    static final String DOCUMENTS_RESTORED = "documentsRestored";

    /** The size of the written documents together. */
    static final String DOCUMENT_BYTES = "documentBytes";

    private final BpmService bpmService;
    private final ProcessEngine processEngine;

    TenantImportProcess(BpmService bpmService, ProcessEngine processEngine) {
        this.bpmService = bpmService;
        this.processEngine = processEngine;
    }

    @Override
    public String getIdentifier() {
        return KEY;
    }

    @Override
    public String getDeploymentKey() {
        return KEY;
    }

    @Override
    public String getResourcePath() {
        return "/system-processes/import-tenant.bpmn";
    }

    /**
     * Starts the process for an import, in the current tenant.
     *
     * @param importId the import
     * @return the process instance's id
     */
    String start(long importId) {
        return bpmService.startProcess(KEY, String.valueOf(importId), new JsonProcessVariablesBuilder().addVariable(IMPORT_ID, importId)
                                                                                                       .build());
    }

    /**
     * Why an import's process will not complete it.
     *
     * @param processInstanceId the process instance
     * @return the failure of a step that gave up, or that the process ended; empty while it runs
     */
    Optional<String> failure(String processInstanceId) {
        List<Job> dead = processEngine.getManagementService()
                                      .createDeadLetterJobQuery()
                                      .processInstanceId(processInstanceId)
                                      .list();
        if (!dead.isEmpty()) {
            String message = dead.get(0)
                                 .getExceptionMessage();
            return Optional.of(message == null || message.isBlank() ? "A step of the import failed" : message);
        }
        return isRunning(processInstanceId) ? Optional.empty() : Optional.of("The import's process ended before it completed the import");
    }

    /**
     * Ends an import's process, if it still runs.
     *
     * @param processInstanceId the process instance
     */
    void cancel(String processInstanceId) {
        if (isRunning(processInstanceId)) {
            processEngine.getRuntimeService()
                         .deleteProcessInstance(processInstanceId, "The tenant import failed");
        }
    }

    private boolean isRunning(String processInstanceId) {
        RuntimeService runtimeService = processEngine.getRuntimeService();
        return runtimeService.createProcessInstanceQuery()
                             .processInstanceId(processInstanceId)
                             .count() > 0;
    }

}
