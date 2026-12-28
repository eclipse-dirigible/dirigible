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

import static org.awaitility.Awaitility.await;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.eachItem;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.flow;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.path;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.service;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.subProcess;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.twoPaths;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine;
import org.flowable.common.engine.api.async.AsyncTaskExecutor;
import org.flowable.common.engine.impl.util.DefaultClockImpl;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.cfg.StandaloneProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.flowable.job.api.JobInfo;
import org.flowable.job.service.JobServiceConfiguration;
import org.flowable.job.service.impl.asyncexecutor.AsyncJobExecutorConfiguration;
import org.flowable.job.service.impl.asyncexecutor.ExecuteAsyncRunnableFactory;
import org.flowable.job.service.impl.cmd.AcquireJobsCmd;
import org.flowable.job.service.impl.cmd.AcquireTimerJobsCmd;
import org.flowable.job.service.impl.cmd.LockExclusiveJobCmd;
import org.flowable.job.service.impl.cmd.MoveTimerJobsToExecutableJobsCmd;
import org.flowable.job.service.impl.cmd.UnlockExclusiveJobCmd;
import org.flowable.job.service.impl.persistence.entity.JobEntity;
import org.flowable.job.service.impl.persistence.entity.TimerJobEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The exclusive jobs of a process instance run in the order in which they were created, after the
 * timers that are due (#9961).
 *
 * <p>
 * But for the last test no thread of the engine takes part: what the engine hands to its executor
 * is kept, and the test runs it in the order it wants to force.
 */
@Timeout(180)
class ExclusiveJobOrderEngineTest {

    private static final Duration LOCK_TIME = Duration.ofHours(1);

    /**
     * A task that expires, which withdraws it, and has a timeout, which leaves it. The one that is due
     * later is drawn first, so that the engine creates its timer first.
     */
    private static final String TIMED_TASK =
            "<startEvent id=\"start\"/>\n<endEvent id=\"end\"/>\n<userTask id=\"review\"/>\n" + timer("expire", "review", true)
                    + timer("timeout", "review", false) + service("markExpired", Recorder.class, "flowable:async=\"true\"")
                    + service("escalate", Recorder.class, "flowable:async=\"true\"") + flow("start", "review") + flow("review", "end")
                    + flow("expire", "markExpired") + flow("markExpired", "end") + flow("timeout", "escalate") + flow("escalate", "end");

    /** A subprocess with a step for every item, all of which a timer cuts off. */
    private static final String TIMED_STEPS =
            path(subProcess("work", eachItem(service("step", Recorder.class, "flowable:async=\"true\""), false), "step"), "work")
                    + timer("cutOff", "work", true) + service("markCutOff", Recorder.class, "") + flow("cutOff", "markCutOff")
                    + flow("markCutOff", "end");

    /** Records the steps that ran by instance, and fails the first run of a step a test names. */
    public static class Recorder implements JavaDelegate {

        static final Map<String, List<String>> RAN = new ConcurrentHashMap<>();
        static volatile String failing;

        @Override
        public void execute(DelegateExecution execution) {
            Object item = execution.getVariable("item");
            String step = execution.getCurrentActivityId() + (item == null ? "" : "-" + item);
            RAN.computeIfAbsent(execution.getProcessInstanceId(), id -> new CopyOnWriteArrayList<>())
               .add(step);
            if (step.equals(failing)) {
                failing = null;
                throw new IllegalStateException("the first run fails");
            }
        }
    }

    /** A clock a test moves, either by itself or by a millisecond each time it is read. */
    private static final class TestClock extends DefaultClockImpl {

        private final AtomicLong millis = new AtomicLong(System.currentTimeMillis());
        private volatile int step;

        @Override
        public Date getCurrentTime() {
            return new Date(millis.getAndAdd(step));
        }

        void advance(Duration duration) {
            millis.addAndGet(duration.toMillis());
        }
    }

    private record Handed(JobInfo job, Runnable runnable) implements Runnable {

        @Override
        public void run() {
            runnable.run();
        }
    }

    /** Keeps the jobs it is given for the test to run. */
    private static final class HeldJobs implements AsyncTaskExecutor {

        private final Deque<Handed> handed = new ArrayDeque<>();

        @Override
        public void execute(Runnable task) {
            handed.add((Handed) task);
        }

        @Override
        public CompletableFuture<?> submit(Runnable task) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> CompletableFuture<T> submit(Callable<T> task) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void shutdown() {
            handed.clear();
        }

        @Override
        public int getRemainingCapacity() {
            return Integer.MAX_VALUE;
        }

        Handed take(String elementId) {
            Handed found = handed.stream()
                                 .filter(waiting -> elementId.equals(((Job) waiting.job()).getElementId()))
                                 .findFirst()
                                 .orElseThrow(() -> new AssertionError(elementId + " is not among " + elements()));
            handed.remove(found);
            return found;
        }

        List<String> elements() {
            return handed.stream()
                         .map(waiting -> ((Job) waiting.job()).getElementId())
                         .toList();
        }

        void runAll() {
            for (Handed next = handed.poll(); next != null; next = handed.poll()) {
                next.run();
            }
        }
    }

    private final TestClock clock = new TestClock();
    private final HeldJobs jobs = new HeldJobs();
    private final List<ProcessEngine> engines = new ArrayList<>();
    private StandaloneProcessEngineConfiguration configuration;

    @BeforeEach
    void forgetWhatRan() {
        Recorder.RAN.clear();
        Recorder.failing = null;
    }

    @AfterEach
    void stopEngines() throws SQLException {
        Collections.reverse(engines);
        engines.forEach(ProcessEngine::close);
        try (Connection connection = DriverManager.getConnection(url(), user(), password());
                Statement statement = connection.createStatement()) {
            statement.execute(emptyDatabase());
        }
    }

    /** The order of the issue: the older step was put back while the newer one was created. */
    @Test
    void aStepRunsAfterAnOlderOneThatWasPutBack() {
        startEngine();
        ProcessInstance instance = startTimedTask();
        moveDueTimers();

        Handed timeout = jobs.take("timeout");
        Handed expire = jobs.take("expire");
        runWhileLockedFor(timeout, expire);
        timeout.run();
        Handed escalate = jobs.take("escalate");
        expire = jobs.take("expire");
        runWhileLockedFor(expire, escalate);
        expire.run();
        jobs.take("markExpired")
            .run();
        jobs.runAll();

        assertRan(instance, "escalate", "markExpired");
    }

    /** The thread of the later timer is the faster one. */
    @Test
    void theTimerThatWasDueFirstFiresFirst() {
        startEngine();
        ProcessInstance instance = startTimedTask();
        moveDueTimers();

        jobs.take("expire")
            .run();
        jobs.runAll();

        assertRan(instance, "escalate", "markExpired");
    }

    @Test
    void timersThatBecomeJobsInOneMillisecondFireInTheOrderOfTheirDueDates() {
        startEngine();
        clock.step = 0;
        ProcessInstance instance = startTimedTask();
        moveDueTimers();

        jobs.take("expire")
            .run();
        jobs.runAll();

        assertRan(instance, "escalate", "markExpired");
    }

    @Test
    void stepsCreatedInOneMillisecondRunInTheOrderOfTheirCreation() {
        startEngine();
        clock.step = 0;
        // enough for ids of a different number of digits
        List<String> items = IntStream.range(0, 40)
                                      .mapToObj(String::valueOf)
                                      .toList();
        ProcessInstance instance =
                start(path(eachItem(service("step", Recorder.class, "flowable:async=\"true\""), false), "step"), Map.of("names", items));
        assertEquals(items.size(), jobs.handed.size());

        List<Handed> newestFirst = new ArrayList<>(jobs.handed);
        Collections.reverse(newestFirst);
        jobs.handed.clear();
        newestFirst.forEach(Handed::run);
        jobs.runAll();

        assertRan(instance, items.stream()
                                 .map(item -> "step-" + item)
                                 .toArray(String[]::new));
    }

    /** The database returns timers in any order, here in that of their creation. */
    @Test
    void timersFoundInAnotherOrderFireInTheOrderOfTheirDueDates() {
        startEngine();
        ProcessInstance instance = startTimedTask();
        List<TimerJobEntity> due = new ArrayList<>(acquireDueTimers());
        due.sort(Comparator.comparing(TimerJobEntity::getDuedate)
                           .reversed());
        moveTimers(due);
        assertEquals(List.of("expire", "timeout"), jobs.elements());

        jobs.runAll();

        assertRan(instance, "escalate", "markExpired");
    }

    /** The timer due later was found first and waits for a thread. */
    @Test
    void aTimerFoundLaterFiresFirstWhenItWasDueFirst() {
        startEngine();
        ProcessInstance instance = startTimedTask();
        List<TimerJobEntity> due = acquireDueTimers();
        moveTimers(due.stream()
                      .filter(timer -> "expire".equals(timer.getElementId()))
                      .toList());
        moveTimers(due.stream()
                      .filter(timer -> "timeout".equals(timer.getElementId()))
                      .toList());

        jobs.runAll();

        assertRan(instance, "escalate", "markExpired");
    }

    /** The task expires while the step after its timeout waits. */
    @Test
    void aTimerGoesBeforeAWaitingStepAndTheStepAfterItBehind() {
        startEngine();
        ProcessInstance instance = startTimedTask();
        List<TimerJobEntity> due = acquireDueTimers();
        moveTimers(due.stream()
                      .filter(timer -> "timeout".equals(timer.getElementId()))
                      .toList());
        jobs.take("timeout")
            .run();
        moveTimers(due.stream()
                      .filter(timer -> "expire".equals(timer.getElementId()))
                      .toList());

        jobs.take("escalate")
            .run();
        assertEquals(Map.of(), Recorder.RAN);
        jobs.take("expire")
            .run();
        jobs.take("markExpired")
            .run();
        assertEquals(Map.of(), Recorder.RAN);
        jobs.runAll();

        assertRan(instance, "escalate", "markExpired");
    }

    @Test
    void aTimerCutsOffTheStepsThatHaveNotRun() {
        startEngine();
        ProcessInstance instance = start(TIMED_STEPS, Map.of("names", List.of("0", "1", "2"), "cutOffAt", clock.getCurrentTime()));
        jobs.handed.poll()
                   .run();
        moveDueTimers();

        jobs.runAll();

        assertRan(instance, "step-0", "markCutOff");
    }

    /** The engine keeps a failed step among its timers until it is due again. */
    @Test
    void aStepThatComesBackFromItsRetryIsNoTimer() {
        startEngine();
        ProcessInstance instance = start(twoPaths(service("first", Recorder.class, "flowable:async=\"true\""),
                service("second", Recorder.class, "flowable:async=\"true\""), "first", "second"), Map.of());
        Recorder.failing = "first";
        jobs.take("first")
            .run();
        Handed second = jobs.take("second");
        clock.advance(Duration.ofMinutes(1));
        moveDueTimers();

        jobs.take("first")
            .run();
        second.run();
        jobs.runAll();

        assertRan(instance, "first", "second", "first");
    }

    /** The newer job is not started again and again while the older one waits for a thread. */
    @Test
    void aStepThatGaveWayIsStartedOnceTheOlderOneHasRun() {
        startEngine();
        ProcessInstance instance = startWithBothStepsHanded();
        Handed escalate = jobs.take("escalate");

        jobs.take("markExpired")
            .run();
        assertEquals(List.of(), jobs.elements());
        escalate.run();
        assertEquals(List.of("markExpired"), jobs.elements());
        jobs.runAll();

        assertRan(instance, "escalate", "markExpired");
    }

    /** The older job was acquired by an instance that crashed, so nobody knows when it runs. */
    @Test
    void aStepWaitsForAnAcquiredOneOnlyAsLongAsThatIsExpectedToRun() {
        startEngine();
        ProcessInstance instance = startWithBothStepsHanded();
        Handed escalate = jobs.take("escalate");
        updateJob(escalate, job -> job.setLockOwner("crashed"));

        jobs.take("markExpired")
            .run();
        assertEquals(Map.of(), Recorder.RAN);
        clock.advance(ExclusiveJobOrder.ABOUT_TO_RUN);
        acquireJobs();
        assertEquals(List.of("markExpired"), jobs.elements());
        jobs.runAll();

        assertRan(instance, "markExpired");
        assertEquals("crashed", readJob(escalate).getLockOwner());
    }

    /** The one that locked the instance has crashed: its lock ends an hour later. */
    @Test
    void aStepOfALockedInstanceIsNotStartedAgainAndAgain() {
        startEngine();
        startWithBothStepsHanded();
        Handed escalate = jobs.take("escalate");
        jobs.handed.clear();

        runWhileLockedFor(escalate, escalate);

        assertEquals(List.of(), jobs.elements());
        assertNull(readJob(escalate).getLockOwner());
    }

    /** All threads were busy for longer than a job of another platform instance is waited for. */
    @Test
    void aStepWaitsForAnOlderOneHoweverLongThatWaitsForAThread() {
        startEngine();
        ProcessInstance instance = startWithBothStepsHanded();
        clock.advance(ExclusiveJobOrder.ABOUT_TO_RUN.multipliedBy(2));

        jobs.take("markExpired")
            .run();
        jobs.runAll();

        assertRan(instance, "escalate", "markExpired");
    }

    /** The executor that owns the older job is alive and has no run of it any more. */
    @Test
    void aStepDoesNotWaitForAJobThatIsKeptAfterAFailure() {
        startEngine();
        ProcessInstance instance = startWithBothStepsHanded();
        Recorder.failing = "escalate";
        configuration.getJobServiceConfiguration()
                     .setFailedJobCommandFactory((jobId, failure) -> commandContext -> {
                         throw new IllegalStateException("the failure cannot be handled");
                     });
        Handed escalate = jobs.take("escalate");
        assertThrows(IllegalStateException.class, escalate::run);
        assertEquals("this-instance", readJob(escalate).getLockOwner());
        clock.advance(ExclusiveJobOrder.ABOUT_TO_RUN);

        jobs.runAll();

        assertRan(instance, "escalate", "markExpired");
        assertEquals("this-instance", readJob(escalate).getLockOwner());
    }

    @Test
    void aStepDoesNotWaitForTheRetryOfAnOlderOne() {
        startEngine();
        ProcessInstance instance = startWithBothStepsHanded();
        Recorder.failing = "escalate";

        jobs.runAll();

        assertRan(instance, "escalate", "markExpired");
        clock.advance(Duration.ofHours(1));
        moveDueTimers();
        jobs.runAll();
        assertRan(instance, "escalate", "markExpired", "escalate");
    }

    @Test
    void aStepDoesNotWaitForAnotherInstance() {
        startEngine();
        startWithBothStepsHanded();
        jobs.handed.clear();
        ProcessInstance instance = startWithBothStepsHanded();

        jobs.runAll();

        assertRan(instance, "escalate", "markExpired");
        assertEquals(1, Recorder.RAN.size());
    }

    /** Another platform instance has acquired the older job and runs it a moment later. */
    @Test
    void aStepWaitsForAnOlderOneOfAnotherPlatformInstance() {
        startEngine();
        HeldJobs otherJobs = new HeldJobs();
        StandaloneProcessEngineConfiguration other = build("other-instance", "false");
        holdJobs(other, otherJobs);
        engines.add(other.buildProcessEngine());
        ProcessInstance instance = startWithBothStepsHanded();
        Handed escalate = jobs.take("escalate");
        updateJob(escalate, job -> job.setLockOwner("other-instance"));

        jobs.runAll();
        assertEquals(Map.of(), Recorder.RAN);
        other.getAsyncExecutor()
             .executeAsyncJob(readJob(escalate));
        otherJobs.runAll();

        assertRan(instance, "escalate", "markExpired");
    }

    /** With the engine's own threads, all instances at once. */
    @Test
    void timersDueTogetherLeaveTheStateOfTheLaterOneUnderLoad() {
        configuration = build("this-instance", "true");
        AsyncJobExecutorConfiguration executor = configuration.getAsyncExecutorConfiguration();
        executor.setDefaultAsyncJobAcquireWaitTime(Duration.ofMillis(100));
        executor.setDefaultTimerJobAcquireWaitTime(Duration.ofMillis(100));
        engines.add(configuration.buildProcessEngine());
        engines.get(0)
               .getRepositoryService()
               .createDeployment()
               .addString("probe.bpmn20.xml", ShapeEngine.definition(TIMED_TASK))
               .deploy();
        int instances = 100;
        Instant due = Instant.now()
                             .plusSeconds(1);
        for (int instance = 0; instance < instances; instance++) {
            engines.get(0)
                   .getRuntimeService()
                   .startProcessInstanceByKey("probe", dueAt(due));
        }

        await().atMost(Duration.ofSeconds(120))
               .dontCatchUncaughtExceptions()
               .until(() -> engines.get(0)
                                   .getRuntimeService()
                                   .createProcessInstanceQuery()
                                   .count() == 0);
        assertEquals(instances, Recorder.RAN.size());
        assertEquals(List.of(), Recorder.RAN.values()
                                            .stream()
                                            .filter(ran -> !ran.equals(List.of("escalate", "markExpired")))
                                            .toList());
    }

    String url() {
        return "jdbc:h2:mem:exclusive-job-order-test;DB_CLOSE_DELAY=1000;LOCK_TIMEOUT=30000";
    }

    String user() {
        return "sa";
    }

    String password() {
        return "";
    }

    String emptyDatabase() {
        return "DROP ALL OBJECTS";
    }

    private void startEngine() {
        configuration = build("this-instance", "true");
        holdJobs(configuration, jobs);
        engines.add(configuration.buildProcessEngine());
        configuration.getAsyncExecutor()
                     .start();
    }

    private StandaloneProcessEngineConfiguration build(String name, String schemaUpdate) {
        StandaloneProcessEngineConfiguration engineConfiguration = new StandaloneProcessEngineConfiguration();
        engineConfiguration.setEngineName(name);
        engineConfiguration.setJdbcUrl(url());
        engineConfiguration.setJdbcUsername(user());
        engineConfiguration.setJdbcPassword(password());
        engineConfiguration.setDatabaseSchemaUpdate(schemaUpdate);
        engineConfiguration.setAsyncExecutorActivate(true);
        InstanceReleasingAsyncRunnable.register(engineConfiguration);
        AsyncJobExecutorConfiguration executor = engineConfiguration.getAsyncExecutorConfiguration();
        executor.setLockOwner(name);
        executor.setAsyncJobLockTime(LOCK_TIME);
        return engineConfiguration;
    }

    /** Leaves the engine without a thread of its own. */
    private void holdJobs(StandaloneProcessEngineConfiguration engineConfiguration, HeldJobs held) {
        clock.step = 1;
        engineConfiguration.setClock(clock);
        ExecuteAsyncRunnableFactory runnables = engineConfiguration.getAsyncExecutorExecuteAsyncRunnableFactory();
        engineConfiguration.setAsyncExecutorExecuteAsyncRunnableFactory(
                (JobInfo job, JobServiceConfiguration service) -> new Handed(job, runnables.createExecuteAsyncRunnable(job, service)));
        engineConfiguration.setAsyncTaskExecutor(held);
        AsyncJobExecutorConfiguration executor = engineConfiguration.getAsyncExecutorConfiguration();
        executor.setAsyncJobAcquisitionEnabled(false);
        executor.setTimerJobAcquisitionEnabled(false);
        executor.setResetExpiredJobEnabled(false);
    }

    private ProcessInstance start(String body, Map<String, Object> variables) {
        ProcessEngine engine = engines.get(0);
        engine.getRepositoryService()
              .createDeployment()
              .addString("probe.bpmn20.xml", ShapeEngine.definition(body))
              .deploy();
        return engine.getRuntimeService()
                     .startProcessInstanceByKey("probe", variables);
    }

    private ProcessInstance startTimedTask() {
        return start(TIMED_TASK, dueAt(clock.getCurrentTime()
                                            .toInstant()
                                            .minusSeconds(60)));
    }

    /** The timeout before the expiry, both at the given time or just after it. */
    private static Map<String, Object> dueAt(Instant due) {
        return Map.of("timeoutAt", Date.from(due), "expireAt", Date.from(due.plusMillis(5)));
    }

    /** Both timers have fired, and the steps after them wait for a thread. */
    private ProcessInstance startWithBothStepsHanded() {
        ProcessInstance instance = startTimedTask();
        moveDueTimers();
        jobs.take("timeout")
            .run();
        jobs.take("expire")
            .run();
        if (jobs.elements()
                .contains("expire")) {
            jobs.take("expire")
                .run();
        }
        assertEquals(List.of("escalate", "markExpired"), jobs.elements());
        return instance;
    }

    /** What the engine does every ten seconds. */
    private void moveDueTimers() {
        moveTimers(acquireDueTimers());
    }

    private List<TimerJobEntity> acquireDueTimers() {
        return configuration.getCommandExecutor()
                            .execute(new AcquireTimerJobsCmd(configuration.getAsyncExecutor()));
    }

    private void moveTimers(List<TimerJobEntity> due) {
        configuration.getCommandExecutor()
                     .execute(new MoveTimerJobsToExecutableJobsCmd(configuration.getJobServiceConfiguration()
                                                                                .getJobManager(),
                             due));
    }

    /** What the engine does every ten seconds. */
    private void acquireJobs() {
        configuration.getCommandExecutor()
                     .execute(new AcquireJobsCmd(configuration.getAsyncExecutor()))
                     .forEach(configuration.getAsyncExecutor()::executeAsyncJob);
    }

    /** Runs a job between the moment in which another one locks the instance and its run. */
    private void runWhileLockedFor(Handed locking, Handed other) {
        configuration.getCommandExecutor()
                     .execute(new LockExclusiveJobCmd((Job) locking.job(), configuration.getJobServiceConfiguration()));
        other.run();
        configuration.getCommandExecutor()
                     .execute(new UnlockExclusiveJobCmd((Job) locking.job(), configuration.getJobServiceConfiguration()));
    }

    private void updateJob(Handed handed, Consumer<JobEntity> change) {
        configuration.getCommandExecutor()
                     .execute(commandContext -> {
                         change.accept(configuration.getJobServiceConfiguration()
                                                    .getJobEntityManager()
                                                    .findById(handed.job()
                                                                    .getId()));
                         return null;
                     });
    }

    private JobEntity readJob(Handed handed) {
        return configuration.getCommandExecutor()
                            .execute(commandContext -> configuration.getJobServiceConfiguration()
                                                                    .getJobEntityManager()
                                                                    .findById(handed.job()
                                                                                    .getId()));
    }

    private static void assertRan(ProcessInstance instance, String... steps) {
        assertEquals(List.of(steps), Recorder.RAN.get(instance.getId()));
    }

    private static String timer(String id, String activity, boolean interrupting) {
        return "<boundaryEvent id=\"" + id + "\" attachedToRef=\"" + activity + "\" cancelActivity=\"" + interrupting
                + "\"><timerEventDefinition><timeDate>${" + id + "At}</timeDate></timerEventDefinition></boundaryEvent>\n";
    }
}
