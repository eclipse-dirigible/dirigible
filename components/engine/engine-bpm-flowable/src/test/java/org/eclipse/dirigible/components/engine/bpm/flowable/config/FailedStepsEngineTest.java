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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.DirigibleTaskListener;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.ResilientActivityBehaviorFactory;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.ResilientClassDelegateFactory;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService;
import org.eclipse.dirigible.components.open.telemetry.OpenTelemetryProvider;
import org.eclipse.dirigible.repository.api.IRepository;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.bpmn.parser.factory.DefaultListenerFactory;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.ApplicationContext;

import io.opentelemetry.api.OpenTelemetry;

/**
 * Retry and Skip of failed steps against a REAL Flowable engine (in-memory, async executor on):
 * Retry runs every step it repeats, and Skip passes over the step it was asked for and no other -
 * whichever way the step is implemented, and also when the attempt itself fails (#9891).
 */
class FailedStepsEngineTest {

    private static final String TENANT_ID = "failed-steps-tenant";
    private static final Duration PATIENCE = Duration.ofSeconds(20);

    /** The steps that fail when they run. */
    private static final Set<String> FAILING = ConcurrentHashMap.newKeySet();
    /** The steps that ran, in order; an item of a multi-instance step with its number. */
    private static final List<String> RAN = new CopyOnWriteArrayList<>();

    private static ProcessEngine engine;
    private static BpmService bpmService;

