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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;

import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.components.base.callable.CallableResultAndException;
import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.spring.BeanProvider;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantConfigurationScope;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.ResilientActivityBehaviorFactory;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.ResilientClassDelegateFactory;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.PrincipalType;
import org.eclipse.dirigible.repository.api.IRepository;
import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.bpmn.parser.factory.DefaultListenerFactory;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationContext;

/**
 * A flow run once per row (issue #9891) against a REAL Flowable engine (in-memory, async executor
 * on), in the shape the intent generator emits: what one row's variables, failure, retry, error
 * route and deletion do to the others, and how the step ends.
 */
class RowFlowsEngineTest {

    private static final String TENANT_ID = "row-flows-tenant";
    private static final Duration PATIENCE = Duration.ofSeconds(20);
    private static final ThreadLocal<String> CURRENT_TENANT = new ThreadLocal<>();

    private static volatile List<Integer> rows = List.of();
    /** The rows whose work fails. */
    private static final Set<Integer> FAILING = ConcurrentHashMap.newKeySet();
    /** The rows that are deleted before their flow starts. */
    private static final Set<Integer> GONE = ConcurrentHashMap.newKeySet();
    /**
     * The preparing steps that fail: {@code rows} before the flows, {@code open} at the start of each.
     */
    private static final Set<String> UNPREPARED = ConcurrentHashMap.newKeySet();
    /** The rows worked on, each with the tenant scope its delegate ran in. */
    private static final List<String> WORKED = new CopyOnWriteArrayList<>();
    /** The result each instance went on with. */
    private static final List<String> DECIDED = new CopyOnWriteArrayList<>();

    /** The runs of the synchronous step after a task, and the point all of them reach together. */
    /** What the step that reads the rows does besides, before it commits. */
    private static volatile Runnable afterReading = () -> {
    };
    /** What the author's step does besides, by the row it works on. */
    private static volatile IntConsumer besides = row -> {
    };
    private static final AtomicInteger FOLLOWED = new AtomicInteger();
    private static volatile CountDownLatch meeting;

    private static ProcessEngine engine;
    private static BpmProviderFlowable provider;
    private static BpmService bpmService;
    private static BpmTenantSuspension suspension;

