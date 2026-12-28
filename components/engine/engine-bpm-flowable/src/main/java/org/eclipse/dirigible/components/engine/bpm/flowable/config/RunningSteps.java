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

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import org.flowable.engine.ProcessEngine;
import org.flowable.engine.ProcessEngineConfiguration;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.job.api.JobInfo;
import org.flowable.job.service.JobServiceConfiguration;
import org.flowable.job.service.impl.asyncexecutor.ExecuteAsyncRunnableFactory;

/**
 * The jobs of an engine that run in this platform instance, by process instance. The suspension of
 * a tenant lets no further one of the tenant begin and passes over the instances of those that run
 * (#9781).
 *
 * <p>
 * For a step that is not exclusive this is the only trace of its run: it holds no row, and must
 * not, since another step of the instance may interrupt it. For an exclusive one, whose instance's
 * row is locked while it runs, it means that a chain of steps ends with the one that runs.
 *
 * <p>
 * In memory, so the jobs another platform instance runs on the same database are not known. There
 * an exclusive step is still seen by its row, one that is not exclusive is not.
 */
final class RunningSteps {

    /** The number of running jobs by process instance. */
    private final Map<String, Integer> running = new HashMap<>();
    /** The tenants of which no job begins, with the process instances that go on nevertheless. */
    private final Map<String, Set<String>> paused = new HashMap<>();
    /**
     * The runs handed to the engine's executor that have not ended, whether they wait for a thread or
     * have one. Weak, as the executor drops a run without a word when its queue is full.
     */
    private final Set<InstanceReleasingAsyncRunnable> handedOver = Collections.newSetFromMap(new WeakHashMap<>());

    /** Creates the engine's jobs, all with the same register. */
    private record RunnableFactory(RunningSteps steps) implements ExecuteAsyncRunnableFactory {

        @Override
        public Runnable createExecuteAsyncRunnable(JobInfo job, JobServiceConfiguration jobServiceConfiguration) {
            InstanceReleasingAsyncRunnable run = new InstanceReleasingAsyncRunnable(job, jobServiceConfiguration, steps);
            steps.handOver(run);
            return run;
        }
    }

    /**
     * Makes the engine's async executor run its jobs with a register of its own.
     *
     * @param configuration the engine configuration, before the engine is built
     */
    static void register(ProcessEngineConfigurationImpl configuration) {
        configuration.setAsyncExecutorExecuteAsyncRunnableFactory(new RunnableFactory(new RunningSteps()));
    }

    /**
     * The register of an engine.
     *
     * @param engine the engine
     * @return its register, an empty one when its jobs do not run with one
     */
    static RunningSteps of(ProcessEngine engine) {
        ProcessEngineConfiguration configuration = engine.getProcessEngineConfiguration();
        return configuration instanceof ProcessEngineConfigurationImpl engineConfiguration
                && engineConfiguration.getAsyncExecutorExecuteAsyncRunnableFactory() instanceof RunnableFactory factory ? factory.steps()
                        : new RunningSteps();
    }

    private synchronized void handOver(InstanceReleasingAsyncRunnable run) {
        handedOver.add(run);
    }

    /**
     * Forgets a run that has ended.
     *
     * @param run the run
     */
    synchronized void leave(InstanceReleasingAsyncRunnable run) {
        handedOver.remove(run);
    }

    /**
     * Whether a job waits for a thread of this platform instance or has one.
     *
     * @param jobId the job
     * @return true when its run was handed over and has not ended
     */
    synchronized boolean isHandedOver(String jobId) {
        return handedOver.stream()
                         .anyMatch(run -> run.isOf(jobId));
    }

    /**
     * Registers a job that is about to run.
     *
     * @param tenantId the job's tenant
     * @param instanceId the job's process instance
     * @return false when the tenant is paused, so the job must not run now
     */
    synchronized boolean begin(String tenantId, String instanceId) {
        Set<String> goOn = paused.get(tenantId);
        if (goOn != null && !goOn.contains(instanceId)) {
            return false;
        }
        running.merge(instanceId, 1, Integer::sum);
        return true;
    }

    /**
     * Unregisters a job once its transactions have ended.
     *
     * @param instanceId the job's process instance
     */
    synchronized void end(String instanceId) {
        running.computeIfPresent(instanceId, (id, count) -> count == 1 ? null : count - 1);
    }

    /**
     * Lets no further job of a tenant begin, until {@link #unpause}.
     *
     * @param tenantId the tenant
     * @param goOn the process instances whose jobs go on, in place of those named before
     */
    synchronized void pause(String tenantId, Set<String> goOn) {
        paused.put(tenantId, Set.copyOf(goOn));
    }

    /**
     * Lets the jobs of a tenant begin again.
     *
     * @param tenantId the tenant
     */
    synchronized void unpause(String tenantId) {
        paused.remove(tenantId);
    }

    /**
     * Whether a job of one of the process instances runs. Once their tenant is paused, none begins
     * after the answer no.
     *
     * @param instanceIds the process instances
     * @return true when one runs
     */
    synchronized boolean isAnyRunning(Collection<String> instanceIds) {
        return instanceIds.stream()
                          .anyMatch(running::containsKey);
    }
}
