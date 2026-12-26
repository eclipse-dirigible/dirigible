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
import java.util.HashMap;
import java.util.Map;

import org.flowable.common.engine.api.FlowableException;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.ProcessEngineConfiguration;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.job.api.JobInfo;
import org.flowable.job.service.JobServiceConfiguration;
import org.flowable.job.service.impl.asyncexecutor.ExecuteAsyncRunnableFactory;

/**
 * Which process instances have a non-exclusive step running in this platform instance (#9781). An
 * exclusive step holds the row of its process instance until it ends, which is what a tenant's
 * suspension waits for. A step marked {@code flowable:exclusive="false"} must not: other steps of
 * the instance run beside it, and one of them may interrupt it. No row can say that it runs without
 * standing in their way, so it is remembered here.
 *
 * <p>
 * In memory, so a step another platform instance runs on the same database is not known: a tenant
 * is suspended by one platform instance that runs its processes.
 */
final class NonExclusiveSteps {

    /** The running steps by process instance. */
    private final Map<String, Integer> running = new HashMap<>();
    /** The process instances that start no further step, by how many ask for it. */
    private final Map<String, Integer> paused = new HashMap<>();

    /** Creates the engine's jobs, all with the same register of the steps that run. */
    private record RunnableFactory(NonExclusiveSteps steps) implements ExecuteAsyncRunnableFactory {

        @Override
        public Runnable createExecuteAsyncRunnable(JobInfo job, JobServiceConfiguration jobServiceConfiguration) {
            return new InstanceReleasingAsyncRunnable(job, jobServiceConfiguration, steps);
        }
    }

    /**
     * Makes the engine's async executor run its jobs with a register of its own.
     *
     * @param configuration the engine configuration, before the engine is built
     */
    static void register(ProcessEngineConfigurationImpl configuration) {
        configuration.setAsyncExecutorExecuteAsyncRunnableFactory(new RunnableFactory(new NonExclusiveSteps()));
    }

    /**
     * The register of an engine.
     *
     * @param engine the engine
     * @return its register, an empty one when its jobs do not run with one
     */
    static NonExclusiveSteps of(ProcessEngine engine) {
        ProcessEngineConfiguration configuration = engine.getProcessEngineConfiguration();
        return configuration instanceof ProcessEngineConfigurationImpl engineConfiguration
                && engineConfiguration.getAsyncExecutorExecuteAsyncRunnableFactory() instanceof RunnableFactory factory ? factory.steps()
                        : new NonExclusiveSteps();
    }

    /**
     * Registers a step that is about to run.
     *
     * @param instanceId the step's process instance
     * @return false when the instance is paused, so the step must not run now
     */
    synchronized boolean begin(String instanceId) {
        if (paused.containsKey(instanceId)) {
            return false;
        }
        running.merge(instanceId, 1, Integer::sum);
        return true;
    }

    /**
     * Unregisters a step once its transaction has ended.
     *
     * @param instanceId the step's process instance
     */
    synchronized void end(String instanceId) {
        decrement(running, instanceId);
        notifyAll();
    }

    /**
     * Lets no further step of the instances begin.
     *
     * @param instanceIds the process instances
     */
    synchronized void pause(Collection<String> instanceIds) {
        instanceIds.forEach(instanceId -> paused.merge(instanceId, 1, Integer::sum));
    }

    /**
     * Takes one {@link #pause} back.
     *
     * @param instanceIds the process instances
     */
    synchronized void unpause(Collection<String> instanceIds) {
        instanceIds.forEach(instanceId -> decrement(paused, instanceId));
    }

    /**
     * Waits until no step of the instances runs. They are paused, so none begins afterwards.
     *
     * @param instanceIds the process instances
     */
    synchronized void awaitNone(Collection<String> instanceIds) {
        while (instanceIds.stream()
                          .anyMatch(running::containsKey)) {
            try {
                wait();
            } catch (InterruptedException ex) {
                Thread.currentThread()
                      .interrupt();
                throw new FlowableException("Interrupted while a step of process instances " + instanceIds + " was running", ex);
            }
        }
    }

    private static void decrement(Map<String, Integer> counts, String instanceId) {
        counts.computeIfPresent(instanceId, (id, count) -> count == 1 ? null : count - 1);
    }
}
