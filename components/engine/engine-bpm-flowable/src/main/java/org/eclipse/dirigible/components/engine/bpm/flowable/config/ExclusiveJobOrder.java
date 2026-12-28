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

import java.time.Duration;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Optional;

import org.flowable.engine.impl.jobexecutor.TriggerTimerEventJobHandler;
import org.flowable.job.api.Job;
import org.flowable.job.service.JobServiceConfiguration;
import org.flowable.job.service.impl.persistence.entity.JobEntity;

/**
 * The order in which the exclusive jobs of a process instance run: timers that are due, then the
 * others in the order in which they were created (#9961).
 *
 * <p>
 * The engine runs them one at a time, in any order: a job that finds its instance locked is put
 * back, and one created meanwhile goes straight to a thread. So the step after an expired task
 * could run before the step after its earlier timeout, which then had the last word on the record.
 *
 * <p>
 * <b>A timer that is due goes before the waiting steps</b>, although its job is younger: one that
 * interrupts a subprocess has to cut off the steps that have not run, not wait for the last of
 * them. A failed step also comes back from its retry through the engine's table of timers, but
 * keeps the type of a step.
 *
 * <p>
 * Timers fire in the order of their due dates. The engine creates the jobs of all timers it finds
 * due in one transaction, so it does not matter in which order it finds them. <b>But it takes only
 * as many at a time as its page allows (512), in no order.</b> When more are due at once, a timer
 * may fire before one of the same instance that was due earlier and is left for the next page.
 *
 * <p>
 * Steps created in one millisecond run in the order of their ids, which one platform instance hands
 * out in ascending order.
 *
 * <p>
 * A job that goes first and is already acquired is waited for as well, for as long as this platform
 * instance has a run of it. Of one that another instance has acquired nothing is known but when, so
 * it is waited for only {@link #ABOUT_TO_RUN}: after that its owner may have crashed. The same goes
 * for a job kept after a failure that could not be handled. A job that failed waits for its retry
 * in another table and holds up nobody.
 */
final class ExclusiveJobOrder {

    /**
     * How long after its acquisition a job is expected to run. An executor needs milliseconds, unless
     * many jobs wait for its threads.
     */
    static final Duration ABOUT_TO_RUN = Duration.ofSeconds(30);

    private static final Comparator<Date> DATES = Comparator.nullsFirst(Comparator.naturalOrder());

    private static final Comparator<JobEntity> IDS =
            // numbers without leading zeros
            Comparator.comparing(JobEntity::getId, Comparator.comparingInt(String::length))
                      .thenComparing(JobEntity::getId);

    private static final Comparator<JobEntity> TIMERS = Comparator.comparing(JobEntity::getDuedate, DATES)
                                                                  .thenComparing(JobEntity::getCreateTime, DATES)
                                                                  .thenComparing(IDS);

    private static final Comparator<JobEntity> STEPS = Comparator.comparing(JobEntity::getCreateTime, DATES)
                                                                 .thenComparing(JobEntity::getDuedate, DATES)
                                                                 .thenComparing(IDS);

    /** Total, so that of two jobs exactly one lets the other go first. */
    private static final Comparator<JobEntity> ORDER = Comparator.comparing(ExclusiveJobOrder::firesTimer, Comparator.reverseOrder())
                                                                 .thenComparing((job,
                                                                         other) -> (firesTimer(job) ? TIMERS : STEPS).compare(job, other));

    private final JobServiceConfiguration jobServiceConfiguration;
    private final RunningSteps runningSteps;

    ExclusiveJobOrder(JobServiceConfiguration jobServiceConfiguration, RunningSteps runningSteps) {
        this.jobServiceConfiguration = jobServiceConfiguration;
        this.runningSteps = runningSteps;
    }

    /** Of the engine's timer jobs this is the only type that belongs to a process instance. */
    private static boolean firesTimer(JobEntity job) {
        return TriggerTimerEventJobHandler.TYPE.equals(job.getJobHandlerType());
    }

    /**
     * Whether another job of the same process instance has to run before a job. Reads the instance's
     * jobs, by their index, in the running command.
     *
     * @param job an exclusive job
     * @return true when the job has to wait; false also for a job that is gone, which runs nothing
     */
    boolean isPrecededByAnother(Job job) {
        if (job.getProcessInstanceId() == null) {
            return false;
        }
        List<JobEntity> jobs = findJobs(job.getProcessInstanceId());
        return jobs.stream()
                   .filter(current -> current.getId()
                                             .equals(job.getId()))
                   .findFirst()
                   .filter(current -> jobs.stream()
                                          .anyMatch(other -> ORDER.compare(other, current) < 0 && isToRunSoon(other)))
                   .isPresent();
    }

    /**
     * The job of a process instance that has to be started next.
     *
     * @param instanceId the process instance
     * @return the first job, unless a thread has it already and will run it
     */
    Optional<JobEntity> findNextToStart(String instanceId) {
        return findJobs(instanceId).stream()
                                   .sorted(ORDER)
                                   .filter(this::isToRunSoon)
                                   .findFirst()
                                   .filter(next -> next.getLockOwner() == null);
    }

    private List<JobEntity> findJobs(String instanceId) {
        return jobServiceConfiguration.getJobEntityManager()
                                      .findJobsByProcessInstanceId(instanceId)
                                      .stream()
                                      .filter(JobEntity::isExclusive)
                                      .toList();
    }

    /**
     * Whether a job waits to be acquired, has a run here or was acquired a moment ago. The engine keeps
     * when a lock ends, not when it began. The clock of another platform instance may be ahead, so the
     * moment may also lie in the future.
     */
    private boolean isToRunSoon(JobEntity job) {
        if (job.getLockOwner() == null || job.getLockExpirationTime() == null) {
            return true;
        }
        long acquired = job.getLockExpirationTime()
                           .getTime()
                - jobServiceConfiguration.getAsyncExecutor()
                                         .getAsyncJobLockTimeInMillis();
        long now = jobServiceConfiguration.getClock()
                                          .getCurrentTime()
                                          .getTime();
        return Math.abs(now - acquired) < ABOUT_TO_RUN.toMillis() || job.getLockOwner()
                                                                        .equals(jobServiceConfiguration.getAsyncExecutor()
                                                                                                       .getLockOwner())
                && runningSteps.isHandedOver(job.getId());
    }
}
