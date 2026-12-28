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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.ActivityStatusData;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService;
import org.eclipse.dirigible.components.engine.bpm.flowable.shape.BpmnShapeCorrections;
import org.eclipse.dirigible.components.engine.bpm.flowable.shape.BpmnShapes;
import org.eclipse.dirigible.repository.api.IRepository;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/**
 * A user task asked once per row (issue #9891) against a REAL Flowable engine (in-memory): who is
 * asked, when the step is decided and with what result, and what a deleted row, a repeated answer
 * and two simultaneous answers do.
 */
class TaskRowsEngineTest {

    private static final String TENANT_ID = "task-rows-tenant";

    /** The rows the delegate before the task publishes, by the login they name. */
    private static volatile Map<Integer, String> rows = Map.of();

    /** The result each instance went on with, recorded outside the engine as a data-store write is. */
    private static final List<String> DECIDED = new CopyOnWriteArrayList<>();

    private static volatile CountDownLatch entered;
    private static volatile CountDownLatch released;

    private static ProcessEngine engine;
    private static BpmProviderFlowable provider;
    private static BpmService bpmService;

    /** Stands for the generated delegate before the task. */
    public static class PublishRows implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            TaskRows.publish(execution, "approve", rows);
        }
    }

    /** Stands for the step after the decision; it holds when the test asks it to. */
    public static class Decided implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            DECIDED.add(String.valueOf(execution.getVariable("approveResult")));
            CountDownLatch hold = released;
            if (hold != null) {
                entered.countDown();
                try {
                    hold.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread()
                          .interrupt();
                }
            }
        }
    }

    private static String process(String key, boolean sequential, String completeWhen, String failWhen) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                  <process id="%1$s" name="Approval" isExecutable="true">
                    <startEvent id="start"></startEvent>
                    <serviceTask id="rows" flowable:class="%2$s"></serviceTask>
                    <userTask id="approve" name="Approve" flowable:assignee="${__assignees_approve[loopCounter]}" flowable:candidateGroups="manager">
                      <extensionElements>
                        <flowable:property name="taskActions" value="approve,reject"></flowable:property>
                        <flowable:property name="taskWrites" value=""></flowable:property>
                        <flowable:property name="taskRows" value="approve"></flowable:property>
                        <flowable:property name="taskCompleteWhen" value="%5$s"></flowable:property>
                        %6$s
                      </extensionElements>
                      <multiInstanceLoopCharacteristics isSequential="%4$s" flowable:collection="${approveRows}" flowable:elementVariable="approveRow">
                        <completionCondition>${approveDecided}</completionCondition>
                      </multiInstanceLoopCharacteristics>
                    </userTask>
                    <serviceTask id="decided" flowable:class="%3$s"></serviceTask>
                    <userTask id="activate" name="Activate">
                      <extensionElements>
                        <flowable:property name="taskSeparateFrom" value="approve"></flowable:property>
                      </extensionElements>
                    </userTask>
                    <endEvent id="end"></endEvent>
                    <sequenceFlow id="f1" sourceRef="start" targetRef="rows"></sequenceFlow>
                    <sequenceFlow id="f2" sourceRef="rows" targetRef="approve"></sequenceFlow>
                    <sequenceFlow id="f3" sourceRef="approve" targetRef="decided"></sequenceFlow>
                    <sequenceFlow id="f4" sourceRef="decided" targetRef="activate"></sequenceFlow>
                    <sequenceFlow id="f5" sourceRef="activate" targetRef="end"></sequenceFlow>
                  </process>
                </definitions>
                """.formatted(
                key, PublishRows.class.getName(), Decided.class.getName(), sequential, completeWhen,
                failWhen == null ? "" : "<flowable:property name=\"taskFailWhen\" value=\"" + failWhen + "\"></flowable:property>");
    }

    @BeforeAll
    @SuppressWarnings("unchecked")
    static void startEngine() {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:task-rows-test;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        configuration.setCustomPreVariableTypes(List.of(new SimpleCollectionVariableType()));
        TaskCompletionLock.register(configuration);
        TaskRowsAnswers.register(configuration);
        MultiInstanceFailedJobCommandFactory.register(configuration);
        BpmnShapeCorrections.register(configuration);
        engine = configuration.buildProcessEngine();
        deploy("two", process("two", false, "approve:count:2", "reject:count:1"));
        deploy("everybody", process("everybody", false, "*:percent:100", null));
        deploy("half", process("half", false, "approve:percent:50", null));
        deploy("inOrder", process("inOrder", true, "approve:count:2", "reject:count:1"));
        deploy("beside", besideAFailingStep(process("beside", false, "approve:count:2", "reject:count:1")));

        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(TENANT_ID);
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        provider = new BpmProviderFlowable(mock(IRepository.class), tenantContext, mock(FlowableArtefactsValidator.class), engine);
        bpmService = new BpmService(mock(ObjectProvider.class), provider, mock(ObjectProvider.class));
    }

    @AfterAll
    static void stopEngine() {
        if (engine != null) {
            engine.close();
        }
    }

    @BeforeEach
    void reset() {
        DECIDED.clear();
        released = null;
        entered = null;
    }

    @Test
    void eachPersonGetsATaskAndTheQuorumWithdrawsTheRest() {
        ProcessInstance instance = start("two", people("ann", "bob", "cid"));
        assertEquals(List.of("ann", "bob", "cid"), assignees(instance));

        answer(instance, "ann", "approve");
        assertEquals(List.of("bob", "cid"), assignees(instance), "one approval of the two asked for decides nothing");
        answer(instance, "bob", "approve");

        assertEquals("activate", engine.getTaskService()
                                       .createTaskQuery()
                                       .processInstanceId(instance.getId())
                                       .singleResult()
                                       .getTaskDefinitionKey());
        assertEquals(List.of(TaskRows.COMPLETE), DECIDED);
    }

    @Test
    void theFailRuleDecidesAtOnce() {
        ProcessInstance instance = start("two", people("ann", "bob", "cid"));

        answer(instance, "bob", "reject");

        assertEquals(List.of(TaskRows.FAILED), DECIDED);
    }

    @Test
    void everybodyAnsweringWithNoRuleMetIsExhausted() {
        ProcessInstance instance = start("half", people("ann", "bob", "cid"));

        answer(instance, "ann", "approve");
        assertTrue(DECIDED.isEmpty(), "half of three people is two of them");
        answer(instance, "bob", "reject");
        answer(instance, "cid", "reject");

        assertEquals(List.of(TaskRows.EXHAUSTED), DECIDED);
    }

    @Test
    void nobodyToAskIsPassedAtOnceAsExhausted() {
        start("everybody", Map.of());

        assertEquals(List.of(TaskRows.EXHAUSTED), DECIDED);
    }

    @Test
    void oneAfterAnotherInRowOrder() {
        ProcessInstance instance = start("inOrder", people("cid", "ann", "bob"));

        assertEquals(List.of("cid"), assignees(instance));
        answer(instance, "cid", "approve");
        assertEquals(List.of("ann"), assignees(instance));
        answer(instance, "ann", "approve");

        assertEquals(List.of(TaskRows.COMPLETE), DECIDED);
    }

    @Test
    void aPersonNamedTwiceIsAskedOnceForBothRows() {
        ProcessInstance instance = start("everybody", people("ann", "bob", "ANN "));

        assertEquals(List.of("ann", "bob"), assignees(instance));
        assertEquals(List.of("1,3", "2"), engine.getRuntimeService()
                                                .getVariable(instance.getId(), "__rows_approve"));
    }

    @Test
    void aRowNamingNobodyIsOfferedToTheGroupAndNotToSomeoneWhoAnswered() {
        ProcessInstance instance = start("two", people("ann", null, ""));
        List<Task> unassigned = engine.getTaskService()
                                      .createTaskQuery()
                                      .processInstanceId(instance.getId())
                                      .taskCandidateGroup("manager")
                                      .list();
        assertEquals(2, unassigned.size());
        assertNull(unassigned.get(0)
                             .getAssignee());
        answer(instance, "ann", "approve");

        try (OriginatingUser.Binding ann = OriginatingUser.bind("ann")) {
            String task = unassigned.get(0)
                                    .getId();
            Refusal claim = assertThrows(Refusal.class, () -> bpmService.claimTask(task, "ann"));
            Refusal completion = assertThrows(Refusal.class, () -> bpmService.completeTask(task, action("approve")));
            assertEquals("application-core:refusals.bpm.answeredAlready", claim.getMessageKey());
            assertEquals("application-core:refusals.bpm.answeredAlready", completion.getMessageKey());
        }
        assertTrue(DECIDED.isEmpty());
    }

    @Test
    void aDeletedRowEndsItsTaskAndCountsAsNotAnswered() {
        ProcessInstance instance = start("everybody", people("ann", "bob"));

        assertTrue(provider.withdrawTaskRow(instance.getId(), "approve", 2));
        assertEquals(List.of("ann"), assignees(instance));
        assertFalse(provider.withdrawTaskRow(instance.getId(), "approve", 2), "it is withdrawn once");
        assertFalse(provider.withdrawTaskRow(instance.getId(), "approve", 9), "a row added later was never asked");
        answer(instance, "ann", "approve");

        assertEquals(List.of(TaskRows.EXHAUSTED), DECIDED, "not everybody asked has answered");
    }

    @Test
    void aPersonWithAnotherRowLeftKeepsTheTask() {
        ProcessInstance instance = start("everybody", people("ann", "ann"));

        assertFalse(provider.withdrawTaskRow(instance.getId(), "approve", 1));
        assertEquals(List.of("ann"), assignees(instance));
        assertTrue(provider.withdrawTaskRow(instance.getId(), "approve", 2));

        assertEquals(List.of(TaskRows.EXHAUSTED), DECIDED);
    }

    @Test
    void theProcessPageCountsTheAnswers() {
        ProcessInstance instance = start("two", people("ann", "bob", "cid", "dan"));
        answer(instance, "cid", "approve");
        provider.withdrawTaskRow(instance.getId(), "approve", 1);

        ActivityStatusData status = provider.getProcessInstanceActiveActivityIds(instance.getId())
                                            .get("approve");

        assertEquals(1, status.answered);
        assertEquals(4, status.asked);
    }

    /** Asking per row is no shape the engine runs wrongly, although the tasks are beside each other. */
    @Test
    void nothingIsReportedAboutTheProcess() {
        for (String key : List.of("two", "inOrder")) {
            BpmnModel model = engine.getRepositoryService()
                                    .getBpmnModel(engine.getRepositoryService()
                                                        .createProcessDefinitionQuery()
                                                        .processDefinitionKey(key)
                                                        .singleResult()
                                                        .getId());
            assertEquals(List.of(), BpmnShapes.check("/orders/approval.bpmn", model));
        }
    }

    /**
     * The tasks that ended or were withdrawn do not make the instance look like one left open (#9899).
     */
    @Test
    void anInstanceIsNeverTakenForOneThatDoesNotEnd() {
        for (String key : List.of("two", "inOrder")) {
            ProcessInstance instance = start(key, people("ann", "bob", "cid"));
            assertWaits(instance);
            answer(instance, "ann", "approve");
            assertWaits(instance);
            answer(instance, "bob", "approve");
            assertEquals("activate", engine.getTaskService()
                                           .createTaskQuery()
                                           .processInstanceId(instance.getId())
                                           .singleResult()
                                           .getTaskDefinitionKey());
            assertWaits(instance);
        }
    }

    private static void assertWaits(ProcessInstance instance) {
        assertEquals(Set.of(), provider.getProcessInstancesWithNothingToWaitFor(List.of(instance)));
    }

    /** A failed item is set active again (#9900), which is not an answer and not an open task. */
    @Test
    void theFailedItemsOfAnotherStepDoNotCountAsAnswers() {
        ProcessInstance instance = start("beside", people("ann", "bob", "cid"));
        for (int attempt = 0; attempt < 3; attempt++) {
            engine.getManagementService()
                  .createTimerJobQuery()
                  .processInstanceId(instance.getId())
                  .list()
                  .forEach(timer -> engine.getManagementService()
                                          .moveTimerToExecutableJob(timer.getId()));
            engine.getManagementService()
                  .createJobQuery()
                  .processInstanceId(instance.getId())
                  .list()
                  .forEach(job -> assertThrows(RuntimeException.class, () -> engine.getManagementService()
                                                                                   .executeJob(job.getId())));
        }
        answer(instance, "ann", "approve");

        Map<String, ActivityStatusData> statuses = provider.getProcessInstanceActiveActivityIds(instance.getId());
        assertEquals(1, statuses.get("approve").answered);
        assertEquals(3, statuses.get("approve").asked);
        assertEquals(0, statuses.get("approve").negative);
        assertEquals(3, statuses.get("notify").negative);
        assertEquals(0, statuses.get("notify").positive);

        answer(instance, "bob", "approve");
        assertEquals(List.of(TaskRows.COMPLETE), DECIDED);
        assertWaits(instance);
    }

    /** Fails for every row. */
    public static class Refused implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            throw new IllegalStateException("refused");
        }
    }

    /** Beside the task, an asynchronous step that fails for each row. */
    private static String besideAFailingStep(String process) {
        String step =
                """
                        <serviceTask id="notify" flowable:async="true" flowable:class="REFUSED">
                          <multiInstanceLoopCharacteristics isSequential="false" flowable:collection="${approveRows}" flowable:elementVariable="row"/>
                        </serviceTask>
                        <sequenceFlow id="f2b" sourceRef="rows" targetRef="notify"></sequenceFlow>
                        """;
        return process.replace("</process>", step.replace("REFUSED", Refused.class.getName()) + "</process>");
    }

    @Test
    void separationKeepsOutEverybodyWhoAnswered() {
        ProcessInstance instance = start("two", people("ann", "bob"));
        answer(instance, "ann", "approve");
        answer(instance, "bob", "approve");
        String activate = engine.getTaskService()
                                .createTaskQuery()
                                .processInstanceId(instance.getId())
                                .singleResult()
                                .getId();

        assertTrue(provider.getSeparation(activate, "ann")
                           .isPresent(),
                "not only the last of them");
        assertTrue(provider.getSeparation(activate, "bob")
                           .isPresent());
        assertTrue(provider.getSeparation(activate, "cid")
                           .isEmpty());
    }

    /**
     * Bob and Cid each give the second approval while the step after the decision is held: only one of
     * them may run it, and the other finds the task gone rather than deciding again.
     */
    @Test
    void ofTwoSimultaneousDecidingAnswersOnlyOneMovesTheProcessOn() throws Exception {
        ProcessInstance instance = start("two", people("ann", "bob", "cid"));
        answer(instance, "ann", "approve");
        String bob = taskOf(instance, "bob");
        String cid = taskOf(instance, "cid");
        entered = new CountDownLatch(1);
        released = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = threads.submit(() -> complete(bob, "bob", "approve"));
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            Future<?> second = threads.submit(() -> complete(cid, "cid", "approve"));
            Thread.sleep(500);
            released.countDown();
            first.get(20, TimeUnit.SECONDS);
            assertThrows(java.util.concurrent.ExecutionException.class, () -> second.get(20, TimeUnit.SECONDS));
        } finally {
            threads.shutdownNow();
        }

        assertEquals(List.of(TaskRows.COMPLETE), DECIDED);
    }

    /** Neither of two simultaneous answers that decide nothing is lost. */
    @Test
    void simultaneousAnswersAreAllCounted() throws Exception {
        String[] people = {"p1", "p2", "p3", "p4", "p5", "p6"};
        ProcessInstance instance = start("everybody", people(people));
        ExecutorService threads = Executors.newFixedThreadPool(3);
        try {
            List<Future<?>> answers = new java.util.ArrayList<>();
            for (String person : people) {
                String task = taskOf(instance, person);
                answers.add(threads.submit(() -> complete(task, person, "approve")));
            }
            for (Future<?> answer : answers) {
                answer.get(30, TimeUnit.SECONDS);
            }
        } finally {
            threads.shutdownNow();
        }

        assertEquals(List.of(TaskRows.COMPLETE), DECIDED);
    }

    @Test
    void moreRowsThanAllowedFailTheStepNamingTheKey() {
        DirigibleConfig.BPM_FOR_EACH_MAX_ROWS.setIntValue(2);
        try {
            RuntimeException refused = assertThrows(RuntimeException.class, () -> start("two", people("ann", "bob", "cid")));
            assertTrue(refused.getMessage()
                              .contains("DIRIGIBLE_BPM_FOR_EACH_MAX_ROWS"),
                    refused.getMessage());
        } finally {
            DirigibleConfig.BPM_FOR_EACH_MAX_ROWS.setIntValue(500);
        }
    }

    private static Map<Integer, String> people(String... logins) {
        Map<Integer, String> byRow = new LinkedHashMap<>();
        for (String login : logins) {
            byRow.put(byRow.size() + 1, login);
        }
        return byRow;
    }

    private static ProcessInstance start(String key, Map<Integer, String> asked) {
        rows = asked;
        return engine.getRuntimeService()
                     .startProcessInstanceByKeyAndTenantId(key, Map.of("Id", 7), TENANT_ID);
    }

    private static List<String> assignees(ProcessInstance instance) {
        return engine.getTaskService()
                     .createTaskQuery()
                     .processInstanceId(instance.getId())
                     .list()
                     .stream()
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

    private static void answer(ProcessInstance instance, String login, String action) {
        complete(taskOf(instance, login), login, action);
    }

    private static void complete(String task, String login, String action) {
        try (OriginatingUser.Binding user = OriginatingUser.bind(login)) {
            bpmService.completeTask(task, action(action));
        }
    }

    private static Map<String, Object> action(String action) {
        return Map.of("action", action);
    }

    private static void deploy(String key, String xml) {
        engine.getRepositoryService()
              .createDeployment()
              .tenantId(TENANT_ID)
              .addString(key + ".bpmn20.xml", xml)
              .deploy();
    }
}