    /** A step of a process. Setting a variable of its own is what the gateways read. */
    public static class Step implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            run(execution);
            execution.setVariable(execution.getCurrentActivityId() + "Done", "yes");
        }

        /** The same work, for a step bound by an expression. */
        public void run(DelegateExecution execution) {
            Object item = execution.getVariable("item");
            String step = execution.getCurrentActivityId() + (item == null ? "" : item);
            if (FAILING.contains(step)) {
                throw new IllegalStateException(step + " failed");
            }
            RAN.add(step);
        }
    }

    private static final String BY_CLASS = "flowable:class=\"" + Step.class.getName() + "\"";
    private static final String BY_BEAN = "flowable:delegateExpression=\"${step}\"";
    private static final String BY_EXPRESSION = "flowable:expression=\"${step.run(execution)}\"";

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void startEngine() {
        ApplicationContext telemetry = mock(ApplicationContext.class);
        when(telemetry.getBean(OpenTelemetry.class)).thenReturn(OpenTelemetry.noop());
        new OpenTelemetryProvider().setApplicationContext(telemetry);
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:failed-steps-test;DB_CLOSE_DELAY=1000;LOCK_TIMEOUT=10000");
        configuration.setBeans(Map.of("step", new Step(), "JSListener", scriptListener()));
        ResilientClassDelegateFactory classDelegateFactory = new ResilientClassDelegateFactory();
        configuration.setActivityBehaviorFactory(new ResilientActivityBehaviorFactory(classDelegateFactory));
        configuration.setListenerFactory(new DefaultListenerFactory(classDelegateFactory));
        configuration.setAsyncFailedJobWaitTime(1);
        configuration.setAsyncExecutorActivate(true);
        configuration.getAsyncExecutorConfiguration()
                     .setDefaultAsyncJobAcquireWaitTime(Duration.ofMillis(100));
        engine = configuration.buildProcessEngine();
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(TENANT_ID);
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        BpmProviderFlowable provider =
                new BpmProviderFlowable(mock(IRepository.class), tenantContext, mock(FlowableArtefactsValidator.class), engine);
        bpmService = new BpmService(mock(ObjectProvider.class), provider, mock(ObjectProvider.class));
    }

    /**
     * The platform's own listener. No handler is given to it, so it fails whenever it is not passed
     * over.
     */
    private static Object scriptListener() {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("tenantContext", mock(TenantContext.class));
        return beans.autowire(DirigibleTaskListener.class, AutowireCapableBeanFactory.AUTOWIRE_CONSTRUCTOR, false);
    }

    @AfterAll
    static void stopEngine() {
        if (engine != null) {
            engine.close();
        }
        new OpenTelemetryProvider().setApplicationContext(null);
    }

    @BeforeEach
    void reset() {
        FAILING.clear();
        RAN.clear();
    }

    /** What follows the step fails without the step's result; the step itself is repaired meanwhile. */
    @Test
    void aRetryRunsTheStepAlsoAfterASkipOfItFailed() {
        for (String implementation : List.of(BY_BEAN, BY_CLASS)) {
            reset();
            FAILING.add("work");
            ProcessInstance instance = start(inARow(implementation, "${workDone == 'yes'}"));
            Job failed = awaitFailed(instance, 1).get(0);
            bpmService.skipFailedStep(instance.getId(), null);
            await().atMost(PATIENCE)
                   .until(() -> deadLetter(instance), jobs -> jobs.size() == 1 && !jobs.get(0)
                                                                                       .getExceptionMessage()
                                                                                       .equals(failed.getExceptionMessage()));
            FAILING.clear();

            bpmService.retryFailedSteps(instance.getId(), null);

            awaitTask(instance, "wait");
            assertEquals(List.of("work", "next"), RAN, implementation);
            assertNoMark(instance);
        }
    }

    @Test
    void aSkipPassesOverTheStepAndTheNextOneRuns() {
        for (String implementation : List.of(BY_BEAN, BY_CLASS)) {
            reset();
            FAILING.add("work");
            ProcessInstance instance = start(inARow(implementation, "${true}"));
            awaitFailed(instance, 1);

            bpmService.skipFailedStep(instance.getId(), null);

            awaitTask(instance, "wait");
            assertEquals(List.of("next"), RAN, implementation);
            assertNoMark(instance);
        }
    }

    /**
     * What is passed over at a user task is the script of its creation: the person still gets the task.
     */
    @Test
    void aSkipOfAFailedScriptListenerLeavesTheUserTask() {
        ProcessInstance instance = start("""
                <startEvent id="start"></startEvent>
                <userTask id="wait" flowable:async="true">
                  <extensionElements>
                    <flowable:failedJobRetryTimeCycle>R1/PT1S</flowable:failedJobRetryTimeCycle>
                    <flowable:taskListener event="create" delegateExpression="${JSListener}"></flowable:taskListener>
                  </extensionElements>
                </userTask>
                <sequenceFlow id="f1" sourceRef="start" targetRef="wait"></sequenceFlow>
                """);
        Job failed = awaitFailed(instance, 1).get(0);
        assertTrue(failed.getExceptionMessage()
                         .contains("Handler cannot be null"),
                failed.getExceptionMessage());

        bpmService.skipFailedStep(instance.getId(), null);

        awaitTask(instance, "wait");
        assertNoMark(instance);
    }

    /** A step that cannot be passed over is not, and neither is the one after it. */
    @Test
    void aSkipOfAStepBoundByAnExpressionIsRefused() {
        FAILING.add("work");
        ProcessInstance instance = start(inARow(BY_EXPRESSION, "${true}"));
        awaitFailed(instance, 1);

        Refusal refusal = assertThrows(Refusal.class, () -> bpmService.skipFailedStep(instance.getId(), null));

        assertEquals("application-core:refusals.bpm.notSkippable", refusal.getMessageKey());
        assertNoMark(instance);
        FAILING.clear();
        bpmService.retryFailedSteps(instance.getId(), null);
        awaitTask(instance, "wait");
        assertEquals(List.of("work", "next"), RAN);
    }

    @Test
    void aRetryClearsAMarkAnEarlierVersionLeftOnTheInstance() {
        FAILING.add("work");
        ProcessInstance instance = start(inARow(BY_BEAN, "${true}"));
        awaitFailed(instance, 1);
        engine.getRuntimeService()
              .setVariable(instance.getId(), BpmService.DIRIGIBLE_BPM_INTERNAL_SKIP_STEP, "SKIP");
        FAILING.clear();

        bpmService.retryFailedSteps(instance.getId(), null);

        awaitTask(instance, "wait");
        assertEquals(List.of("work", "next"), RAN);
        assertNoMark(instance);
    }

    @Test
    void aRetryOfTheInstanceRepeatsEveryFailedStep() {
        FAILING.addAll(List.of("left", "right"));
        ProcessInstance instance = start(sideBySide());
        awaitFailed(instance, 2);
        FAILING.clear();

        bpmService.retryFailedSteps(instance.getId(), null);

        awaitTask(instance, "wait");
        assertEquals(Set.of("left", "right"), Set.copyOf(RAN));
    }

    @Test
    void oneOfSeveralFailedStepsIsRetriedAlone() {
        FAILING.addAll(List.of("left", "right"));
        ProcessInstance instance = start(sideBySide());
        Job right = failedAt("right", awaitFailed(instance, 2));
        FAILING.clear();

        bpmService.retryFailedSteps(instance.getId(), right.getId());

        await().atMost(PATIENCE)
               .until(() -> RAN, List.of("right")::equals);
        assertEquals("left", awaitFailed(instance, 1).get(0)
                                                     .getElementId());
    }

    /** Skip has to be told which of several, and passes over that one only. */
    @Test
    void oneOfSeveralFailedStepsIsSkipped() {
        FAILING.addAll(List.of("left", "right"));
        ProcessInstance instance = start(sideBySide());
        Job right = failedAt("right", awaitFailed(instance, 2));

        Refusal refusal = assertThrows(Refusal.class, () -> bpmService.skipFailedStep(instance.getId(), null));
        assertEquals("application-core:refusals.bpm.chooseFailedStep", refusal.getMessageKey());
        assertNoMark(instance);

        FAILING.remove("left");
        bpmService.skipFailedStep(instance.getId(), right.getId());
        assertEquals("left", awaitFailed(instance, 1).get(0)
                                                     .getElementId());
        bpmService.retryFailedSteps(instance.getId(), null);

        awaitTask(instance, "wait");
        assertEquals(List.of("left"), RAN);
        assertNoMark(instance);
    }

    @Test
    void aJobOfAnotherInstanceIsRefused() {
        FAILING.add("work");
        ProcessInstance first = start(inARow(BY_BEAN, "${true}"));
        ProcessInstance second = start(inARow(BY_BEAN, "${true}"));
        awaitFailed(first, 1);
        String foreign = awaitFailed(second, 1).get(0)
                                               .getId();

        assertEquals("application-core:refusals.bpm.failedStepGone",
                assertThrows(Refusal.class, () -> bpmService.retryFailedSteps(first.getId(), foreign)).getMessageKey());
        assertEquals("application-core:refusals.bpm.failedStepGone",
                assertThrows(Refusal.class, () -> bpmService.skipFailedStep(first.getId(), foreign)).getMessageKey());
        assertEquals(1, deadLetter(first).size());
        assertEquals(1, deadLetter(second).size());
        assertNoMark(second);
    }

    /** One item of a multi-instance step is passed over; the others of it are not. */
    @Test
    void oneItemOfAMultiInstanceStepIsSkipped() {
        FAILING.add("work2");
        ProcessInstance instance = start(perItem(BY_BEAN));
        awaitFailed(instance, 1);

        bpmService.skipFailedStep(instance.getId(), null);

        awaitTask(instance, "wait");
        assertEquals(Set.of("work1", "work3"), Set.copyOf(RAN));
        assertNoMark(instance);
    }

    @Test
    void anItemOfAMultiInstanceClassStepIsOnlyRetried() {
        FAILING.add("work2");
        ProcessInstance instance = start(perItem(BY_CLASS));
        awaitFailed(instance, 1);

        assertEquals("application-core:refusals.bpm.notSkippable",
                assertThrows(Refusal.class, () -> bpmService.skipFailedStep(instance.getId(), null)).getMessageKey());
        assertNoMark(instance);
    }

    /** Sequential, so that the items do not contend for the execution they share. */
    private static String perItem(String implementation) {
        return """
                <startEvent id="start"></startEvent>
                <serviceTask id="work" flowable:async="true" %s>
                  <extensionElements><flowable:failedJobRetryTimeCycle>R1/PT1S</flowable:failedJobRetryTimeCycle></extensionElements>
                  <multiInstanceLoopCharacteristics isSequential="true" flowable:collection="${items}" flowable:elementVariable="item"></multiInstanceLoopCharacteristics>
                </serviceTask>
                <userTask id="wait"></userTask>
                <sequenceFlow id="f1" sourceRef="start" targetRef="work"></sequenceFlow>
                <sequenceFlow id="f2" sourceRef="work" targetRef="wait"></sequenceFlow>
                """.formatted(
                implementation);
    }

    private static String inARow(String implementation, String gate) {
        return """
                <startEvent id="start"></startEvent>
                <serviceTask id="work" flowable:async="true" %s>
                  <extensionElements><flowable:failedJobRetryTimeCycle>R1/PT1S</flowable:failedJobRetryTimeCycle></extensionElements>
                </serviceTask>
                <exclusiveGateway id="gate"></exclusiveGateway>
                <serviceTask id="next" flowable:async="true" flowable:delegateExpression="${step}"></serviceTask>
                <userTask id="wait"></userTask>
                <sequenceFlow id="f1" sourceRef="start" targetRef="work"></sequenceFlow>
                <sequenceFlow id="f2" sourceRef="work" targetRef="gate"></sequenceFlow>
                <sequenceFlow id="f3" sourceRef="gate" targetRef="next"><conditionExpression><![CDATA[%s]]></conditionExpression></sequenceFlow>
                <sequenceFlow id="f4" sourceRef="next" targetRef="wait"></sequenceFlow>
                <sequenceFlow id="f5" sourceRef="gate" targetRef="wait"><conditionExpression><![CDATA[${false}]]></conditionExpression></sequenceFlow>
                """.formatted(
                implementation, gate);
    }

    private static String sideBySide() {
        return """
                <startEvent id="start"></startEvent>
                <parallelGateway id="fork"></parallelGateway>
                <serviceTask id="left" flowable:async="true" flowable:delegateExpression="${step}">
                  <extensionElements><flowable:failedJobRetryTimeCycle>R1/PT1S</flowable:failedJobRetryTimeCycle></extensionElements>
                </serviceTask>
                <serviceTask id="right" flowable:async="true" flowable:delegateExpression="${step}">
                  <extensionElements><flowable:failedJobRetryTimeCycle>R1/PT1S</flowable:failedJobRetryTimeCycle></extensionElements>
                </serviceTask>
                <parallelGateway id="join"></parallelGateway>
                <userTask id="wait"></userTask>
                <sequenceFlow id="f1" sourceRef="start" targetRef="fork"></sequenceFlow>
                <sequenceFlow id="f2" sourceRef="fork" targetRef="left"></sequenceFlow>
                <sequenceFlow id="f3" sourceRef="fork" targetRef="right"></sequenceFlow>
                <sequenceFlow id="f4" sourceRef="left" targetRef="join"></sequenceFlow>
                <sequenceFlow id="f5" sourceRef="right" targetRef="join"></sequenceFlow>
                <sequenceFlow id="f6" sourceRef="join" targetRef="wait"></sequenceFlow>
                """;
    }

    private static ProcessInstance start(String elements) {
        engine.getRepositoryService()
              .createDeployment()
              .tenantId(TENANT_ID)
              .addString("steps.bpmn20.xml",
                      """
                              <?xml version="1.0" encoding="UTF-8"?>
                              <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                                <process id="steps" isExecutable="true">
                              %s
                                </process>
                              </definitions>
                              """.formatted(
                              elements))
              .deploy();
        return engine.getRuntimeService()
                     .startProcessInstanceByKeyAndTenantId("steps", Map.of("items", List.of(1, 2, 3)), TENANT_ID);
    }

    private static List<Job> awaitFailed(ProcessInstance instance, int count) {
        return await().atMost(PATIENCE)
                      .until(() -> deadLetter(instance), jobs -> jobs.size() == count);
    }

    private static Job failedAt(String step, List<Job> jobs) {
        return jobs.stream()
                   .filter(job -> step.equals(job.getElementId()))
                   .findFirst()
                   .orElseThrow();
    }

    private static List<Job> deadLetter(ProcessInstance instance) {
        return engine.getManagementService()
                     .createDeadLetterJobQuery()
                     .processInstanceId(instance.getId())
                     .list();
    }

    private static void awaitTask(ProcessInstance instance, String step) {
        await().atMost(PATIENCE)
               .until(() -> engine.getTaskService()
                                  .createTaskQuery()
                                  .processInstanceId(instance.getId())
                                  .taskDefinitionKey(step)
                                  .count() == 1);
    }

    private static void assertNoMark(ProcessInstance instance) {
        assertTrue(engine.getRuntimeService()
                         .createVariableInstanceQuery()
                         .processInstanceId(instance.getId())
                         .variableName(BpmService.DIRIGIBLE_BPM_INTERNAL_SKIP_STEP)
                         .list()
                         .isEmpty(),
                "no mark is left anywhere in the instance");
    }
}
