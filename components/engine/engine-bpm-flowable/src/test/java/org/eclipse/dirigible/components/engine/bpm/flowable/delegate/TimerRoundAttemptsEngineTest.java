/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.delegate;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntPredicate;

import org.flowable.engine.ProcessEngine;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.flowable.job.service.impl.persistence.entity.TimerJobEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Each round of a repeating timer starts with all its attempts (#9902), on a real engine with its
 * asynchronous executor.
 */
@Timeout(value = 2, unit = TimeUnit.MINUTES)
class TimerRoundAttemptsEngineTest {

    private static final String DATABASE = "jdbc:h2:mem:timer-rounds-test;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000";
    private static final String KEY = "Repeating";

    private static final AtomicInteger CALLS = new AtomicInteger();
    private static volatile IntPredicate failing = call -> false;

    private ProcessEngine engine;

    @BeforeEach
    void startEngine() {
        CALLS.set(0);
        failing = call -> false;
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl(DATABASE);
        configuration.setAsyncExecutorActivate(true);
        configuration.setDefaultFailedJobWaitTime(0);
        configuration.setAsyncFailedJobWaitTime(0);
        configuration.setAsyncExecutorDefaultTimerJobAcquireWaitTime(50);
        configuration.setAsyncExecutorDefaultAsyncJobAcquireWaitTime(50);
        TimerRoundAttempts.register(configuration);
        engine = configuration.buildProcessEngine();
    }

    @AfterEach
    void closeEngine() {
        engine.close();
    }

    /** The issue's process: every round fails once and then succeeds. */
    @Test
    void aBoundaryTimerCompletesAllRoundsAlthoughEachFailsOnce() {
        failing = call -> call % 2 == 1;
        ProcessInstance instance = start(boundary("R4/PT1S", ""));

        awaitCalls(8);
        awaitNoTimer(instance);
        assertEquals(0, failed());
        assertEquals(1, tasks(instance));
    }

    /** A round keeps the engine's limit, and what it used is not given back in between. */
    @Test
    void aRoundThatFailsThreeTimesIsListedAsFailed() throws InterruptedException {
        failing = call -> call > 2;
        start(boundary("R4/PT1S", ""));

        awaitFailed();
        Thread.sleep(2500);

        assertEquals(5, CALLS.get(), "two rounds, then three attempts of the third");
        assertEquals(1, failed());
        assertEquals(0, timers().size(), "no round follows one that failed for good");
    }

    /**
     * Repeated by an operator, the failed round runs and the ones after it follow, each with all
     * attempts.
     */
    @Test
    void theRoundsAfterARepeatedOneHaveAllAttempts() {
        failing = call -> call <= 3;
        ProcessInstance instance = start(boundary("R3/PT1S", ""));
        awaitFailed();

        failing = call -> call == 5 || call == 6;
        // One attempt, as the Processes perspective gives it.
        engine.getManagementService()
              .moveDeadLetterJobToExecutableJob(engine.getManagementService()
                                                      .createDeadLetterJobQuery()
                                                      .singleResult()
                                                      .getId(),
                      1);

        awaitCalls(3 + 1 + 3 + 1);
        awaitNoTimer(instance);
        assertEquals(0, failed());
    }

    /** A timer another version left with one attempt has all of them again from its next round on. */
    @Test
    void aTimerWithReducedAttemptsRecoversAtItsNextRound() throws SQLException {
        failing = call -> call == 2 || call == 3;
        ProcessInstance instance = start(boundary("R3/PT2S", ""));
        try (Connection connection = DriverManager.getConnection(DATABASE, "sa", "")) {
            assertEquals(1, connection.createStatement()
                                      .executeUpdate("update ACT_RU_TIMER_JOB set RETRIES_ = 1"));
        }

        awaitCalls(5);
        awaitNoTimer(instance);
        assertEquals(0, failed());
    }

    /** Suspending and resuming the instance moves the timer without scheduling a round. */
    @Test
    void theAttemptsWithinARoundAreNotGivenBackByASuspension() throws SQLException {
        ProcessInstance instance = start(boundary("R3/PT1H", ""));
        try (Connection connection = DriverManager.getConnection(DATABASE, "sa", "")) {
            connection.createStatement()
                      .executeUpdate("update ACT_RU_TIMER_JOB set RETRIES_ = 2");
        }

        engine.getRuntimeService()
              .suspendProcessInstanceById(instance.getId());
        engine.getRuntimeService()
              .activateProcessInstanceById(instance.getId());

        assertEquals(2, timers().get(0)
                                .getRetries());
    }

    @Test
    void aTimerStartEventStartsAnInstanceInEachRound() {
        failing = call -> call % 2 == 1;
        deploy("""
                <startEvent id="start">
                  <timerEventDefinition><timeCycle>R4/PT1S</timeCycle></timerEventDefinition>
                </startEvent>
                %s
                <endEvent id="end"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="remind"/>
                <sequenceFlow id="f2" sourceRef="remind" targetRef="end"/>
                """.formatted(remind("")));

        awaitCalls(8);
        await().atMost(Duration.ofSeconds(20))
               .until(() -> timers().isEmpty());
        assertEquals(0, failed());
        assertEquals(4, engine.getHistoryService()
                              .createHistoricProcessInstanceQuery()
                              .finished()
                              .count());
    }

    @Test
    void theTimerOfAnEventSubprocessCompletesAllRounds() {
        failing = call -> call % 2 == 1;
        ProcessInstance instance = start("""
                <startEvent id="start"/>
                <userTask id="work"/>
                <endEvent id="end"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="work"/>
                <sequenceFlow id="f2" sourceRef="work" targetRef="end"/>
                <subProcess id="reminder" triggeredByEvent="true">
                  <startEvent id="every" isInterrupting="false">
                    <timerEventDefinition><timeCycle>R4/PT1S</timeCycle></timerEventDefinition>
                  </startEvent>
                  %s
                  <endEvent id="reminded"/>
                  <sequenceFlow id="r1" sourceRef="every" targetRef="remind"/>
                  <sequenceFlow id="r2" sourceRef="remind" targetRef="reminded"/>
                </subProcess>
                """.formatted(remind("")));

        awaitCalls(8);
        awaitNoTimer(instance);
        assertEquals(0, failed());
        assertEquals(1, tasks(instance));
    }

    /** An intermediate timer has one round, and that one its three attempts. */
    @Test
    void anIntermediateTimerHasTheAttemptsOfOneRound() {
        failing = call -> true;
        ProcessInstance instance = start("""
                <startEvent id="start"/>
                <intermediateCatchEvent id="pause">
                  <timerEventDefinition><timeDuration>PT1S</timeDuration></timerEventDefinition>
                </intermediateCatchEvent>
                %s
                <endEvent id="end"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="pause"/>
                <sequenceFlow id="f2" sourceRef="pause" targetRef="remind"/>
                <sequenceFlow id="f3" sourceRef="remind" targetRef="end"/>
                """.formatted(remind("")));

        assertNull(((TimerJobEntity) timers().get(0)).getRepeat());
        awaitFailed();
        assertEquals(3, CALLS.get());
        assertEquals(1, engine.getManagementService()
                              .createDeadLetterJobQuery()
                              .processInstanceId(instance.getId())
                              .count());
    }

    /**
     * The cycle of the step the timer leads to: the step is a job of its own there, so its attempts
     * apply to each round.
     */
    @Test
    void theRetryCycleOfAnAsynchronousStepAppliesToEachRound() {
        failing = call -> call % 5 != 0;
        ProcessInstance instance = start(boundary("R3/PT1S",
                " flowable:async=\"true\"><extensionElements><flowable:failedJobRetryTimeCycle>R5/PT0S</flowable:failedJobRetryTimeCycle>"
                        + "</extensionElements></serviceTask>"));

        awaitCalls(15);
        awaitNoTimer(instance);
        assertEquals(0, failed());
    }

    private static String boundary(String cycle, String remindRest) {
        return """
                <startEvent id="start"/>
                <userTask id="work"/>
                <boundaryEvent id="every" attachedToRef="work" cancelActivity="false">
                  <timerEventDefinition><timeCycle>%s</timeCycle></timerEventDefinition>
                </boundaryEvent>
                %s
                <endEvent id="end"/>
                <endEvent id="reminded"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="work"/>
                <sequenceFlow id="f2" sourceRef="work" targetRef="end"/>
                <sequenceFlow id="f3" sourceRef="every" targetRef="remind"/>
                <sequenceFlow id="f4" sourceRef="remind" targetRef="reminded"/>
                """.formatted(cycle, remind(remindRest));
    }

    private static String remind(String rest) {
        return "<serviceTask id=\"remind\" flowable:class=\"" + Remind.class.getName() + "\"" + (rest.isEmpty() ? "/>" : rest);
    }

    private ProcessInstance start(String content) {
        deploy(content);
        return engine.getRuntimeService()
                     .startProcessInstanceByKey(KEY);
    }

    private void deploy(String content) {
        engine.getRepositoryService()
              .createDeployment()
              .addString(KEY + ".bpmn20.xml", """
                      <?xml version="1.0" encoding="UTF-8"?>
                      <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn"
                          targetNamespace="http://www.flowable.org/processdef">
                        <process id="%s" isExecutable="true">%s</process>
                      </definitions>
                      """.formatted(KEY, content))
              .deploy();
    }

    private static void awaitCalls(int calls) {
        await().atMost(Duration.ofSeconds(40))
               .pollInterval(Duration.ofMillis(50))
               .until(() -> CALLS.get() >= calls);
    }

    private void awaitFailed() {
        await().atMost(Duration.ofSeconds(40))
               .pollInterval(Duration.ofMillis(50))
               .until(() -> failed() == 1);
    }

    /** Every round is done: no timer and no job of the instance is left, and none has run too much. */
    private void awaitNoTimer(ProcessInstance instance) {
        int calls = CALLS.get();
        await().atMost(Duration.ofSeconds(20))
               .pollInterval(Duration.ofMillis(50))
               .until(() -> timers().isEmpty() && engine.getManagementService()
                                                        .createJobQuery()
                                                        .processInstanceId(instance.getId())
                                                        .count() == 0);
        assertEquals(calls, CALLS.get());
    }

    private List<Job> timers() {
        return engine.getManagementService()
                     .createTimerJobQuery()
                     .list();
    }

    private long failed() {
        return engine.getManagementService()
                     .createDeadLetterJobQuery()
                     .count();
    }

    private long tasks(ProcessInstance instance) {
        return engine.getTaskService()
                     .createTaskQuery()
                     .processInstanceId(instance.getId())
                     .count();
    }

    /** Fails on the calls the test names. */
    public static class Remind implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            if (failing.test(CALLS.incrementAndGet())) {
                throw new IllegalStateException("not now");
            }
        }
    }
}
