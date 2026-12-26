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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.tenant.TenantSuspensionParticipant;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.ProcessInstanceRows.Row;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.ProcessInstanceRows.StillLockedException;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.common.engine.impl.interceptor.CommandContext;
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
 * The tenant's processes run while they are being suspended, and a step that runs must not run a
 * second time after the resume (#9781). So an instance is suspended only when nothing of it runs,
 * and nothing of the instances that called it, which could end it: {@link #suspendNow}. That also
 * keeps the suspension out of the way of the steps' own transactions; what is left of that is
 * repeated, see {@link #isLostToConcurrentTransaction}. An instance that called another one is
 * suspended after it, since the last step of the called one goes on in its caller, and activated
 * before it.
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
    /** The engine's running steps that hold no row. */
    private final NonExclusiveSteps nonExclusiveSteps;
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
        this.nonExclusiveSteps = NonExclusiveSteps.of(processEngine);
        this.exemptions = List.copyOf(exemptions);
    }

    @Override
    public int order() {
        return ORDER;
    }

    /**
     * Suspends the tenant's active instances. They are listed again until none is left: one that was
     * being started by a step or by a request is not in the first list.
     */
    @Override
    public void suspend(String tenantId) {
        int suspended = 0;
        Set<String> exempt = new HashSet<>();
        for (List<String> active = toSuspend(tenantId, exempt); !active.isEmpty(); active = toSuspend(tenantId, exempt)) {
            for (String instanceId : active) {
                suspended += suspendAfterCalled(instanceId, tenantId, exempt);
            }
        }
        LOGGER.info("Suspended [{}] process instance(s) of tenant [{}]; [{}] are named to go on while it is suspended.", suspended,
                LogSanitizer.sanitize(tenantId), exempt.size());
    }

    private List<String> toSuspend(String tenantId, Set<String> exempt) {
        List<ProcessInstance> active = processEngine.getRuntimeService()
                                                    .createProcessInstanceQuery()
                                                    .processInstanceTenantId(tenantId)
                                                    .active()
                                                    .list();
        for (RunsWhileTenantSuspended exemption : exemptions) {
            exempt.addAll(exemption.processInstanceIds(tenantId));
        }
        return withoutExempt(active, exempt);
    }

    private static List<String> withoutExempt(List<ProcessInstance> instances, Set<String> exempt) {
        return instances.stream()
                        .map(ProcessInstance::getId)
                        .filter(instanceId -> !exempt.contains(instanceId))
                        .toList();
    }

    /**
     * Suspends an instance once the instances it called are, and once nothing of it runs.
     *
     * @return how many instances were suspended, none when this one has ended or is suspended
     */
    private int suspendAfterCalled(String instanceId, String tenantId, Set<String> exempt) {
        List<String> withCallers = withCallers(instanceId);
        int suspended = 0;
        Row awaited = null;
        while (true) {
            Attempt attempt = attemptToSuspend(instanceId, withCallers, awaited, tenantId, exempt);
            for (String called : attempt.called()) {
                suspended += suspendAfterCalled(called, tenantId, exempt);
            }
            if (attempt.done()) {
                return suspended + (attempt.changed() ? 1 : 0);
            }
            if (awaited == null && attempt.busy() != null) {
                LOGGER.info("Process instance [{}] is at work - it is suspended once its running step has ended", instanceId);
            }
            awaited = attempt.busy();
        }
    }

    /** The instance and those that called it, the nearest first. */
    private List<String> withCallers(String instanceId) {
        List<String> instanceIds = new ArrayList<>();
        for (String current = instanceId; current != null;) {
            instanceIds.add(current);
            ProcessInstance caller = callerOf(current);
            current = caller == null ? null : caller.getId();
        }
        return instanceIds;
    }

    private ProcessInstance callerOf(String instanceId) {
        return processEngine.getRuntimeService()
                            .createProcessInstanceQuery()
                            .subProcessInstanceId(instanceId)
                            .singleResult();
    }

    /**
     * What came of one attempt to suspend an instance.
     *
     * @param done whether there is nothing left to do: it is suspended, or has ended
     * @param changed whether this attempt suspended it
     * @param busy what another transaction held, or null
     * @param called the active instances that have to be suspended first
     */
    private record Attempt(boolean done, boolean changed, Row busy, List<String> called) {
    }

    private Attempt attemptToSuspend(String instanceId, List<String> withCallers, Row awaited, String tenantId, Set<String> exempt) {
        nonExclusiveSteps.pause(withCallers);
        try {
            nonExclusiveSteps.awaitNone(withCallers);
            return repeatWhileLost(instanceId, () -> processEngine.getManagementService()
                                                                  .executeCommand(commandContext -> suspendNow(commandContext, instanceId,
                                                                          withCallers, awaited, tenantId, exempt)));
        } catch (StillLockedException ex) {
            LOGGER.debug("Process instance [{}] is still at work - waiting on", instanceId, ex);
            return new Attempt(false, false, awaited, List.of());
        } finally {
            nonExclusiveSteps.unpause(withCallers);
        }
    }

    /**
     * Suspends an instance if nothing of it runs, in one transaction. It waits for what the attempt
     * before found running, while it holds nothing itself, and then only takes what is free - a step
     * may need, to end, any row that would be held here. A caller of the instance must not be at work
     * either: it may be ending the instance. When every row is held, no instance can be called and none
     * can end, so the called ones read here are all there are.
     */
    private Attempt suspendNow(CommandContext commandContext, String instanceId, List<String> withCallers, Row awaited, String tenantId,
            Set<String> exempt) {
        if (awaited != null) {
            ProcessInstanceRows.awaitRow(commandContext, awaited);
        }
        Row busy = ProcessInstanceRows.tryLock(commandContext, withCallers)
                                      .orElse(null);
        if (busy != null) {
            return new Attempt(false, false, busy, List.of());
        }
        RuntimeService runtime = processEngine.getRuntimeService();
        ProcessInstance instance = read(instanceId);
        if (instance == null || instance.isSuspended()) {
            return new Attempt(true, false, null, List.of());
        }
        List<String> called = withoutExempt(runtime.createProcessInstanceQuery()
                                                   .superProcessInstanceId(instanceId)
                                                   .processInstanceTenantId(tenantId)
                                                   .active()
                                                   .list(),
                exempt);
        if (!called.isEmpty()) {
            return new Attempt(false, false, null, called);
        }
        runtime.suspendProcessInstanceById(instanceId);
        return new Attempt(true, true, null, List.of());
    }

    private ProcessInstance read(String instanceId) {
        return processEngine.getRuntimeService()
                            .createProcessInstanceQuery()
                            .processInstanceId(instanceId)
                            .singleResult();
    }

    @Override
    public void resume(String tenantId) {
        List<ProcessInstance> suspended = processEngine.getRuntimeService()
                                                       .createProcessInstanceQuery()
                                                       .processInstanceTenantId(tenantId)
                                                       .suspended()
                                                       .list();
        Map<String, ProcessInstance> toActivate = new LinkedHashMap<>();
        suspended.forEach(instance -> toActivate.put(instance.getId(), instance));
        int activated = 0;
        for (ProcessInstance instance : suspended) {
            activated += activateAfterCaller(instance, toActivate);
        }
        LOGGER.info("Activated [{}] process instance(s) of tenant [{}].", activated, LogSanitizer.sanitize(tenantId));
    }

    /**
     * Activates an instance once its caller is active: the last step of a called process goes on in the
     * caller.
     *
     * @param toActivate the instances that are still to be activated; those activated here leave it
     * @return how many instances were activated
     */
    private int activateAfterCaller(ProcessInstance instance, Map<String, ProcessInstance> toActivate) {
        if (toActivate.remove(instance.getId()) == null) {
            return 0;
        }
        int activated = 0;
        if (instance.getSuperExecutionId() != null) {
            ProcessInstance caller = callerOf(instance.getId());
            if (caller != null) {
                activated = activateAfterCaller(caller, toActivate);
            }
        }
        return activated + (activate(instance.getId()) ? 1 : 0);
    }

    private boolean activate(String instanceId) {
        return repeatWhileLost(instanceId, () -> {
            ProcessInstance instance = read(instanceId);
            if (instance == null || !instance.isSuspended()) {
                return false;
            }
            try {
                processEngine.getRuntimeService()
                             .activateProcessInstanceById(instanceId);
                return true;
            } catch (FlowableObjectNotFoundException ex) {
                LOGGER.debug("Process instance [{}] ended before it could be activated", instanceId, ex);
                return false;
            }
        });
    }

    /**
     * Changes an instance, again while a concurrent transaction on it wins. Repeating it is safe: the
     * change is one transaction of the engine's own, it was rolled back whole, and it reads the
     * instance anew.
     */
    private static <T> T repeatWhileLost(String instanceId, Supplier<T> change) {
        for (int attempt = 1;; attempt++) {
            try {
                return change.get();
            } catch (RuntimeException ex) {
                if (!isLostToConcurrentTransaction(ex) || attempt == BpmProviderFlowable.CONCURRENT_TRANSACTION_ATTEMPTS
                        || !BpmProviderFlowable.pauseBeforeRetry(attempt)) {
                    throw ex;
                }
                LOGGER.debug("Process instance [{}] was moved on by another transaction while it was changed - repeating", instanceId, ex);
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
    static boolean isLostToConcurrentTransaction(Throwable failure) {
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
