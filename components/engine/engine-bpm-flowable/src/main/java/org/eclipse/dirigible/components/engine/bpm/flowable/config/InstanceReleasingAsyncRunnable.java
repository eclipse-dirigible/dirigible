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

import java.util.Date;

import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.job.api.Job;
import org.flowable.job.api.JobInfo;
import org.flowable.job.service.JobServiceConfiguration;
import org.flowable.job.service.impl.asyncexecutor.ExecuteAsyncRunnable;
import org.flowable.job.service.impl.asyncexecutor.JobExecutionObservationProvider;
import org.flowable.job.service.impl.cmd.ExecuteAsyncRunnableJobCmd;
import org.flowable.job.service.impl.cmd.UnlockExclusiveJobCmd;
import org.flowable.job.service.impl.persistence.entity.JobInfoEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs a job as the engine does, and releases the job's process instance in the two cases in which
 * the engine forgets to (#9710). An exclusive job locks its instance ({@code LOCK_OWNER_} /
 * {@code LOCK_TIME_} of {@code ACT_RU_EXECUTION}) before it runs. A lock left behind keeps every
 * later job of the instance from running, on every platform instance, until the async job lock time
 * has passed - an hour by default:
 * <ul>
 * <li><b>The handling of a failed job loses to another transaction</b> on the instance - its
 * tenant's suspension, or any other change of it. The engine releases the lock only after a
 * handling that succeeded. Here the handling is repeated, and the instance is released whatever its
 * outcome.</li>
 * <li><b>The job is gone when it is about to run</b>, because the instance was suspended between
 * the job's acquisition and its run. The engine locks the instance, finds nothing to run and
 * returns.</li>
 * </ul>
 *
 * <p>
 * The lock of a step that is still running is never taken: nothing here looks for locks to clear.
 * The thread that took a lock releases it, once its own job has ended. Until the lock time has
 * passed nobody else can have locked the instance; after that another thread may have, so a failed
 * handling then leaves the lock alone.
 */
class InstanceReleasingAsyncRunnable extends ExecuteAsyncRunnable {

    private static final Logger LOGGER = LoggerFactory.getLogger(InstanceReleasingAsyncRunnable.class);

    /**
     * Instantiates a new runnable.
     *
     * @param job the acquired job
     * @param jobServiceConfiguration the engine's job service configuration
     */
    InstanceReleasingAsyncRunnable(JobInfo job, JobServiceConfiguration jobServiceConfiguration) {
        super(job, jobServiceConfiguration, jobServiceConfiguration.getJobEntityManager(), null, JobExecutionObservationProvider.NOOP);
    }

    /**
     * Makes the engine's async executor run its jobs this way.
     *
     * @param configuration the engine configuration, before the engine is built
     */
    static void register(ProcessEngineConfigurationImpl configuration) {
        configuration.setAsyncExecutorExecuteAsyncRunnableFactory(InstanceReleasingAsyncRunnable::new);
    }

    @Override
    protected void handleTransactionalJob(boolean unlock) {
        jobServiceConfiguration.getCommandExecutor()
                               .execute(new ExecuteAsyncRunnableJobCmd(job.getId(), jobEntityManager, jobServiceConfiguration, unlock) {

                                   private static final long serialVersionUID = 1L;

                                   @Override
                                   public Object execute(CommandContext commandContext) {
                                       if (unlock && jobEntityManager.findById(jobId) == null) {
                                           LOGGER.debug("Job [{}] was moved or deleted before it could run - releasing its instance",
                                                   jobId);
                                           return new UnlockExclusiveJobCmd((Job) job, jobServiceConfiguration).execute(commandContext);
                                       }
                                       return super.execute(commandContext);
                                   }
                               });
    }

    /**
     * Has the engine decide what follows a failed job - a retry, or the dead letters - again while a
     * concurrent transaction on the instance wins. Repeating it is safe: the decision is one
     * transaction, it was rolled back whole, and the job is read anew. A job that is gone by then was
     * suspended or deleted, which leaves nothing to decide.
     */
    @Override
    protected void handleFailedJob(Throwable exception) {
        for (int attempt = 1;; attempt++) {
            try {
                super.handleFailedJob(exception);
                return;
            } catch (RuntimeException ex) {
                if (!holdsInstance()) {
                    throw ex;
                }
                if (!BpmTenantSuspension.isLostToConcurrentTransaction(ex) || attempt == BpmProviderFlowable.CONCURRENT_TRANSACTION_ATTEMPTS
                        || !BpmProviderFlowable.pauseBeforeRetry(attempt)) {
                    unlockJobIfNeeded();
                    throw ex;
                }
                LOGGER.debug("The handling of failed job [{}] lost to another transaction on its process instance - repeating", job.getId(),
                        ex);
            }
        }
    }

    /**
     * Whether the job's process instance is certainly still locked by this thread.
     *
     * @return false for a job that locks no instance, and once another thread may have taken the lock
     */
    private boolean holdsInstance() {
        if (!(job instanceof Job exclusive) || !exclusive.isExclusive() || !(job instanceof JobInfoEntity locked)) {
            return false;
        }
        Date expiry = locked.getLockExpirationTime();
        return expiry != null && expiry.after(jobServiceConfiguration.getClock()
                                                                     .getCurrentTime());
    }
}
