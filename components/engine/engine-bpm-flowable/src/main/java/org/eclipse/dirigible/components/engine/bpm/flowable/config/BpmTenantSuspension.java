/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.config;

import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.tenant.TenantSuspensionParticipant;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.runtime.ProcessInstance;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Suspension: suspends every active process instance of the tenant, and activates them again.
 * Flowable moves a suspended instance's timer and async jobs to its suspended-job tables, so
 * nothing of it runs - no timer fires, no async step executes - and its user tasks cannot be
 * completed. No other platform path suspends a process instance (a retired deployment suspends its
 * definitions, never their instances), so every suspended instance of a suspended tenant is one
 * this participant suspended, and resuming activates them all. The engine's tenant id is the
 * platform's ({@link BpmProviderFlowable} deploys under it).
 *
 * <p>
 * The tenant's processes run while they are being suspended, so the change of an instance can meet
 * the transaction of one of its jobs. Both write the instance's executions and jobs, in an order
 * the engine decides, and the database breaks the deadlock by rolling one of them back - see
 * {@link #change}.
 */
@Component
class BpmTenantSuspension implements TenantSuspensionParticipant {

    /** The Constant LOGGER. */
    private static final Logger LOGGER = LoggerFactory.getLogger(BpmTenantSuspension.class);

    /** The order of this participant: what runs for the tenant. */
    static final int ORDER = 100;

    /** The SQL states of a row that refers to one that is not there: PostgreSQL's and H2's. */
    private static final Set<String> MISSING_PARENT_SQL_STATES = Set.of("23503", "23506");

    /** The process engine. */
    private final ProcessEngine processEngine;
    /** Who names instances that go on while their tenant is suspended. */
    private final List<RunsWhileTenantSuspended> exemptions;

    /**
     * Instantiates a new BPM suspension.
     *
     * @param processEngine the process engine
     * @param exemptions who names instances that go on while their tenant is suspended, none when no
     *        module has any
     */
    BpmTenantSuspension(ProcessEngine processEngine, List<RunsWhileTenantSuspended> exemptions) {
        this.processEngine = processEngine;
        this.exemptions = List.copyOf(exemptions);
    }

    @Override
    public int order() {
        return ORDER;
    }

    @Override
    public void suspend(String tenantId) {
        RuntimeService runtime = processEngine.getRuntimeService();
        List<ProcessInstance> active = runtime.createProcessInstanceQuery()
                                              .processInstanceTenantId(tenantId)
                                              .active()
                                              .list();
        Set<String> exempt = new HashSet<>();
        for (RunsWhileTenantSuspended exemption : exemptions) {
            exempt.addAll(exemption.processInstanceIds(tenantId));
        }
        int suspended = 0;
        int ended = 0;
        for (ProcessInstance instance : active) {
            if (exempt.contains(instance.getId())) {
                continue;
            }
            if (change(instance.getId(), true, runtime::suspendProcessInstanceById)) {
                suspended++;
            } else {
                ended++;
            }
        }
        LOGGER.info("Suspended [{}] process instance(s) of tenant [{}]; [{}] go on while it is suspended.", suspended,
                LogSanitizer.sanitize(tenantId), active.size() - suspended - ended);
    }

    @Override
    public void resume(String tenantId) {
        RuntimeService runtime = processEngine.getRuntimeService();
        List<ProcessInstance> suspended = runtime.createProcessInstanceQuery()
                                                 .processInstanceTenantId(tenantId)
                                                 .suspended()
                                                 .list();
        int activated = 0;
        for (ProcessInstance instance : suspended) {
            if (change(instance.getId(), false, runtime::activateProcessInstanceById)) {
                activated++;
            }
        }
        LOGGER.info("Activated [{}] process instance(s) of tenant [{}].", activated, LogSanitizer.sanitize(tenantId));
    }

    /**
     * Suspends or activates one instance, again while a concurrent transaction on it wins. Repeating it
     * is safe: the change is one transaction of the engine's own and it was rolled back whole, and the
     * instance is read anew before every repeat, so one that ended or was changed meanwhile is left
     * alone.
     *
     * @param instanceId the instance
     * @param suspended whether it is to be suspended or active
     * @param change the engine's call
     * @return false when the instance has ended, so there is nothing to change
     */
    private boolean change(String instanceId, boolean suspended, Consumer<String> change) {
        for (int attempt = 1;; attempt++) {
            try {
                change.accept(instanceId);
                return true;
            } catch (FlowableObjectNotFoundException ex) {
                LOGGER.debug("Process instance [{}] ended before it could be changed to suspended [{}]", instanceId, suspended, ex);
                return false;
            } catch (RuntimeException ex) {
                if (!isLostToConcurrentTransaction(ex) || attempt == BpmProviderFlowable.CONCURRENT_TRANSACTION_ATTEMPTS
                        || !BpmProviderFlowable.pauseBeforeRetry(attempt)) {
                    throw ex;
                }
                LOGGER.debug("Process instance [{}] was moved on by another transaction while it was changed to suspended [{}] - repeating",
                        instanceId, suspended, ex);
            }
            ProcessInstance now = processEngine.getRuntimeService()
                                               .createProcessInstanceQuery()
                                               .processInstanceId(instanceId)
                                               .singleResult();
            if (now == null) {
                return false;
            }
            if (now.isSuspended() == suspended) {
                return true;
            }
        }
    }

    /**
     * Whether a change of an instance failed because one of its jobs moved it on meanwhile. Besides a
     * deadlock and a lost optimistic lock that is a job that is moved to another job table while the
     * execution it belongs to is deleted: the engine's foreign key refuses the job.
     *
     * @param failure the failure of the change
     * @return true when the change is worth repeating against the instance's new state
     */
    private static boolean isLostToConcurrentTransaction(Throwable failure) {
        if (BpmProviderFlowable.isLostToConcurrentTransaction(failure)) {
            return true;
        }
        for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (cause instanceof SQLException sql && MISSING_PARENT_SQL_STATES.contains(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }
}
