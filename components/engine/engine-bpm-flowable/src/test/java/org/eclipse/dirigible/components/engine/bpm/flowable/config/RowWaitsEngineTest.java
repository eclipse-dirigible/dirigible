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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.eclipse.dirigible.components.base.callable.CallableResultAndException;
import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.base.spring.BeanProvider;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantConfigurationScope;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.EarlyMessages;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.ResilientActivityBehaviorFactory;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.ResilientClassDelegateFactory;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.ActivityStatusData;
import org.eclipse.dirigible.repository.api.IRepository;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.ExecutionListener;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.impl.jobexecutor.AsyncContinuationJobHandler;
import org.flowable.job.service.impl.persistence.entity.JobEntity;
import org.flowable.variable.api.delegate.VariableScope;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.flowable.engine.impl.bpmn.parser.factory.DefaultListenerFactory;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.Execution;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.service.impl.asyncexecutor.AsyncExecutor;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.context.ApplicationContext;

/**
 * A wait per row (issue #9891) against a REAL Flowable engine (in-memory, async executor on), in
 * the shape the intent generator emits: when an answer counts, what ends the step, and what an
 * answer, a deletion and the deadline do to each other.
 */
class RowWaitsEngineTest {

    private static final String TENANT_ID = "row-waits-tenant";
    private static final Duration PATIENCE = Duration.ofSeconds(20);
    private static final Date NEVER = Date.from(Instant.parse("9999-12-31T00:00:00Z"));
    private static final ThreadLocal<String> CURRENT_TENANT = new ThreadLocal<>();

    /** The party of each row, by the row's id. */
    private static volatile Map<Integer, String> rows = Map.of();
    /** What the delegate does once it has read the rows. */
    private static volatile Runnable afterReading = () -> {
    };
    /** When the step expires. */
    private static volatile Date deadline = NEVER;
    /** What each instance went on with. */
    private static final List<String> DECIDED = new CopyOnWriteArrayList<>();
    private static volatile Consumer<ExecutionEntity> ending;
    private static final AtomicInteger LEFT = new AtomicInteger();
    /** The rows reminded. */
    private static final List<String> REMINDED = new CopyOnWriteArrayList<>();

    private static ProcessEngine engine;
    private static BpmProviderFlowable provider;

