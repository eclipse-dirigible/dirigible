/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.base.ProjectUtil;
import org.flowable.engine.ProcessEngine;
import org.junit.jupiter.api.Test;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.JobExecutionContext;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.TriggerBuilder;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A language a client class leaves on a pooled thread does not reach the next unit of work on it
 * (#9693), as {@link RequestLanguageLeakIT} holds for a request: a job of any kind on the Quartz
 * workers, and a step on the Flowable job executor after a client listener. Each round leaks a
 * language on a worker - set and never cleared, as the deprecated {@code User.setLanguage} does -
 * and then probes the pool; over the rounds the leak reaches every worker, so a probe that
 * inherited it would read it.
 */
class PooledThreadLanguageLeakIT extends IntegrationTest {

    private static final String PROJECT = "PooledThreadLanguageLeakIT";
    private static final String LEAKED = "zz";
    private static final String NONE = "none";
    private static final int ROUNDS = 30;
    private static final Duration ROUND_TIMEOUT = Duration.ofSeconds(30);
    private static final String JOB_GROUP = "pooled-thread-language-leak-it";

    private static final AtomicInteger LEAKS = new AtomicInteger();
    private static final Queue<String> PROBES = new ConcurrentLinkedQueue<>();

    @Autowired
    private IRepository repository;

    @Autowired
    private ProjectUtil projectUtil;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private Scheduler scheduler;

    @Autowired
    private ProcessEngine processEngine;

    /** A system job that sets a language and leaves it. */
    public static class LeakingJob implements Job {

        @Override
        public void execute(JobExecutionContext context) {
            ThreadLanguage.set(LEAKED);
            LEAKS.incrementAndGet();
        }
    }

    /** A system job that records the language it starts with. */
    public static class ProbingJob implements Job {

        @Override
        public void execute(JobExecutionContext context) {
            PROBES.add(ThreadLanguage.get()
                                     .orElse(NONE));
        }
    }

    @Test
    void a_language_a_job_leaves_does_not_reach_the_next_job() throws SchedulerException {
        for (int round = 0; round < ROUNDS; round++) {
            int leaks = LEAKS.get();
            fire(LeakingJob.class, "leak-" + round);
            await().atMost(ROUND_TIMEOUT)
                   .until(() -> LEAKS.get() > leaks);
            int probes = PROBES.size();
            fire(ProbingJob.class, "probe-" + round);
            await().atMost(ROUND_TIMEOUT)
                   .until(() -> PROBES.size() > probes);
        }

        assertThat(counted(new ArrayList<>(PROBES))).containsExactly(Map.entry(NONE, ROUNDS));
    }

    @Test
    void a_language_a_process_listener_leaves_does_not_reach_the_next_step() {
        ClientJavaProjectDeployer.deploy(repository, projectUtil, synchronizationProcessor, PROJECT, PROJECT);
        String tenantId = processEngine.getRepositoryService()
                                       .createProcessDefinitionQuery()
                                       .processDefinitionKey("language-probing")
                                       .latestVersion()
                                       .singleResult()
                                       .getTenantId();

        List<String> probed = new ArrayList<>();
        for (int round = 0; round < ROUNDS; round++) {
            // One leak in one round, two in the next: the executor hands its jobs to its threads in
            // turn, and a fixed leak-probe rhythm would keep the probes off the leaking threads.
            for (int leak = 0; leak <= round % 2; leak++) {
                String leaking = start("language-leaking", tenantId);
                await().atMost(ROUND_TIMEOUT)
                       .until(() -> ended(leaking));
            }
            // Nobody starts the probing process: its step binds no user, and would keep the language
            // its executor thread had - an offered one (bg), since a language read through the SDK is
            // one the instance offers.
            String probing = start("language-probing", tenantId);
            await().atMost(ROUND_TIMEOUT)
                   .until(() -> ended(probing));
            probed.add(String.valueOf(processEngine.getHistoryService()
                                                   .createHistoricVariableInstanceQuery()
                                                   .processInstanceId(probing)
                                                   .variableName("probedLanguage")
                                                   .singleResult()
                                                   .getValue()));
        }

        assertThat(counted(probed)).containsExactly(Map.entry(NONE, ROUNDS));
    }

    private void fire(Class<? extends Job> type, String name) throws SchedulerException {
        scheduler.scheduleJob(JobBuilder.newJob(type)
                                        .withIdentity(name, JOB_GROUP)
                                        .build(),
                TriggerBuilder.newTrigger()
                              .withIdentity(name, JOB_GROUP)
                              .startNow()
                              .build());
    }

    private String start(String processKey, String tenantId) {
        return processEngine.getRuntimeService()
                            .startProcessInstanceByKeyAndTenantId(processKey, tenantId)
                            .getId();
    }

    private boolean ended(String instanceId) {
        return processEngine.getHistoryService()
                            .createHistoricProcessInstanceQuery()
                            .processInstanceId(instanceId)
                            .finished()
                            .count() == 1;
    }

    private static Map<String, Integer> counted(List<String> languages) {
        Map<String, Integer> counts = new TreeMap<>();
        languages.forEach(language -> counts.merge(language, 1, Integer::sum));
        return counts;
    }
}
