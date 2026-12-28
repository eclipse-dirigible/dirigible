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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.flowable.common.engine.api.delegate.event.AbstractFlowableEventListener;
import org.flowable.common.engine.api.delegate.event.FlowableEngineEventType;
import org.flowable.common.engine.api.delegate.event.FlowableEvent;
import org.flowable.common.engine.api.delegate.event.FlowableEventListener;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.ProcessEngineConfiguration;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.ExecutionListener;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * An error raised while an error event subprocess handles one, on a REAL Flowable engine (#9901).
 * The stock engine has the event subprocess catch its own error, start again and raise it again,
 * without end, in one thread and one transaction; here the error goes to the scope around it.
 *
 * <p>
 * Every process is the issue's: {@code work} raises {@code bad} inside {@code part}, the event
 * subprocess {@code handler} of {@code part} catches it and raises it again, and the boundary event
 * {@code outer} of {@code part} leads to the user task {@code decide}. The engine stops after
 * {@value #MOST_ERRORS} caught errors, so a loop fails its test and never hangs it.
 */
@Timeout(value = 2, unit = TimeUnit.MINUTES)
class ErrorRaisedByItsHandlerEngineTest {

    private static final int MOST_ERRORS = 50;

    private static final AtomicInteger CAUGHT = new AtomicInteger();
    private static final AtomicInteger REPAIRS = new AtomicInteger();

    private static final String DATABASE = "jdbc:h2:mem:error-by-handler-test;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000";

    private static ProcessEngine engine;
    private static int definitions;

    /** Raises {@code bad}. */
    public static class RaiseBad implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            if ("repair".equals(execution.getCurrentActivityId())) {
                REPAIRS.incrementAndGet();
            }
            throw new BpmnError("bad", "raised by " + execution.getCurrentActivityId());
        }
    }

    /** Raises the error code named by the step's id: {@code raise_other} raises {@code other}. */
    public static class RaiseNamed implements JavaDelegate, ExecutionListener {

        private static final long serialVersionUID = 1L;

        @Override
        public void notify(DelegateExecution execution) {
            REPAIRS.incrementAndGet();
            execute(execution);
        }

        @Override
        public void execute(DelegateExecution execution) {
            throw new BpmnError(execution.getCurrentActivityId()
                                         .substring("raise_".length()));
        }
    }

    /** Raises {@code bad} until the variable {@code rounds} is used up. */
    public static class RaiseWhileRounds implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            int rounds = (Integer) execution.getVariable("rounds");
            if (rounds > 0) {
                execution.setVariable("rounds", rounds - 1);
                throw new BpmnError("bad");
            }
        }
    }

    /** Raises {@code other} at its first run in the instance, counted in the variable {@code runs}. */
    public static class RaiseOtherOnce implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            int runs = execution.getVariable("runs") instanceof Integer before ? before : 0;
            execution.setVariable("runs", runs + 1);
            if (runs == 0) {
                throw new BpmnError("other");
            }
        }
    }

    /** Raises {@code bad} once the variable {@code again} is set. */
    public static class RaiseBadAgain implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            if (execution.hasVariable("again")) {
                throw new BpmnError("bad");
            }
        }
    }

    /** Fails with an exception a step maps to {@code bad}. */
    public static class FailPlain implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            throw new IllegalStateException("plain failure of " + execution.getCurrentActivityId());
        }
    }

    /** Succeeds and counts. */
    public static class Repair implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            REPAIRS.incrementAndGet();
        }
    }

    /** What the expression and script steps call, and what raises in a listener. */
    public static class Raiser implements ExecutionListener {

        private static final long serialVersionUID = 1L;

        /** Raises {@code other}. */
        public Object raiseOther() {
            REPAIRS.incrementAndGet();
            throw new BpmnError("other", "raised by an expression");
        }

        /** Raises {@code bad}. */
        public Object raise() {
            REPAIRS.incrementAndGet();
            throw new BpmnError("bad", "raised by an expression");
        }

        @Override
        public void notify(DelegateExecution execution) {
            raise();
        }
    }

    @BeforeAll
    static void startEngine() {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl(DATABASE);
        configuration.setActivityBehaviorFactory(new ResilientActivityBehaviorFactory(new ResilientClassDelegateFactory()));
        FlowableEventListener limit = new AbstractFlowableEventListener() {

            @Override
            public void onEvent(FlowableEvent event) {
                if (CAUGHT.incrementAndGet() > MOST_ERRORS) {
                    throw new IllegalStateException("the errors have no end");
                }
            }

            @Override
            public boolean isFailOnException() {
                return true;
            }
        };
        configuration.setTypedEventListeners(Map.of(FlowableEngineEventType.ACTIVITY_ERROR_RECEIVED.name(), List.of(limit)));
        SelfCaughtErrorGuard.register(configuration);
        configuration.setBeans(Map.<Object, Object>of("raiser", new Raiser(), "raiseBad", new RaiseBad(), "failPlain", new FailPlain()));
        configuration.setAsyncExecutorActivate(true);
        configuration.getAsyncExecutorConfiguration()
                     .setDefaultAsyncJobAcquireWaitTime(Duration.ofMillis(100));
        configuration.setAsyncFailedJobWaitTime(0);
        configuration.setDefaultFailedJobWaitTime(0);
        configuration.setAsyncExecutorDefaultTimerJobAcquireWaitTime(100);
        engine = configuration.buildProcessEngine();
    }

    @AfterAll
    static void stopEngine() {
        engine.close();
    }

    @BeforeEach
    void reset() {
        CAUGHT.set(0);
        REPAIRS.set(0);
    }

    @Test
    void aClassDelegateInTheHandlerRaisesToTheScopeAround() {
        ProcessInstance instance = start(step("repair", RaiseBad.class));

        assertWaitsAtDecideAfterOneRepair(instance);
        assertEquals(1, engine.getHistoryService()
                              .createHistoricActivityInstanceQuery()
                              .processInstanceId(instance.getId())
                              .activityId("handler")
                              .count(),
                "the handler runs once");
        complete(instance);
        assertEnded(instance);
        assertEquals(0, engine.getHistoryService()
                              .createHistoricActivityInstanceQuery()
                              .processInstanceId(instance.getId())
                              .unfinished()
                              .count());
    }

    @Test
    void aDelegateExpressionInTheHandlerRaisesToTheScopeAround() {
        assertWaitsAtDecideAfterOneRepair(start("<serviceTask id=\"repair\" flowable:delegateExpression=\"${raiseBad}\"/>"));
    }

    @Test
    void anExpressionInTheHandlerRaisesToTheScopeAround() {
        assertWaitsAtDecideAfterOneRepair(start("<serviceTask id=\"repair\" flowable:expression=\"${raiser.raise()}\"/>"));
    }

    @Test
    void aScriptInTheHandlerRaisesToTheScopeAround() {
        assertWaitsAtDecideAfterOneRepair(
                start("<scriptTask id=\"repair\" scriptFormat=\"juel\"><script>${raiser.raise()}</script></scriptTask>"));
    }

    @Test
    void anErrorEndEventInTheHandlerRaisesToTheScopeAround() {
        ProcessInstance instance = startWithHandlerEnd("""
                <endEvent id="repair"><errorEventDefinition errorRef="bad"/></endEvent>
                """);

        assertWaitsAtDecide(instance);
        assertEquals(2, CAUGHT.get());
    }

    @Test
    void anExceptionMappedToTheErrorRaisesToTheScopeAround() {
        for (String implementation : List.of("flowable:class=\"" + FailPlain.class.getName() + "\"",
                "flowable:delegateExpression=\"${failPlain}\"")) {
            CAUGHT.set(0);
            ProcessInstance instance = start("""
                    <serviceTask id="repair" %s><extensionElements>
                      <flowable:mapException errorCode="bad">java.lang.IllegalStateException</flowable:mapException>
                    </extensionElements></serviceTask>
                    """.formatted(implementation));

            assertWaitsAtDecide(instance);
            assertEquals(2, CAUGHT.get(), implementation);
        }
    }

    @Test
    void theScopeAroundReceivesTheErrorsData() {
        ProcessInstance instance = start(step("repair", RaiseBad.class));

        assertEquals("bad", engine.getRuntimeService()
                                  .getVariable(instance.getId(), "outerCode"));
        assertEquals("raised by repair", engine.getRuntimeService()
                                               .getVariable(instance.getId(), "outerMessage"));
    }

    @Test
    void anAsynchronousStepInTheHandlerRaisesToTheScopeAround() {
        ProcessInstance instance =
                start("<serviceTask id=\"repair\" flowable:async=\"true\" flowable:class=\"" + RaiseBad.class.getName() + "\"/>");

        await().atMost(Duration.ofSeconds(30))
               .pollInterval(Duration.ofMillis(50))
               .until(() -> activities(instance).equals(List.of("decide")));
        assertWaitsAtDecideAfterOneRepair(instance);
        assertNoJobs(instance);
    }

    /** The handler's own subprocess has its own handler for the same code: that one catches. */
    @Test
    void aHandlerInsideTheHandlerCatchesWhatItsScopeRaises() {
        // The engine took either of the two, by chance, for the error of a step outside both.
        for (int i = 0; i < 10; i++) {
            REPAIRS.set(0);
            CAUGHT.set(0);
            ProcessInstance instance = start(inner(step("innerRepair", Repair.class)));

            assertEnded(instance);
            assertEquals(1, REPAIRS.get());
            assertEquals(2, CAUGHT.get());
        }
    }

    @Test
    void aHandlerInsideTheHandlerRaisesPastBoth() {
        ProcessInstance instance = start(inner(step("innerRepair", RaiseBad.class)));

        assertWaitsAtDecide(instance);
        assertEquals(3, CAUGHT.get(), "work's error, innerWork's and innerRepair's are caught once each");
    }

    /**
     * A step of the handler may have a boundary event for the error: the process goes on from there.
     */
    @Test
    void aBoundaryEventInsideTheHandlerCatchesTheErrorOfItsStep() {
        ProcessInstance instance = start(deploy(process(step("work", RaiseBad.class) + """
                <startEvent id="partStart"/>
                <endEvent id="partEnd"/>
                <sequenceFlow id="partStart_work" sourceRef="partStart" targetRef="work"/>
                <sequenceFlow id="work_partEnd" sourceRef="work" targetRef="partEnd"/>
                <subProcess id="handler" triggeredByEvent="true">
                  <startEvent id="caught"><errorEventDefinition errorRef="bad"/></startEvent>
                  %s
                  <boundaryEvent id="repairBad" attachedToRef="repair"><errorEventDefinition errorRef="bad"/></boundaryEvent>
                  %s
                  <endEvent id="repaired"/>
                  <sequenceFlow id="h1" sourceRef="caught" targetRef="repair"/>
                  <sequenceFlow id="h2" sourceRef="repairBad" targetRef="secondRepair"/>
                  <sequenceFlow id="h3" sourceRef="secondRepair" targetRef="repaired"/>
                </subProcess>
                """.formatted(step("repair", RaiseBad.class), step("secondRepair", Repair.class)))), Map.of());

        assertEnded(instance);
        assertEquals(2, REPAIRS.get());
    }

    /**
     * An instance the engine brought into the handler before the correction: the subprocess of the
     * handler runs beside it, not below it. The error still leaves the handler.
     */
    @Test
    void anInstanceStartedBeforeTheCorrectionRaisesToTheScopeAround() {
        StandaloneInMemProcessEngineConfiguration before = new StandaloneInMemProcessEngineConfiguration();
        before.setJdbcUrl(DATABASE);
        before.setDatabaseSchemaUpdate(ProcessEngineConfiguration.DB_SCHEMA_UPDATE_FALSE);
        String key = deploy(process(partBody(step("work", RaiseBad.class), """
                <subProcess id="inner">
                  <startEvent id="innerStart"/>
                  <userTask id="ask"/>
                  %s
                  <sequenceFlow id="i1" sourceRef="innerStart" targetRef="ask"/>
                  <sequenceFlow id="i2" sourceRef="ask" targetRef="repair"/>
                </subProcess>
                """.formatted(step("repair", RaiseBad.class)))));
        ProcessInstance instance = before.buildProcessEngine()
                                         .getRuntimeService()
                                         .startProcessInstanceByKey(key);
        assertTrue(activities(instance).contains("ask"));

        complete(instance);

        assertWaitsAtDecide(instance);
        assertEquals(1, REPAIRS.get());
    }

    /** The normal flow raises the error again in a later round of the scope: the handler runs again. */
    @Test
    void theHandlerRunsAgainForAnErrorOfTheNormalFlow() {
        ProcessInstance instance = start(deploy("""
                <startEvent id="start"/>
                %s
                <exclusiveGateway id="again" default="again_end"/>
                <endEvent id="end"/>
                <sequenceFlow id="start_part" sourceRef="start" targetRef="part"/>
                <sequenceFlow id="part_again" sourceRef="part" targetRef="again"/>
                <sequenceFlow id="again_part" sourceRef="again" targetRef="part">
                  <conditionExpression xsi:type="tFormalExpression">${rounds &gt; 0}</conditionExpression>
                </sequenceFlow>
                <sequenceFlow id="again_end" sourceRef="again" targetRef="end"/>
                """.formatted(part(step("work", RaiseWhileRounds.class), step("repair", Repair.class)))), Map.of("rounds", 3));

        assertEnded(instance);
        assertEquals(3, REPAIRS.get());
    }

    /** Two branches of one scope raise the error each: neither is raised by the handler. */
    @Test
    void theHandlerRunsForEachBranchThatRaises() {
        ProcessInstance instance = start(deploy("""
                <startEvent id="start"/>
                <subProcess id="part">
                  <startEvent id="partStart"/>
                  <parallelGateway id="fork"/>
                  %s
                  %s
                  <endEvent id="partEnd"/>
                  <sequenceFlow id="p1" sourceRef="partStart" targetRef="fork"/>
                  <sequenceFlow id="p2" sourceRef="fork" targetRef="work"/>
                  <sequenceFlow id="p3" sourceRef="fork" targetRef="work2"/>
                  <sequenceFlow id="p4" sourceRef="work" targetRef="partEnd"/>
                  <sequenceFlow id="p5" sourceRef="work2" targetRef="partEnd"/>
                  %s
                </subProcess>
                <endEvent id="end"/>
                <sequenceFlow id="start_part" sourceRef="start" targetRef="part"/>
                <sequenceFlow id="part_end" sourceRef="part" targetRef="end"/>
                """.formatted(step("work", RaiseBad.class), step("work2", RaiseBad.class),
                handler("handler", "bad", step("repair", Repair.class)))), Map.of());

        assertEnded(instance);
        assertEquals(2, REPAIRS.get());
    }

    /** The handler of a called process raises: the call activity's boundary event catches. */
    @Test
    void aHandlerInACalledProcessRaisesToTheCaller() {
        String called = deploy("""
                <startEvent id="calledStart"/>
                %s
                <endEvent id="calledEnd"/>
                <sequenceFlow id="c1" sourceRef="calledStart" targetRef="work"/>
                <sequenceFlow id="c2" sourceRef="work" targetRef="calledEnd"/>
                %s
                """.formatted(step("work", RaiseBad.class), handler("handler", "bad", step("repair", RaiseBad.class))));
        ProcessInstance instance = start(deploy("""
                <startEvent id="start"/>
                <callActivity id="part" calledElement="%s"/>
                %s
                <sequenceFlow id="start_part" sourceRef="start" targetRef="part"/>
                """.formatted(called, outer())), Map.of());

        assertWaitsAtDecideAfterOneRepair(instance);
        assertEquals(1, engine.getRuntimeService()
                              .createProcessInstanceQuery()
                              .processInstanceIds(Set.of(instance.getId()))
                              .count());
        assertEquals(0, engine.getRuntimeService()
                              .createProcessInstanceQuery()
                              .superProcessInstanceId(instance.getId())
                              .count(),
                "the called instance ends with its error");
    }

    /** The handler calls a process that raises: the error is the handler's own. */
    @Test
    void aProcessCalledByTheHandlerRaisesToTheScopeAroundTheHandler() {
        String called = deploy("""
                <startEvent id="calledStart"/>
                %s
                <endEvent id="calledEnd"/>
                <sequenceFlow id="c1" sourceRef="calledStart" targetRef="repair"/>
                <sequenceFlow id="c2" sourceRef="repair" targetRef="calledEnd"/>
                """.formatted(step("repair", RaiseBad.class)));

        ProcessInstance instance = start("<callActivity id=\"call\" calledElement=\"" + called + "\"/>");

        assertWaitsAtDecideAfterOneRepair(instance);
    }

    /**
     * A process whose handler calls the process itself: the called instance's handler is another run.
     */
    @Test
    void theHandlerOfAProcessCalledByItselfCatches() {
        String key = "self" + ++definitions;
        deployAs(key, """
                <startEvent id="start"/>
                %s
                <endEvent id="end"/>
                <sequenceFlow id="s1" sourceRef="start" targetRef="work"/>
                <sequenceFlow id="s2" sourceRef="work" targetRef="end"/>
                %s
                """.formatted(step("work", RaiseWhileRounds.class), handler("handler", "bad", """
                <callActivity id="call" calledElement="%s"><extensionElements>
                  <flowable:in source="rounds" target="rounds"/>
                </extensionElements></callActivity>
                """.formatted(key))));

        ProcessInstance instance = start(key, Map.of("rounds", 2));

        assertEnded(instance);
        assertEquals(2, CAUGHT.get());
    }

    @Test
    void withNoScopeAroundTheProcessFailsOnceAndSaysWhere() {
        String key = deploy("""
                <startEvent id="start"/>
                %s
                <endEvent id="end"/>
                <sequenceFlow id="s1" sourceRef="start" targetRef="work"/>
                <sequenceFlow id="s2" sourceRef="work" targetRef="end"/>
                %s
                """.formatted(step("work", RaiseBad.class), handler("handler", "bad", step("repair", RaiseBad.class))));

        RuntimeException failure = assertThrows(RuntimeException.class, () -> start(key, Map.of()));

        assertEquals(1, REPAIRS.get());
        assertNamesTheStep(failure, key, "repair");
    }

    /** The scope around may hold an event subprocess of its own instead of a boundary event. */
    @Test
    void theHandlerOfAnEnclosingSubprocessCatchesAndTheProcessGoesOn() {
        ProcessInstance instance = start(deploy("""
                <startEvent id="start"/>
                <subProcess id="whole">
                  <startEvent id="wholeStart"/>
                  %s
                  <endEvent id="wholeEnd"/>
                  <sequenceFlow id="w1" sourceRef="wholeStart" targetRef="part"/>
                  <sequenceFlow id="w2" sourceRef="part" targetRef="wholeEnd"/>
                  %s
                </subProcess>
                <userTask id="decide"/>
                <endEvent id="end"/>
                <sequenceFlow id="start_whole" sourceRef="start" targetRef="whole"/>
                <sequenceFlow id="whole_decide" sourceRef="whole" targetRef="decide"/>
                <sequenceFlow id="decide_end" sourceRef="decide" targetRef="end"/>
                """.formatted(part(step("work", RaiseBad.class), step("repair", RaiseBad.class)),
                handler("wholeHandler", "bad", step("wholeRepair", Repair.class)))), Map.of());

        assertWaitsAtDecide(instance);
        complete(instance);
        assertEnded(instance);
    }

    /** Another handler of the same scope catches another error the handler raises, as before. */
    @Test
    void aSiblingHandlerCatchesAnotherErrorOfTheHandler() {
        ProcessInstance instance = start(deploy(process("""
                <startEvent id="partStart"/>
                %s
                <endEvent id="partEnd"/>
                <sequenceFlow id="partStart_work" sourceRef="partStart" targetRef="work"/>
                <sequenceFlow id="work_partEnd" sourceRef="work" targetRef="partEnd"/>
                %s
                %s
                """.formatted(step("work", RaiseBad.class), handler("handler", "bad", step("raise_other", RaiseNamed.class)),
                handler("sibling", "other", step("repair", Repair.class))))), Map.of());

        assertEnded(instance);
        assertEquals(1, REPAIRS.get());
    }

    /** Two handlers of one scope that raise each other's error end after one run each. */
    @Test
    void siblingHandlersDoNotRaiseEachOtherWithoutEnd() {
        for (String async : List.of("", "flowable:async=\"true\"")) {
            CAUGHT.set(0);
            ProcessInstance instance = start(deploy(process("""
                    <startEvent id="partStart"/>
                    %s
                    <endEvent id="partEnd"/>
                    <sequenceFlow id="partStart_work" sourceRef="partStart" targetRef="work"/>
                    <sequenceFlow id="work_partEnd" sourceRef="work" targetRef="partEnd"/>
                    %s
                    %s
                    """.formatted(step("work", RaiseBad.class), handler("handler", "bad", step("raise_other", RaiseNamed.class)),
                    handler("sibling", "other",
                            "<serviceTask id=\"raise_bad\" " + async + " flowable:class=\"" + RaiseNamed.class.getName() + "\"/>")))),
                    Map.of());

            await().atMost(Duration.ofSeconds(30))
                   .pollInterval(Duration.ofMillis(50))
                   .until(() -> activities(instance).equals(List.of("decide")));
            assertEquals(3, CAUGHT.get());
        }
    }

    /**
     * The scope is a multi-instance subprocess. In BPMN the error a handler raises leaves its instance,
     * and with it all the instances: whoever catches around them goes on once, and what the other
     * instances still do is over. Whether the handler raises once or always makes no difference, as it
     * runs again only for an instance that is still there.
     */
    @ParameterizedTest
    @CsvSource({"BOUNDARY_ON_WHOLE,true", "BOUNDARY_ON_WHOLE,false", "HANDLER_OF_WHOLE,true", "HANDLER_OF_WHOLE,false",
            "BOUNDARY_ON_PART,true", "BOUNDARY_ON_PART,false"})
    void theHandlerOfAMultiInstanceSubprocessRaisesToTheScopeAroundAllInstances(String catcher, boolean sequential) {
        for (int raises : List.of(1, 100)) {
            CAUGHT.set(0);
            ProcessInstance instance =
                    start(deploy(multiInstancePart(catcher, sequential, step("repair", RaiseWhileRounds.class))), Map.of("rounds", raises));

            // the error of work in each instance that started, and the one the handler raises
            assertEquals(sequential ? 2 : 3, CAUGHT.get());
            assertEquals(1, engine.getTaskService()
                                  .createTaskQuery()
                                  .processInstanceId(instance.getId())
                                  .taskDefinitionKey("decide")
                                  .count(),
                    () -> "at " + activities(instance));
            assertEquals(0, engine.getRuntimeService()
                                  .createExecutionQuery()
                                  .processInstanceId(instance.getId())
                                  .activityId("part")
                                  .count(),
                    "no instance of part is left");
            complete(instance);
            assertEnded(instance);
        }
    }

    /** A handler that repairs keeps its instance: the other instances and the process go on. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theHandlerOfAMultiInstanceSubprocessRepairsEachInstance(boolean sequential) {
        ProcessInstance instance =
                start(deploy(multiInstancePart("BOUNDARY_ON_WHOLE", sequential, step("repair", Repair.class))), Map.of());

        assertEquals(2, REPAIRS.get());
        assertEnded(instance);
    }

    /** Two branches of the handler raise: the first error interrupts the scope, the second is over. */
    @Test
    void twoBranchesOfTheHandlerRaiseOneError() {
        ProcessInstance instance = start(deploy(process(step("work", RaiseBad.class) + """
                <startEvent id="partStart"/>
                <sequenceFlow id="partStart_work" sourceRef="partStart" targetRef="work"/>
                <subProcess id="handler" triggeredByEvent="true">
                  <startEvent id="caught"><errorEventDefinition errorRef="bad"/></startEvent>
                  <parallelGateway id="fork"/>
                  %s
                  %s
                  <sequenceFlow id="h1" sourceRef="caught" targetRef="fork"/>
                  <sequenceFlow id="h2" sourceRef="fork" targetRef="repair1"/>
                  <sequenceFlow id="h3" sourceRef="fork" targetRef="repair2"/>
                </subProcess>
                """.formatted(step("repair1", RaiseBad.class), step("repair2", RaiseBad.class)))), Map.of());

        assertWaitsAtDecide(instance);
        assertEquals(2, CAUGHT.get());
        complete(instance);
        assertEnded(instance);
    }

    /**
     * Whom an error has left is forgotten when the event subprocesses it went through have ended: a
     * later error of the normal flow finds them all again.
     */
    @Test
    void aLaterErrorOfAnotherBranchFindsEveryHandlerAgain() {
        ProcessInstance instance = start(deploy(process("""
                <startEvent id="partStart"/>
                <parallelGateway id="fork"/>
                %s
                <userTask id="later"/>
                <serviceTask id="workLater" flowable:expression="${raiser.raiseOther()}"/>
                <sequenceFlow id="p1" sourceRef="partStart" targetRef="fork"/>
                <sequenceFlow id="p2" sourceRef="fork" targetRef="work"/>
                <sequenceFlow id="p3" sourceRef="fork" targetRef="later"/>
                <sequenceFlow id="p4" sourceRef="later" targetRef="workLater"/>
                %s
                %s
                """.formatted(step("work", RaiseBad.class), handler("handler", "bad", step("repair", RaiseOtherOnce.class)),
                handler("sibling", "other", step("repairOther", RaiseBadAgain.class))))), Map.of());
        assertEquals(2, CAUGHT.get(), "bad by handler, other by sibling");

        engine.getRuntimeService()
              .setVariable(instance.getId(), "again", true);
        complete(instance);

        assertEnded(instance);
        assertEquals(4, CAUGHT.get(), "other by sibling, bad by handler");
        assertRemembersNothing(instance);
    }

    /** The chains of two branches do not know of each other, also while both run. */
    @Test
    void theChainOfABranchDoesNotCountForAnotherOne() {
        ProcessInstance instance = start(deploy(process("""
                <startEvent id="partStart"/>
                <parallelGateway id="fork"/>
                %s
                <userTask id="later"/>
                <serviceTask id="workLater" flowable:expression="${raiser.raise()}"/>
                <sequenceFlow id="p1" sourceRef="partStart" targetRef="fork"/>
                <sequenceFlow id="p2" sourceRef="fork" targetRef="work"/>
                <sequenceFlow id="p3" sourceRef="fork" targetRef="later"/>
                <sequenceFlow id="p4" sourceRef="later" targetRef="workLater"/>
                %s
                %s
                """.formatted(step("work", RaiseBad.class), handler("handler", "bad", step("repair", RaiseOtherOnce.class)),
                handler("sibling", "other", "<userTask id=\"ask\"/>")))), Map.of());

        completeTask(instance, "later");

        assertEquals(3, CAUGHT.get(), "the second bad is caught by handler although the first one has left it");
        assertEquals(List.of(), engine.getHistoryService()
                                      .createHistoricActivityInstanceQuery()
                                      .processInstanceId(instance.getId())
                                      .activityId("decide")
                                      .list());
        completeTask(instance, "ask");
        assertEnded(instance);
    }

    /**
     * Event subprocesses whose listeners raise each other's errors, in one transaction or with an
     * asynchronous step between them: the engine's own search let them do so without end.
     */
    @Test
    void siblingHandlersWhoseListenersRaiseEachOthersErrorFailOnce() {
        String key = deploy(process(partBody(step("work", RaiseBad.class), listenerRaises("other", ""))
                + handler("sibling", "other", listenerRaises("bad", ""))));

        RuntimeException failure = assertThrows(RuntimeException.class, () -> start(key, Map.of()));

        assertNamesTheStep(failure, key, "handler");
        assertEquals(2, REPAIRS.get(), "each listener ran once");
    }

    @Test
    void anAsynchronousChainOfListenersEndsAsWell() {
        String async = "flowable:async=\"true\"";
        ProcessInstance instance = start(deploy(process(partBody(step("work", RaiseBad.class), listenerRaises("other", async))
                + handler("sibling", "other", listenerRaises("bad", async)))), Map.of());

        await().atMost(Duration.ofSeconds(30))
               .pollInterval(Duration.ofMillis(50))
               .until(() -> engine.getManagementService()
                                  .createDeadLetterJobQuery()
                                  .processInstanceId(instance.getId())
                                  .count() == 1);
        String message = engine.getManagementService()
                               .createDeadLetterJobQuery()
                               .processInstanceId(instance.getId())
                               .singleResult()
                               .getExceptionMessage();
        assertTrue(message.contains("[handler]") && message.contains("[bad]"), message);
        assertEquals(4, REPAIRS.get(), "the first listener once, the second once in each of its three attempts");
    }

    /** A listener's error that another event subprocess handles is no loop: the process goes on. */
    @Test
    void aSiblingHandlerCatchesTheErrorOfAListener() {
        ProcessInstance instance = start(deploy(process(partBody(step("work", RaiseBad.class), listenerRaises("other", ""))
                + handler("sibling", "other", step("repairOther", Repair.class)))), Map.of());

        assertEnded(instance);
        assertEquals(2, REPAIRS.get());
        assertRemembersNothing(instance);
    }

    /**
     * What the platform does not correct - an error of a listener, of a multi-instance step - fails
     * once.
     */
    @Test
    void anErrorTheEngineRaisesItselfFailsOnceAndSaysWhere() {
        String listener = deploy(process(partBody(step("work", RaiseBad.class), """
                <serviceTask id="repair" flowable:class="%s"><extensionElements>
                  <flowable:executionListener event="start" delegateExpression="${raiser}"/>
                </extensionElements></serviceTask>
                """.formatted(Repair.class.getName()))));
        String repairTwice =
                """
                        <serviceTask id="repair" flowable:class="%s">
                          <multiInstanceLoopCharacteristics isSequential="false"><loopCardinality>2</loopCardinality></multiInstanceLoopCharacteristics>
                        </serviceTask>
                        """.formatted(
                        RaiseBad.class.getName());
        String multiInstance = deploy(process(partBody(step("work", RaiseBad.class), repairTwice)));
        for (String key : List.of(listener, multiInstance)) {
            CAUGHT.set(0);
            REPAIRS.set(0);

            RuntimeException failure = assertThrows(RuntimeException.class, () -> start(key, Map.of()));

            assertTrue(REPAIRS.get() <= 2, "each of the two instances raises at most once: " + REPAIRS.get());
            assertNamesTheStep(failure, key, "handler");
        }
    }

    /** A step whose start listener raises the error. */
    private static String listenerRaises(String error, String attributes) {
        return """
                <serviceTask id="raise_%s" %s flowable:class="%s"><extensionElements>
                  <flowable:executionListener event="start" class="%s"/>
                </extensionElements></serviceTask>
                """.formatted(error, attributes, Repair.class.getName(), RaiseNamed.class.getName());
    }

    private static void assertRemembersNothing(ProcessInstance instance) {
        assertEquals(0, engine.getRuntimeService()
                              .createVariableInstanceQuery()
                              .processInstanceId(instance.getId())
                              .variableName(HandlerErrorPropagation.LEFT_HANDLERS_VARIABLE)
                              .count());
        assertEquals(0, engine.getHistoryService()
                              .createHistoricVariableInstanceQuery()
                              .processInstanceId(instance.getId())
                              .variableName(HandlerErrorPropagation.LEFT_HANDLERS_VARIABLE)
                              .count());
    }

    private static void completeTask(ProcessInstance instance, String task) {
        engine.getTaskService()
              .complete(engine.getTaskService()
                              .createTaskQuery()
                              .processInstanceId(instance.getId())
                              .taskDefinitionKey(task)
                              .singleResult()
                              .getId());
    }

    /** {@code part}, run twice inside {@code whole}, with someone around it who catches {@code bad}. */
    private static String multiInstancePart(String catcher, boolean sequential, String repair) {
        String boundary = """
                <boundaryEvent id="outer" attachedToRef="%s"><errorEventDefinition errorRef="bad"/></boundaryEvent>
                <userTask id="decide"/>
                <sequenceFlow id="outer_decide" sourceRef="outer" targetRef="decide"/>
                """;
        String inWhole = switch (catcher) {
            case "HANDLER_OF_WHOLE" -> handler("wholeHandler", "bad", "<userTask id=\"decide\"/>");
            case "BOUNDARY_ON_PART" -> boundary.formatted("part");
            default -> "";
        };
        return """
                <startEvent id="start"/>
                <subProcess id="whole">
                  <startEvent id="wholeStart"/>
                  <subProcess id="part">
                    <multiInstanceLoopCharacteristics isSequential="%s"><loopCardinality>2</loopCardinality></multiInstanceLoopCharacteristics>
                    %s
                  </subProcess>
                  <endEvent id="wholeEnd"/>
                  <sequenceFlow id="w1" sourceRef="wholeStart" targetRef="part"/>
                  <sequenceFlow id="w2" sourceRef="part" targetRef="wholeEnd"/>
                  %s
                </subProcess>
                %s
                <endEvent id="end"/>
                <sequenceFlow id="start_whole" sourceRef="start" targetRef="whole"/>
                <sequenceFlow id="whole_end" sourceRef="whole" targetRef="end"/>
                """.formatted(
                sequential, partBody(step("work", RaiseBad.class), repair), inWhole,
                "BOUNDARY_ON_WHOLE".equals(catcher) ? boundary.formatted("whole") : "");
    }

    private static void assertNamesTheStep(RuntimeException failure, String process, String step) {
        String message = failure.getMessage();
        assertTrue(message.contains("[" + process + "]") && message.contains("[" + step + "]") && message.contains("[bad]"), message);
    }

    private static void assertWaitsAtDecideAfterOneRepair(ProcessInstance instance) {
        assertWaitsAtDecide(instance);
        assertEquals(1, REPAIRS.get());
        assertEquals(2, CAUGHT.get(), "work's error is caught by the handler, the handler's by outer");
    }

    private static void assertWaitsAtDecide(ProcessInstance instance) {
        assertEquals(List.of("decide"), activities(instance));
    }

    private static void assertEnded(ProcessInstance instance) {
        assertEquals(0, engine.getRuntimeService()
                              .createProcessInstanceQuery()
                              .processInstanceId(instance.getId())
                              .count(),
                () -> "still at " + activities(instance));
    }

    private static void assertNoJobs(ProcessInstance instance) {
        await().atMost(Duration.ofSeconds(30))
               .pollInterval(Duration.ofMillis(50))
               .until(() -> engine.getManagementService()
                                  .createJobQuery()
                                  .processInstanceId(instance.getId())
                                  .count() == 0);
        assertEquals(0, engine.getManagementService()
                              .createTimerJobQuery()
                              .processInstanceId(instance.getId())
                              .count());
    }

    private static List<String> activities(ProcessInstance instance) {
        return engine.getRuntimeService()
                     .getActiveActivityIds(instance.getId());
    }

    private static void complete(ProcessInstance instance) {
        engine.getTaskService()
              .complete(engine.getTaskService()
                              .createTaskQuery()
                              .processInstanceId(instance.getId())
                              .singleResult()
                              .getId());
    }

    /** Starts the issue's process with the given step in the handler. */
    private static ProcessInstance start(String repair) {
        return start(deploy(process(partBody(step("work", RaiseBad.class), repair))), Map.of());
    }

    /** Starts the issue's process with a handler that ends in the given event. */
    private static ProcessInstance startWithHandlerEnd(String repairEnd) {
        return start(deploy(process(step("work", RaiseBad.class) + """
                <startEvent id="partStart"/>
                <endEvent id="partEnd"/>
                <sequenceFlow id="partStart_work" sourceRef="partStart" targetRef="work"/>
                <sequenceFlow id="work_partEnd" sourceRef="work" targetRef="partEnd"/>
                <subProcess id="handler" triggeredByEvent="true">
                  <startEvent id="caught"><errorEventDefinition errorRef="bad"/></startEvent>
                  %s
                  <sequenceFlow id="caught_repair" sourceRef="caught" targetRef="repair"/>
                </subProcess>
                """.formatted(repairEnd))), Map.of());
    }

    private static ProcessInstance start(String key, Map<String, Object> variables) {
        return engine.getRuntimeService()
                     .startProcessInstanceByKey(key, variables);
    }

    private static String step(String id, Class<?> delegate) {
        return "<serviceTask id=\"" + id + "\" flowable:class=\"" + delegate.getName() + "\"/>";
    }

    /** The issue's process around the content of {@code part}. */
    private static String process(String partBody) {
        return """
                <startEvent id="start"/>
                <subProcess id="part">%s</subProcess>
                %s
                <sequenceFlow id="start_part" sourceRef="start" targetRef="part"/>
                """.formatted(partBody, outer());
    }

    private static String outer() {
        return """
                <boundaryEvent id="outer" attachedToRef="part">
                  <extensionElements><flowable:in source="errorMessage" target="outerMessage"/></extensionElements>
                  <errorEventDefinition errorRef="bad" flowable:errorVariableName="outerCode"/>
                </boundaryEvent>
                <userTask id="decide"/>
                <endEvent id="end"/>
                <sequenceFlow id="part_end" sourceRef="part" targetRef="end"/>
                <sequenceFlow id="outer_decide" sourceRef="outer" targetRef="decide"/>
                <sequenceFlow id="decide_end" sourceRef="decide" targetRef="end"/>
                """;
    }

    private static String part(String work, String repair) {
        return "<subProcess id=\"part\">" + partBody(work, repair) + "</subProcess>";
    }

    private static String partBody(String work, String repair) {
        return """
                <startEvent id="partStart"/>
                %s
                <endEvent id="partEnd"/>
                <sequenceFlow id="partStart_work" sourceRef="partStart" targetRef="work"/>
                <sequenceFlow id="work_partEnd" sourceRef="work" targetRef="partEnd"/>
                %s
                """.formatted(work, handler("handler", "bad", repair));
    }

    /** An event subprocess of one step for an error. */
    private static String handler(String id, String error, String step) {
        String stepId = step.replaceFirst("(?s)^.*? id=\"([^\"]+)\".*$", "$1");
        return """
                <subProcess id="%1$s" triggeredByEvent="true">
                  <startEvent id="%1$sCaught"><errorEventDefinition errorRef="%2$s"/></startEvent>
                  %3$s
                  <endEvent id="%1$sDone"/>
                  <sequenceFlow id="%1$s_1" sourceRef="%1$sCaught" targetRef="%4$s"/>
                  <sequenceFlow id="%1$s_2" sourceRef="%4$s" targetRef="%1$sDone"/>
                </subProcess>
                """.formatted(id, error, step, stepId);
    }

    /** A subprocess for the handler, with a step that raises and a handler of its own. */
    private static String inner(String innerRepair) {
        return """
                <subProcess id="inner">
                  <startEvent id="innerStart"/>
                  %s
                  <endEvent id="innerEnd"/>
                  <sequenceFlow id="i1" sourceRef="innerStart" targetRef="innerWork"/>
                  <sequenceFlow id="i2" sourceRef="innerWork" targetRef="innerEnd"/>
                  %s
                </subProcess>
                """.formatted(step("innerWork", RaiseBad.class), handler("innerHandler", "bad", innerRepair));
    }

    private static String deploy(String content) {
        String key = "errorAgain" + ++definitions;
        deployAs(key, content);
        return key;
    }

    private static void deployAs(String key, String content) {
        engine.getRepositoryService()
              .createDeployment()
              .addString(key + ".bpmn20.xml", """
                      <?xml version="1.0" encoding="UTF-8"?>
                      <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn"
                          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" targetNamespace="http://www.flowable.org/processdef">
                        <error id="bad" errorCode="bad"/>
                        <error id="other" errorCode="other"/>
                        <process id="%s" isExecutable="true">%s</process>
                      </definitions>
                      """.formatted(key, content))
              .deploy();
    }
}
