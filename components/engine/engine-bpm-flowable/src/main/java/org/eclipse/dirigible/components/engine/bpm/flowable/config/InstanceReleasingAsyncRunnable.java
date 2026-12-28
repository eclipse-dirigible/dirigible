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

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.Objects;
import java.util.Optional;

import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.job.api.Job;
import org.flowable.job.api.JobInfo;
import org.flowable.job.service.JobServiceConfiguration;
import org.flowable.job.service.impl.asyncexecutor.AsyncExecutor;
import org.flowable.job.service.impl.asyncexecutor.ExecuteAsyncRunnable;
import org.flowable.job.service.impl.asyncexecutor.JobExecutionObservation;
import org.flowable.job.service.impl.asyncexecutor.JobExecutionObservationProvider;
import org.flowable.job.service.impl.cmd.ExecuteAsyncRunnableJobCmd;
import org.flowable.job.service.impl.cmd.LockExclusiveJobCmd;
import org.flowable.job.service.impl.cmd.UnlockExclusiveJobCmd;
import org.flowable.job.service.impl.persistence.entity.JobEntity;
import org.flowable.job.service.impl.persistence.entity.JobInfoEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs a job as the engine does, but so that its step runs once around a suspension of its process
 * instance, and so that the instance is released in the cases in which the engine forgets to.
 *
 * <p>
 * <b>A step runs once</b> (#9781, #9801). A job that waits for a thread while its instance is
 * suspended and resumed is acquired again, under the same id, so two threads have it:
 * <ul>
 * <li><b>Only the thread the job belongs to runs it.</b> The engine lets the one that locks the
 * instance first run it, and the other one's giving it back then fails the end of the step.</li>
 * <li><b>Only that thread gives it back</b> when the instance is locked.</li>
 * <li><b>The step cannot be overtaken</b> by the suspension between the reading of its job and its
 * start: its run is registered ({@link RunningSteps}), and an exclusive one holds the row of its
 * instance before the job is read.</li>
 * </ul>
 *
 * <p>
 * <b>The instance is released</b> (#9710). An exclusive job locks its instance ({@code LOCK_OWNER_}
 * / {@code LOCK_TIME_} of {@code ACT_RU_EXECUTION}) before it runs. A lock left behind keeps every
 * later job of the instance from running, on every platform instance, until the async job lock time
 * has passed - an hour by default:
 * <ul>
 * <li><b>The handling of a failed job loses to another transaction</b> on the instance - its
 * tenant's suspension, or any other change of it. The engine releases the lock only after a
 * handling that succeeded. Here the handling is repeated, and the instance is released also when it
 * does not succeed.</li>
 * <li><b>The job is gone when it is about to run</b>, or another thread's, because the instance was
 * suspended between the job's acquisition and its run. The engine locks the instance, finds nothing
 * to run and returns.</li>
 * </ul>
 *
 * <p>
 * <b>The next job of the instance follows at once</b> (#9899). A job that finds its instance locked
 * is given back, and the engine looks for such jobs every ten seconds only, so the steps of paths
 * beside each other ran ten seconds apart. Here the run that released the instance acquires the
 * next waiting job of it, as the engine's own acquisition would, and hands it to the executor. A
 * run that did not get the instance does the same when the instance is free by then, as the one
 * that released it may not have seen its job yet.
 *
 * <p>
 * <b>The jobs of an instance run in the order in which they were created</b> (#9961). A job is
 * given back also when an older one of its instance has yet to run ({@link ExclusiveJobOrder}), and
 * the older one is started if no thread has it. The end of its run starts the job that was given
 * back.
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

    /**
     * How far a time read from the database may be from the one written: SQL Server's datetime rounds.
     * Two acquisitions of a job are further apart, with a suspension and a resume between them.
     */
    private static final Duration DATABASE_TIME_ROUNDING = Duration.ofMillis(2);

    private final RunningSteps runningSteps;
    private final ExclusiveJobOrder jobOrder;

    /** Whether this run locked the job's process instance. Written and read by the running thread. */
    private boolean instanceLocked;

    /**
     * Whether the next waiting job of the instance may start after this run. Not after a run whose job
     * was given back for another reason than the lock, as that job would be the next one, again and
     * again.
     */
    private boolean nextMayFollow;

    /**
     * Instantiates a new runnable.
     *
     * @param job the acquired job
     * @param jobServiceConfiguration the engine's job service configuration
     * @param runningSteps the engine's register of the jobs that run
     */
    InstanceReleasingAsyncRunnable(JobInfo job, JobServiceConfiguration jobServiceConfiguration, RunningSteps runningSteps) {
        super(job, jobServiceConfiguration, jobServiceConfiguration.getJobEntityManager(), null, JobExecutionObservationProvider.NOOP);
        this.runningSteps = runningSteps;
        this.jobOrder = new ExclusiveJobOrder(jobServiceConfiguration, runningSteps);
    }

    /**
     * Makes the engine's async executor run its jobs this way.
     *
     * @param configuration the engine configuration, before the engine is built
     */
    static void register(ProcessEngineConfigurationImpl configuration) {
        RunningSteps.register(configuration);
        ExclusiveJobOrder.register(configuration);
    }

    /** Whether this is a run of a job. */
    boolean isOf(String jobId) {
        return job.getId()
                  .equals(jobId);
    }

    @Override
    public void run() {
        try {
            super.run();
        } finally {
            runningSteps.leave(this);
        }
    }

    @Override
    protected void runInternally(JobExecutionObservation observation) {
        super.runInternally(observation);
        if (nextMayFollow && job instanceof Job step && step.getProcessInstanceId() != null) {
            startNextJobOf(step.getProcessInstanceId());
        }
    }

    /**
     * Hands the next job that waits for the instance to the executor. When it cannot be acquired - by
     * then another thread or platform instance has it - or the queue is full, it is found by the
     * engine's own acquisition, as before.
     */
    private void startNextJobOf(String instanceId) {
        AsyncExecutor executor = jobServiceConfiguration.getAsyncExecutor();
        if (!executor.isActive()) {
            return;
        }
        try {
            jobServiceConfiguration.getCommandExecutor()
                                   .execute(commandContext -> acquireNextJob(commandContext, instanceId, executor))
                                   .ifPresent(executor::executeAsyncJob);
        } catch (FlowableOptimisticLockingException ex) {
            LOGGER.debug("The next job of process instance [{}] was acquired by another transaction", instanceId, ex);
        } catch (RuntimeException ex) {
            LOGGER.warn("The next job of process instance [{}] could not be started - it is acquired later", instanceId, ex);
        }
    }

    private Optional<JobEntity> acquireNextJob(CommandContext commandContext, String instanceId, AsyncExecutor executor) {
        Optional<JobEntity> next = jobOrder.findNextToStart(instanceId);
        if (next.isEmpty() || !ProcessInstanceRows.isFree(commandContext, instanceId, now())) {
            return Optional.empty();
        }
        next.get()
            .setLockOwner(executor.getLockOwner());
        next.get()
            .setLockExpirationTime(Date.from(now().plusMillis(executor.getAsyncJobLockTimeInMillis())));
        return next;
    }

    private Instant now() {
        return jobServiceConfiguration.getClock()
                                      .getCurrentTime()
                                      .toInstant();
    }

    /**
     * Locks the job's process instance as the engine does, and remembers whether there was one to lock:
     * the engine locks nothing, and says nothing, when the job's execution is gone. The execution is
     * looked up in the transaction that locks, which reads the same one, so nothing can come between.
     * An older job of the instance goes first, as if it had locked the instance already.
     */
    @Override
    protected boolean lockJob(JobExecutionObservation observation) {
        Job exclusive = (Job) job;
        try (JobExecutionObservation.Scope ignored = observation.lockScope()) {
            instanceLocked = jobServiceConfiguration.getCommandExecutor()
                                                    .execute(commandContext -> {
                                                        if (jobOrder.isPrecededByAnother(exclusive)) {
                                                            throw new FlowableOptimisticLockingException(
                                                                    "An older job of the process instance has yet to run");
                                                        }
                                                        boolean lockable = jobServiceConfiguration.getInternalJobManager()
                                                                                                  .resolveVariableScope(exclusive) != null;
                                                        new LockExclusiveJobCmd(exclusive, jobServiceConfiguration).execute(commandContext);
                                                        return lockable;
                                                    });
            return true;
        } catch (RuntimeException | Error ex) {
            LOGGER.debug("Job [{}] could not lock its process instance - it is acquired again later", job.getId(), ex);
            unacquireJob();
            nextMayFollow = ex instanceof FlowableOptimisticLockingException;
            observation.lockError(ex);
            return false;
        }
    }

    /**
     * Runs the job and handles its failure, registered while it does. While the job's tenant is being
     * suspended the job is given back instead.
     */
    @Override
    protected void executeJob(boolean unlock, JobExecutionObservation observation) {
        String instanceId = job instanceof Job step ? step.getProcessInstanceId() : null;
        if (instanceId == null) {
            super.executeJob(unlock, observation);
            return;
        }
        if (!runningSteps.begin(job.getTenantId(), instanceId)) {
            LOGGER.debug("The tenant of process instance [{}] is being suspended - job [{}] is acquired again later", instanceId,
                    job.getId());
            unlockJobIfNeeded();
            unacquireJob();
            return;
        }
        nextMayFollow = unlock;
        try {
            super.executeJob(unlock, observation);
        } finally {
            runningSteps.end(instanceId);
        }
    }

    @Override
    protected void handleTransactionalJob(boolean unlock) {
        if (!(job instanceof Job step)) {
            super.handleTransactionalJob(unlock);
            return;
        }
        jobServiceConfiguration.getCommandExecutor()
                               .execute(new ExecuteAsyncRunnableJobCmd(job.getId(), jobEntityManager, jobServiceConfiguration, unlock) {

                                   private static final long serialVersionUID = 1L;

                                   @Override
                                   public Object execute(CommandContext commandContext) {
                                       if (unlock && step.getProcessInstanceId() != null) {
                                           ProcessInstanceRows.hold(commandContext, step.getProcessInstanceId());
                                       }
                                       if (isAcquiredByThisRun(jobEntityManager.findById(jobId))) {
                                           return super.execute(commandContext);
                                       }
                                       LOGGER.debug("Job [{}] was moved, deleted or acquired again before it could run", jobId);
                                       return holdsInstance()
                                               ? new UnlockExclusiveJobCmd(step, jobServiceConfiguration).execute(commandContext)
                                               : null;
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
                    nextMayFollow = false;
                    if (lost) {
                        unacquireJob();
                    }
                    unlockJobIfNeeded();
                    throw ex;
                }
                if (instanceLocked ? !holdsInstance() : !holdsJob()) {
                    nextMayFollow = false;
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

    /**
     * Whether a job is still acquired as this run acquired it. The times are compared as the database
     * keeps them, without a zone: in the hour a clock is set back, the same time read back is another
     * instant.
     */
    private boolean isAcquiredByThisRun(JobInfoEntity current) {
        JobInfoEntity acquired = (JobInfoEntity) job;
        return current != null && current.getLockExpirationTime() != null && acquired.getLockExpirationTime() != null
                && Objects.equals(current.getLockOwner(), acquired.getLockOwner())
                && Duration.between(localTime(acquired.getLockExpirationTime()), localTime(current.getLockExpirationTime()))
                           .abs()
                           .compareTo(DATABASE_TIME_ROUNDING) <= 0;
    }

    private static LocalDateTime localTime(Date time) {
        return new Timestamp(time.getTime()).toLocalDateTime();
    }

    /**
     * Gives the job back to be acquired again, unless it is another thread's by now, which may be
     * running it.
     */
    @Override
    protected void unacquireJob() {
        try {
            jobServiceConfiguration.getCommandExecutor()
                                   .execute(commandContext -> {
                                       if (isAcquiredByThisRun(jobEntityManager.findById(job.getId()))) {
                                           jobServiceConfiguration.getJobManager()
                                                                  .unacquire(job);
                                       }
                                       return null;
                                   });
        } catch (FlowableOptimisticLockingException ex) {
            LOGGER.debug("Job [{}] was moved on by another transaction while it was given back", job.getId(), ex);
        } catch (RuntimeException ex) {
            LOGGER.warn("Job [{}] could not be given back - it waits until its lock time has passed", job.getId(), ex);
        }
    }
}
