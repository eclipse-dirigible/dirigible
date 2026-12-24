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
import java.util.Objects;

import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.job.api.Job;
import org.flowable.job.api.JobInfo;
import org.flowable.job.service.JobServiceConfiguration;
import org.flowable.job.service.impl.asyncexecutor.ExecuteAsyncRunnable;
import org.flowable.job.service.impl.asyncexecutor.JobExecutionObservation;
import org.flowable.job.service.impl.asyncexecutor.JobExecutionObservationProvider;
import org.flowable.job.service.impl.cmd.ExecuteAsyncRunnableJobCmd;
import org.flowable.job.service.impl.cmd.LockExclusiveJobCmd;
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
 * handling that succeeded. Here the handling is repeated, and the instance is released also when it
 * does not succeed.</li>
 * <li><b>The job is gone when it is about to run</b>, because the instance was suspended between
 * the job's acquisition and its run. The engine locks the instance, finds nothing to run and
 * returns.</li>
 * </ul>
 *
 * <p>
 * Nothing here looks for locks to clear: the thread that took a lock releases it, once its own job
 * has ended. Whether it took one is remembered, as a job whose step was interrupted locks nothing:
 * its execution is gone. Once the lock time has passed another thread may have locked the instance,
 * so the lock is then left alone. Both hold after a handling that succeeded too, where the engine
 * releases the instance without looking.
 *
 * <p>
 * The limits: whether the time has passed is judged by this platform instance's clock, so another
 * one whose clock is ahead may take the lock earlier; and an engine that stops clears all the locks
 * it owns, also that of a job thread that outlives the stop. A job that succeeds has its lock
 * cleared by the engine, in the job's transaction and before the step runs, without either check.
 * The release is one statement: when the database does not answer it, the lock stays for its time.
 */
class InstanceReleasingAsyncRunnable extends ExecuteAsyncRunnable {

    private static final Logger LOGGER = LoggerFactory.getLogger(InstanceReleasingAsyncRunnable.class);

    /** Whether this run locked the job's process instance. Written and read by the running thread. */
    private boolean instanceLocked;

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

    /**
     * Locks the job's process instance as the engine does, and remembers whether there was one to lock:
     * the engine locks nothing, and says nothing, when the job's execution is gone. The execution is
     * looked up in the transaction that locks, which reads the same one, so nothing can come between.
     */
    @Override
    protected boolean lockJob(JobExecutionObservation observation) {
        Job exclusive = (Job) job;
        try (JobExecutionObservation.Scope ignored = observation.lockScope()) {
            instanceLocked = jobServiceConfiguration.getCommandExecutor()
                                                    .execute(commandContext -> {
                                                        boolean lockable = jobServiceConfiguration.getInternalJobManager()
                                                                                                  .resolveVariableScope(exclusive) != null;
                                                        new LockExclusiveJobCmd(exclusive, jobServiceConfiguration).execute(commandContext);
                                                        return lockable;
                                                    });
            return true;
        } catch (RuntimeException | Error ex) {
            LOGGER.debug("Job [{}] could not lock its process instance - it is acquired again later", job.getId(), ex);
            unacquireJob();
            observation.lockError(ex);
            return false;
        }
    }

    @Override
    protected void handleTransactionalJob(boolean unlock) {
        jobServiceConfiguration.getCommandExecutor()
                               .execute(new ExecuteAsyncRunnableJobCmd(job.getId(), jobEntityManager, jobServiceConfiguration, unlock) {

                                   private static final long serialVersionUID = 1L;

                                   @Override
                                   public Object execute(CommandContext commandContext) {
                                       if (holdsInstance() && jobEntityManager.findById(jobId) == null) {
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
     * suspended or deleted, which leaves nothing to decide. When every repeat loses, the job is given
     * back to be acquired again. A handling that fails for a reason of its own keeps the job for its
     * lock time, as the engine does: given back, its step would run again every few seconds.
     */
    @Override
    protected void handleFailedJob(Throwable exception) {
        for (int attempt = 1;; attempt++) {
            try {
                super.handleFailedJob(exception);
                return;
            } catch (RuntimeException | Error ex) {
                boolean lost = BpmTenantSuspension.isLostToConcurrentTransaction(ex);
                boolean repeat = lost && attempt < BpmProviderFlowable.CONCURRENT_TRANSACTION_ATTEMPTS
                        && BpmProviderFlowable.pauseBeforeRetry(attempt);
                if (!repeat) {
                    if (lost) {
                        giveJobBack();
                    }
                    unlockJobIfNeeded();
                    throw ex;
                }
                if (instanceLocked ? !holdsInstance() : !holdsJob()) {
                    throw ex;
                }
                LOGGER.debug("The handling of failed job [{}] lost to another transaction on its process instance - repeating", job.getId(),
                        ex);
            }
        }
    }

    /**
     * Releases the job's process instance after its failure was handled, only while this run holds it.
     * The engine clears the lock whoever took it.
     */
    @Override
    protected void unlockJobIfNeeded() {
        if (holdsInstance()) {
            super.unlockJobIfNeeded();
        }
    }

    /** Whether this run locked the job's process instance and the lock time has not passed. */
    private boolean holdsInstance() {
        Date expiry = ((JobInfoEntity) job).getLockExpirationTime();
        return instanceLocked && expiry != null && expiry.after(jobServiceConfiguration.getClock()
                                                                                       .getCurrentTime());
    }

    /**
     * Whether the job is still the one this run acquired. A suspension and a resume put it back under
     * another lock, and another thread may be running it.
     */
    private boolean holdsJob() {
        return jobServiceConfiguration.getCommandExecutor()
                                      .execute(commandContext -> isAcquiredByThisRun(jobEntityManager.findById(job.getId())));
    }

    private boolean isAcquiredByThisRun(JobInfoEntity current) {
        JobInfoEntity acquired = (JobInfoEntity) job;
        return current != null && current.getLockExpirationTime() != null && acquired.getLockExpirationTime() != null
                && current.getLockExpirationTime()
                          .getTime() == acquired.getLockExpirationTime()
                                                .getTime()
                && Objects.equals(current.getLockOwner(), acquired.getLockOwner());
    }

    private void giveJobBack() {
        try {
            jobServiceConfiguration.getCommandExecutor()
                                   .execute(commandContext -> {
                                       if (isAcquiredByThisRun(jobEntityManager.findById(job.getId()))) {
                                           jobServiceConfiguration.getJobManager()
                                                                  .unacquire(job);
                                       }
                                       return null;
                                   });
        } catch (RuntimeException ex) {
            LOGGER.warn("Failed job [{}] could not be given back - it waits until its lock time has passed", job.getId(), ex);
        }
    }
}
