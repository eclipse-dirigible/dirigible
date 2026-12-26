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

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ExecutionException;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.ibatis.datasource.pooled.PoolState;
import org.apache.ibatis.datasource.pooled.PooledDataSource;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.base.tenant.TenantSuspensionSupersededException;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.flowable.job.api.JobInfo;
import org.flowable.job.service.JobServiceConfiguration;
import org.flowable.job.service.impl.asyncexecutor.AsyncJobExecutorConfiguration;
import org.flowable.job.service.impl.asyncexecutor.JobExecutionObservation;
import org.flowable.job.service.impl.asyncexecutor.ResetExpiredJobsCmd;
import org.flowable.job.service.impl.cmd.AcquireJobsCmd;
import org.flowable.job.service.impl.persistence.entity.JobInfoEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * A step runs once when its tenant is suspended and resumed around it (#9781, #9801), against real
 * Flowable engines with their job executors running. Every order is forced.
 */
@Timeout(120)
class BpmTenantSuspensionStepRunsOnceEngineTest {

    private static final String URL = "jdbc:h2:mem:step-runs-once-test;DB_CLOSE_DELAY=1000;LOCK_TIMEOUT=30000";
    private static final String USER = "sa";
    private static final String PASSWORD = "";
    private static final String DROP_ALL = "DROP ALL OBJECTS";

    private static final String ACME = "acme";
    private static final Duration LONG_ENOUGH = Duration.ofSeconds(30);
    /** Longer than PostgreSQL waits before it looks for a deadlock. */
    private static final Duration A_WHILE = Duration.ofMillis(1500);

    /** Records which steps ran, and holds as many first runs of a step as a test asks for. */
    public static class StepDelegate implements JavaDelegate {

        static final List<String> RAN = new CopyOnWriteArrayList<>();
        static final Map<String, Queue<Runnable>> FIRST_RUNS = new ConcurrentHashMap<>();

        static void onNextRun(String step, Runnable action) {
            FIRST_RUNS.computeIfAbsent(step, id -> new ConcurrentLinkedQueue<>())
                      .add(action);
        }

        @Override
        public void execute(DelegateExecution execution) {
            RAN.add(execution.getCurrentActivityId());
            Runnable firstRun = FIRST_RUNS.getOrDefault(execution.getCurrentActivityId(), new ConcurrentLinkedQueue<>())
                                          .poll();
            if (firstRun != null) {
                firstRun.run();
            }
        }
    }

    /** The first runs of a step, which do not end before they are let go. */
    private static final class HeldStep {

        private static final List<HeldStep> ALL = new CopyOnWriteArrayList<>();

        private final CountDownLatch running;
        private final CountDownLatch end = new CountDownLatch(1);

        HeldStep(String step) {
            this(step, 1);
        }

        HeldStep(String step, int runs) {
            ALL.add(this);
            running = new CountDownLatch(runs);
            for (int run = 0; run < runs; run++) {
                StepDelegate.onNextRun(step, () -> {
                    running.countDown();
                    awaitLatch(end);
                });
            }
        }

        void awaitRunning() {
            awaitLatch(running);
        }

        void letGo() {
            end.countDown();
        }
    }

    private final TenantContext tenants = BpmTenantSuspensionTest.suspendedTenants();
    private String url;
    private StandaloneInMemProcessEngineConfiguration configuration;
    private ProcessEngine engine;
    private BpmTenantSuspension suspension;
    /** The engine of another platform instance on the same database. */
    private ProcessEngine otherEngine;
    /** What the suspension says when it begins to wait. */
    private final ListAppender<ILoggingEvent> waits = new ListAppender<>();

    @BeforeEach
    void reset() {
        waits.start();
        suspensionLogger().addAppender(waits);
        url = URL;
        StepDelegate.RAN.clear();
        StepDelegate.FIRST_RUNS.clear();
    }

    @AfterEach
    void stopEngine() throws SQLException {
        HeldStep.ALL.forEach(HeldStep::letGo);
        HeldStep.ALL.clear();
        suspensionLogger().detachAppender(waits);
        if (otherEngine != null) {
            otherEngine.close();
        }
        if (engine != null) {
            engine.close();
        }
        try (Connection connection = DriverManager.getConnection(URL, USER, PASSWORD); Statement statement = connection.createStatement()) {
            statement.execute(DROP_ALL);
        }
    }

    /**
     * The engine reads instances by id, so the direction of the ids decides whether the suspension
     * meets the caller or the called process first.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theLastStepOfACalledProcessRunsOnce(boolean callerReadFirst) {
        startEngine(true, callerReadFirst, process("caller", call("called"), step("after")), process("called", step("last")));
        HeldStep last = new HeldStep("last");
        ProcessInstance caller = start("caller");
        last.awaitRunning();

        assertSuspendedOnlyAfter(last);

        suspension.resume(ACME);
        awaitFinished(caller);
        assertEquals(List.of("last", "after"), StepDelegate.RAN);
    }

    /** Three processes that call one another, the innermost called twice at the same time. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theLastStepsOfDeeplyCalledProcessesRunOnce(boolean callerReadFirst) {
        String twice =
                "<callActivity id='call' calledElement='inner'><multiInstanceLoopCharacteristics isSequential='false'><loopCardinality>2</loopCardinality></multiInstanceLoopCharacteristics></callActivity>";
        startEngine(true, callerReadFirst, process("outer", call("middle"), step("after")), process("middle", twice),
                process("inner", step("last")));
        HeldStep last = new HeldStep("last", 2);
        ProcessInstance outer = start("outer");
        last.awaitRunning();

        assertSuspendedOnlyAfter(last);

        suspension.resume(ACME);
        awaitFinished(outer);
        assertEquals(List.of("last", "last", "after"), StepDelegate.RAN);
    }

    /** The end of a process deletes the execution that a suspended job of it refers to. */
    @Test
    void theLastStepOfAProcessRunsOnce() {
        startEngine(true, true, process("plain", step("last")));
        HeldStep last = new HeldStep("last");
        ProcessInstance instance = start("plain");
        last.awaitRunning();

        assertSuspendedOnlyAfter(last);

        awaitFinished(instance);
        assertEquals(List.of("last"), StepDelegate.RAN);
    }

    /**
     * The step that runs when the suspension begins calls a process, which the suspension did not find
     * when it began. It is suspended too, before its first step, and the caller after it.
     */
    @Test
    void aProcessCalledWhileItsCallerIsSuspendedIsSuspendedBeforeTheCaller() {
        startEngine(true, true, process("caller", step("before"), call("called"), step("after")), process("called", step("last")));
        HeldStep before = new HeldStep("before");
        ProcessInstance caller = start("caller");
        before.awaitRunning();
        CompletableFuture<Void> suspending = suspendMeanwhile();
        assertStaysActive(suspending);

        before.letGo();
        suspending.join();
        assertNothingActive();
        assertEquals(2, engine.getRuntimeService()
                              .createProcessInstanceQuery()
                              .suspended()
                              .count());
        assertEquals(List.of("before"), StepDelegate.RAN);

        suspension.resume(ACME);
        awaitFinished(caller);
        assertEquals(List.of("before", "last", "after"), StepDelegate.RAN);
    }

    /**
     * The called process goes on at once, and its last step ends before the next instance is resumed.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aCalledProcessIsResumedAfterItsCaller(boolean callerReadFirst) {
        startEngine(true, callerReadFirst, process("caller", call("called"), step("after")),
                process("called", step("first"), step("last")));
        HeldStep first = new HeldStep("first");
        ProcessInstance caller = start("caller");
        first.awaitRunning();
        assertSuspendedOnlyAfter(first);

        RuntimeService runtime = spy(engine.getRuntimeService());
        ProcessEngine spied = mock(ProcessEngine.class);
        when(spied.getRuntimeService()).thenReturn(runtime);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            TimeUnit.SECONDS.sleep(1);
            return null;
        }).when(runtime)
          .activateProcessInstanceById(anyString());
        new BpmTenantSuspension(spied, tenants, List.of()).resume(ACME);

        awaitFinished(caller);
        assertEquals(List.of("first", "last", "after"), StepDelegate.RAN);
    }

    /**
     * A step of the caller interrupts the called process and goes on with another step, all in one
     * transaction. The called process looks idle, but suspending it now would fail that transaction. A
     * step of another platform instance is seen by its row only.
     */
    @ParameterizedTest
    @CsvSource({"true,false", "false,false", "true,true", "false,true"})
    void aStepOfTheCallerThatEndsTheCalledProcessRunsOnce(boolean callerReadFirst, boolean onAnotherInstance) {
        startEngine(true, callerReadFirst, process("caller", call("called"), step("after")).replace("</process>",
                "<boundaryEvent id='late' attachedToRef='call'><timerEventDefinition><timeDuration>PT0.1S</timeDuration></timerEventDefinition></boundaryEvent>"
                        + step("remind").replace("flowable:async='true' ", "") + "<endEvent id='reminded'/>" + flow("late", "remind")
                        + flow("remind", "reminded") + "</process>"),
                process("called", "<userTask id='approve'/>"));
        HeldStep remind = new HeldStep("remind");
        ProcessInstance caller = start("caller");
        remind.awaitRunning();
        if (onAnotherInstance) {
            suspendFromAnotherInstance();
        }

        assertSuspendedOnlyAfter(remind);

        awaitFinished(caller);
        assertEquals(List.of("remind"), StepDelegate.RAN);
    }

    /**
     * As above, by a branch of the caller that is not exclusive: it holds no row, and only its
     * registration shows it. Its signal interrupts the called process, and a step follows at once.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aNonExclusiveStepOfTheCallerThatEndsTheCalledProcessRunsOnce(boolean callerReadFirst) {
        String signal = "<signalEventDefinition signalRef='late'/>";
        String branches = "<intermediateThrowEvent id='raise' flowable:async='true' flowable:exclusive='false'>" + signal
                + "</intermediateThrowEvent><endEvent id='raised'/><boundaryEvent id='interrupt' attachedToRef='call'>" + signal
                + "</boundaryEvent>" + step("remind").replace("flowable:async='true' ", "") + "<endEvent id='reminded'/>"
                + flow("fork", "raise") + flow("raise", "raised") + flow("interrupt", "remind") + flow("remind", "reminded");
        String caller = process("caller", "<parallelGateway id='fork'/>", call("called")).replace("</process>", branches + "</process>");
        caller = caller.replace("<process ", "<signal id='late' name='late' flowable:scope='processInstance'/><process ");
        startEngine(true, callerReadFirst, caller, process("called", "<userTask id='approve'/>"));
        HeldStep remind = new HeldStep("remind");
        ProcessInstance instance = start("caller");
        remind.awaitRunning();

        assertSuspendedOnlyAfter(remind);

        awaitFinished(instance);
        assertEquals(List.of("remind"), StepDelegate.RAN);
    }

    /** A step that follows a user task runs in the completion's transaction. */
    @Test
    void aStepThatACompletionRunsRunsOnce() {
        startEngine(true, true,
                process("approval", "<userTask id='approve'/>", step("stamp").replace("flowable:async='true' ", ""), step("after")));
        ProcessInstance instance = start("approval");
        String task = engine.getTaskService()
                            .createTaskQuery()
                            .processInstanceId(instance.getId())
                            .singleResult()
                            .getId();
        HeldStep stamp = new HeldStep("stamp");
        CompletableFuture<Void> completing = CompletableFuture.runAsync(() -> engine.getTaskService()
                                                                                    .complete(task));
        stamp.awaitRunning();

        CompletableFuture<Void> suspending = suspendMeanwhile();
        assertStaysActive(suspending);
        stamp.letGo();
        completing.join();
        suspending.join();
        assertNothingActive();

        suspension.resume(ACME);
        awaitFinished(instance);
        assertEquals(List.of("stamp", "after"), StepDelegate.RAN);
    }

    /** The database gives up waiting for the step's row long before the step ends. */
    @Test
    void aStepLongerThanTheDatabaseWaitsForALockRunsOnce() {
        url = URL.replace("LOCK_TIMEOUT=30000", "LOCK_TIMEOUT=200");
        theLastStepOfAProcessRunsOnce();
    }

    /** The step runs in another platform instance on the same database. */
    @Test
    void aStepOfAnotherInstanceRunsOnce() {
        startEngine(true, true, process("caller", call("called"), step("after")), process("called", step("last")));
        HeldStep last = new HeldStep("last");
        ProcessInstance caller = start("caller");
        last.awaitRunning();
        suspendFromAnotherInstance();

        assertSuspendedOnlyAfter(last);

        suspension.resume(ACME);
        awaitFinished(caller);
        assertEquals(List.of("last", "after"), StepDelegate.RAN);
    }

    /** Only the step that runs is waited for, not those that follow it. */
    @Test
    void noFurtherStepBeginsWhileItsTenantIsBeingSuspended() {
        startEngine(true, true, process("chain", step("first"), step("second"), step("third")));
        HeldStep first = new HeldStep("first");
        ProcessInstance instance = start("chain");
        first.awaitRunning();

        assertSuspendedOnlyAfter(first);
        assertEquals(List.of("first"), StepDelegate.RAN);

        suspension.resume(ACME);
        awaitFinished(instance);
        assertEquals(List.of("first", "second", "third"), StepDelegate.RAN);
    }

    /**
     * The step does not end, and the tenant is resumed meanwhile. The suspension must not take the
     * tenant back when the step ends at last: neither the instances that are active again nor those
     * started since.
     */
    @Test
    void aResumeSupersedesASuspensionThatStillWaits() {
        startEngine(true, true, process("plain", step("only")), process("idle", "<userTask id='approve'/>"));
        HeldStep only = new HeldStep("only");
        ProcessInstance atWork = start("plain");
        only.awaitRunning();
        ProcessInstance idle = start("idle");
        CompletableFuture<Void> suspending = suspendMeanwhile();
        assertStaysActive(suspending);
        assertTrue(isSuspended(idle), "an instance at work does not keep the others from being suspended");

        suspension.resume(ACME);

        assertSuperseded(suspending);
        assertFalse(isSuspended(idle));
        ProcessInstance startedSince = start("idle");
        only.letGo();
        awaitFinished(atWork);
        await().during(A_WHILE)
               .atMost(LONG_ENOUGH)
               .until(() -> !isSuspended(idle) && !isSuspended(startedSince));
        assertEquals(List.of("only"), StepDelegate.RAN);
    }

    /** Another platform instance resumed the tenant: only its saved status says so. */
    @Test
    void aSuspensionEndsWhenTheTenantIsNotSuspendedAnyMore() {
        startEngine(true, true, process("plain", step("only")));
        HeldStep only = new HeldStep("only");
        ProcessInstance instance = start("plain");
        only.awaitRunning();
        CompletableFuture<Void> suspending = suspendMeanwhile();
        assertStaysActive(suspending);

        when(tenants.isSuspended(ACME)).thenReturn(false);

        assertSuperseded(suspending);
        only.letGo();
        awaitFinished(instance);
    }

    @Test
    void aSuspensionGivesUpAfterItsWaitAndARepeatedOneFinishesIt() {
        startEngine(true, true, process("plain", step("only")), process("idle", "<userTask id='approve'/>"));
        HeldStep only = new HeldStep("only");
        ProcessInstance atWork = start("plain");
        only.awaitRunning();
        ProcessInstance idle = start("idle");
        BpmTenantSuspension impatient = new BpmTenantSuspension(engine, tenants, List.of(), RunningSteps.of(engine), Duration.ofSeconds(1));

        IllegalStateException gaveUp = assertThrows(IllegalStateException.class, () -> impatient.suspend(ACME));

        assertTrue(gaveUp.getMessage()
                         .contains(atWork.getId()),
                gaveUp.getMessage());
        assertTrue(isSuspended(idle));
        assertFalse(isSuspended(atWork));
        ProcessInstance next = start("plain");
        awaitFinished(next); // the steps of the tenant are not held back any more
        only.letGo();
        impatient.suspend(ACME);
        assertNothingActive();
    }

    /**
     * The step holds one connection of the process engine's data source, which all tenants share. The
     * suspension that waits for it holds none.
     */
    @Test
    void aSuspensionHoldsNoConnectionWhileItWaits() {
        startEngine(true, true, process("plain", step("only")));
        HeldStep only = new HeldStep("only");
        start("plain");
        only.awaitRunning();
        PoolState pool = ((PooledDataSource) configuration.getDataSource()).getPoolState();
        CompletableFuture<Void> suspending = suspendMeanwhile();
        assertStaysActive(suspending);

        for (int pause = 0; pause < 5; pause++) {
            await().pollInterval(Duration.ofMillis(5))
                   .atMost(Duration.ofSeconds(5))
                   .until(() -> pool.getActiveConnectionCount() == 1);
            assertFalse(suspending.isDone());
        }

        assertThrows(IllegalStateException.class, () -> suspension.suspend(ACME), "one suspension of a tenant at a time");
        only.letGo();
        suspending.join();
    }

    /** The steps of an instance that is named to go on are not held back. */
    @Test
    void anInstanceNamedToGoOnGoesOnWhileTheTenantIsBeingSuspended() {
        startEngine(true, true, process("plain", step("only")), process("copy", "<userTask id='approve'/>", step("copied")));
        HeldStep only = new HeldStep("only");
        start("plain");
        only.awaitRunning();
        ProcessInstance copy = start("copy");
        suspension = new BpmTenantSuspension(engine, tenants, List.of(tenantId -> Set.of(copy.getId())));
        CompletableFuture<Void> suspending = suspendMeanwhile();
        assertStaysActive(suspending);

        engine.getTaskService()
              .complete(engine.getTaskService()
                              .createTaskQuery()
                              .processInstanceId(copy.getId())
                              .singleResult()
                              .getId());

        awaitFinished(copy);
        assertFalse(suspending.isDone());
        only.letGo();
        suspending.join();
    }

    /**
     * As a complete export does: an instance that goes on calls another one just when the suspension
     * asks who goes on, so the answer does not name it. It must not be suspended.
     */
    @Test
    void aProcessCalledWhileTheSuspensionAsksWhoGoesOnGoesOn() {
        startEngine(true, true, process("copy", step("before"), call("part"), step("after")),
                process("part", "<userTask id='approve'/>", step("copied")));
        HeldStep before = new HeldStep("before");
        ProcessInstance copy = start("copy");
        before.awaitRunning();
        suspension = suspensionThatMeetsACall(copy, before, 1);

        suspension.suspend(ACME);

        assertFalse(isSuspended(copy));
        engine.getTaskService()
              .complete(engine.getTaskService()
                              .createTaskQuery()
                              .processInstanceId(called(copy).getFirst())
                              .singleResult()
                              .getId());
        awaitFinished(copy);
        assertEquals(List.of("before", "copied", "after"), StepDelegate.RAN);
    }

    /**
     * As above in a later pass, while the steps of the tenant are held back already: the first one of
     * the called process is refused until the suspension has asked again.
     */
    @Test
    void aProcessCalledInALaterPassGoesOnWhileTheSuspensionWaits() {
        startEngine(true, true, process("plain", step("only")), process("copy", step("before"), call("part"), step("after")),
                process("part", step("first"), step("second")));
        HeldStep only = new HeldStep("only");
        ProcessInstance plain = start("plain");
        only.awaitRunning();
        HeldStep before = new HeldStep("before");
        ProcessInstance copy = start("copy");
        before.awaitRunning();
        suspension = suspensionThatMeetsACall(copy, before, 3);

        CompletableFuture<Void> suspending = suspendMeanwhile();

        awaitFinished(copy);
        assertFalse(suspending.isDone());
        only.letGo();
        suspending.join();
        suspension.resume(ACME);
        awaitFinished(plain);
        assertEquals(List.of("only", "before", "first", "second", "after"), StepDelegate.RAN);
    }

    /**
     * The instance goes on, and calls the other process while the suspension asks for the n-th time.
     */
    private BpmTenantSuspension suspensionThatMeetsACall(ProcessInstance caller, HeldStep before, int call) {
        AtomicInteger asked = new AtomicInteger();
        return new BpmTenantSuspension(engine, tenants, List.of(tenantId -> {
            Set<String> goOn = new HashSet<>(called(caller));
            goOn.add(caller.getId());
            if (asked.incrementAndGet() == call) {
                before.letGo();
                await().atMost(LONG_ENOUGH)
                       .until(() -> !called(caller).isEmpty());
            }
            return goOn;
        }));
    }

    private List<String> called(ProcessInstance caller) {
        return engine.getRuntimeService()
                     .createProcessInstanceQuery()
                     .superProcessInstanceId(caller.getId())
                     .list()
                     .stream()
                     .map(ProcessInstance::getId)
                     .toList();
    }

    /** Steps that run beside each other: they hold nothing in the database. */
    @Test
    void nonExclusiveStepsRunOnce() {
        startEngine(true, true, beside("beside"));
        HeldStep left = new HeldStep("left");
        HeldStep right = new HeldStep("right");
        ProcessInstance instance = start("beside");
        left.awaitRunning();
        right.awaitRunning();

        CompletableFuture<Void> suspending = suspendMeanwhile();
        assertStaysActive(suspending);
        left.letGo();
        assertStaysActive(suspending);
        right.letGo();
        suspending.join();
        assertNothingActive();

        suspension.resume(ACME);
        awaitFinished(instance);
        assertEquals(List.of("after", "left", "right"), StepDelegate.RAN.stream()
                                                                        .sorted()
                                                                        .toList());
    }

    /** A suspension waits for the steps that run, not for all that could run beside them. */
    @Test
    void aNonExclusiveStepDoesNotBeginWhileItsInstanceIsAboutToBeSuspended() {
        startEngine(false, true, beside("beside"));
        ProcessInstance instance = start("beside");
        List<? extends JobInfo> jobs = configuration.getCommandExecutor()
                                                    .execute(new AcquireJobsCmd(configuration.getAsyncExecutor()));
        assertEquals(2, jobs.size());
        String first = ((Job) jobs.get(0)).getElementId();
        HeldStep held = new HeldStep(first);
        CompletableFuture<Void> running = CompletableFuture.runAsync(() -> run(jobs.get(0)));
        held.awaitRunning();
        CompletableFuture<Void> suspending = suspendMeanwhile();
        assertStaysActive(suspending);

        run(jobs.get(1));

        assertEquals(List.of(first), StepDelegate.RAN);
        held.letGo();
        running.join();
        suspending.join();
        assertNothingActive();
        configuration.getAsyncExecutor()
                     .start();
        suspension.resume(ACME);
        awaitFinished(instance);
        assertEquals(List.of("after", "left", "right"), StepDelegate.RAN.stream()
                                                                        .sorted()
                                                                        .toList());
    }

    /** What must not change: a step that is not exclusive can be interrupted while it runs. */
    @Test
    void aRunningNonExclusiveStepIsInterrupted() {
        String work = "<subProcess id='work'><startEvent id='workStart'/>" + besideOthers(step("slow")) + flow("workStart", "slow")
                + "</subProcess><boundaryEvent id='late' attachedToRef='work'><timerEventDefinition><timeDuration>PT0.5S</timeDuration></timerEventDefinition></boundaryEvent>";
        startEngine(true, true, process("interrupted", work).replace("</process>",
                step("remind") + "<endEvent id='reminded'/>" + flow("late", "remind") + flow("remind", "reminded") + "</process>"));
        HeldStep slow = new HeldStep("slow");
        ProcessInstance instance = start("interrupted");
        slow.awaitRunning();

        awaitFinished(instance);

        assertEquals(List.of("slow", "remind"), StepDelegate.RAN);
        slow.letGo();
    }

    /** A step that is not exclusive, acquired again while its first thread has not begun it. */
    @Test
    void aNonExclusiveStepWhoseJobWasAcquiredTwiceRunsOnce() {
        startEngine(false, true, process("plain", besideOthers(step("only"))));
        ProcessInstance instance = start("plain");
        JobInfo earlier = acquire();
        suspendAndResume();
        JobInfo later = acquire();
        HeldStep only = new HeldStep("only");
        CompletableFuture<Void> running = CompletableFuture.runAsync(() -> run(later));
        only.awaitRunning();

        run(earlier);

        only.letGo();
        running.join();
        awaitFinished(instance);
        assertEquals(List.of("only"), StepDelegate.RAN);
    }

    /**
     * The order of #9801: the job was acquired again after the resume, but the thread that acquired it
     * before the suspension locks the instance first. The other one gives the job back while the step
     * would run.
     */
    @Test
    void aStepWhoseJobWasAcquiredTwiceRunsOnce() {
        assertRunsOnceWhenAcquiredTwice(true);
    }

    /**
     * The same with the two threads changed over: now the job belongs to the one that runs the step.
     */
    @Test
    void aStepIsNotDisturbedByTheThreadThatAcquiredItsJobBefore() {
        assertRunsOnceWhenAcquiredTwice(false);
    }

    private void assertRunsOnceWhenAcquiredTwice(boolean earlierLocksFirst) {
        startEngine(false, true, process("plain", step("first"), step("second")));
        ProcessInstance instance = start("plain");
        JobInfo earlier = acquire();
        suspendAndResume();
        JobInfo later = acquire();
        assertEquals(earlier.getId(), later.getId());
        CountDownLatch refused = new CountDownLatch(1);
        CountDownLatch runningOrDone = new CountDownLatch(1);
        CountDownLatch gaveBack = new CountDownLatch(1);
        StepDelegate.onNextRun("first", () -> {
            runningOrDone.countDown();
            awaitLatch(gaveBack);
        });
        InstanceReleasingAsyncRunnable second = new InstanceReleasingAsyncRunnable(earlierLocksFirst ? later : earlier,
                configuration.getJobServiceConfiguration(), new RunningSteps()) {
            @Override
            protected void unacquireJob() {
                refused.countDown();
                awaitLatch(runningOrDone);
                super.unacquireJob();
                gaveBack.countDown();
            }
        };
        CompletableFuture<?>[] secondRun = new CompletableFuture<?>[1];

        new InstanceReleasingAsyncRunnable(earlierLocksFirst ? earlier : later, configuration.getJobServiceConfiguration(),
                new RunningSteps()) {
            @Override
            protected boolean lockJob(JobExecutionObservation observation) {
                boolean locked = super.lockJob(observation);
                secondRun[0] = CompletableFuture.runAsync(second);
                awaitLatch(refused);
                return locked;
            }
        }.run();
        runningOrDone.countDown();
        secondRun[0].join();

        configuration.getAsyncExecutor()
                     .start();
        awaitFinished(instance);
        assertEquals(List.of("first", "second"), StepDelegate.RAN);
    }

    /** The first thread comes to its job when the job's lock time has passed and another one has it. */
    @Test
    void aJobAcquiredAgainAfterItsLockTimeIsLeftToTheOtherThread() {
        startEngine(false, true, process("plain", step("only")));
        configuration.getAsyncExecutor()
                     .setAsyncJobLockTimeInMillis(1);
        ProcessInstance instance = start("plain");
        JobInfo earlier = acquire();
        configuration.getAsyncExecutor()
                     .setAsyncJobLockTimeInMillis((int) Duration.ofHours(1)
                                                                .toMillis());
        await().until(() -> earlier instanceof JobInfoEntity entity && entity.getLockExpirationTime()
                                                                             .before(new Date()));
        JobServiceConfiguration jobs = configuration.getJobServiceConfiguration();
        engine.getManagementService()
              .executeCommand(new ResetExpiredJobsCmd(List.of(earlier.getId()), jobs.getJobEntityManager(), jobs));
        JobInfo later = acquire();

        run(earlier);
        assertEquals(List.of(), StepDelegate.RAN);

        run(later);
        assertEquals(List.of("only"), StepDelegate.RAN);
        awaitFinished(instance);
    }

    private void startEngine(boolean executing, boolean ascendingIds, String... processes) {
        configuration = configure(executing, ascendingIds ? 100_000 : -900_000);
        engine = configuration.buildProcessEngine();
        for (int i = 0; i < processes.length; i++) {
            engine.getRepositoryService()
                  .createDeployment()
                  .addString(i + ".bpmn20.xml", processes[i])
                  .tenantId(ACME)
                  .deploy();
        }
        suspension = new BpmTenantSuspension(engine, tenants, List.of());
    }

    /**
     * A configuration whose ids go up from the first one, or down from its amount when it is negative.
     */
    private StandaloneInMemProcessEngineConfiguration configure(boolean executing, int firstId) {
        AtomicInteger id = new AtomicInteger(firstId);
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl(url);
        configuration.setJdbcUsername(USER);
        configuration.setJdbcPassword(PASSWORD);
        configuration.setIdGenerator(() -> String.valueOf(Math.abs(id.incrementAndGet())));
        configuration.setDatabaseSchemaUpdate("true");
        configuration.setAsyncExecutorActivate(executing);
        configuration.setAsyncFailedJobWaitTime(1);
        InstanceReleasingAsyncRunnable.register(configuration);
        TaskCompletionLock.register(configuration);
        AsyncJobExecutorConfiguration executor = configuration.getAsyncExecutorConfiguration();
        executor.setAsyncJobLockTime(Duration.ofHours(1));
        executor.setDefaultAsyncJobAcquireWaitTime(Duration.ofMillis(100));
        executor.setDefaultTimerJobAcquireWaitTime(Duration.ofMillis(100));
        return configuration;
    }

    /** A process of the given activities, one after the other. */
    private static String process(String key, String... activities) {
        StringBuilder xml = new StringBuilder(
                "<?xml version='1.0' encoding='UTF-8'?><definitions xmlns='http://www.omg.org/spec/BPMN/20100524/MODEL' xmlns:flowable='http://flowable.org/bpmn' targetNamespace='test'><process id='"
                        + key + "' isExecutable='true'><startEvent id='start'/>");
        String previous = "start";
        for (String activity : activities) {
            String id = activity.replaceFirst("(?s)^\\S+ id='([^']+)'.*", "$1");
            xml.append(activity)
               .append(flow(previous, id));
            previous = id;
        }
        return xml.append("<endEvent id='end'/>")
                  .append(flow(previous, "end"))
                  .append("</process></definitions>")
                  .toString();
    }

    private static String step(String id) {
        return "<serviceTask id='" + id + "' flowable:async='true' flowable:class='" + StepDelegate.class.getName() + "'/>";
    }

    private static String besideOthers(String step) {
        return step.replace("flowable:async='true'", "flowable:async='true' flowable:exclusive='false'");
    }

    /** Two steps that are not exclusive in parallel branches, and one after them. */
    private static String beside(String key) {
        return process(key, "<parallelGateway id='fork'/>", besideOthers(step("left")), "<parallelGateway id='join'/>",
                step("after")).replace("</process>",
                        besideOthers(step("right")) + flow("fork", "right") + flow("right", "join") + "</process>");
    }

    private static String call(String process) {
        return "<callActivity id='call' calledElement='" + process + "'/>";
    }

    private static String flow(String from, String to) {
        return "<sequenceFlow id='" + from + "_" + to + "' sourceRef='" + from + "' targetRef='" + to + "'/>";
    }

    private ProcessInstance start(String process) {
        return engine.getRuntimeService()
                     .startProcessInstanceByKeyAndTenantId(process, null, Map.of(), ACME);
    }

    private JobInfo acquire() {
        List<? extends JobInfo> acquired = configuration.getCommandExecutor()
                                                        .execute(new AcquireJobsCmd(configuration.getAsyncExecutor()));
        assertEquals(1, acquired.size());
        return acquired.get(0);
    }

    private void run(JobInfo job) {
        configuration.getAsyncExecutorExecuteAsyncRunnableFactory()
                     .createExecuteAsyncRunnable(job, configuration.getJobServiceConfiguration())
                     .run();
    }

    /** An acquisition is known by its time, so the next one is not in the same milliseconds. */
    private void suspendAndResume() {
        suspension.suspend(ACME);
        await().pollDelay(Duration.ofMillis(50))
               .until(() -> true);
        suspension.resume(ACME);
    }

    private void assertSuspendedOnlyAfter(HeldStep step) {
        CompletableFuture<Void> suspending = suspendMeanwhile();
        assertStaysActive(suspending);
        step.letGo();
        suspending.join();
        assertNothingActive();
    }

    private CompletableFuture<Void> suspendMeanwhile() {
        return CompletableFuture.runAsync(() -> suspension.suspend(ACME));
    }

    /** The suspension has come to wait, and goes on waiting. */
    private void assertStaysActive(CompletableFuture<Void> suspending) {
        await().atMost(LONG_ENOUGH)
               .until(() -> suspending.isDone() || List.copyOf(waits.list)
                                                       .stream()
                                                       .anyMatch(event -> event.getFormattedMessage()
                                                                               .contains("waits")));
        await().during(A_WHILE)
               .atMost(LONG_ENOUGH)
               .until(() -> !suspending.isDone());
    }

    private static void assertSuperseded(CompletableFuture<Void> suspending) {
        ExecutionException ended = assertThrows(ExecutionException.class, () -> suspending.get(5, TimeUnit.SECONDS));
        assertInstanceOf(TenantSuspensionSupersededException.class, ended.getCause());
    }

    private static Logger suspensionLogger() {
        return (Logger) LoggerFactory.getLogger(BpmTenantSuspension.class);
    }

    /** Leaves the running steps to this engine and suspends from another one on its database. */
    private void suspendFromAnotherInstance() {
        otherEngine = engine;
        engine = configure(false, 500_000).buildProcessEngine();
        suspension = new BpmTenantSuspension(engine, tenants, List.of());
    }

    private void assertNothingActive() {
        assertEquals(0, engine.getRuntimeService()
                              .createProcessInstanceQuery()
                              .active()
                              .count());
    }

    private boolean isSuspended(ProcessInstance instance) {
        return engine.getRuntimeService()
                     .createProcessInstanceQuery()
                     .processInstanceId(instance.getId())
                     .singleResult()
                     .isSuspended();
    }

    private void awaitFinished(ProcessInstance instance) {
        await().atMost(LONG_ENOUGH)
               .dontCatchUncaughtExceptions()
               .until(() -> isFinished(instance));
    }

    private boolean isFinished(ProcessInstance instance) {
        return engine.getHistoryService()
                     .createHistoricProcessInstanceQuery()
                     .processInstanceId(instance.getId())
                     .finished()
                     .count() == 1;
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            assertTrue(latch.await(LONG_ENOUGH.toSeconds(), TimeUnit.SECONDS), "the other thread did not come this far");
        } catch (InterruptedException ex) {
            Thread.currentThread()
                  .interrupt();
            throw new IllegalStateException(ex);
        }
    }
}
