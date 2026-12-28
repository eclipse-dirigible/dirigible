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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.EarlyMessageJobHandler;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.EarlyMessages;
import org.eclipse.dirigible.repository.api.IRepository;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.ExecutionListener;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A receive task takes the message it names, as a catch event does (#9904), on a real engine.
 */
@Timeout(value = 2, unit = TimeUnit.MINUTES)
class ReceiveTaskMessageEngineTest {

    private static final String TENANT_ID = "receive-task-tenant";

    private static final String RECEIVE = "<receiveTask id=\"wait\" messageRef=\"answer\"/>";
    private static final String CATCH =
            "<intermediateCatchEvent id=\"wait\"><messageEventDefinition messageRef=\"answer\"/></intermediateCatchEvent>";

    private static final AtomicInteger AFTER = new AtomicInteger();
    /** How many more runs of the step after the wait fail. */
    private static final AtomicInteger FAILURES = new AtomicInteger();
    private static volatile CountDownLatch hold = new CountDownLatch(0);

    private static ProcessEngine engine;
    private static BpmProviderFlowable provider;
    private static int definitions;

    @BeforeAll
    static void startEngine() {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:receive-task-test;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
        configuration.setAsyncExecutorActivate(true);
        configuration.setAsyncExecutorDefaultAsyncJobAcquireWaitTime(50);
        configuration.setAsyncExecutorDefaultTimerJobAcquireWaitTime(50);
        configuration.setAsyncFailedJobWaitTime(0);
        configuration.setDefaultFailedJobWaitTime(0);
        configuration.setBeans(Map.<Object, Object>of(EarlyMessages.BEAN_NAME, new EarlyMessages()));
        configuration.setCustomJobHandlers(List.of(new EarlyMessageJobHandler()));
        engine = configuration.buildProcessEngine();
        TenantContext tenantContext = tenantContext();
        provider = new BpmProviderFlowable(mock(IRepository.class), tenantContext, new FlowableArtefactsValidator(engine, tenantContext),
                engine);
    }

    @AfterAll
    static void stopEngine() {
        engine.close();
    }

    @BeforeEach
    void reset() {
        AFTER.set(0);
        FAILURES.set(0);
        hold = new CountDownLatch(0);
    }

    /** The issue's two forms. */
    @Test
    void theMessageContinuesAReceiveTaskAndACatchEventAlike() {
        for (String wait : List.of(RECEIVE, CATCH)) {
            AFTER.set(0);
            ProcessInstance instance = start(wait);

            try (OriginatingUser.Binding sender = OriginatingUser.bind("ivan", "bg")) {
                provider.correlateMessageEvent(instance.getId(), "answer", Map.of("reply", "yes"));
            }

            assertEnded(instance);
            assertEquals(1, AFTER.get(), wait);
            assertEquals("yes", variable(instance, "reply"), wait);
            assertEquals("ivan", variable(instance, BpmProviderFlowable.LAST_COMPLETED_BY), wait);
        }
    }

    @Test
    void aMessageWithoutVariablesContinuesTheTask() {
        ProcessInstance instance = start(RECEIVE);

        provider.correlateMessageEvent(instance.getId(), "answer", null);

        assertEnded(instance);
    }

    /**
     * The reference is the id of the message element, the message is sent by its name - in both forms.
     */
    @Test
    void theNameOfTheMessageElementCountsAndNotItsId() {
        for (String reference : List.of("answerId", "tns:answerId")) {
            for (String wait : List.of(RECEIVE, CATCH)) {
                ProcessInstance instance = start(wait.replace("\"answer\"", "\"" + reference + "\""));

                assertNotWaiting(instance, "answerId");
                provider.correlateMessageEvent(instance.getId(), "the answer", Map.of());

                assertEnded(instance);
            }
        }
    }

    /**
     * Without a message element the reference itself is the name. The engine refuses such a catch event
     * when it is deployed, and does not look at the reference of a receive task.
     */
    @Test
    void aReferenceWithoutAMessageElementIsTheName() {
        ProcessInstance instance = start(RECEIVE.replace("answer", "undeclared"));

        provider.correlateMessageEvent(instance.getId(), "undeclared", Map.of());

        assertEnded(instance);
    }

    @Test
    void anotherNameIsRefusedAsBefore() {
        for (String wait : List.of(RECEIVE, CATCH)) {
            ProcessInstance instance = start(wait);

            assertNotWaiting(instance, "question");
            assertEquals(List.of("wait"), activities(instance));
        }
    }

    @Test
    void aReceiveTaskThatNamesNoMessageDoesNotReact() {
        ProcessInstance instance = start("<receiveTask id=\"wait\"/>");

        assertNotWaiting(instance, "answer");
        assertNotWaiting(instance, "wait");
        assertNotWaiting(instance, "");
        assertEquals(List.of("wait"), activities(instance));
    }

    /**
     * Several tasks wait: each takes its own message. Two for one message are refused, like two catch
     * events.
     */
    @Test
    void severalWaitingTasksTakeTheirOwnMessages() {
        ProcessInstance instance = start(parallel(RECEIVE, "<receiveTask id=\"other\" messageRef=\"otherId\"/>"));

        provider.correlateMessageEvent(instance.getId(), "other", Map.of());
        assertTrue(activities(instance).contains("wait"));
        assertNotWaiting(instance, "other");
        provider.correlateMessageEvent(instance.getId(), "answer", Map.of());

        assertEnded(instance);
    }

    @Test
    void twoTasksForOneMessageAreRefusedLikeTwoCatchEvents() {
        for (String wait : List.of(RECEIVE, CATCH)) {
            ProcessInstance instance = start(parallel(wait, wait.replace("\"wait\"", "\"other\"")));

            assertThrows(FlowableException.class, () -> provider.correlateMessageEvent(instance.getId(), "answer", Map.of()));
            assertEquals(2, activities(instance).size());
        }
    }

    /** One message continues one of the instances of a multi-instance task. */
    @Test
    void eachMessageContinuesOneInstanceOfAMultiInstanceTask() {
        for (String sequential : List.of("false", "true")) {
            ProcessInstance instance =
                    start("""
                            <receiveTask id="wait" messageRef="answer">
                              <multiInstanceLoopCharacteristics isSequential="%s"><loopCardinality>3</loopCardinality></multiInstanceLoopCharacteristics>
                            </receiveTask>
                            """.formatted(
                            sequential));

            for (int message = 0; message < 3; message++) {
                assertTrue(activities(instance).contains("wait"), sequential + " " + message);
                sendRepeating(instance);
            }

            assertEnded(instance);
        }
    }

    /**
     * Both forms refuse a message for a suspended instance, and take it after the instance is resumed.
     */
    @Test
    void aSuspendedInstanceRefusesTheMessage() {
        for (String wait : List.of(RECEIVE, CATCH)) {
            ProcessInstance instance = start(wait);
            engine.getRuntimeService()
                  .suspendProcessInstanceById(instance.getId());

            assertThrows(FlowableException.class, () -> provider.correlateMessageEvent(instance.getId(), "answer", Map.of()));

            engine.getRuntimeService()
                  .activateProcessInstanceById(instance.getId());
            provider.correlateMessageEvent(instance.getId(), "answer", Map.of());
            assertEnded(instance);
        }
    }

    /** A subscription to the message is asked first. */
    @Test
    void aBoundaryEventSubscribedToTheMessageComesFirst() {
        ProcessInstance instance = start("""
                <receiveTask id="wait" messageRef="answer"/>
                <boundaryEvent id="instead" attachedToRef="wait"><messageEventDefinition messageRef="answer"/></boundaryEvent>
                <userTask id="decide"/>
                <sequenceFlow id="b1" sourceRef="instead" targetRef="decide"/>
                """);

        provider.correlateMessageEvent(instance.getId(), "answer", Map.of());

        assertEquals(List.of("decide"), activities(instance));
    }

    /**
     * A task that is not reached yet - its asynchronous continuation is still a job - or is already
     * left does not take a message.
     */
    @Test
    void aTaskBeforeOrAfterItsWaitDoesNotTakeTheMessage() {
        hold = new CountDownLatch(1);
        ProcessInstance before =
                start("<receiveTask id=\"wait\" messageRef=\"answer\" flowable:async=\"true\">" + holdListener("start") + "</receiveTask>");
        try {
            assertNotWaiting(before, "answer");
        } finally {
            hold.countDown();
        }
        awaitNoJobs(before);
        provider.correlateMessageEvent(before.getId(), "answer", Map.of());
        assertEnded(before);

        hold = new CountDownLatch(1);
        ProcessInstance after = start(
                "<receiveTask id=\"wait\" messageRef=\"answer\" flowable:asyncLeave=\"true\">" + holdListener("end") + "</receiveTask>");
        provider.correlateMessageEvent(after.getId(), "answer", Map.of());
        try {
            assertNotWaiting(after, "answer");
        } finally {
            hold.countDown();
        }
        awaitEnded(after);
        assertEquals(2, AFTER.get(), "once for each of the two instances");
    }

    /** Of two callers at once one continues the process; the other fails before it runs any step. */
    @Test
    void twoMessagesAtOnceContinueTheTaskOnce() throws InterruptedException {
        for (int round = 0; round < 20; round++) {
            AFTER.set(0);
            ProcessInstance instance = start(RECEIVE);
            CountDownLatch go = new CountDownLatch(1);
            List<CompletableFuture<Void>> senders = new ArrayList<>();
            for (int sender = 0; sender < 2; sender++) {
                senders.add(CompletableFuture.runAsync(() -> {
                    try {
                        go.await();
                    } catch (InterruptedException interrupted) {
                        throw new IllegalStateException(interrupted);
                    }
                    provider.correlateMessageEvent(instance.getId(), "answer", Map.of());
                }));
            }
            go.countDown();

            int taken = 0;
            for (CompletableFuture<Void> sender : senders) {
                try {
                    sender.join();
                    taken++;
                } catch (CompletionException refused) {
                    Throwable cause = refused.getCause();
                    assertTrue(cause instanceof FlowableOptimisticLockingException || cause instanceof IllegalArgumentException,
                            () -> "unexpected " + cause);
                }
            }

            assertEquals(1, taken);
            assertEquals(1, AFTER.get(), "the steps after the task ran for the message that was taken");
            assertEnded(instance);
        }
    }

    /** The loser waits for the winner's steps and runs none of its own, however long they take. */
    @Test
    void aMessageThatArrivesWhileTheStepsOfAnotherRunIsRefused() throws InterruptedException {
        hold = new CountDownLatch(1);
        ProcessInstance instance = start(RECEIVE);
        CompletableFuture<Void> first =
                CompletableFuture.runAsync(() -> provider.correlateMessageEvent(instance.getId(), "answer", Map.of()));
        await().atMost(Duration.ofSeconds(20))
               .pollInterval(Duration.ofMillis(20))
               .until(() -> AFTER.get() == 1);
        CompletableFuture<Void> second =
                CompletableFuture.runAsync(() -> provider.correlateMessageEvent(instance.getId(), "answer", Map.of()));
        Thread.sleep(500);
        assertEquals(1, AFTER.get(), "the second message waits for the first one");
        hold.countDown();

        first.join();
        CompletionException refused = assertThrows(CompletionException.class, second::join);
        assertEquals(FlowableOptimisticLockingException.class, refused.getCause()
                                                                      .getClass());
        assertEquals(1, AFTER.get());
        assertEnded(instance);
    }

    /**
     * A failure of the steps after the wait makes the engine repeat the delivery of a kept message, and
     * after three of them list it as failed. The process still waits meanwhile, in both forms.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void anEarlyMessageIsDeliveredAgainAfterAFailure(boolean receive) {
        FAILURES.set(1);

        ProcessInstance instance = startWithEarlyMessage(receive);

        awaitEnded(instance);
        assertEquals(2, AFTER.get());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aMessageContinuesTheProcessWhoseEarlyMessageFailedForGood(boolean receive) {
        FAILURES.set(3);
        ProcessInstance instance = startWithEarlyMessage(receive);
        awaitDeadLetter(instance);
        assertEquals(3, AFTER.get());

        provider.correlateMessageEvent(instance.getId(), "the answer", Map.of());

        assertEnded(instance);
        assertEquals(4, AFTER.get());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void anEarlyMessageThatFailedForGoodCanBeRepeated(boolean receive) {
        FAILURES.set(3);
        ProcessInstance instance = startWithEarlyMessage(receive);

        engine.getManagementService()
              .moveDeadLetterJobToExecutableJob(awaitDeadLetter(instance).getId(), 1);

        awaitEnded(instance);
        assertEquals(4, AFTER.get());
    }

    /** The task that follows a repeated delivery is active for everybody who looks, in both forms. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theTaskAfterARepeatedDeliveryIsActive(boolean receive) {
        FAILURES.set(1);
        ProcessInstance instance = start(afterUserTask(earlyWait(receive)) + """
                <sequenceFlow id="u2" sourceRef="wait" targetRef="decide"/>
                <userTask id="decide"><extensionElements>
                  <flowable:executionListener event="start" class="%s"/>
                </extensionElements></userTask>
                """.formatted(After.class.getName()), "decide");
        provider.deliverMessageEvent(instance.getId(), "the answer");
        complete(instance);

        await().atMost(Duration.ofSeconds(30))
               .pollInterval(Duration.ofMillis(50))
               .until(() -> activities(instance).equals(List.of("decide")));
        assertEquals(2, AFTER.get(), "the first delivery failed");
        assertNotWaiting(instance, "the answer");
    }

    /**
     * A task whose asynchronous start failed for good is not reached, also after an operator removed
     * the failed job: neither form takes a message.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aTaskWhoseStartFailedDoesNotTakeTheMessage(boolean receive) {
        String wait = (receive ? RECEIVE.replace("/>", " flowable:async=\"true\">") + "%s</receiveTask>"
                : CATCH.replace("id=\"wait\">", "id=\"wait\" flowable:async=\"true\">%s")).formatted(
                        "<extensionElements><flowable:executionListener event=\"start\" class=\"" + After.class.getName()
                                + "\"/></extensionElements>");
        FAILURES.set(3);
        ProcessInstance instance = start(wait);
        Job failed = awaitDeadLetter(instance);

        assertNotWaiting(instance, "answer");
        engine.getManagementService()
              .deleteDeadLetterJob(failed.getId());
        assertNotWaiting(instance, "answer");
        assertEquals(3, AFTER.get());
    }

    private static ProcessInstance startWithEarlyMessage(boolean receive) {
        ProcessInstance instance = start(afterUserTask(earlyWait(receive)));
        provider.deliverMessageEvent(instance.getId(), "the answer");
        complete(instance);
        return instance;
    }

    private static Job awaitDeadLetter(ProcessInstance instance) {
        return await().atMost(Duration.ofSeconds(30))
                      .pollInterval(Duration.ofMillis(50))
                      .until(() -> engine.getManagementService()
                                         .createDeadLetterJobQuery()
                                         .processInstanceId(instance.getId())
                                         .singleResult(),
                              Objects::nonNull);
    }

    /** A wait that takes a message kept for it. */
    private static String earlyWait(boolean receive) {
        String listeners = """
                <extensionElements>
                  <flowable:executionListener event="start" expression="${EarlyMessages.checkWhenArmed(execution)}"/>
                  <flowable:executionListener event="end" expression="${EarlyMessages.consumed(execution)}"/>
                </extensionElements>
                """;
        return receive ? "<receiveTask id=\"wait\" messageRef=\"answerId\">" + listeners + "</receiveTask>"
                : "<intermediateCatchEvent id=\"wait\">" + listeners
                        + "<messageEventDefinition messageRef=\"answerId\"/></intermediateCatchEvent>";
    }

    /** A message that arrives before the process reaches the wait is kept for it, in both forms. */
    @Test
    void anEarlyMessageIsDeliveredWhenTheTaskIsReached() {
        for (String wait : List.of(earlyWait(true), earlyWait(false))) {
            ProcessInstance instance = start(afterUserTask(wait));

            try (OriginatingUser.Binding sender = OriginatingUser.bind("ivan", "bg")) {
                provider.deliverMessageEvent(instance.getId(), "the answer");
            }
            assertEquals(List.of("first"), activities(instance));
            complete(instance);

            awaitEnded(instance);
            assertEquals("ivan", variable(instance, BpmProviderFlowable.LAST_COMPLETED_BY), wait);

            // Nothing kept: the check when the task is reached leaves it waiting.
            ProcessInstance waiting = start(afterUserTask(wait));
            complete(waiting);
            awaitNoJobs(waiting);
            assertEquals(List.of("wait"), activities(waiting));
            provider.deliverMessageEvent(waiting.getId(), "the answer");
            assertEnded(waiting);
        }
    }

    /** Without the listeners neither form takes a message sent too early. */
    @Test
    void aMessageSentTooEarlyIsRefusedInBothForms() {
        for (String wait : List.of(RECEIVE, CATCH)) {
            ProcessInstance instance = start(afterUserTask(wait));

            assertNotWaiting(instance, "answer");
            complete(instance);

            assertEquals(List.of("wait"), activities(instance));
        }
    }

    /**
     * The engine may delete the executions of a parallel multi-instance step in an order its own
     * foreign key refuses, when they were created in the same millisecond, and then fails the last
     * completion - of a user task as well - as an optimistic lock. A repetition succeeds.
     */
    private static void sendRepeating(ProcessInstance instance) {
        await().atMost(Duration.ofSeconds(10))
               .ignoreException(FlowableOptimisticLockingException.class)
               .until(() -> {
                   provider.correlateMessageEvent(instance.getId(), "answer", Map.of());
                   return true;
               });
    }

    private static void assertNotWaiting(ProcessInstance instance, String messageName) {
        IllegalArgumentException refused =
                assertThrows(IllegalArgumentException.class, () -> provider.correlateMessageEvent(instance.getId(), messageName, Map.of()));
        assertEquals(
                "Process instance with id [" + instance.getId() + "] is not waiting on a message event with name [" + messageName + "]",
                refused.getMessage());
    }

    private static String holdListener(String event) {
        return "<extensionElements><flowable:executionListener event=\"" + event + "\" class=\"" + Hold.class.getName()
                + "\"/></extensionElements>";
    }

    private static String parallel(String one, String two) {
        return """
                <parallelGateway id="fork"/>
                <parallelGateway id="join"/>
                %s
                %s
                <sequenceFlow id="p1" sourceRef="fork" targetRef="wait"/>
                <sequenceFlow id="p2" sourceRef="fork" targetRef="other"/>
                <sequenceFlow id="p3" sourceRef="wait" targetRef="join"/>
                <sequenceFlow id="p4" sourceRef="other" targetRef="join"/>
                """.formatted(one, two);
    }

    private static String afterUserTask(String wait) {
        return "<userTask id=\"first\"/><sequenceFlow id=\"u1\" sourceRef=\"first\" targetRef=\"wait\"/>" + wait;
    }

    /** Starts a process that begins at the first step of the content and ends after {@code after}. */
    private static ProcessInstance start(String content) {
        return start(content, content.contains("id=\"join\"") ? "join" : "wait");
    }

    /** As above; {@code after} follows the given step. */
    private static ProcessInstance start(String content, String last) {
        String key = "receive" + ++definitions;
        String first = content.contains("id=\"fork\"") ? "fork" : content.contains("id=\"first\"") ? "first" : "wait";
        engine.getRepositoryService()
              .createDeployment()
              .tenantId(TENANT_ID)
              .addString(key + ".bpmn20.xml", """
                      <?xml version="1.0" encoding="UTF-8"?>
                      <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn"
                          xmlns:tns="http://www.flowable.org/processdef" targetNamespace="http://www.flowable.org/processdef">
                        <message id="answer" name="answer"/>
                        <message id="answerId" name="the answer"/>
                        <message id="otherId" name="other"/>
                        <process id="%s" isExecutable="true">
                          <startEvent id="start"/>
                          <sequenceFlow id="f1" sourceRef="start" targetRef="%s"/>
                          %s
                          <sequenceFlow id="f2" sourceRef="%s" targetRef="after"/>
                          <serviceTask id="after" flowable:class="%s"/>
                          <endEvent id="end"/>
                          <sequenceFlow id="f3" sourceRef="after" targetRef="end"/>
                        </process>
                      </definitions>
                      """.formatted(key, first, content, last, After.class.getName()))
              .deploy();
        return engine.getRuntimeService()
                     .startProcessInstanceByKeyAndTenantId(key, null, Map.of(), TENANT_ID);
    }

    private static void complete(ProcessInstance instance) {
        engine.getTaskService()
              .complete(engine.getTaskService()
                              .createTaskQuery()
                              .processInstanceId(instance.getId())
                              .singleResult()
                              .getId());
    }

    private static List<String> activities(ProcessInstance instance) {
        return engine.getRuntimeService()
                     .getActiveActivityIds(instance.getId());
    }

    private static Object variable(ProcessInstance instance, String name) {
        return engine.getHistoryService()
                     .createHistoricVariableInstanceQuery()
                     .processInstanceId(instance.getId())
                     .variableName(name)
                     .singleResult()
                     .getValue();
    }

    private static void assertEnded(ProcessInstance instance) {
        assertEquals(1, ended(instance), () -> "still at " + activities(instance));
    }

    private static void awaitEnded(ProcessInstance instance) {
        await().atMost(Duration.ofSeconds(30))
               .pollInterval(Duration.ofMillis(50))
               .until(() -> ended(instance) == 1);
    }

    private static long ended(ProcessInstance instance) {
        return engine.getHistoryService()
                     .createHistoricProcessInstanceQuery()
                     .processInstanceId(instance.getId())
                     .finished()
                     .count();
    }

    private static void awaitNoJobs(ProcessInstance instance) {
        await().atMost(Duration.ofSeconds(30))
               .pollInterval(Duration.ofMillis(50))
               .until(() -> {
                   List<Job> jobs = engine.getManagementService()
                                          .createJobQuery()
                                          .processInstanceId(instance.getId())
                                          .list();
                   return jobs.isEmpty();
               });
    }

    /** The provider resolves its tenant per call; it must match the one the instances run in. */
    private static TenantContext tenantContext() {
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(TENANT_ID);
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        return tenantContext;
    }

    /**
     * The step after the wait: counts its runs, and holds its transaction open for as long as a test
     * says.
     */
    public static class After implements JavaDelegate, ExecutionListener {

        private static final long serialVersionUID = 1L;

        @Override
        public void notify(DelegateExecution execution) {
            execute(execution);
        }

        @Override
        public void execute(DelegateExecution execution) {
            AFTER.incrementAndGet();
            waitForTheTest();
            if (FAILURES.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
                throw new IllegalStateException("not now");
            }
        }
    }

    /** Holds the job that enters or leaves the task. */
    public static class Hold implements ExecutionListener {

        private static final long serialVersionUID = 1L;

        @Override
        public void notify(DelegateExecution execution) {
            waitForTheTest();
        }
    }

    private static void waitForTheTest() {
        try {
            if (!hold.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the test never let the step go");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread()
                  .interrupt();
            throw new IllegalStateException(interrupted);
        }
    }
}