    /** Stands for whatever the process does before the step. */
    public static class Before implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            execution.setVariable("due", deadline);
        }
    }

    /** Stands for the generated delegate before the step. */
    public static class PublishRows implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            Map<Integer, String> read = new LinkedHashMap<>(rows);
            afterReading.run();
            RowWaits.publish(execution, "quotes", read);
        }
    }

    /** Stands for the generated first delegate of a row's reminder. */
    public static class EnterRow implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            Map<String, Object> record = new HashMap<>();
            record.put("Id", RowFlows.rowOf(execution, "quotes"));
            RowFlows.enter(execution, record, List.of("note"));
            execution.setVariable("note", "reminded");
            REMINDED.add(String.valueOf(execution.getVariable("Id")));
        }
    }

    /** Stands for the step after the rows. */
    public static class Decided implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            DECIDED.add(execution.getVariable("quotesResult") + "/" + execution.getVariable("Id") + "/" + execution.getVariable("note")
                    + "/" + execution.getVariable(BpmProviderFlowable.LAST_COMPLETED_BY));
        }
    }

    /** Runs the engine's asynchronous steps, after whatever a test wants to happen first in the job. */
    private static final class AsyncSteps extends AsyncContinuationJobHandler {

        @Override
        public void execute(JobEntity job, String configuration, VariableScope variableScope, CommandContext commandContext) {
            if ("quotesEnd".equals(job.getElementId())) {
                ending.accept((ExecutionEntity) variableScope);
            }
            super.execute(job, configuration, variableScope, commandContext);
        }
    }

    /** What runs with whatever left the step, in its transaction. */
    public static class Left implements ExecutionListener {

        @Override
        public void notify(DelegateExecution execution) {
            LEFT.incrementAndGet();
        }
    }

    private static String process(String key, String rule, boolean reminder) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                  <process id="%1$s" name="Quotes" isExecutable="true">
                    <startEvent id="start"></startEvent>
                    <receiveTask id="hold"></receiveTask>
                    <serviceTask id="before" flowable:async="true" flowable:class="%2$s"></serviceTask>
                    <serviceTask id="quotesRows" flowable:async="true" flowable:class="%3$s"></serviceTask>
                    <subProcess id="quotes">
                      <extensionElements>
                        <flowable:property name="taskRows" value="quotes"></flowable:property>
                        <flowable:property name="taskCompleteWhen" value="%6$s"></flowable:property>
                      </extensionElements>
                      <multiInstanceLoopCharacteristics isSequential="false" flowable:collection="${quotesRows}" flowable:elementVariable="quotesRow"><completionCondition>${quotesDecided}</completionCondition></multiInstanceLoopCharacteristics>
                      <startEvent id="quotesStart"></startEvent>
                      <receiveTask id="quotesAnswer"></receiveTask>
                      %7$s
                      <endEvent id="quotesEnd" flowable:async="true"><extensionElements><flowable:executionListener event="start" expression="${execution.setVariable('quotesDecided', __over_quotes)}"></flowable:executionListener></extensionElements></endEvent>
                      <sequenceFlow id="r1" sourceRef="quotesStart" targetRef="quotesAnswer"></sequenceFlow>
                      <sequenceFlow id="r2" sourceRef="quotesAnswer" targetRef="quotesEnd"></sequenceFlow>
                    </subProcess>
                    <boundaryEvent id="quotesExpire" attachedToRef="quotes" cancelActivity="true"><timerEventDefinition><timeDate>${due}</timeDate></timerEventDefinition></boundaryEvent>
                    <serviceTask id="decided" flowable:async="true" flowable:class="%4$s"></serviceTask>
                    <userTask id="again">
                      <extensionElements><flowable:executionListener event="end" expression="${EarlyMessages.discardAll(execution)}"></flowable:executionListener></extensionElements>
                    </userTask>
                    <sequenceFlow id="f0" sourceRef="start" targetRef="hold"></sequenceFlow>
                    <sequenceFlow id="f1" sourceRef="hold" targetRef="before"></sequenceFlow>
                    <sequenceFlow id="f2" sourceRef="before" targetRef="quotesRows"></sequenceFlow>
                    <sequenceFlow id="f3" sourceRef="quotesRows" targetRef="quotes"></sequenceFlow>
                    <sequenceFlow id="f4" sourceRef="quotes" targetRef="decided"><extensionElements><flowable:executionListener event="take" class="%8$s"></flowable:executionListener></extensionElements></sequenceFlow>
                    <sequenceFlow id="f5" sourceRef="quotesExpire" targetRef="decided"></sequenceFlow>
                    <sequenceFlow id="f6" sourceRef="decided" targetRef="again"></sequenceFlow>
                    <sequenceFlow id="f7" sourceRef="again" targetRef="before"></sequenceFlow>
                  </process>
                </definitions>
                """.formatted(
                key, Before.class.getName(), PublishRows.class.getName(), Decided.class.getName(), EnterRow.class.getName(), rule, reminder
                        ? """
                                <boundaryEvent id="quotesTimeout" attachedToRef="quotesAnswer" cancelActivity="false"><timerEventDefinition><timeDuration>PT0.2S</timeDuration></timerEventDefinition></boundaryEvent>
                                <serviceTask id="quotesOpen" flowable:async="true" flowable:class="%s"></serviceTask>
                                <userTask id="call" flowable:assignee="call-${Id}">
                                  <extensionElements><flowable:executionListener event="end" expression="${EarlyMessages.discardAll(execution)}"></flowable:executionListener></extensionElements>
                                </userTask>
                                <endEvent id="quotesReminded" flowable:async="true"></endEvent>
                                <sequenceFlow id="t1" sourceRef="quotesTimeout" targetRef="quotesOpen"></sequenceFlow>
                                <sequenceFlow id="t2" sourceRef="quotesOpen" targetRef="call"></sequenceFlow>
                                <sequenceFlow id="t3" sourceRef="call" targetRef="quotesReminded"></sequenceFlow>
                                """.formatted(
                                EnterRow.class.getName())
                        : "",
                Left.class.getName());
    }

    @BeforeAll
    static void startEngine() {
        new BeanProvider().setApplicationContext(platformContext());
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:row-waits-test;DB_CLOSE_DELAY=1000;LOCK_TIMEOUT=10000");
        // More than answer at once: the engine's own pool lets a thread it has no connection for wait 20
        // seconds.
        configuration.setJdbcMaxActiveConnections(50);
        configuration.setJdbcMaxIdleConnections(50);
        configuration.setCustomPreVariableTypes(List.of(new SimpleCollectionVariableType()));
        configuration.setCustomJobHandlers(List.of(new RowWithdrawalJobHandler(), new AsyncSteps()));
        configuration.setBeans(Map.of(EarlyMessages.BEAN_NAME, new EarlyMessages()));
        ResilientClassDelegateFactory classDelegateFactory = new ResilientClassDelegateFactory();
        configuration.setActivityBehaviorFactory(new ResilientActivityBehaviorFactory(classDelegateFactory));
        configuration.setListenerFactory(new DefaultListenerFactory(classDelegateFactory));
        TaskCompletionLock.register(configuration);
        TaskRowsAnswers.register(configuration);
        InstanceReleasingAsyncRunnable.register(configuration);
        configuration.setAsyncExecutorActivate(true);
        configuration.getAsyncExecutorConfiguration()
                     .setDefaultAsyncJobAcquireWaitTime(Duration.ofMillis(100));
        configuration.getAsyncExecutorConfiguration()
                     .setDefaultTimerJobAcquireWaitTime(Duration.ofMillis(100));
        engine = configuration.buildProcessEngine();
        deploy("two", process("two", "*:count:2", false));
        deploy("all", process("all", "*:percent:100", false));
        deploy("any", process("any", "*:count:1", false));
        deploy("reminded", process("reminded", "*:percent:100", true));
        // Entered again without a person completing a task in between.
        deploy("looping", process("looping", "*:count:1", false).replaceAll("(?s)<userTask id=\"again\">.*?</userTask>",
                "<receiveTask id=\"again\"></receiveTask>"));

        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(TENANT_ID);
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        provider = new BpmProviderFlowable(mock(IRepository.class), tenantContext, mock(FlowableArtefactsValidator.class), engine);
    }

    @AfterAll
    static void stopEngine() {
        if (engine != null) {
            engine.close();
        }
        new BeanProvider().setApplicationContext(null);
    }

    @BeforeEach
    void reset() {
        rows = Map.of();
        afterReading = () -> {
        };
        deadline = NEVER;
        ending = execution -> {
        };
        DECIDED.clear();
        REMINDED.clear();
    }

    @Test
    void enoughAnswersEndTheStep() {
        ProcessInstance instance = start("two", 1, 2, 3);
        awaitWaiting(instance, 3);

        assertTrue(answer(instance, "ann", 1));
        assertFalse(answer(instance, "ann", 1), "a second answer of the same party");
        assertFalse(answer(instance, "eve", 9), "a row the step does not ask");
        assertStatus(instance, 1, 3);
        assertTrue(DECIDED.isEmpty());

        assertTrue(answer(instance, "bob", 3));
        awaitDecided(instance, "complete/7/null/bob");
        assertEquals(0, waiting(instance));
    }

    @Test
    void rowsOfOnePartyAreOneParty() {
        rows = parties(1, "a", 2, "b", 3, "a");
        ProcessInstance instance = start("all");
        awaitWaiting(instance, 2);

        assertTrue(answer(instance, "ann", 1, 3));
        assertFalse(answer(instance, "ann", 3));
        assertStatus(instance, 1, 2);
        assertTrue(answer(instance, "bob", 2));
        awaitDecided(instance, "complete/7/null/bob");
    }

    @Test
    void noRowsPassAtOnce() {
        awaitDecided(start("all"), "exhausted/7/null/null");
    }

    @Test
    void theDeadlineEndsTheStepWithWhatHasArrived() {
        ProcessInstance none = start("two", 1, 2);
        awaitWaiting(none, 2);
        expire(none);
        awaitDecided(none, "exhausted/7/null/null");
        DECIDED.clear();

        ProcessInstance some = start("two", 1, 2, 3);
        awaitWaiting(some, 3);
        answer(some, "ann", 2);
        expire(some);
        awaitDecided(some, "exhausted/7/null/null");
        assertFalse(answer(some, "bob", 3), "after the deadline nothing is counted");
        assertEquals(1, DECIDED.size());
    }

    @Test
    void aDeadlineThatHasPassedEndsTheStepAtOnceAndSoDoNoRows() {
        deadline = Date.from(Instant.parse("2020-01-01T00:00:00Z"));

        awaitDecided(start("two", 1, 2), "exhausted/7/null/null");
        DECIDED.clear();
        awaitDecided(start("two"), "exhausted/7/null/null");
    }

    @Test
    void aDeletedRowIsNotWaitedFor() {
        ProcessInstance instance = start("all", 1, 2, 3);
        awaitWaiting(instance, 3);

        assertTrue(provider.withdrawRowFlow(instance.getId(), "quotes", 2));
        assertFalse(provider.withdrawRowFlow(instance.getId(), "quotes", 2));
        assertFalse(answer(instance, "bob", 2));
        assertStatus(instance, 0, 3);
        assertTrue(answer(instance, "ann", 1));
        assertFalse(provider.withdrawRowFlow(instance.getId(), "quotes", 1), "it has answered, and that counts");
        assertStatus(instance, 1, 3);
        assertTrue(provider.withdrawRowFlow(instance.getId(), "quotes", 3), "the last one waited for");

        awaitDecided(instance, "exhausted/7/null/null");
        assertFalse(provider.withdrawRowFlow(instance.getId(), "quotes", 3), "the step is over");
    }

    @Test
    void aPartyWithAnotherRowIsStillWaitedFor() {
        rows = parties(1, "a", 2, "b", 3, "a");
        ProcessInstance instance = start("reminded");
        await().atMost(PATIENCE)
               .until(() -> assignees(instance), List.of("call-1", "call-2")::equals);

        assertFalse(provider.withdrawRowFlow(instance.getId(), "quotes", 1));
        assertEquals(List.of("call-2"), assignees(instance), "the reminder about the deleted row ends with it");
        assertEquals(2, waiting(instance));
        assertTrue(answer(instance, "ann", 3));
        assertTrue(answer(instance, "bob", 2));
        awaitDecided(instance, "complete/7/null/bob");
    }

    @Test
    void aReminderRunsBesideTheWaitAndEndsWithTheAnswer() {
        ProcessInstance instance = start("reminded", 1, 2);
        await().atMost(PATIENCE)
               .until(() -> assignees(instance), List.of("call-1", "call-2")::equals);
        assertEquals(2, waiting(instance));

        assertTrue(answer(instance, "ann", 1));
        assertEquals(List.of("call-2"), assignees(instance));
        engine.getTaskService()
              .complete(taskOf(instance, "call-2"));
        await().atMost(PATIENCE)
               .until(() -> jobs(instance) == 0);
        assertEquals(1, waiting(instance), "a reminder that has run its course leaves the wait open");
        assertTrue(DECIDED.isEmpty());
        assertTrue(answer(instance, "bob", 2));

        awaitDecided(instance, "complete/7/null/bob");
        assertEquals(2, REMINDED.size(), "no row is reminded twice");
    }

    @Test
    void anAnswerBeforeTheStepIsCountedByIt() {
        rows = parties(1, "a", 2, "b", 3, "c");
        ProcessInstance instance = held("two");
        assertFalse(answer(instance, "ann", 2));
        release(instance);

        awaitWaiting(instance, 2);
        assertStatus(instance, 1, 3);
        assertFalse(answer(instance, "ann", 2), "it has answered already");
        assertTrue(answer(instance, "bob", 3));
        awaitDecided(instance, "complete/7/null/bob");
    }

    @Test
    void enoughAnswersBeforeTheStepPassIt() {
        rows = parties(1, "a", 2, "b");
        ProcessInstance instance = held("any");
        assertFalse(answer(instance, "ann", 2));
        release(instance);

        awaitDecided(instance, "complete/7/null/ann");
    }

    @Test
    void enteredAgainTheStepAsksEverybodyAgain() {
        ProcessInstance instance = start("any", 1, 2);
        awaitWaiting(instance, 2);
        answer(instance, "ann", 1);
        Task again = awaitDecided(instance, "complete/7/null/ann");
        assertFalse(answer(instance, "bob", 2), "too late");
        DECIDED.clear();
        engine.getTaskService()
              .complete(again.getId());

        awaitWaiting(instance, 2);
        assertStatus(instance, 0, 2);
        assertTrue(answer(instance, "bob", 2));
        awaitDecided(instance, "complete/7/null/bob");
    }

    @Test
    void anAnswerOfTheRoundThatIsOverDoesNotCountInTheNext() {
        ProcessInstance instance = start("looping", 1, 2);
        awaitWaiting(instance, 2);
        answer(instance, "ann", 1);
        await().atMost(PATIENCE)
               .until(() -> executionAt(instance, "again") != null);

        assertFalse(answer(instance, "ann", 1), "a second one");
        assertFalse(answer(instance, "bob", 2), "a late one");
        DECIDED.clear();
        engine.getRuntimeService()
              .trigger(executionAt(instance, "again"));

        awaitWaiting(instance, 2);
        assertStatus(instance, 0, 2);
        assertTrue(DECIDED.isEmpty(), DECIDED.toString());
    }

    @Test
    void anAnswerAfterAPersonHasCompletedATaskIsOneToTheNextRound() {
        ProcessInstance instance = start("any", 1, 2);
        awaitWaiting(instance, 2);
        answer(instance, "ann", 1);
        Task again = awaitDecided(instance, "complete/7/null/ann");
        DECIDED.clear();
        withoutJobs(() -> {
            engine.getTaskService()
                  .complete(again.getId());
            assertFalse(answer(instance, "bob", 2), "the step is not reached yet");
        });

        awaitDecided(instance, "complete/7/null/bob");
    }

    @Test
    void aTaskCompletedWhileTheStepWaitsDoesNotMakeALateAnswerOneToTheNextRound() {
        ProcessInstance instance = start("reminded", 1);
        await().atMost(PATIENCE)
               .until(() -> assignees(instance), List.of("call-1")::equals);
        engine.getTaskService()
              .complete(taskOf(instance, "call-1"));
        await().atMost(PATIENCE)
               .until(() -> jobs(instance) == 0);
        answer(instance, "ann", 1);
        awaitDecided(instance, "complete/7/null/ann");

        assertFalse(answer(instance, "ann", 1));
        assertFalse(engine.getRuntimeService()
                          .hasVariable(instance.getId(), EarlyMessages.variableName("quotes#")),
                "kept for the next round");
    }

    @Test
    void anEarlyAnswerIsKeptForThePartyWhateverBecomesOfItsRow() {
        rows = parties(1, "a", 2, "b");
        ProcessInstance instance = held("all");
        assertFalse(answer(instance, "ann", 1));
        // The row it was given for is deleted, and the party has another one by then.
        rows = parties(2, "b", 3, "a");
        release(instance);

        awaitWaiting(instance, 1);
        assertStatus(instance, 1, 2);
        assertTrue(answer(instance, "bob", 2));
        awaitDecided(instance, "complete/7/null/bob");
    }

    /** The rows are read, but nobody can see yet that the step waits for them. */
    @Test
    void anAnswerWhileTheRowsArePublishedIsNotLost() throws Exception {
        rows = parties(1, "a", 2, "b");
        ProcessInstance instance = held("any");

        inTheWindow(instance, () -> answer(instance, "ann", 1));

        awaitDecided(instance, "complete/7/null/ann");
    }

    @Test
    void aRowDeletedWhileTheRowsArePublishedIsNotWaitedFor() throws Exception {
        rows = parties(1, "a", 2, "b");
        ProcessInstance instance = held("two");

        inTheWindow(instance, () -> {
            rows = parties(2, "b");
            provider.withdrawRowFlow(instance.getId(), "quotes", 1);
        });

        awaitWaiting(instance, 1);
        assertFalse(answer(instance, "ann", 1));
        assertTrue(answer(instance, "bob", 2));
        awaitDecided(instance, "exhausted/7/null/bob");
    }

    /** All answer at the same moment: each counts, and the step still ends once. */
    @Test
    void answersAtTheSameMomentAllCountAndEndTheStepOnce() throws Exception {
        for (int round = 0; round < 5; round++) {
            DECIDED.clear();
            ProcessInstance instance = start("all", 1, 2, 3, 4);
            awaitWaiting(instance, 4);

            List<Runnable> answers = new ArrayList<>();
            for (int row = 1; row <= 4; row++) {
                int answering = row;
                answers.add(() -> assertTrue(answer(instance, "user" + answering, answering)));
            }
            together(answers);

            awaitTask(instance, "again");
            assertEquals(1, DECIDED.size());
            assertTrue(DECIDED.get(0)
                              .startsWith("complete/7/null/user"),
                    DECIDED.toString());
        }
    }

    /** Sixteen at once: each counts or finds the step over, and what follows runs exactly once. */
    @Test
    void manyAnswersAtTheSameMomentRunWhatFollowsOnce() throws Exception {
        List<Integer> sixteen = IntStream.rangeClosed(1, 16)
                                         .boxed()
                                         .toList();
        rows = sixteen.stream()
                      .collect(Collectors.toMap(row -> row, row -> "row " + row));
        for (Map.Entry<String, Integer> needed : Map.of("any", 1, "two", 2, "all", 16)
                                                    .entrySet()) {
            for (int round = 0; round < 5; round++) {
                DECIDED.clear();
                LEFT.set(0);
                ProcessInstance instance = start(needed.getKey());
                awaitWaiting(instance, 16);
                AtomicInteger counted = new AtomicInteger();

                together(sixteen.stream()
                                .<Runnable>map(row -> () -> {
                                    if (answer(instance, "user" + row, row)) {
                                        counted.incrementAndGet();
                                    }
                                })
                                .toList());

                awaitTask(instance, "again");
                assertEquals(needed.getValue(), counted.get(), needed.getKey());
                assertEquals(1, DECIDED.size(), DECIDED.toString());
                assertEquals(1, LEFT.get(), "the step was left by more than one answer");
            }
        }
    }

    /** Many at once for a step with as many rows as it may have: none may run out of attempts. */
    @Test
    void manyAnswersForManyRowsAllCount() throws Exception {
        rows = IntStream.rangeClosed(1, 500)
                        .boxed()
                        .collect(Collectors.toMap(row -> row, row -> "row " + row));
        ProcessInstance instance = start("all");
        awaitWaiting(instance, 500);

        together(IntStream.rangeClosed(1, 40)
                          .<Runnable>mapToObj(row -> () -> assertTrue(answer(instance, "user" + row, row)))
                          .toList());

        assertStatus(instance, 40, 500);
        provider.deleteProcess(instance.getId(), "enough");
    }

    /** Whoever comes first, the instance ends and nobody fails. */
    @Test
    void answersAndTheEndOfTheInstanceAtTheSameMoment() throws Exception {
        for (int round = 0; round < 10; round++) {
            ProcessInstance instance = start("reminded", 1, 2, 3, 4, 5, 6, 7, 8);
            await().atMost(PATIENCE)
                   .until(() -> assignees(instance).size() == 8);
            List<Runnable> actions = new ArrayList<>();
            for (int row = 1; row <= 8; row++) {
                int answering = row;
                actions.add(() -> {
                    try {
                        answer(instance, "user" + answering, answering);
                    } catch (IllegalArgumentException ended) {
                        assertTrue(ended.getMessage()
                                        .endsWith("is not running"),
                                ended.toString());
                    }
                });
            }
            actions.add(() -> provider.deleteProcess(instance.getId(), "cancelled"));

            together(actions);

            assertEquals(0, engine.getRuntimeService()
                                  .createProcessInstanceQuery()
                                  .processInstanceId(instance.getId())
                                  .count());
        }
    }

    /**
     * An answer that arrives while a job of the instance runs waits for it, and then counts - also when
     * the job takes longer than the database lets a transaction wait.
     */
    @Test
    void anAnswerWaitsForTheJobThatRuns() throws Exception {
        LEFT.set(0);
        ProcessInstance instance = start("two", 1, 2, 3);
        awaitWaiting(instance, 3);
        CompletableFuture<Boolean> second = new CompletableFuture<>();
        AtomicBoolean waited = new AtomicBoolean();
        AtomicBoolean first = new AtomicBoolean(true);
        ending = execution -> {
            if (first.getAndSet(false)) {
                second.completeAsync(() -> answer(instance, "bob", 2));
                try {
                    second.get(11, TimeUnit.SECONDS);
                } catch (TimeoutException stillWaiting) {
                    waited.set(true);
                } catch (InterruptedException | ExecutionException e) {
                    throw new IllegalStateException(e);
                }
            }
        };

        assertTrue(answer(instance, "ann", 1));

        assertTrue(second.get(PATIENCE.toSeconds(), TimeUnit.SECONDS));
        awaitDecided(instance, "complete/7/null/bob");
        assertTrue(waited.get(), "it was counted on what the job was changing");
        assertEquals(1, LEFT.get(), "the step was left by another answer than the one that decided");
    }

    /** Sixteen for a step that is not reached yet: each is kept. */
    @Test
    void manyAnswersBeforeTheStepAreAllKept() throws Exception {
        rows = IntStream.rangeClosed(1, 16)
                        .boxed()
                        .collect(Collectors.toMap(row -> row, row -> "row " + row));
        ProcessInstance instance = held("all");

        together(IntStream.rangeClosed(1, 16)
                          .<Runnable>mapToObj(row -> () -> answer(instance, "ann", row))
                          .toList());
        release(instance);

        awaitDecided(instance, "complete/7/null/ann");
    }

    /** Decided, but its instance is held before it goes on: the time that is up changes nothing. */
    @Test
    void theDeadlineOfADecidedStepIsDropped() {
        ProcessInstance instance = start("any", 1, 2);
        awaitWaiting(instance, 2);
        withoutJobs(() -> {
            assertTrue(answer(instance, "ann", 1));
            assertFalse(answer(instance, "bob", 2), "the step is over");
            assertTrue(DECIDED.isEmpty(), "what follows does not run with the answer");
            assertEquals(0, engine.getManagementService()
                                  .createTimerJobQuery()
                                  .processInstanceId(instance.getId())
                                  .count());
        });
        awaitDecided(instance, "complete/7/null/ann");
    }

    @Test
    void anAnswerAndADeletionAtTheSameMomentEndTheStepOnce() throws Exception {
        for (int round = 0; round < 5; round++) {
            DECIDED.clear();
            ProcessInstance instance = start("all", 1, 2);
            awaitWaiting(instance, 2);

            together(List.of(() -> assertTrue(answer(instance, "ann", 1)),
                    () -> assertTrue(provider.withdrawRowFlow(instance.getId(), "quotes", 2))));

            awaitTask(instance, "again");
            assertEquals(1, DECIDED.size());
            assertTrue(DECIDED.get(0)
                              .startsWith("exhausted/"));
        }
    }

    /** The last answer needed and the deadline: one of them ends the step, never both. */
    @Test
    void anAnswerAndTheDeadlineAtTheSameMomentEndTheStepOnce() throws Exception {
        for (int round = 0; round < 10; round++) {
            DECIDED.clear();
            ProcessInstance instance = start("any", 1, 2);
            awaitWaiting(instance, 2);
            boolean[] counted = new boolean[1];

            together(List.of(() -> counted[0] = answer(instance, "ann", 1), () -> {
                try {
                    expire(instance);
                } catch (RuntimeException lost) {
                    assertTrue(counted[0] || BpmProviderFlowable.isLostToConcurrentTransaction(lost), lost.toString());
                }
            }));

            awaitTask(instance, "again");
            assertEquals(List.of(counted[0] ? "complete/7/null/ann" : "exhausted/7/null/null"), DECIDED);
        }
    }

    @Test
    void aSuspendedInstanceTakesNoAnswer() {
        ProcessInstance instance = start("any", 1);
        awaitWaiting(instance, 1);
        engine.getRuntimeService()
              .suspendProcessInstanceById(instance.getId());

        assertThrows(FlowableException.class, () -> answer(instance, "ann", 1));

        engine.getRuntimeService()
              .activateProcessInstanceById(instance.getId());
        assertTrue(answer(instance, "ann", 1));
        awaitDecided(instance, "complete/7/null/ann");
    }

    /** The resume has read the jobs to bring back when the deletion adds one, and commits after it. */
    @Test
    void aRowDeletedDuringTheResumeIsNotWaitedForAfterwards() {
        ProcessInstance instance = start("all", 1);
        awaitWaiting(instance, 1);
        engine.getRuntimeService()
              .suspendProcessInstanceById(instance.getId());
        AtomicInteger resumes = new AtomicInteger();

        RowFlowsEngineTest.resumeBeside(engine, instance, resumes,
                () -> assertTrue(provider.withdrawRowFlow(instance.getId(), "quotes", 1)));

        assertEquals(2, resumes.get(), "the resume that missed the deletion is repeated");
        awaitDecided(instance, "exhausted/7/null/null");
    }

    /** The event of a deletion comes once: refused, the step would wait for the row for ever. */
    @Test
    void aRowDeletedWhileTheInstanceIsSuspendedIsNotWaitedForAfterwards() throws Exception {
        ProcessInstance instance = start("all", 1, 2);
        awaitWaiting(instance, 2);
        engine.getRuntimeService()
              .suspendProcessInstanceById(instance.getId());

        assertTrue(provider.withdrawRowFlow(instance.getId(), "quotes", 1));
        assertTrue(provider.withdrawRowFlow(instance.getId(), "quotes", 2));
        TimeUnit.MILLISECONDS.sleep(500);
        assertEquals(2, waiting(instance), "a suspended instance does not move");
        assertTrue(DECIDED.isEmpty());

        engine.getRuntimeService()
              .activateProcessInstanceById(instance.getId());
        awaitDecided(instance, "exhausted/7/null/null");
    }

    @Test
    void anInstanceThatHasEndedOrHasNoSuchStepTakesNoAnswer() {
        ProcessInstance instance = start("any", 1);
        awaitWaiting(instance, 1);
        assertFalse(provider.deliverRowAnswer(instance.getId(), "offers", "row 1", List.of(1)));
        assertFalse(provider.withdrawRowFlow(instance.getId(), "offers", 1));
        engine.getRuntimeService()
              .deleteProcessInstance(instance.getId(), "cancelled");

        assertThrows(IllegalArgumentException.class, () -> answer(instance, "ann", 1));
    }

    /** Runs the action while the transaction that has read the rows has not written them yet. */
    private static void inTheWindow(ProcessInstance instance, Runnable action) throws Exception {
        CountDownLatch read = new CountDownLatch(1);
        afterReading = () -> {
            afterReading = () -> {
            };
            read.countDown();
            try {
                TimeUnit.MILLISECONDS.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread()
                      .interrupt();
            }
        };
        release(instance);
        assertTrue(read.await(PATIENCE.toSeconds(), TimeUnit.SECONDS));
        action.run();
    }

    /** Runs the action while no job runs. */
    private static void withoutJobs(Runnable action) {
        AsyncExecutor executor = ((ProcessEngineConfigurationImpl) engine.getProcessEngineConfiguration()).getAsyncExecutor();
        executor.shutdown();
        try {
            action.run();
        } finally {
            executor.start();
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(PATIENCE.toSeconds(), TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread()
                  .interrupt();
        }
    }

    private static void together(List<Runnable> actions) throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(actions.size());
        CountDownLatch together = new CountDownLatch(1);
        try {
            List<Future<?>> done = new ArrayList<>();
            actions.forEach(action -> done.add(threads.submit(() -> {
                awaitQuietly(together);
                action.run();
            })));
            together.countDown();
            for (Future<?> each : done) {
                each.get(30, TimeUnit.SECONDS);
            }
        } finally {
            threads.shutdownNow();
        }
    }

    @SuppressWarnings("unchecked")
    private static ApplicationContext platformContext() {
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.execute(anyString(), any(CallableResultAndException.class))).thenAnswer(invocation -> {
            String previous = CURRENT_TENANT.get();
            CURRENT_TENANT.set(invocation.getArgument(0));
            try {
                return invocation.<CallableResultAndException<Object, Throwable>>getArgument(1)
                                 .call();
            } finally {
                CURRENT_TENANT.set(previous);
            }
        });
        TenantConfigurationScope configurationScope = mock(TenantConfigurationScope.class);
        when(configurationScope.executeWithTenantOverrides(any(CallableResultAndException.class))).thenAnswer(
                invocation -> invocation.<CallableResultAndException<Object, Throwable>>getArgument(0)
                                        .call());
        ApplicationContext context = mock(ApplicationContext.class);
        when(context.getBean(any(Class.class))).thenAnswer(invocation -> {
            Class<?> type = invocation.getArgument(0);
            if (type == TenantContext.class) {
                return tenantContext;
            }
            if (type == TenantConfigurationScope.class) {
                return configurationScope;
            }
            throw new NoSuchBeanDefinitionException(type);
        });
        return context;
    }

    private static Map<Integer, String> parties(Object... rowsAndParties) {
        Map<Integer, String> parties = new LinkedHashMap<>();
        for (int i = 0; i < rowsAndParties.length; i += 2) {
            parties.put((Integer) rowsAndParties[i], (String) rowsAndParties[i + 1]);
        }
        return parties;
    }

    /** Starts the process for rows of one party each. */
    private static ProcessInstance start(String key, Integer first, Integer... further) {
        Map<Integer, String> published = new LinkedHashMap<>();
        published.put(first, "row " + first);
        for (Integer row : further) {
            published.put(row, "row " + row);
        }
        rows = published;
        return start(key);
    }

    private static ProcessInstance start(String key) {
        ProcessInstance instance = held(key);
        release(instance);
        return instance;
    }

    /** Lets a held instance go on to the step. */
    private static void release(ProcessInstance instance) {
        engine.getRuntimeService()
              .trigger(engine.getRuntimeService()
                             .createExecutionQuery()
                             .processInstanceId(instance.getId())
                             .activityId("hold")
                             .singleResult()
                             .getId());
    }

    /** Starts the process and leaves it before the step. */
    private static ProcessInstance held(String key) {
        return engine.getRuntimeService()
                     .startProcessInstanceByKeyAndTenantId(key, Map.of("Id", 7), TENANT_ID);
    }

    private static boolean answer(ProcessInstance instance, String login, Integer... partyRows) {
        try (OriginatingUser.Binding user = OriginatingUser.bind(login)) {
            return provider.deliverRowAnswer(instance.getId(), "quotes", String.valueOf(rows.get(partyRows[0])), List.of(partyRows));
        }
    }

    /** Fires the deadline now. */
    private static void expire(ProcessInstance instance) {
        String timer = engine.getManagementService()
                             .createTimerJobQuery()
                             .processInstanceId(instance.getId())
                             .elementId("quotesExpire")
                             .singleResult()
                             .getId();
        engine.getManagementService()
              .moveTimerToExecutableJob(timer);
    }

    private static void awaitWaiting(ProcessInstance instance, int parties) {
        await().atMost(PATIENCE)
               .until(() -> waiting(instance) == parties);
    }

    private static String executionAt(ProcessInstance instance, String step) {
        Execution execution = engine.getRuntimeService()
                                    .createExecutionQuery()
                                    .processInstanceId(instance.getId())
                                    .activityId(step)
                                    .singleResult();
        return execution == null ? null : execution.getId();
    }

    private static long waiting(ProcessInstance instance) {
        return engine.getRuntimeService()
                     .createExecutionQuery()
                     .processInstanceId(instance.getId())
                     .activityId("quotesAnswer")
                     .count();
    }

    private static long jobs(ProcessInstance instance) {
        return engine.getManagementService()
                     .createJobQuery()
                     .processInstanceId(instance.getId())
                     .count();
    }

    private static void assertStatus(ProcessInstance instance, int answered, int asked) {
        ActivityStatusData status = provider.getProcessInstanceActiveActivityIds(instance.getId())
                                            .get("quotesAnswer");
        assertEquals(answered + " of " + asked, status.answered + " of " + status.asked);
    }

    private static Task awaitDecided(ProcessInstance instance, String decided) {
        Task again = awaitTask(instance, "again");
        assertEquals(List.of(decided), DECIDED);
        return again;
    }

    private static Task awaitTask(ProcessInstance instance, String step) {
        return await().atMost(PATIENCE)
                      .until(() -> engine.getTaskService()
                                         .createTaskQuery()
                                         .processInstanceId(instance.getId())
                                         .taskDefinitionKey(step)
                                         .singleResult(),
                              task -> task != null);
    }

    private static List<String> assignees(ProcessInstance instance) {
        List<String> assignees = new ArrayList<>(engine.getTaskService()
                                                       .createTaskQuery()
                                                       .processInstanceId(instance.getId())
                                                       .list()
                                                       .stream()
                                                       .map(Task::getAssignee)
                                                       .toList());
        Collections.sort(assignees);
        return assignees;
    }

    private static String taskOf(ProcessInstance instance, String login) {
        return engine.getTaskService()
                     .createTaskQuery()
                     .processInstanceId(instance.getId())
                     .taskAssignee(login)
                     .singleResult()
                     .getId();
    }

    private static void deploy(String key, String xml) {
        engine.getRepositoryService()
              .createDeployment()
              .tenantId(TENANT_ID)
              .addString(key + ".bpmn20.xml", xml)
              .deploy();
    }
}