    /** Stands for the generated delegate before the step. */
    public static class PublishRows implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            requirePrepared("rows");
            RowFlows.publish(execution, "lines", rows);
            afterReading.run();
        }
    }

    private static void requirePrepared(String step) {
        if (UNPREPARED.contains(step)) {
            throw new IllegalStateException("the " + step + " cannot be read");
        }
    }

    /** Stands for the generated first delegate of a row's flow. */
    public static class EnterRow implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            requirePrepared("open");
            int row = RowFlows.rowOf(execution, "lines")
                              .intValue();
            Map<String, Object> record = new HashMap<>();
            record.put("Id", GONE.contains(row) ? null : row);
            record.put("__entityId", String.valueOf(row));
            RowFlows.enter(execution, record, List.of("note"));
        }
    }

    /** Stands for the author's work on a row. */
    public static class Work implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            int row = (Integer) execution.getVariable("Id");
            if (FAILING.contains(row)) {
                throw new IllegalStateException("row " + row + " is out of stock");
            }
            besides.accept(row);
            execution.setVariable("note", "note of " + row);
            WORKED.add(row + "@" + CURRENT_TENANT.get());
        }
    }

    /** Stands for the step after the rows. */
    public static class Decided implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            DECIDED.add(execution.getVariable("linesResult") + "/" + execution.getVariable("Id") + "/" + execution.getVariable("note"));
        }
    }

    /**
     * A synchronous step after a user task: it runs inside the completion, and goes on once all have
     * come.
     */
    public static class Follow implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            FOLLOWED.incrementAndGet();
            meeting.countDown();
            try {
                if (!meeting.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("a completion waits for another one");
                }
            } catch (InterruptedException e) {
                Thread.currentThread()
                      .interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    /**
     * A subprocess that is not run per row: two tasks side by side, each followed by a synchronous
     * step.
     */
    private static final String PLAIN_SUBPROCESS =
            """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                      <process id="subprocess" isExecutable="true">
                        <startEvent id="start"></startEvent>
                        <subProcess id="both">
                          <startEvent id="bothStart"></startEvent>
                          <parallelGateway id="fork"></parallelGateway>
                          <userTask id="one" flowable:assignee="one"></userTask>
                          <userTask id="two" flowable:assignee="two"></userTask>
                          <serviceTask id="afterOne" flowable:class="%1$s"></serviceTask>
                          <serviceTask id="afterTwo" flowable:class="%1$s"></serviceTask>
                          <parallelGateway id="join"></parallelGateway>
                          <endEvent id="bothEnd"></endEvent>
                          <sequenceFlow id="s1" sourceRef="bothStart" targetRef="fork"></sequenceFlow>
                          <sequenceFlow id="s2" sourceRef="fork" targetRef="one"></sequenceFlow>
                          <sequenceFlow id="s3" sourceRef="fork" targetRef="two"></sequenceFlow>
                          <sequenceFlow id="s4" sourceRef="one" targetRef="afterOne"></sequenceFlow>
                          <sequenceFlow id="s5" sourceRef="two" targetRef="afterTwo"></sequenceFlow>
                          <sequenceFlow id="s6" sourceRef="afterOne" targetRef="join"></sequenceFlow>
                          <sequenceFlow id="s7" sourceRef="afterTwo" targetRef="join"></sequenceFlow>
                          <sequenceFlow id="s8" sourceRef="join" targetRef="bothEnd"></sequenceFlow>
                        </subProcess>
                        <sequenceFlow id="f1" sourceRef="start" targetRef="both"></sequenceFlow>
                      </process>
                    </definitions>
                    """.formatted(
                    Follow.class.getName());

    private static String process(String key, String retry, boolean confirm, boolean onError, boolean reminder) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                  <error id="err" errorCode="INTENT_STEP_FAILED"></error>
                  <process id="%1$s" name="Lines" isExecutable="true">
                    <startEvent id="start"></startEvent>
                    <serviceTask id="linesRows" flowable:async="true" flowable:class="%2$s">
                      <extensionElements><flowable:failedJobRetryTimeCycle>R1/PT1S</flowable:failedJobRetryTimeCycle><flowable:property name="stepRequired" value="true"></flowable:property></extensionElements>
                    </serviceTask>
                    <subProcess id="lines">
                      <multiInstanceLoopCharacteristics isSequential="false" flowable:collection="${linesRows}" flowable:elementVariable="linesRow"></multiInstanceLoopCharacteristics>
                      <startEvent id="linesStart"></startEvent>
                      <serviceTask id="linesOpen" flowable:async="true" flowable:class="%3$s">
                      <extensionElements><flowable:failedJobRetryTimeCycle>R1/PT1S</flowable:failedJobRetryTimeCycle><flowable:property name="stepRequired" value="true"></flowable:property></extensionElements>
                      </serviceTask>
                      <exclusiveGateway id="linesFound" default="g2"></exclusiveGateway>
                      <serviceTask id="reserve" flowable:async="true" flowable:class="%4$s">
                        <extensionElements>%6$s</extensionElements>
                      </serviceTask>
                      %8$s
                      <userTask id="ask" flowable:assignee="ask-${Id}">
                        <extensionElements>
                          <flowable:property name="taskActions" value="again"></flowable:property>
                          <flowable:property name="taskWrites" value="Quantity"></flowable:property>
                        </extensionElements>
                      </userTask>
                      <exclusiveGateway id="confirmed" default="c2"></exclusiveGateway>
                      <userTask id="confirm" flowable:assignee="confirm-${Id}">
                        <extensionElements>
                          <flowable:property name="taskActions" value="ok"></flowable:property>
                          <flowable:property name="taskWrites" value=""></flowable:property>
                          <flowable:property name="taskSeparateFrom" value="ask,confirm"></flowable:property>
                        </extensionElements>
                      </userTask>
                      %9$s
                      <serviceTask id="linesDone" flowable:async="true" flowable:expression="${RowFlows.completed(execution, 'lines')}"></serviceTask>
                      <endEvent id="linesEnd"%10$s></endEvent>
                      <sequenceFlow id="r1" sourceRef="linesStart" targetRef="linesOpen"></sequenceFlow>
                      <sequenceFlow id="r2" sourceRef="linesOpen" targetRef="linesFound"></sequenceFlow>
                      <sequenceFlow id="g1" sourceRef="linesFound" targetRef="linesEnd"><conditionExpression><![CDATA[${Id == null}]]></conditionExpression></sequenceFlow>
                      <sequenceFlow id="g2" sourceRef="linesFound" targetRef="reserve"></sequenceFlow>
                      <sequenceFlow id="r3" sourceRef="reserve" targetRef="confirmed"></sequenceFlow>
                      <sequenceFlow id="r4" sourceRef="ask" targetRef="reserve"></sequenceFlow>
                      <sequenceFlow id="c1" sourceRef="confirmed" targetRef="confirm"><conditionExpression><![CDATA[${%7$s}]]></conditionExpression></sequenceFlow>
                      <sequenceFlow id="c2" sourceRef="confirmed" targetRef="linesDone"></sequenceFlow>
                      <sequenceFlow id="c3" sourceRef="confirm" targetRef="linesDone"></sequenceFlow>
                      <sequenceFlow id="c4" sourceRef="linesDone" targetRef="linesEnd"></sequenceFlow>
                    </subProcess>
                    <serviceTask id="decided" flowable:async="true" flowable:class="%5$s"></serviceTask>
                    <userTask id="activate" name="Activate">
                      <extensionElements>
                        <flowable:property name="taskSeparateFrom" value="confirm,remind"></flowable:property>
                      </extensionElements>
                    </userTask>
                    <endEvent id="end"></endEvent>
                    <sequenceFlow id="f1" sourceRef="start" targetRef="linesRows"></sequenceFlow>
                    <sequenceFlow id="f2" sourceRef="linesRows" targetRef="lines"></sequenceFlow>
                    <sequenceFlow id="f3" sourceRef="lines" targetRef="decided"></sequenceFlow>
                    <sequenceFlow id="f4" sourceRef="decided" targetRef="activate"></sequenceFlow>
                    <sequenceFlow id="f5" sourceRef="activate" targetRef="end"></sequenceFlow>
                  </process>
                </definitions>
                """.formatted(
                key, PublishRows.class.getName(), EnterRow.class.getName(), Work.class.getName(), Decided.class.getName(),
                "<flowable:failedJobRetryTimeCycle>" + retry + "</flowable:failedJobRetryTimeCycle>", confirm,
                onError ? """
                        <boundaryEvent id="reserveFailed" attachedToRef="reserve" cancelActivity="true"><errorEventDefinition errorRef="err"></errorEventDefinition></boundaryEvent>
                        <sequenceFlow id="b1" sourceRef="reserveFailed" targetRef="ask"></sequenceFlow>
                        """
                        : "",
                reminder ? """
                        <boundaryEvent id="confirmLate" attachedToRef="confirm" cancelActivity="false"><timerEventDefinition><timeDuration>PT0.1S</timeDuration></timerEventDefinition></boundaryEvent>
                        <userTask id="remind" flowable:assignee="remind-${Id}"></userTask>
                        <sequenceFlow id="t1" sourceRef="confirmLate" targetRef="remind"></sequenceFlow>
                        <sequenceFlow id="t2" sourceRef="remind" targetRef="linesEnd"></sequenceFlow>
                        """
                        : "",
                reminder ? " flowable:async=\"true\"" : "");
    }

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void startEngine() {
        new BeanProvider().setApplicationContext(platformContext());
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:row-flows-test;DB_CLOSE_DELAY=1000;LOCK_TIMEOUT=10000");
        configuration.setJdbcMaxActiveConnections(60);
        configuration.setCustomPreVariableTypes(List.of(new SimpleCollectionVariableType()));
        configuration.setCustomJobHandlers(List.of(new RowWithdrawalJobHandler()));
        configuration.setBeans(Map.of(RowFlows.BEAN_NAME, new RowFlows()));
        ResilientClassDelegateFactory classDelegateFactory = new ResilientClassDelegateFactory();
        configuration.setActivityBehaviorFactory(new ResilientActivityBehaviorFactory(classDelegateFactory));
        configuration.setListenerFactory(new DefaultListenerFactory(classDelegateFactory));
        TaskCompletionLock.register(configuration);
        InstanceReleasingAsyncRunnable.register(configuration);
        TaskRowsAnswers.register(configuration);
        configuration.setAsyncExecutorActivate(true);
        configuration.getAsyncExecutorConfiguration()
                     .setDefaultAsyncJobAcquireWaitTime(Duration.ofMillis(100));
        configuration.getAsyncExecutorConfiguration()
                     .setDefaultTimerJobAcquireWaitTime(Duration.ofMillis(100));
        engine = configuration.buildProcessEngine();
        deploy("plain", process("plain", "R1/PT1S", false, false, false));
        deploy("routed", process("routed", "R2/PT1S", false, true, false));
        deploy("reminded", process("reminded", "R1/PT1S", true, false, true));
        deploy("perPerson", process("perPerson", "R1/PT1S", true, false, false));

        deploy("followed",
                process("followed", "R1/PT1S", true, false, false).replace(
                        "<sequenceFlow id=\"c3\" sourceRef=\"confirm\" targetRef=\"linesDone\"></sequenceFlow>",
                        "<serviceTask id=\"follow\" flowable:class=\"" + Follow.class.getName() + "\"></serviceTask>"
                                + "<sequenceFlow id=\"c3\" sourceRef=\"confirm\" targetRef=\"follow\"></sequenceFlow>"
                                + "<sequenceFlow id=\"c5\" sourceRef=\"follow\" targetRef=\"linesDone\"></sequenceFlow>"));
        deploy("subprocess", PLAIN_SUBPROCESS);
        deploy("patient", process("patient", "R3/PT1H", false, false, false));
        deploy("timed", process("timed", "R1/PT1S", true, false, true).replace("PT0.1S", "PT1H"));
        deploy("again", process("again", "R1/PT1S", true, false, false).replace("sourceRef=\"activate\" targetRef=\"end\"",
                "sourceRef=\"activate\" targetRef=\"linesRows\""));

        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(TENANT_ID);
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        provider = new BpmProviderFlowable(mock(IRepository.class), tenantContext, mock(FlowableArtefactsValidator.class), engine);
        suspension = new BpmTenantSuspension(engine, BpmTenantSuspensionTest.suspendedTenants(), List.of());
        bpmService = new BpmService(mock(ObjectProvider.class), provider, mock(ObjectProvider.class));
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
        FAILING.clear();
        GONE.clear();
        UNPREPARED.clear();
        WORKED.clear();
        DECIDED.clear();
        FOLLOWED.set(0);
        besides = row -> {
        };
        afterReading = () -> {
        };
    }

    @Test
    void everyRowRunsItsOwnFlowInTheTenantAndLeavesTheDocumentsVariablesAlone() {
        ProcessInstance instance = start("plain", 1, 2, 3, 4, 5);

        awaitTask(instance, "activate");
        List<String> worked = new ArrayList<>(WORKED);
        Collections.sort(worked);
        assertEquals(List.of("1@" + TENANT_ID, "2@" + TENANT_ID, "3@" + TENANT_ID, "4@" + TENANT_ID, "5@" + TENANT_ID), worked);
        assertEquals(List.of("complete/7/null"), DECIDED, "the document's key is untouched and no row's note reached it");
    }

    @Test
    void noRowsPassAtOnce() {
        ProcessInstance instance = start("plain");

        awaitTask(instance, "activate");
        assertEquals(List.of("exhausted/7/null"), DECIDED);
        assertTrue(WORKED.isEmpty());
    }

    @Test
    void aFailedRowIsOneFailedJobAndHoldsUpNobodyElse() {
        FAILING.add(2);
        ProcessInstance instance = start("plain", 1, 2, 3);

        Job failed = await().atMost(PATIENCE)
                            .until(() -> deadLetter(instance), jobs -> jobs.size() == 1)
                            .get(0);
        await().atMost(PATIENCE)
               .until(() -> WORKED.size() == 2);
        assertEquals("reserve", failed.getElementId());
        assertTrue(DECIDED.isEmpty(), "the step waits for its failed row");

        FAILING.clear();
        engine.getManagementService()
              .moveDeadLetterJobToExecutableJob(failed.getId(), 1);

        awaitTask(instance, "activate");
        assertEquals(3, WORKED.size());
        assertEquals(List.of("complete/7/null"), DECIDED);
    }

    @Test
    void retriedThenAskedAndBack() {
        FAILING.addAll(List.of(2, 3));
        ProcessInstance instance = start("routed", 1, 2, 3);

        await().atMost(PATIENCE)
               .until(() -> tasks(instance), tasks -> tasks.size() == 2);
        assertEquals(List.of("ask-2", "ask-3"), assignees(instance));
        assertEquals("row 2 is out of stock", engine.getTaskService()
                                                    .getVariable(taskOf(instance, "ask-2"), "__errorMessage"));
        assertEquals("row 3 is out of stock", engine.getTaskService()
                                                    .getVariable(taskOf(instance, "ask-3"), "__errorMessage"));
        FAILING.remove(2);
        complete(taskOf(instance, "ask-2"), "ann", Map.of("action", "again", "Quantity", 5));
        await().atMost(PATIENCE)
               .until(() -> WORKED.size() == 2);
        assertNull(engine.getTaskService()
                         .getVariable(taskOf(instance, "ask-3"), "Quantity"),
                "one row's answer is not the other's");
        assertFalse(engine.getRuntimeService()
                          .hasVariable(instance.getId(), "action"));
        FAILING.clear();
        complete(taskOf(instance, "ask-3"), "ann", Map.of("action", "again"));

        awaitTask(instance, "activate");
        assertTrue(deadLetter(instance).isEmpty());
        assertEquals(List.of("complete/7/null"), DECIDED);
    }

    @Test
    void aDeletedRowEndsItsFlowWhereverItStands() {
        FAILING.addAll(List.of(2, 3));
        ProcessInstance instance = start("routed", 1, 2, 3);
        await().atMost(PATIENCE)
               .until(() -> tasks(instance), tasks -> tasks.size() == 2);

        assertTrue(provider.withdrawRowFlow(instance.getId(), "lines", 2));
        await().atMost(PATIENCE)
               .until(() -> assignees(instance), List.of("ask-3")::equals);
        assertFalse(provider.withdrawRowFlow(instance.getId(), "lines", 9), "a row added later has no flow");
        assertTrue(provider.withdrawRowFlow(instance.getId(), "lines", 3));

        awaitTask(instance, "activate");
        assertFalse(provider.withdrawRowFlow(instance.getId(), "lines", 3), "the step is over");
        assertEquals(List.of("complete/7/null"), DECIDED, "the first row went through");
    }

    /** The row's flow is over, so its deletion is no second end: the other row is still worked on. */
    @Test
    void aRowDeletedAfterItsFlowEndedChangesNothing() {
        ProcessInstance instance = start("perPerson", 1, 2);
        await().atMost(PATIENCE)
               .until(() -> tasks(instance), tasks -> tasks.size() == 2);
        complete(taskOf(instance, "confirm-1"), "ann", Map.of("action", "ok"));
        await().atMost(PATIENCE)
               .until(() -> engine.getHistoryService()
                                  .createHistoricActivityInstanceQuery()
                                  .processInstanceId(instance.getId())
                                  .activityId("linesDone")
                                  .finished()
                                  .count() == 1);

        provider.withdrawRowFlow(instance.getId(), "lines", 1);
        await().atMost(PATIENCE)
               .until(() -> engine.getManagementService()
                                  .createJobQuery()
                                  .processInstanceId(instance.getId())
                                  .count() == 0);

        assertEquals(List.of("confirm-2"), assignees(instance));
        complete(taskOf(instance, "confirm-2"), "bob", Map.of("action", "ok"));
        awaitTask(instance, "activate");
        assertEquals(List.of("complete/7/null"), DECIDED);
    }

    @Test
    void aDeletedRowWithAFailedJobEndsToo() {
        FAILING.add(1);
        ProcessInstance instance = start("plain", 1);
        await().atMost(PATIENCE)
               .until(() -> deadLetter(instance), jobs -> jobs.size() == 1);

        assertTrue(provider.withdrawRowFlow(instance.getId(), "lines", 1));

        awaitTask(instance, "activate");
        assertTrue(deadLetter(instance).isEmpty());
        assertEquals(List.of("exhausted/7/null"), DECIDED);
    }

    @Test
    void aRowDeletedWhileTheInstanceIsSuspendedEndsAfterTheResume() {
        ProcessInstance instance = start("perPerson", 1, 2);
        awaitQuiet(instance, () -> tasks(instance).size() == 2);

        withdrawSuspended(instance, 1);

        await().atMost(PATIENCE)
               .until(() -> assignees(instance), List.of("confirm-2")::equals);
        complete(taskOf(instance, "confirm-2"), "bob", Map.of("action", "ok"));
        awaitTask(instance, "activate");
        assertEquals(List.of("complete/7/null"), DECIDED);
    }

    @Test
    void everyRowDeletedWhileTheInstanceIsSuspendedEndsTheStepAfterTheResume() {
        ProcessInstance instance = start("perPerson", 1, 2);
        awaitQuiet(instance, () -> tasks(instance).size() == 2);

        withdrawSuspended(instance, 1, 2);

        awaitExhausted(instance);
    }

    @Test
    void aSuspendedRowWithAFailedJobEndsAfterTheResume() {
        FAILING.add(1);
        ProcessInstance instance = start("plain", 1);
        awaitQuiet(instance, () -> deadLetter(instance).size() == 1);

        withdrawSuspended(instance, 1);

        awaitExhausted(instance);
        assertTrue(deadLetter(instance).isEmpty());
    }

    @Test
    void aSuspendedRowWaitingForItsRetryEndsAfterTheResume() {
        FAILING.add(1);
        ProcessInstance instance = start("patient", 1);
        awaitQuiet(instance, () -> timers(instance) == 1);

        withdrawSuspended(instance, 1);

        awaitExhausted(instance);
        assertEquals(0, timers(instance));
    }

    @Test
    void aSuspendedRowWithARunningTimeoutEndsAfterTheResume() {
        ProcessInstance instance = start("timed", 1);
        awaitQuiet(instance, () -> tasks(instance).size() == 1 && timers(instance) == 1);

        withdrawSuspended(instance, 1);

        awaitExhausted(instance);
        assertEquals(0, timers(instance));
    }

    @Test
    void aRowDeletedAfterItsFlowEndedChangesNothingInASuspendedInstanceEither() {
        ProcessInstance instance = start("perPerson", 1, 2);
        awaitQuiet(instance, () -> tasks(instance).size() == 2);
        complete(taskOf(instance, "confirm-1"), "ann", Map.of("action", "ok"));
        awaitQuiet(instance, () -> tasks(instance).size() == 1);

        withdrawSuspended(instance, 1);

        awaitQuiet(instance, () -> suspendedJobs(instance) == 0);
        assertEquals(List.of("confirm-2"), assignees(instance));
        assertTrue(DECIDED.isEmpty());
        complete(taskOf(instance, "confirm-2"), "bob", Map.of("action", "ok"));
        awaitTask(instance, "activate");
        assertEquals(List.of("complete/7/null"), DECIDED);
    }

    /** The suspension has set the instance's jobs aside already, but nobody sees that yet. */
    @Test
    void aDeletionDuringTheSuspensionWaitsForIt() throws Exception {
        ProcessInstance instance = start("perPerson", 1);
        awaitQuiet(instance, () -> tasks(instance).size() == 1);
        CompletableFuture<Boolean> withdrawn = new CompletableFuture<>();

        engine.getManagementService()
              .executeCommand(commandContext -> {
                  ProcessInstanceRows.hold(commandContext, instance.getId());
                  engine.getRuntimeService()
                        .suspendProcessInstanceById(instance.getId());
                  withdrawn.completeAsync(() -> provider.withdrawRowFlow(instance.getId(), "lines", 1));
                  try {
                      withdrawn.get(500, TimeUnit.MILLISECONDS);
                  } catch (TimeoutException waits) {
                      return null;
                  } catch (InterruptedException | ExecutionException e) {
                      throw new IllegalStateException(e);
                  }
                  return null;
              });

        assertTrue(withdrawn.get(PATIENCE.toSeconds(), TimeUnit.SECONDS));
        assertEquals(1, suspendedJobs(instance));
        assertEquals(List.of("confirm-1"), assignees(instance));
        suspension.resume(TENANT_ID);
        awaitExhausted(instance);
    }

    /** The resume has read the jobs to bring back when the deletion adds one, and commits after it. */
    @Test
    void aDeletionDuringTheResumeIsNotLeftBehind() {
        ProcessInstance instance = start("perPerson", 1, 2);
        awaitQuiet(instance, () -> tasks(instance).size() == 2);
        suspension.suspend(TENANT_ID);
        AtomicInteger resumes = new AtomicInteger();

        resumeBeside(engine, instance, resumes, () -> assertTrue(provider.withdrawRowFlow(instance.getId(), "lines", 1)));

        assertEquals(2, resumes.get(), "the resume that missed the deletion is repeated");
        assertEquals(0, suspendedJobs(instance));
        await().atMost(PATIENCE)
               .until(() -> assignees(instance), List.of("confirm-2")::equals);
    }

    /**
     * Resumes the tenant; the first attempt for the instance reads all it needs, and commits after the
     * action has.
     */
    static void resumeBeside(ProcessEngine engine, ProcessInstance instance, AtomicInteger resumes, Runnable action) {
        RuntimeService runtime = mock(RuntimeService.class, delegatesTo(engine.getRuntimeService()));
        doAnswer(call -> engine.getManagementService()
                               .executeCommand(commandContext -> {
                                   engine.getRuntimeService()
                                         .activateProcessInstanceById(call.getArgument(0));
                                   if (instance.getId()
                                               .equals(call.getArgument(0))
                                           && resumes.incrementAndGet() == 1) {
                                       CompletableFuture.runAsync(action)
                                                        .orTimeout(PATIENCE.toSeconds(), TimeUnit.SECONDS)
                                                        .join();
                                   }
                                   return null;
                               })).when(runtime)
                                  .activateProcessInstanceById(anyString());
        ProcessEngine paused = mock(ProcessEngine.class, delegatesTo(engine));
        when(paused.getRuntimeService()).thenReturn(runtime);
        new BpmTenantSuspension(paused, BpmTenantSuspensionTest.suspendedTenants(), List.of()).resume(instance.getTenantId());
    }

    /** Two deletions beside a resume, in whatever order they come. */
    @Test
    void aResumeAndDeletionsAtTheSameMoment() throws Exception {
        for (int round = 0; round < 40; round++) {
            DECIDED.clear();
            ProcessInstance instance = start("perPerson", 1, 2);
            awaitQuiet(instance, () -> tasks(instance).size() == 2);
            suspension.suspend(TENANT_ID);
            ExecutorService threads = Executors.newFixedThreadPool(3);
            try {
                List<Callable<Object>> actions = List.of(() -> {
                    suspension.resume(TENANT_ID);
                    return null;
                }, () -> provider.withdrawRowFlow(instance.getId(), "lines", 1),
                        () -> provider.withdrawRowFlow(instance.getId(), "lines", 2));
                for (Future<Object> action : threads.invokeAll(actions)) {
                    action.get();
                }
            } finally {
                threads.shutdownNow();
            }
            awaitExhausted(instance);
            assertEquals(0, suspendedJobs(instance));
        }
    }

    /**
     * Neither a row added later nor one of a step that is over keeps the listener's other deletions.
     */
    @Test
    void aDeletionOfARowWithoutAFlowDoesNotWaitForTheStepThatRuns() throws Exception {
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        besides = row -> {
            running.countDown();
            awaitLatch(release);
        };
        ProcessInstance instance = start("perPerson", 1);
        awaitLatch(running);
        try {
            assertFalse(CompletableFuture.supplyAsync(() -> provider.withdrawRowFlow(instance.getId(), "lines", 99))
                                         .get(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
        await().atMost(PATIENCE)
               .until(() -> assignees(instance), List.of("confirm-1")::equals);
    }

    /**
     * Its flow is not to be seen yet, so nothing is withdrawn; the flow's first step passes the row.
     */
    @Test
    void aRowDeletedWhileTheRowsAreReadIsPassedOver() throws Exception {
        CountDownLatch read = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        afterReading = () -> {
            read.countDown();
            awaitLatch(release);
        };
        ProcessInstance instance = start("perPerson", 1, 2);
        awaitLatch(read);
        try {
            GONE.add(1);
            assertFalse(CompletableFuture.supplyAsync(() -> provider.withdrawRowFlow(instance.getId(), "lines", 1))
                                         .get(5, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
        awaitQuiet(instance, () -> assignees(instance).equals(List.of("confirm-2")));
        complete(taskOf(instance, "confirm-2"), "bob", Map.of("action", "ok"));
        awaitTask(instance, "activate");
        assertEquals(List.of("complete/7/null"), DECIDED);
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            assertTrue(latch.await(PATIENCE.toSeconds(), TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Whoever comes first: nothing moves while the instance is suspended, and the row ends. */
    @Test
    void aSuspensionAndADeletionAtTheSameMoment() throws Exception {
        for (int round = 0; round < 30; round++) {
            DECIDED.clear();
            ProcessInstance instance = start("perPerson", 1);
            awaitQuiet(instance, () -> tasks(instance).size() == 1);
            ExecutorService thread = Executors.newSingleThreadExecutor();
            try {
                CountDownLatch together = new CountDownLatch(1);
                Future<Boolean> withdrawn = thread.submit(() -> {
                    together.await();
                    return provider.withdrawRowFlow(instance.getId(), "lines", 1);
                });
                together.countDown();
                TimeUnit.MILLISECONDS.sleep(round % 6);
                suspension.suspend(TENANT_ID);
                assertTrue(withdrawn.get(PATIENCE.toSeconds(), TimeUnit.SECONDS));
            } finally {
                thread.shutdownNow();
            }
            List<String> stands = assignees(instance);
            assertEquals(0, engine.getManagementService()
                                  .createJobQuery()
                                  .processInstanceId(instance.getId())
                                  .count(),
                    "a job that would run in a suspended instance");
            TimeUnit.MILLISECONDS.sleep(150);
            assertEquals(stands, assignees(instance));

            suspension.resume(TENANT_ID);
            awaitExhausted(instance);
        }
    }

    /**
     * The deletion event comes once, so it outlasts a step that holds the instance for longer than the
     * database lets it wait.
     */
    @Test
    void aDeletionWaitsForTheStepThatRuns() throws Exception {
        CompletableFuture<Boolean> withdrawn = new CompletableFuture<>();
        AtomicReference<String> instanceId = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean waited = new AtomicBoolean();
        besides = row -> {
            if (row == 1) {
                try {
                    started.await();
                    withdrawn.completeAsync(() -> provider.withdrawRowFlow(instanceId.get(), "lines", 2));
                    withdrawn.get(11, TimeUnit.SECONDS);
                } catch (TimeoutException stillWaiting) {
                    waited.set(true);
                } catch (InterruptedException | ExecutionException e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        ProcessInstance instance = start("perPerson", 1, 2);
        instanceId.set(instance.getId());
        started.countDown();

        assertTrue(withdrawn.get(30, TimeUnit.SECONDS));
        await().atMost(PATIENCE)
               .until(() -> assignees(instance), List.of("confirm-1")::equals);
        assertTrue(waited.get(), "it was decided on what the step was changing");
    }

    /** The step has the instance already, so what it deletes does not wait for it. */
    @Test
    void aRowDeletedByAStepOfTheInstance() {
        AtomicReference<String> instanceId = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);
        besides = row -> {
            if (row == 1) {
                try {
                    started.await();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                provider.withdrawRowFlow(instanceId.get(), "lines", 1);
                provider.withdrawRowFlow(instanceId.get(), "lines", 2);
            }
        };
        ProcessInstance instance = start("perPerson", 1, 2);
        instanceId.set(instance.getId());
        started.countDown();

        awaitExhausted(instance);
    }

    /** Deletions beside completions, the instance's end among them: nothing is lost, nobody fails. */
    @Test
    void deletionsBesideCompletionsAndTheEndOfTheInstance() throws Exception {
        for (int round = 0; round < 20; round++) {
            DECIDED.clear();
            boolean ends = round % 2 == 0;
            ProcessInstance instance = start("perPerson", 1, 2, 3, 4, 5, 6);
            awaitQuiet(instance, () -> tasks(instance).size() == 6);
            List<Callable<Object>> actions = new ArrayList<>();
            for (int row = 1; row <= 6; row++) {
                int moved = row;
                String task = taskOf(instance, "confirm-" + row);
                actions.add(row <= 3 ? () -> provider.withdrawRowFlow(instance.getId(), "lines", moved) : () -> {
                    if (!ends) {
                        complete(task, "user" + moved, Map.of("action", "ok"));
                    }
                    return null;
                });
            }
            if (ends) {
                actions.add(() -> {
                    provider.deleteProcess(instance.getId(), "cancelled");
                    return null;
                });
            }
            ExecutorService threads = Executors.newFixedThreadPool(actions.size());
            try {
                for (Future<Object> action : threads.invokeAll(actions)) {
                    action.get();
                }
            } finally {
                threads.shutdownNow();
            }
            if (ends) {
                assertEquals(0, engine.getRuntimeService()
                                      .createProcessInstanceQuery()
                                      .processInstanceId(instance.getId())
                                      .count());
            } else {
                awaitTask(instance, "activate");
                assertEquals(1, DECIDED.size());
            }
        }
    }

    /**
     * Withdraws the rows while the instance is suspended, and resumes it: nothing moves before that.
     */
    private static void withdrawSuspended(ProcessInstance instance, int... withdrawn) {
        suspension.suspend(TENANT_ID);
        assertTrue(engine.getRuntimeService()
                         .createProcessInstanceQuery()
                         .processInstanceId(instance.getId())
                         .singleResult()
                         .isSuspended());
        List<String> stands = assignees(instance);
        for (int row : withdrawn) {
            assertTrue(provider.withdrawRowFlow(instance.getId(), "lines", row));
        }
        await().during(Duration.ofMillis(500))
               .atMost(PATIENCE)
               .until(() -> stands.equals(assignees(instance)) && DECIDED.isEmpty());
        suspension.resume(TENANT_ID);
    }

    private static void awaitExhausted(ProcessInstance instance) {
        awaitTask(instance, "activate");
        assertEquals(List.of("exhausted/7/null"), DECIDED);
    }

    /** Waits for the instance to stand so, with no job of it left to run. */
    private static void awaitQuiet(ProcessInstance instance, BooleanSupplier stands) {
        await().atMost(PATIENCE)
               .until(() -> stands.getAsBoolean() && engine.getManagementService()
                                                           .createJobQuery()
                                                           .processInstanceId(instance.getId())
                                                           .count() == 0);
    }

    private static long timers(ProcessInstance instance) {
        return engine.getManagementService()
                     .createTimerJobQuery()
                     .processInstanceId(instance.getId())
                     .count();
    }

    private static long suspendedJobs(ProcessInstance instance) {
        return engine.getManagementService()
                     .createSuspendedJobQuery()
                     .processInstanceId(instance.getId())
                     .count();
    }

    @Test
    void aRowGoneBeforeItsFlowStartsIsPassedOver() {
        GONE.addAll(List.of(1, 2));
        ProcessInstance instance = start("plain", 1, 2);

        awaitTask(instance, "activate");
        assertTrue(WORKED.isEmpty());
        assertEquals(List.of("exhausted/7/null"), DECIDED);
    }

    /** The Inbox names a row's task by the row, from the variables it lists the task with. */
    @Test
    void theInboxListsARowsTaskWithTheRowsLocators() {
        ProcessInstance instance = start("perPerson", 1, 2);
        await().atMost(PATIENCE)
               .until(() -> tasks(instance), tasks -> tasks.size() == 2);

        for (int row = 1; row <= 2; row++) {
            try (MockedStatic<UserFacade> user = mockStatic(UserFacade.class)) {
                user.when(UserFacade::getUserRoles)
                    .thenReturn(List.of("clerk"));
                user.when(UserFacade::getName)
                    .thenReturn("confirm-" + row);
                List<Task> page = provider.getTaskService()
                                          .findTasksWithProcessVariables(PrincipalType.ASSIGNEE, 0, 10);
                List<Task> ofInstance = provider.getTaskService()
                                                .findTasksWithProcessVariables(instance.getId(), PrincipalType.ASSIGNEE);
                for (List<Task> listing : List.of(page, ofInstance)) {
                    Map<String, Object> variables = listing.stream()
                                                           .filter(task -> instance.getId()
                                                                                   .equals(task.getProcessInstanceId()))
                                                           .findFirst()
                                                           .orElseThrow()
                                                           .getProcessVariables();
                    assertEquals(String.valueOf(row), variables.get("__entityId"));
                    assertEquals(List.of("1", "2"), variables.get("linesRows"), "what the row does not name itself stays the document's");
                }
            }
        }
    }

    @Test
    void separationIsPerRowInsideAndOverAllRowsAfter() {
        ProcessInstance instance = start("perPerson", 1, 2);
        await().atMost(PATIENCE)
               .until(() -> tasks(instance), tasks -> tasks.size() == 2);
        complete(taskOf(instance, "confirm-1"), "ann", Map.of("action", "ok"));
        assertTrue(provider.getSeparation(taskOf(instance, "confirm-2"), "ann")
                           .isEmpty(),
                "answering one row does not keep a person off another");
        complete(taskOf(instance, "confirm-2"), "bob", Map.of("action", "ok"));

        String activate = awaitTask(instance, "activate").getId();
        assertTrue(provider.getSeparation(activate, "ann")
                           .isPresent());
        assertTrue(provider.getSeparation(activate, "bob")
                           .isPresent());
        assertTrue(provider.getSeparation(activate, "cid")
                           .isEmpty());
    }

    /**
     * The step reached again asks about the rows anew: those who answered the first time count no more.
     */
    @Test
    void whoAnsweredBeforeTheStepWasReachedAgainIsFree() {
        ProcessInstance instance = start("again", 1);
        complete(awaitTask(instance, "confirm").getId(), "ann", Map.of("action", "ok"));
        complete(awaitTask(instance, "activate").getId(), "bob", Map.of("action", "ok"));
        complete(awaitTask(instance, "confirm").getId(), "eve", Map.of("action", "ok"));

        String activate = awaitTask(instance, "activate").getId();

        assertTrue(provider.getSeparation(activate, "eve")
                           .isPresent());
        assertTrue(provider.getSeparation(activate, "ann")
                           .isEmpty());
    }

    /** A system step may complete a task that names nobody: there is nobody to keep apart. */
    @Test
    void aTaskCompletedByNobodyIsSeparatedFromNobody() {
        ProcessInstance instance = start("perPerson", 1);
        await().atMost(PATIENCE)
               .until(() -> tasks(instance), tasks -> tasks.size() == 1);
        String confirm = taskOf(instance, "confirm-1");
        engine.getTaskService()
              .unclaim(confirm);
        bpmService.completeTask(confirm, Map.of("action", "ok"));

        assertTrue(provider.getSeparation(awaitTask(instance, "activate").getId(), "ann")
                           .isEmpty());
    }

    /** The user who acted last is the document's when a row starts, and from then on the row's own. */
    @Test
    void aRowStartsWithTheLastUserOfTheDocumentAndKeepsItsOwn() {
        rows = List.of(1, 2);
        ProcessInstance instance = engine.getRuntimeService()
                                         .startProcessInstanceByKeyAndTenantId("perPerson",
                                                 Map.of("Id", 7, BpmProviderFlowable.LAST_COMPLETED_BY, "sam"), TENANT_ID);
        await().atMost(PATIENCE)
               .until(() -> tasks(instance), tasks -> tasks.size() == 2);
        assertEquals("sam", lastUser(taskOf(instance, "confirm-2")));

        complete(taskOf(instance, "confirm-1"), "ann", Map.of("action", "ok"));

        assertEquals("sam", lastUser(taskOf(instance, "confirm-2")), "one row's user is not the other's");
        assertEquals("sam", engine.getRuntimeService()
                                  .getVariable(instance.getId(), BpmProviderFlowable.LAST_COMPLETED_BY),
                "nor the document's");
    }

    /** The chain of a timeout may end last, and past the end every row's own way goes through. */
    @Test
    void whoAnsweredBesideTheRowsOwnWayIsKeptApartToo() {
        ProcessInstance instance = start("reminded", 1);
        await().atMost(PATIENCE)
               .until(() -> assignees(instance), List.of("confirm-1", "remind-1")::equals);
        complete(taskOf(instance, "confirm-1"), "ann", Map.of("action", "ok"));
        complete(taskOf(instance, "remind-1"), "bob", Map.of());

        String activate = awaitTask(instance, "activate").getId();
        assertTrue(provider.getSeparation(activate, "ann")
                           .isPresent());
        assertTrue(provider.getSeparation(activate, "bob")
                           .isPresent());
    }

    @Test
    void whoAnsweredForARowDeletedAfterwardsIsKeptApartToo() {
        ProcessInstance instance = start("reminded", 1, 2);
        await().atMost(PATIENCE)
               .until(() -> tasks(instance), tasks -> tasks.size() == 4);
        complete(taskOf(instance, "remind-1"), "ann", Map.of());
        assertTrue(provider.withdrawRowFlow(instance.getId(), "lines", 1));
        complete(taskOf(instance, "confirm-2"), "bob", Map.of("action", "ok"));
        complete(taskOf(instance, "remind-2"), "bob", Map.of());

        String activate = awaitTask(instance, "activate").getId();
        assertTrue(provider.getSeparation(activate, "ann")
                           .isPresent());
    }

    /** What is left of every row is the chain of its timeout, and those end at the same moment. */
    @Test
    void timeoutChainsEndingTogetherEndTheStepOnce() throws Exception {
        for (int round = 0; round < 5; round++) {
            DECIDED.clear();
            ProcessInstance instance = start("reminded", 1, 2);
            await().atMost(PATIENCE)
                   .until(() -> tasks(instance), tasks -> tasks.size() == 4);
            complete(taskOf(instance, "confirm-1"), "ann", Map.of("action", "ok"));
            complete(taskOf(instance, "confirm-2"), "bob", Map.of("action", "ok"));
            await().atMost(PATIENCE)
                   .until(() -> engine.getManagementService()
                                      .createJobQuery()
                                      .processInstanceId(instance.getId())
                                      .count() == 0);

            completeTogether(Map.of(taskOf(instance, "remind-1"), "cid", taskOf(instance, "remind-2"), "dan"));

            String activate = awaitTask(instance, "activate").getId();
            assertEquals(List.of("complete/7/null"), DECIDED);
            for (String user : List.of("ann", "bob", "cid", "dan")) {
                assertTrue(provider.getSeparation(activate, user)
                                   .isPresent(),
                        user + " answered");
            }
        }
    }

    /** Passed over, the preparing steps would leave the flows on the document, or without rows. */
    @Test
    void thePreparingStepsCannotBeSkipped() {
        for (String step : List.of("rows", "open")) {
            WORKED.clear();
            UNPREPARED.add(step);
            ProcessInstance instance = start("plain", 1);
            await().atMost(PATIENCE)
                   .until(() -> deadLetter(instance), jobs -> jobs.size() == 1);

            assertEquals("application-core:refusals.bpm.notSkippable",
                    assertThrows(Refusal.class, () -> bpmService.skipFailedStep(instance.getId(), null)).getMessageKey());

            UNPREPARED.clear();
            bpmService.retryFailedSteps(instance.getId(), null);
            awaitTask(instance, "activate");
            assertEquals(List.of("1@" + TENANT_ID), WORKED);
        }
    }

    /** All rows are answered at the same moment: the step still ends, once. */
    @Test
    void rowsEndingTogetherEndTheStepOnce() throws Exception {
        int people = 6;
        ProcessInstance instance = start("perPerson", 1, 2, 3, 4, 5, 6);
        await().atMost(PATIENCE)
               .until(() -> tasks(instance), tasks -> tasks.size() == people);
        Map<String, String> answers = new HashMap<>();
        for (int row = 1; row <= people; row++) {
            answers.put(taskOf(instance, "confirm-" + row), "user" + row);
        }

        completeTogether(answers);

        String activate = awaitTask(instance, "activate").getId();
        assertEquals(List.of("complete/7/null"), DECIDED);
        for (int row = 1; row <= people; row++) {
            assertTrue(provider.getSeparation(activate, "user" + row)
                               .isPresent(),
                    "nobody who answered is lost");
        }
        engine.getTaskService()
              .complete(activate);
        assertEquals(0, engine.getRuntimeService()
                              .createExecutionQuery()
                              .processInstanceId(instance.getId())
                              .count());
    }

    /**
     * Answers for different rows have nothing to do with each other: none waits and none is refused.
     */
    @Test
    void rowsAnsweredTogetherDoNotWaitForEachOther() throws Exception {
        int people = 16;
        ProcessInstance instance = start("followed", IntStream.rangeClosed(1, people)
                                                              .boxed()
                                                              .toArray(Integer[]::new));
        await().atMost(PATIENCE)
               .until(() -> tasks(instance), tasks -> tasks.size() == people);
        Map<String, String> answers = new HashMap<>();
        for (int row = 1; row <= people; row++) {
            answers.put(taskOf(instance, "confirm-" + row), "user" + row);
        }

        meeting = new CountDownLatch(people);
        completeTogether(answers);

        assertEquals(people, FOLLOWED.get(), "what follows a task runs once per answer");
        String activate = awaitTask(instance, "activate").getId();
        for (String user : answers.values()) {
            assertTrue(provider.getSeparation(activate, user)
                               .isPresent(),
                    user + " answered");
        }
    }

    /** Where nothing is asked per row, a completion is tried once, as it always was. */
    @Test
    void aCompletionInAnOrdinarySubprocessIsNotRepeated() throws Exception {
        int rounds = 10;
        for (int round = 0; round < rounds; round++) {
            ProcessInstance instance = start("subprocess");
            meeting = new CountDownLatch(2);
            try {
                completeTogether(Map.of(taskOf(instance, "one"), "ann", taskOf(instance, "two"), "bob"));
            } catch (ExecutionException e) {
                assertInstanceOf(FlowableOptimisticLockingException.class, e.getCause());
            }
        }
        assertEquals(2 * rounds, FOLLOWED.get());
    }

    /** Completes each task by its user, all at the same moment. */
    private static void completeTogether(Map<String, String> userByTask) throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(userByTask.size());
        CountDownLatch together = new CountDownLatch(1);
        try {
            List<Future<?>> answers = new ArrayList<>();
            userByTask.forEach((task, user) -> answers.add(threads.submit(() -> {
                together.await();
                complete(task, user, Map.of("action", "ok"));
                return null;
            })));
            together.countDown();
            threads.shutdown();
            assertTrue(threads.awaitTermination(30, TimeUnit.SECONDS));
            for (Future<?> answer : answers) {
                answer.get();
            }
        } finally {
            threads.shutdownNow();
        }
    }

    private static Object lastUser(String task) {
        return engine.getTaskService()
                     .getVariable(task, BpmProviderFlowable.LAST_COMPLETED_BY);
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

    private static ProcessInstance start(String key, Integer... published) {
        rows = List.of(published);
        return engine.getRuntimeService()
                     .startProcessInstanceByKeyAndTenantId(key, Map.of("Id", 7, "__entityId", "7"), TENANT_ID);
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

    private static List<Task> tasks(ProcessInstance instance) {
        return engine.getTaskService()
                     .createTaskQuery()
                     .processInstanceId(instance.getId())
                     .list();
    }

    private static List<String> assignees(ProcessInstance instance) {
        return tasks(instance).stream()
                              .map(Task::getAssignee)
                              .sorted()
                              .toList();
    }

    private static String taskOf(ProcessInstance instance, String login) {
        return engine.getTaskService()
                     .createTaskQuery()
                     .processInstanceId(instance.getId())
                     .taskAssignee(login)
                     .singleResult()
                     .getId();
    }

    private static List<Job> deadLetter(ProcessInstance instance) {
        return engine.getManagementService()
                     .createDeadLetterJobQuery()
                     .processInstanceId(instance.getId())
                     .list();
    }

    private static void complete(String task, String login, Map<String, Object> variables) {
        try (OriginatingUser.Binding user = OriginatingUser.bind(login)) {
            bpmService.completeTask(task, variables);
        }
    }

    private static void deploy(String key, String xml) {
        engine.getRepositoryService()
              .createDeployment()
              .tenantId(TENANT_ID)
              .addString(key + ".bpmn20.xml", xml)
              .deploy();
    }
}
