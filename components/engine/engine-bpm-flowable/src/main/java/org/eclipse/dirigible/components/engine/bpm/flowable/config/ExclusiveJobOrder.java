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

import org.flowable.common.engine.impl.Page;
import org.flowable.common.engine.impl.ServiceConfigurator;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.job.api.Job;
import org.flowable.job.service.JobServiceConfiguration;
import org.flowable.job.service.impl.persistence.entity.JobEntity;
import org.flowable.job.service.impl.persistence.entity.TimerJobEntity;
import org.flowable.job.service.impl.persistence.entity.data.impl.MybatisTimerJobDataManager;

/**
 * The order in which the exclusive jobs of a process instance run: the one in which they were
 * created (#9961).
 *
 * <p>
 * The engine runs them one at a time, in any order: a job that finds its instance locked is put
 * back, and one created meanwhile goes straight to a thread. So the step after an expired task
 * could run before the step after its earlier timeout, which then had the last word on the record.
 *
 * <p>
 * Jobs of one millisecond run in the order of their due dates, which only timers have, and then of
 * their ids, which one platform instance hands out in ascending order. Timers that are found due
 * together become jobs in the order of their due dates, not as the database returns them.
 *
 * <p>
 * An older job that is already acquired is waited for as well, for as long as this platform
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

    /** Total, so that of two jobs exactly one lets the other go first. */
    private static final Comparator<JobEntity> CREATION = Comparator.comparing(JobEntity::getCreateTime, DATES)
                                                                    .thenComparing(JobEntity::getDuedate, DATES)
                                                                    // the ids are numbers without leading zeros
                                                                    .thenComparing(JobEntity::getId,
                                                                            Comparator.comparingInt(String::length))
                                                                    .thenComparing(JobEntity::getId);

    /** Returns the due timers in the order of their due dates. */
    private static final class TimersInOrder extends MybatisTimerJobDataManager {

        TimersInOrder(JobServiceConfiguration jobServiceConfiguration) {
            super(jobServiceConfiguration);
        }

        @Override
        public List<TimerJobEntity> findJobsToExecute(List<String> enabledCategories, Page page) {
            return super.findJobsToExecute(enabledCategories, page).stream()
                                                                   .sorted(Comparator.comparing(TimerJobEntity::getDuedate, DATES))
                                                                   .toList();
        }
    }

    private final JobServiceConfiguration jobServiceConfiguration;
    private final RunningSteps runningSteps;

    ExclusiveJobOrder(JobServiceConfiguration jobServiceConfiguration, RunningSteps runningSteps) {
        this.jobServiceConfiguration = jobServiceConfiguration;
        this.runningSteps = runningSteps;
    }

    /**
     * Makes timers that are due together become jobs in the order of their due dates.
     *
     * @param configuration the engine configuration, before the engine is built
     */
    static void register(ProcessEngineConfigurationImpl configuration) {
        configuration.addJobServiceConfigurator(new ServiceConfigurator<>() {
            @Override
            public void beforeInit(JobServiceConfiguration service) {
                service.setTimerJobDataManager(new TimersInOrder(service));
            }

            @Override
            public void afterInit(JobServiceConfiguration service) {
                // the engine takes the data manager set before
            }
        });
    }

    /**
     * Whether an older job of the same process instance has to run before a job. Reads the instance's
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
                                          .anyMatch(other -> CREATION.compare(other, current) < 0 && isToRunSoon(other)))
                   .isPresent();
    }

    /**
     * The job of a process instance that has to be started next.
     *
     * @param instanceId the process instance
     * @return the oldest job, unless a thread has it already and will run it
     */
    Optional<JobEntity> findNextToStart(String instanceId) {
        return findJobs(instanceId).stream()
                                   .sorted(CREATION)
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
