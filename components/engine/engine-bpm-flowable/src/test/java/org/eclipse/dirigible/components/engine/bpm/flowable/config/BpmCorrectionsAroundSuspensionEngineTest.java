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

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.ResilientActivityBehaviorFactory;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.ResilientClassDelegateFactory;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.SelfCaughtErrorGuard;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.TimerRoundAttempts;
import org.eclipse.dirigible.repository.api.IRepository;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * What the platform corrects in a running process - the error of an error event subprocess (#9901),
 * the attempts of a repeating timer (#9902), the message of a receive task (#9904) - holds when the
 * tenant is suspended and resumed around it (#9781), and no step runs twice.
 */
@Timeout(value = 2, unit = TimeUnit.MINUTES)
class BpmCorrectionsAroundSuspensionEngineTest {

    private static final String URL = "jdbc:h2:mem:corrections-around-suspension-test;DB_CLOSE_DELAY=-1";
    private static final String ACME = "acme";
    private static final String KEY = "around";

    private static final List<String> RAN = new CopyOnWriteArrayList<>();
    private static volatile String heldStep;
    private static volatile CountDownLatch running;
    private static volatile CountDownLatch letGo;

    private ProcessEngine engine;
    private BpmTenantSuspension suspension;
    private BpmProviderFlowable provider;

    @BeforeEach
    void startEngine() {
        RAN.clear();
        hold(null);
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl(URL + ";LOCK_TIMEOUT=30000");
        configuration.setAsyncExecutorActivate(true);
        configuration.setDefaultFailedJobWaitTime(0);
        configuration.setAsyncFailedJobWaitTime(0);
        configuration.setAsyncExecutorDefaultTimerJobAcquireWaitTime(50);
        configuration.setAsyncExecutorDefaultAsyncJobAcquireWaitTime(50);
        configuration.setActivityBehaviorFactory(new ResilientActivityBehaviorFactory(new ResilientClassDelegateFactory()));
        SelfCaughtErrorGuard.register(configuration);
        TimerRoundAttempts.register(configuration);
        InstanceReleasingAsyncRunnable.register(configuration);
        engine = configuration.buildProcessEngine();
        TenantContext suspended = mock(TenantContext.class);
        when(suspended.isSuspended(ACME)).thenReturn(true);
        suspension = new BpmTenantSuspension(engine, suspended, List.of());
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(ACME);
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        provider = new BpmProviderFlowable(mock(IRepository.class), tenantContext, new FlowableArtefactsValidator(engine, tenantContext),
                engine);
    }

    @AfterEach
    void stopEngine() {
        letGo.countDown();
        engine.close();
    }

    /**
     * The step after a receive task runs in the sender's transaction, which the suspension waits for.
     */
    @Test
    void theStepAfterAReceiveTaskRunsOnceAndASuspendedInstanceRefusesTheMessage() throws Exception {
        String content = """
                <receiveTask id="wait" messageRef="answer"/>
                %s
                <userTask id="decide"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="wait"/>
                <sequenceFlow id="f2" sourceRef="wait" targetRef="after"/>
                <sequenceFlow id="f3" sourceRef="after" targetRef="decide"/>
                <sequenceFlow id="f4" sourceRef="decide" targetRef="end"/>
                """.formatted(step("after", ""));
        ProcessInstance instance = start(content);
        hold("after");
        CompletableFuture<Void> sending = CompletableFuture.runAsync(() -> correlate(instance));
        assertTrue(running.await(30, TimeUnit.SECONDS));

        CompletableFuture<Void> suspending = CompletableFuture.runAsync(() -> suspension.suspend(ACME));
        Thread.sleep(1000);
        assertTrue(!suspending.isDone(), "the suspension waits for the message's transaction");
        letGo.countDown();
        sending.join();
        suspending.join();
        suspension.resume(ACME);

        assertEquals(List.of("decide"), activities(instance));
        assertEquals(List.of("after"), RAN);

        ProcessInstance waiting = engine.getRuntimeService()
                                        .startProcessInstanceByKeyAndTenantId(KEY, ACME);
        suspension.suspend(ACME);
        assertThrows(FlowableException.class, () -> correlate(waiting));
        suspension.resume(ACME);
        assertEquals(List.of("wait"), activities(waiting));
        correlate(waiting);
        assertEquals(List.of("decide"), activities(waiting));
        assertEquals(List.of("after", "after"), RAN);
    }

    /**
     * The step that follows the message ends the process, for which the message needs the row of the
     * instance. A suspension that waits for the message while it holds that row is a deadlock, and the
     * message may lose it after its step ran.
     */
    @Test
    void aSuspensionDoesNotHoldTheInstanceWhileItWaitsForAMessage() throws Exception {
        ProcessInstance instance = start("""
                <receiveTask id="wait" messageRef="answer"/>
                %s
                <sequenceFlow id="f1" sourceRef="start" targetRef="wait"/>
                <sequenceFlow id="f2" sourceRef="wait" targetRef="last"/>
                <sequenceFlow id="f3" sourceRef="last" targetRef="end"/>
                """.formatted(step("last", "")));
        hold("last");
        CompletableFuture<Void> sending = CompletableFuture.runAsync(() -> correlate(instance));
        assertTrue(running.await(30, TimeUnit.SECONDS));
        CompletableFuture<Void> suspending = CompletableFuture.runAsync(() -> suspension.suspend(ACME));
        Thread.sleep(1000);

        assertTrue(!suspending.isDone(), "the suspension waits for the message's transaction");
        try (Connection connection = DriverManager.getConnection(URL + ";LOCK_TIMEOUT=5000", "sa", "");
                PreparedStatement row = connection.prepareStatement("SELECT ID_ FROM ACT_RU_EXECUTION WHERE ID_ = ? FOR UPDATE")) {
            row.setString(1, instance.getId());
            assertTrue(row.executeQuery()
                          .next(),
                    "the row of the instance is free");
        }
        letGo.countDown();
        sending.join();
        suspending.join();

        assertEquals(List.of("last"), RAN);
        assertEquals(0, engine.getRuntimeService()
                              .createProcessInstanceQuery()
                              .count());
    }

    /**
     * The handler's step is running when the suspension begins; its error still leaves the handler,
     * once.
     */
    @Test
    void anErrorOfTheHandlerLeavesItOnceAroundASuspension() throws Exception {
        ProcessInstance instance = start("""
                <subProcess id="part">
                  <startEvent id="partStart"/>
                  %s
                  <sequenceFlow id="p1" sourceRef="partStart" targetRef="raise"/>
                  <subProcess id="handler" triggeredByEvent="true">
                    <startEvent id="caught"><errorEventDefinition errorRef="bad"/></startEvent>
                    %s
                    <sequenceFlow id="h1" sourceRef="caught" targetRef="raiseAgain"/>
                  </subProcess>
                </subProcess>
                <boundaryEvent id="outer" attachedToRef="part"><errorEventDefinition errorRef="bad"/></boundaryEvent>
                <userTask id="decide"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="part"/>
                <sequenceFlow id="f2" sourceRef="outer" targetRef="decide"/>
                <sequenceFlow id="f3" sourceRef="decide" targetRef="end"/>
                """.formatted(step("raise", ""), step("raiseAgain", "flowable:async='true'")), "raiseAgain");
        assertTrue(running.await(30, TimeUnit.SECONDS));

        CompletableFuture<Void> suspending = CompletableFuture.runAsync(() -> suspension.suspend(ACME));
        Thread.sleep(500);
        letGo.countDown();
        suspending.join();
        suspension.resume(ACME);

        await().atMost(Duration.ofSeconds(30))
               .until(() -> activities(instance).equals(List.of("decide")));
        assertEquals(List.of("raise", "raiseAgain"), RAN);
    }

    /** Every round fails twice, and the tenant is suspended and resumed all the while. */
    @Test
    void theRoundsOfATimerKeepTheirAttemptsAroundSuspensions() throws Exception {
        ProcessInstance instance = start("""
                <userTask id="work"/>
                <boundaryEvent id="every" attachedToRef="work" cancelActivity="false">
                  <timerEventDefinition><timeCycle>R4/PT1S</timeCycle></timerEventDefinition>
                </boundaryEvent>
                %s
                <endEvent id="reminded"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="work"/>
                <sequenceFlow id="f2" sourceRef="work" targetRef="end"/>
                <sequenceFlow id="f3" sourceRef="every" targetRef="failTwice"/>
                <sequenceFlow id="f4" sourceRef="failTwice" targetRef="reminded"/>
                """.formatted(step("failTwice", "")));

        await().atMost(Duration.ofSeconds(60))
               .pollInterval(Duration.ofMillis(200))
               .until(() -> {
                   suspension.suspend(ACME);
                   suspension.resume(ACME);
                   return RAN.size() >= 12;
               });
        await().atMost(Duration.ofSeconds(20))
               .until(() -> engine.getManagementService()
                                  .createTimerJobQuery()
                                  .count() == 0
                       && engine.getManagementService()
                                .createJobQuery()
                                .count() == 0);

        assertEquals(12, RAN.size(), "four rounds of three attempts");
        assertEquals(0, engine.getManagementService()
                              .createDeadLetterJobQuery()
                              .count());
        assertEquals(List.of("work"), activities(instance));
    }

    private void correlate(ProcessInstance instance) {
        provider.correlateMessageEvent(instance.getId(), "answer", Map.of());
    }

    private List<String> activities(ProcessInstance instance) {
        return engine.getRuntimeService()
                     .getActiveActivityIds(instance.getId());
    }

    private static void hold(String step) {
        running = new CountDownLatch(1);
        letGo = new CountDownLatch(1);
        heldStep = step;
    }

    private static String step(String id, String attributes) {
        return "<serviceTask id='" + id + "' flowable:class='" + Step.class.getName() + "' " + attributes + "/>";
    }

    private ProcessInstance start(String content) {
        return start(content, null);
    }

    private ProcessInstance start(String content, String held) {
        engine.getRepositoryService()
              .createDeployment()
              .tenantId(ACME)
              .addString(KEY + ".bpmn20.xml", """
                      <?xml version="1.0" encoding="UTF-8"?>
                      <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn"
                          targetNamespace="http://www.flowable.org/processdef">
                        <error id="bad" errorCode="bad"/>
                        <message id="answer" name="answer"/>
                        <process id="%s" isExecutable="true">
                          <startEvent id="start"/>
                          %s
                          <endEvent id="end"/>
                        </process>
                      </definitions>
                      """.formatted(KEY, content))
              .deploy();
        hold(held);
        return engine.getRuntimeService()
                     .startProcessInstanceByKeyAndTenantId(KEY, ACME);
    }

    /** Records its run, waits when the test holds it, and fails as its id says. */
    public static class Step implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            String id = execution.getCurrentActivityId();
            RAN.add(id);
            if (id.equals(heldStep)) {
                heldStep = null;
                running.countDown();
                try {
                    if (!letGo.await(30, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("the test never let the step go");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread()
                          .interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }
            if (id.startsWith("raise")) {
                throw new BpmnError("bad");
            }
            if ("failTwice".equals(id) && RAN.size() % 3 != 0) {
                throw new IllegalStateException("not now");
            }
        }
    }
}
