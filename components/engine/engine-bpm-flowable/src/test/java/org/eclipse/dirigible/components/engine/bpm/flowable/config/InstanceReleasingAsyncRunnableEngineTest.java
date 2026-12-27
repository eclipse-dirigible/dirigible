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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.common.engine.impl.interceptor.Command;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.impl.jobexecutor.DefaultFailedJobCommandFactory;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.flowable.job.api.JobInfo;
import org.flowable.job.service.impl.asyncexecutor.AsyncJobExecutorConfiguration;
import org.flowable.job.service.impl.cmd.AcquireJobsCmd;
import org.flowable.job.service.impl.cmd.LockExclusiveJobCmd;
import org.flowable.job.service.impl.persistence.entity.JobEntityImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * A job always releases the process instance it locked (#9710), against real Flowable engines with
 * their job executors running. The order in which a job meets another transaction on its instance
 * is forced, never hoped for.
 */
@Timeout(120)
class InstanceReleasingAsyncRunnableEngineTest {

    private static final String URL = "jdbc:h2:mem:instance-releasing-test;DB_CLOSE_DELAY=1000;LOCK_TIMEOUT=30000";
    private static final String ACME = "acme";
    /** Longer than any test: an instance that stays locked does not finish. */
    private static final Duration LOCK_TIME = Duration.ofHours(1);
    private static final Duration LONG_ENOUGH = Duration.ofSeconds(30);

    private static final String PROCESS_XML =
            """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                      <process id="twoSteps" name="Two Steps" isExecutable="true">
                        <startEvent id="start"></startEvent>
                        <serviceTask id="first" name="First" flowable:async="true" flowable:class="%1$s"></serviceTask>
                        <serviceTask id="second" name="Second" flowable:async="true" flowable:class="%1$s"></serviceTask>
                        <endEvent id="end"></endEvent>
                        <sequenceFlow id="flow_start_first" sourceRef="start" targetRef="first"></sequenceFlow>
                        <sequenceFlow id="flow_first_second" sourceRef="first" targetRef="second"></sequenceFlow>
                        <sequenceFlow id="flow_second_end" sourceRef="second" targetRef="end"></sequenceFlow>
                      </process>
                    </definitions>
                    """;

    /**
     * Two parallel steps in a sub-process that a message interrupts, and a step after the interruption.
     */
    private static final String INTERRUPTED_XML =
            """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                      <message id="stop" name="stop"></message>
                      <process id="interrupted" name="Interrupted" isExecutable="true">
                        <startEvent id="start"></startEvent>
                        <subProcess id="work">
                          <startEvent id="workStart"></startEvent>
                          <parallelGateway id="fork"></parallelGateway>
                          <serviceTask id="left" flowable:async="true" flowable:class="%1$s"></serviceTask>
                          <serviceTask id="right" flowable:async="true" flowable:class="%1$s"></serviceTask>
                          <sequenceFlow id="flow_start_fork" sourceRef="workStart" targetRef="fork"></sequenceFlow>
                          <sequenceFlow id="flow_fork_left" sourceRef="fork" targetRef="left"></sequenceFlow>
                          <sequenceFlow id="flow_fork_right" sourceRef="fork" targetRef="right"></sequenceFlow>
                        </subProcess>
                        <boundaryEvent id="stopped" attachedToRef="work" cancelActivity="true">
                          <messageEventDefinition messageRef="stop"></messageEventDefinition>
                        </boundaryEvent>
                        <serviceTask id="after" flowable:async="true" flowable:class="%1$s"></serviceTask>
                        <endEvent id="end"></endEvent>
                        <sequenceFlow id="flow_start_work" sourceRef="start" targetRef="work"></sequenceFlow>
                        <sequenceFlow id="flow_work_end" sourceRef="work" targetRef="end"></sequenceFlow>
                        <sequenceFlow id="flow_stopped_after" sourceRef="stopped" targetRef="after"></sequenceFlow>
                        <sequenceFlow id="flow_after_end" sourceRef="after" targetRef="end"></sequenceFlow>
                      </process>
                    </definitions>
                    """;

    /** Records which steps ran, and lets a test decide what the very first run does. */
    public static class StepDelegate implements JavaDelegate {

        static final List<String> RAN = new CopyOnWriteArrayList<>();
        static final AtomicReference<Runnable> FIRST_RUN = new AtomicReference<>();

        @Override
        public void execute(DelegateExecution execution) {
            RAN.add(execution.getCurrentActivityId());
            Runnable firstRun = FIRST_RUN.getAndSet(null);
            if (firstRun != null) {
                firstRun.run();
            }
        }
    }

    /**
     * Lets another transaction commit between the engine's reads and writes for a failed job, once - or
     * every handling lose.
     */
    private static final class OvertakenFailedJobCommandFactory extends DefaultFailedJobCommandFactory {

        private final AtomicReference<Runnable> overtaking = new AtomicReference<>();
        private final AtomicInteger handlings = new AtomicInteger();
        private volatile int losing;
        private volatile Error error;

        @Override
        public Command<Object> getCommand(String jobId, Throwable exception) {
            Command<Object> handling = super.getCommand(jobId, exception);
            return commandContext -> {
                int handled = handlings.incrementAndGet();
                Object result = handling.execute(commandContext);
                Runnable other = overtaking.getAndSet(null);
                if (other != null) {
                    // another thread: the engine's calls would otherwise join this transaction
                    CompletableFuture.runAsync(other)
                                     .join();
                }
                if (error != null) {
                    throw error;
                }
                if (handled <= losing) {
                    throw new FlowableOptimisticLockingException("the job was updated by another transaction concurrently");
                }
                return result;
            };
        }
    }

    private final OvertakenFailedJobCommandFactory failedJobs = new OvertakenFailedJobCommandFactory();

    private StandaloneInMemProcessEngineConfiguration configuration;
    private ProcessEngine engine;
    private ProcessEngine otherInstance;
    private BpmTenantSuspension suspension;

    @BeforeEach
    void reset() {
        StepDelegate.RAN.clear();
        StepDelegate.FIRST_RUN.set(null);
    }

    @AfterEach
    void stopEngines() throws SQLException {
        if (otherInstance != null) {
            otherInstance.close();
        }
        if (engine != null) {
            engine.close();
        }
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute("DROP ALL OBJECTS");
        }
    }

    /** The order of the issue: the tenant is suspended while the engine handles the failed step. */
    @Test
    void aStepSuspendedWhileItFailsGoesOnAfterTheResume() throws SQLException {
        startEngine(LOCK_TIME, true);
        CountDownLatch suspended = new CountDownLatch(1);
        failedJobs.overtaking.set(() -> {
            suspension.suspend(ACME);
            suspended.countDown();
        });
        StepDelegate.FIRST_RUN.set(InstanceReleasingAsyncRunnableEngineTest::fail);

        ProcessInstance instance = start();
        awaitLatch(suspended);
        awaitUnlocked(instance);
        assertEquals(1, engine.getManagementService()
                              .createSuspendedJobQuery()
                              .processInstanceId(instance.getId())
                              .count());
        suspension.resume(ACME);

        awaitFinished(instance);
        assertEquals(List.of("first", "first", "second"), StepDelegate.RAN);
    }

    /**
     * The resume comes before the handling is repeated, so it finds the job of the activated instance.
     */
    @Test
    void aStepSuspendedAndResumedWhileItFailsGoesOn() {
        startEngine(LOCK_TIME, true);
        failedJobs.overtaking.set(() -> {
            suspension.suspend(ACME);
            suspension.resume(ACME);
        });
        StepDelegate.FIRST_RUN.set(InstanceReleasingAsyncRunnableEngineTest::fail);

        awaitFinished(start());

        assertEquals(List.of("first", "first", "second"), StepDelegate.RAN);
    }

    /** The instance is suspended after a job of it was acquired and before the job runs. */
    @Test
    void anInstanceSuspendedBeforeItsAcquiredJobRunsGoesOnAfterTheResume() throws SQLException {
        startEngine(LOCK_TIME, false);
        ProcessInstance instance = start();
        List<? extends JobInfo> acquired = acquire(configuration);
        assertEquals(1, acquired.size());
        suspension.suspend(ACME);

        run(configuration, acquired.get(0));

        assertNull(lockOwner(instance));
        configuration.getAsyncExecutor()
                     .start();
        suspension.resume(ACME);
        awaitFinished(instance);
        assertEquals(List.of("first", "second"), StepDelegate.RAN);
    }

    /**
     * An acquired job waits for a thread while the step it is for is interrupted, and another job of
     * the instance takes the lock. The engine locks nothing for the interrupted job, so it has nothing
     * to release.
     */
    @Test
    void anInterruptedJobLeavesTheLockOfAnotherJobAlone() throws SQLException {
        startEngine(LOCK_TIME, false);
        assertInterruptedJobsLeaveTheLockTo(configuration);
    }

    @Test
    void anInterruptedJobLeavesTheLockOfAnotherInstanceAlone() throws SQLException {
        startEngine(LOCK_TIME, false);
        StandaloneInMemProcessEngineConfiguration other = build("other-instance", LOCK_TIME, false, "false");
        otherInstance = other.buildProcessEngine();
        assertInterruptedJobsLeaveTheLockTo(other);
    }

    /** The run of the interrupted job fails too, and its handling, which finds no job, succeeds. */
    @Test
    void anInterruptedJobWhoseRunFailsLeavesTheLockOfAnotherJobAlone() throws SQLException {
        startEngine(LOCK_TIME, false);
        assertInterruptedJobsLeaveTheLockTo(configuration,
                job -> new InstanceReleasingAsyncRunnable(job, configuration.getJobServiceConfiguration(), new RunningSteps()) {
                    @Override
                    protected void handleTransactionalJob(boolean unlock) {
                        fail();
                    }
                }.run());
        assertEquals(2, failedJobs.handlings.get());
    }

    private void assertInterruptedJobsLeaveTheLockTo(StandaloneInMemProcessEngineConfiguration locking) throws SQLException {
        assertInterruptedJobsLeaveTheLockTo(locking, job -> run(configuration, job));
    }

    private void assertInterruptedJobsLeaveTheLockTo(StandaloneInMemProcessEngineConfiguration locking, Consumer<JobInfo> run)
            throws SQLException {
        ProcessInstance instance = engine.getRuntimeService()
                                         .startProcessInstanceByKeyAndTenantId("interrupted", null, Map.of(), ACME);
        List<? extends JobInfo> interrupted = acquire(configuration);
        assertEquals(2, interrupted.size());
        engine.getRuntimeService()
              .messageEventReceived("stop", engine.getRuntimeService()
                                                  .createExecutionQuery()
                                                  .processInstanceId(instance.getId())
                                                  .messageEventSubscriptionName("stop")
                                                  .singleResult()
                                                  .getId());
        List<? extends JobInfo> after = acquire(locking);
        assertEquals(1, after.size());
        locking.getCommandExecutor()
               .execute(new LockExclusiveJobCmd((Job) after.get(0), locking.getJobServiceConfiguration()));
        String owner = locking.getAsyncExecutor()
                              .getLockOwner();
        assertEquals(owner, lockOwner(instance));

        interrupted.forEach(run);

        assertEquals(owner, lockOwner(instance));
        assertEquals(List.of(), StepDelegate.RAN);
    }

    private static List<? extends JobInfo> acquire(StandaloneInMemProcessEngineConfiguration acquiring) {
        return acquiring.getCommandExecutor()
                        .execute(new AcquireJobsCmd(acquiring.getAsyncExecutor()));
    }

    private static void run(StandaloneInMemProcessEngineConfiguration running, JobInfo job) {
        running.getAsyncExecutorExecuteAsyncRunnableFactory()
               .createExecuteAsyncRunnable(job, running.getJobServiceConfiguration())
               .run();
    }

    /** No tenant is suspended: any other change of the step's execution overtakes the handling. */
    @Test
    void aStepWhoseExecutionChangedWhileItFailsIsRetried() {
        startEngine(LOCK_TIME, true);
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<String> execution = new AtomicReference<>();
        failedJobs.overtaking.set(() -> engine.getRuntimeService()
                                              .setVariableLocal(execution.get(), "changed", "meanwhile"));
        StepDelegate.FIRST_RUN.set(() -> {
            awaitLatch(started);
            fail();
        });

        ProcessInstance instance = start();
        execution.set(engine.getRuntimeService()
                            .createExecutionQuery()
                            .processInstanceId(instance.getId())
                            .activityId("first")
                            .singleResult()
                            .getId());
        started.countDown();

        awaitFinished(instance);
        assertEquals(List.of("first", "first", "second"), StepDelegate.RAN);
    }

    /**
     * The suspension of a tenant waits for a step that is running, so the instance stays active until
     * the step ends. Meanwhile two instances look for jobs: the lock stays, nobody starts the step a
     * second time, and its outcome counts.
     */
    @Test
    void aRunningStepKeepsItsLockAndRunsOnce() throws Exception {
        startEngine(LOCK_TIME, true);
        otherInstance = build("other-instance", LOCK_TIME, true, "false").buildProcessEngine();
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch end = new CountDownLatch(1);
        StepDelegate.FIRST_RUN.set(() -> {
            running.countDown();
            awaitLatch(end);
        });

        ProcessInstance instance = start();
        awaitLatch(running);
        CompletableFuture<Void> suspending = CompletableFuture.runAsync(() -> suspension.suspend(ACME));
        await().during(Duration.ofSeconds(2))
               .atMost(LONG_ENOUGH)
               .until(() -> "this-instance".equals(lockOwner(instance)) && List.of("first")
                                                                               .equals(StepDelegate.RAN));

        assertFalse(suspending.isDone());
        end.countDown();
        suspending.join();
        suspension.resume(ACME);
        awaitFinished(instance);
        assertEquals(List.of("first", "second"), StepDelegate.RAN);
    }

    @Test
    void theInstanceIsReleasedWhenEveryHandlingLoses() throws SQLException {
        startEngine(LOCK_TIME, true);
        failedJobs.losing = Integer.MAX_VALUE;
        StepDelegate.FIRST_RUN.set(InstanceReleasingAsyncRunnableEngineTest::fail);

        ProcessInstance instance = start();

        awaitHandlings(BpmProviderFlowable.CONCURRENT_TRANSACTION_ATTEMPTS);
        awaitUnlocked(instance);
        assertEquals(BpmProviderFlowable.CONCURRENT_TRANSACTION_ATTEMPTS, failedJobs.handlings.get());
    }

    /** The job is given back too, so the step does not wait for its lock time. */
    @Test
    void aStepWhoseEveryHandlingLostIsAcquiredAgain() {
        startEngine(LOCK_TIME, true);
        failedJobs.losing = BpmProviderFlowable.CONCURRENT_TRANSACTION_ATTEMPTS;
        StepDelegate.FIRST_RUN.set(InstanceReleasingAsyncRunnableEngineTest::fail);

        awaitFinished(start());

        assertEquals(List.of("first", "first", "second"), StepDelegate.RAN);
    }

    @Test
    void theInstanceIsReleasedWhenTheHandlingEndsInAnError() throws SQLException {
        startEngine(LOCK_TIME, true);
        failedJobs.error = new NoClassDefFoundError("gone");
        StepDelegate.FIRST_RUN.set(InstanceReleasingAsyncRunnableEngineTest::fail);

        ProcessInstance instance = start();

        awaitHandlings(1);
        awaitUnlocked(instance);
        assertEquals(1, failedJobs.handlings.get());
    }

    /** A step that does not lock its instance: its handling is repeated all the same. */
    @Test
    void aNonExclusiveStepWhoseHandlingLosesIsRetried() {
        startEngine(LOCK_TIME, true);
        failedJobs.losing = 1;
        StepDelegate.FIRST_RUN.set(InstanceReleasingAsyncRunnableEngineTest::fail);

        awaitFinished(start("twoStepsBeside"));

        assertEquals(List.of("first", "first", "second"), StepDelegate.RAN);
        assertEquals(2, failedJobs.handlings.get());
    }

    /** The resumed job may be running in another thread already, so its handling is not repeated. */
    @Test
    void aNonExclusiveStepResumedWhileItFailsIsLeftToItsNextRun() {
        startEngine(LOCK_TIME, true);
        failedJobs.overtaking.set(() -> {
            suspension.suspend(ACME);
            suspension.resume(ACME);
        });
        StepDelegate.FIRST_RUN.set(InstanceReleasingAsyncRunnableEngineTest::fail);

        awaitFinished(start("twoStepsBeside"));

        assertEquals(List.of("first", "first", "second"), StepDelegate.RAN);
        assertEquals(1, failedJobs.handlings.get());
    }

    /** Once the lock time has passed the lock may be another thread's, whose step still runs. */
    @Test
    void aLockWhoseTimeHasPassedIsLeftAlone() throws Exception {
        startEngine(Duration.ofSeconds(1), true);
        failedJobs.losing = Integer.MAX_VALUE;
        StepDelegate.FIRST_RUN.set(() -> {
            await().pollDelay(Duration.ofMillis(1500))
                   .until(() -> true);
            fail();
        });

        ProcessInstance instance = start();

        awaitHandlings(1);
        Thread.sleep(500);
        assertEquals(1, failedJobs.handlings.get());
        assertEquals("this-instance", lockOwner(instance));
    }

    /**
     * The step runs longer than the lock time, and another instance takes the lock while the engine
     * handles the step's failure. The handling succeeds, and the lock is not this run's to release.
     */
    @Test
    void aLockAnotherInstanceTookAfterItsTimeHadPassedIsLeftAlone() throws SQLException {
        startEngine(Duration.ofSeconds(1), false);
        ProcessInstance instance = start();
        JobEntityImpl other = new JobEntityImpl();
        other.setId("other");
        other.setExclusive(true);
        other.setExecutionId(instance.getId());
        other.setProcessInstanceId(instance.getId());
        other.setLockOwner("other-instance");
        other.setLockExpirationTime(Date.from(Instant.now()
                                                     .plus(LOCK_TIME)));
        failedJobs.overtaking.set(() -> configuration.getCommandExecutor()
                                                     .execute(new LockExclusiveJobCmd(other, configuration.getJobServiceConfiguration())));
        StepDelegate.FIRST_RUN.set(() -> {
            await().pollDelay(Duration.ofMillis(1500))
                   .until(() -> true);
            fail();
        });

        run(configuration, acquire(configuration).get(0));

        assertEquals(1, failedJobs.handlings.get());
        assertEquals("other-instance", lockOwner(instance));
    }

    private void startEngine(Duration lockTime, boolean executing) {
        configuration = build("this-instance", lockTime, executing, "true");
        engine = configuration.buildProcessEngine();
        engine.getRepositoryService()
              .createDeployment()
              .addString("twoSteps.bpmn20.xml", PROCESS_XML.formatted(StepDelegate.class.getName()))
              .addString("twoStepsBeside.bpmn20.xml", PROCESS_XML.formatted(StepDelegate.class.getName())
                                                                 .replace("\"twoSteps\"", "\"twoStepsBeside\"")
                                                                 .replace("flowable:async=\"true\"",
                                                                         "flowable:async=\"true\" flowable:exclusive=\"false\""))
              .addString("interrupted.bpmn20.xml", INTERRUPTED_XML.formatted(StepDelegate.class.getName()))
              .tenantId(ACME)
              .deploy();
        // as another platform instance on the database does: this one would wait for its own runs
        suspension = new BpmTenantSuspension(engine, BpmTenantSuspensionTest.suspendedTenants(), List.of(), new RunningSteps(),
                BpmTenantSuspension.MAX_WAIT);
    }

    private StandaloneInMemProcessEngineConfiguration build(String name, Duration lockTime, boolean executing, String schemaUpdate) {
        StandaloneInMemProcessEngineConfiguration engineConfiguration = new StandaloneInMemProcessEngineConfiguration();
        engineConfiguration.setEngineName(name);
        engineConfiguration.setJdbcUrl(URL);
        engineConfiguration.setDatabaseSchemaUpdate(schemaUpdate);
        engineConfiguration.setAsyncExecutorActivate(executing);
        engineConfiguration.setAsyncFailedJobWaitTime(1);
        engineConfiguration.setFailedJobCommandFactory(failedJobs);
        InstanceReleasingAsyncRunnable.register(engineConfiguration);
        AsyncJobExecutorConfiguration executor = engineConfiguration.getAsyncExecutorConfiguration();
        executor.setLockOwner(name);
        executor.setAsyncJobLockTime(lockTime);
        executor.setDefaultAsyncJobAcquireWaitTime(Duration.ofMillis(100));
        executor.setDefaultTimerJobAcquireWaitTime(Duration.ofMillis(100));
        return engineConfiguration;
    }

    private ProcessInstance start() {
        return start("twoSteps");
    }

    private ProcessInstance start(String process) {
        return engine.getRuntimeService()
                     .startProcessInstanceByKeyAndTenantId(process, null, Map.of(), ACME);
    }

    private void awaitFinished(ProcessInstance instance) {
        await().atMost(LONG_ENOUGH)
               .dontCatchUncaughtExceptions()
               .untilAsserted(() -> assertEquals(1, engine.getHistoryService()
                                                          .createHistoricProcessInstanceQuery()
                                                          .processInstanceId(instance.getId())
                                                          .finished()
                                                          .count(),
                       () -> state(instance)));
    }

    private void awaitHandlings(int handlings) {
        await().atMost(LONG_ENOUGH)
               .dontCatchUncaughtExceptions()
               .until(() -> failedJobs.handlings.get() >= handlings);
    }

    private static void awaitUnlocked(ProcessInstance instance) {
        await().atMost(LONG_ENOUGH)
               .dontCatchUncaughtExceptions()
               .untilAsserted(() -> assertNull(lockOwner(instance), () -> state(instance)));
    }

    private static void fail() {
        throw new IllegalStateException("the first run fails");
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ex) {
            Thread.currentThread()
                  .interrupt();
            throw new IllegalStateException(ex);
        }
    }

    private static String lockOwner(ProcessInstance instance) throws SQLException {
        try (Connection connection = connect();
                PreparedStatement select = connection.prepareStatement("SELECT LOCK_OWNER_ FROM ACT_RU_EXECUTION WHERE ID_ = ?")) {
            select.setString(1, instance.getId());
            try (ResultSet row = select.executeQuery()) {
                return row.next() ? row.getString(1) : null;
            }
        }
    }

    /** What the engine's tables say about an instance that does not go on. */
    private static String state(ProcessInstance instance) {
        StringBuilder state = new StringBuilder("the instance did not finish:");
        try (Connection connection = connect()) {
            describe(connection, state,
                    "SELECT ID_, LOCK_OWNER_, LOCK_TIME_, SUSPENSION_STATE_ FROM ACT_RU_EXECUTION WHERE PROC_INST_ID_ = ?", instance);
            for (String table : List.of("ACT_RU_JOB", "ACT_RU_TIMER_JOB", "ACT_RU_SUSPENDED_JOB", "ACT_RU_DEADLETTER_JOB")) {
                describe(connection, state, "SELECT * FROM " + table + " WHERE PROCESS_INSTANCE_ID_ = ?", instance);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
        return state.toString();
    }

    private static void describe(Connection connection, StringBuilder state, String sql, ProcessInstance instance) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(sql)) {
            select.setString(1, instance.getId());
            try (ResultSet row = select.executeQuery()) {
                while (row.next()) {
                    state.append('\n')
                         .append(row.getMetaData()
                                    .getTableName(1));
                    for (int column = 1; column <= row.getMetaData()
                                                      .getColumnCount(); column++) {
                        state.append(' ')
                             .append(row.getMetaData()
                                        .getColumnName(column))
                             .append('=')
                             .append(row.getString(column));
                    }
                }
            }
        }
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(URL, "sa", "");
    }
}
