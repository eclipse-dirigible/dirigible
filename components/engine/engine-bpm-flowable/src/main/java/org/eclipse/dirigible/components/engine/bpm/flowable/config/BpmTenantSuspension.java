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
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.base.tenant.TenantSuspensionParticipant;
import org.eclipse.dirigible.components.base.tenant.TenantSuspensionSupersededException;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.ProcessInstanceRows.HeldException;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.common.engine.impl.db.SuspensionState;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.runtime.ProcessInstance;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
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
 * second time after the resume (#9781). So no further step of the tenant begins here
 * ({@link RunningSteps}), and an instance is suspended only when no job and no user task's
 * completion of it is running, nor of the instances that called it, which could end it:
 * {@link #suspendIfIdle}. One that is at work is passed over and tried again. An instance that
 * called another one is suspended after it, since the last step of the called one goes on in its
 * caller, and activated before it. What is still lost to another transaction is repeated, see
 * {@link #isLostToConcurrentTransaction}.
 *
 * <p>
 * Between two passes it holds nothing of the database, neither a row nor a connection: the process
 * engine's data source is shared by all tenants, and a step may need it to end.
 */
@Component
class BpmTenantSuspension implements TenantSuspensionParticipant {

    /** The Constant LOGGER. */
    private static final Logger LOGGER = LoggerFactory.getLogger(BpmTenantSuspension.class);

    /**
     * The order of this participant in both directions. On suspend after all others: jobs and listeners
     * start processes, and a suspension may stop at a step that does not end, which must not keep the
     * others from stopping. On resume after the listeners, as a topic keeps what a step publishes only
     * for a listener that is there, and before the jobs, which may need the instances.
     */
    static final int ORDER = 200;

    /**
     * How long a suspension waits in all for steps that run: longer than an ordinary step, and short
     * enough to answer the caller before a proxy between the two gives up, which is often after a
     * minute. The repeated call waits as long again.
     */
    static final Duration MAX_WAIT = Duration.ofSeconds(30);

    /** The pause between two passes over the instances that are at work. */
    private static final Duration PAUSE = Duration.ofMillis(100);

    /**
     * How long a resume waits for a suspension it superseded to end. That one waits for no step any
     * more, so it is only as long as its current transaction.
     */
    private static final Duration MAX_WAIT_FOR_SUPERSEDED = Duration.ofSeconds(30);

    /** How many of the instances that are at work a message names. */
    private static final int NAMED_INSTANCES = 5;

    /** The SQL states of a row that refers to one that is not there: PostgreSQL's and H2's. */
    private static final Set<String> MISSING_PARENT_SQL_STATES = Set.of("23503", "23506");

    /** The process engine. */
    private final ProcessEngine processEngine;
    private final TenantContext tenantContext;
    /** The engine's jobs that run in this platform instance. */
    private final RunningSteps runningSteps;
    /** Who names instances that go on while their tenant is suspended. */
    private final List<RunsWhileTenantSuspended> exemptions;
    private final Duration maxWait;
    /** The suspensions that run, by tenant. */
    private final Map<String, Suspension> suspensions = new ConcurrentHashMap<>();

    /** One run of {@link #suspend}. */
    private static final class Suspension {

        private final CountDownLatch superseded = new CountDownLatch(1);
        private final CountDownLatch ended = new CountDownLatch(1);
        private Duration waited = Duration.ZERO;
    }

    /**
     * Instantiates a new BPM tenant suspension.
     *
     * @param processEngine the process engine
     * @param tenantContext tells whether a tenant is still to be suspended
     * @param exemptions who names instances that go on while their tenant is suspended
     */
    @Autowired
    BpmTenantSuspension(ProcessEngine processEngine, TenantContext tenantContext, List<RunsWhileTenantSuspended> exemptions) {
        this(processEngine, tenantContext, exemptions, RunningSteps.of(processEngine), MAX_WAIT);
    }

    /**
     * Instantiates a new BPM tenant suspension.
     *
     * @param processEngine the process engine
     * @param tenantContext tells whether a tenant is still to be suspended
     * @param exemptions who names instances that go on while their tenant is suspended
     * @param runningSteps the engine's register of the jobs that run
     * @param maxWait how long a suspension waits in all for steps that run
     */
    BpmTenantSuspension(ProcessEngine processEngine, TenantContext tenantContext, List<RunsWhileTenantSuspended> exemptions,
            RunningSteps runningSteps, Duration maxWait) {
        this.processEngine = processEngine;
        this.tenantContext = tenantContext;
        this.runningSteps = runningSteps;
        this.exemptions = List.copyOf(exemptions);
        this.maxWait = maxWait;
    }

    @Override
    public int order() {
        return ORDER;
    }

    @Override
    public int resumeOrder() {
        return ORDER;
    }

    /**
     * Suspends the tenant's active instances, pass by pass until none is left: one that is at work is
     * passed over, and one that was being started by a step is in the next listing. Not covered is what
     * neither a job nor a user task's completion runs: an instance being started whose first step runs
     * in the start itself is seen by nobody before it is committed, which may be after this has ended,
     * and one that a message to a catch event moves on holds nothing meanwhile, so its step can run
     * twice.
     *
     * @throws IllegalStateException when a step has not ended in time; what was suspended until then
     *         stays so, and repeating the call goes on
     */
    @Override
    public void suspend(String tenantId) {
        Suspension suspension = new Suspension();
        if (suspensions.putIfAbsent(tenantId, suspension) != null) {
            throw new IllegalStateException("The process instances of tenant [" + tenantId + "] are already being suspended");
        }
        try {
            suspend(tenantId, suspension);
        } finally {
            runningSteps.unpause(tenantId);
            suspensions.remove(tenantId, suspension);
            suspension.ended.countDown();
        }
    }

    private void suspend(String tenantId, Suspension suspension) {
        int suspended = 0;
        while (true) {
            requireCurrent(tenantId, suspension);
            // listed before the exemptions are asked for: an instance that goes on may call another one at
            // any moment, and one that is listed here is known to them
            List<ProcessInstance> listed = active(tenantId);
            Set<String> exempt = exemptOf(tenantId);
            runningSteps.pause(tenantId, exempt);
            List<ProcessInstance> active = listed.stream()
                                                 .filter(instance -> !exempt.contains(instance.getId()))
                                                 .toList();
            if (active.isEmpty()) {
                LOGGER.info("Suspended [{}] process instance(s) of tenant [{}]; [{}] are named to go on while it is suspended.", suspended,
                        LogSanitizer.sanitize(tenantId), exempt.size());
                return;
            }
            List<String> atWork = new ArrayList<>();
            for (ProcessInstance instance : active) {
                requireCurrent(tenantId, suspension);
                switch (suspendIfIdle(instance, tenantId, exempt)) {
                    case SUSPENDED -> suspended++;
                    case AT_WORK -> atWork.add(instance.getId());
                    case DONE_MEANWHILE -> LOGGER.debug("Process instance [{}] ended or was suspended meanwhile", instance.getId());
                }
            }
            if (atWork.size() == active.size()) {
                pause(tenantId, suspension, atWork);
            }
        }
    }

    private void requireCurrent(String tenantId, Suspension suspension) {
        if (suspension.superseded.getCount() == 0 || !tenantContext.isSuspended(tenantId)) {
            throw new TenantSuspensionSupersededException(tenantId);
        }
    }

    /** Waits a moment, holding nothing, unless the suspension has waited long enough. */
    private void pause(String tenantId, Suspension suspension, List<String> atWork) {
        if (suspension.waited.compareTo(maxWait) >= 0) {
            throw new IllegalStateException(describe(atWork) + " still at work after a wait of " + maxWait.toSeconds() + " seconds");
        }
        if (suspension.waited.isZero()) {
            LOGGER.info("Suspending tenant [{}] waits: {} at work.", LogSanitizer.sanitize(tenantId), describe(atWork));
        }
        try {
            if (!suspension.superseded.await(PAUSE.toMillis(), TimeUnit.MILLISECONDS)) {
                suspension.waited = suspension.waited.plus(PAUSE);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread()
                  .interrupt();
            throw new IllegalStateException("Interrupted while " + describe(atWork) + " at work", ex);
        }
    }

    private static String describe(List<String> atWork) {
        List<String> named = atWork.subList(0, Math.min(NAMED_INSTANCES, atWork.size()));
        return "[" + atWork.size() + "] process instance(s), e.g. " + named + ", are";
    }

    private Set<String> exemptOf(String tenantId) {
        Set<String> exempt = new HashSet<>();
        for (RunsWhileTenantSuspended exemption : exemptions) {
            exempt.addAll(exemption.processInstanceIds(tenantId));
        }
        return exempt;
    }

    /** The active instances, the called ones first. */
    private List<ProcessInstance> active(String tenantId) {
        return processEngine.getRuntimeService()
                            .createProcessInstanceQuery()
                            .processInstanceTenantId(tenantId)
                            .active()
                            .list()
                            .stream()
                            .sorted(Comparator.comparing(instance -> instance.getSuperExecutionId() == null))
                            .toList();
    }

    /** What an attempt to suspend an instance found. */
    private enum Outcome {
        SUSPENDED, DONE_MEANWHILE, AT_WORK
    }

    private Outcome suspendIfIdle(ProcessInstance instance, String tenantId, Set<String> exempt) {
        List<String> withCallers = withCallers(instance);
        if (runningSteps.isAnyRunning(withCallers)) {
            return Outcome.AT_WORK;
        }
        try {
            return repeatWhileLost(instance.getId(), () -> processEngine.getManagementService()
                                                                        .executeCommand(commandContext -> suspendIfIdle(commandContext,
                                                                                instance.getId(), withCallers, tenantId, exempt)));
        } catch (HeldException ex) {
            LOGGER.debug("Process instance [{}] is at work", instance.getId(), ex);
            return Outcome.AT_WORK;
        }
    }

    /**
     * Suspends an instance if nothing of it runs, in one transaction. A caller of the instance must not
     * be at work either: it may be ending the instance. When every row is held, no instance can be
     * called by a step and none can end, so the called ones read here are all there are.
     */
    private Outcome suspendIfIdle(CommandContext commandContext, String instanceId, List<String> withCallers, String tenantId,
            Set<String> exempt) {
        Integer state = ProcessInstanceRows.lock(commandContext, withCallers)
                                           .get(instanceId);
        if (state == null || state == SuspensionState.SUSPENDED.getStateCode()) {
            return Outcome.DONE_MEANWHILE;
        }
        RuntimeService runtime = processEngine.getRuntimeService();
        boolean waitsForCalled = runtime.createProcessInstanceQuery()
                                        .superProcessInstanceId(instanceId)
                                        .processInstanceTenantId(tenantId)
                                        .active()
                                        .list()
                                        .stream()
                                        .anyMatch(called -> !exempt.contains(called.getId()));
        if (waitsForCalled) {
            return Outcome.AT_WORK;
        }
        runtime.suspendProcessInstanceById(instanceId);
        return Outcome.SUSPENDED;
    }

    /** The instance and those that called it, the nearest first. */
    private List<String> withCallers(ProcessInstance instance) {
        List<String> instanceIds = new ArrayList<>();
        for (ProcessInstance current = instance; current != null;) {
            instanceIds.add(current.getId());
            current = current.getSuperExecutionId() == null ? null : callerOf(current.getId());
        }
        return instanceIds;
    }

    private ProcessInstance callerOf(String instanceId) {
        return processEngine.getRuntimeService()
                            .createProcessInstanceQuery()
                            .subProcessInstanceId(instanceId)
                            .singleResult();
    }

    private ProcessInstance read(String instanceId) {
        return processEngine.getRuntimeService()
                            .createProcessInstanceQuery()
                            .processInstanceId(instanceId)
                            .singleResult();
    }

    @Override
    public void supersedeSuspend(String tenantId) {
        Suspension suspension = suspensions.get(tenantId);
        if (suspension != null) {
            suspension.superseded.countDown();
        }
    }

    /** Ends a suspension of the tenant that still runs, so that it cannot suspend what is activated. */
    private void endSuspension(String tenantId) {
        Suspension suspension = suspensions.get(tenantId);
        if (suspension == null) {
            return;
        }
        suspension.superseded.countDown();
        try {
            if (!suspension.ended.await(MAX_WAIT_FOR_SUPERSEDED.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new IllegalStateException("The suspension of tenant [" + tenantId + "] that was still running has not ended");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread()
                  .interrupt();
            throw new IllegalStateException("Interrupted while the suspension of tenant [" + tenantId + "] was ending", ex);
        }
    }

    @Override
    public void resume(String tenantId) {
        endSuspension(tenantId);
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
                if (ex instanceof HeldException || !isLostToConcurrentTransaction(ex)
                        || attempt == BpmProviderFlowable.CONCURRENT_TRANSACTION_ATTEMPTS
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
