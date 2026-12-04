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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import org.eclipse.dirigible.components.engine.bpm.flowable.service.RecordsUnitOfWork;
import org.flowable.common.engine.impl.cfg.TransactionState;
import org.flowable.common.engine.impl.context.Context;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A task completion runs its steps in ONE unit of work on the application's records, and each step
 * on a savepoint of it (#8962), on a REAL Flowable engine: a step after the task writes a record,
 * the step after it refuses, fails into its error boundary, or passes.
 *
 * <p>
 * The unit stands for the data store's: it records whether it committed or rolled back and whether
 * a step's savepoint took the step back, and the write step records whether it ran inside it - and,
 * from the engine's after-commit hook, whether the unit was still open when the engine committed.
 */
class TaskCompletionUnitOfWorkEngineTest {

    private static final String PROCESS_KEY = "completionUnit";

    private static final String PROCESS_XML =
            """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                      <process id="%1$s" name="Completion unit" isExecutable="true">
                        <startEvent id="start"></startEvent>
                        <userTask id="review" name="Review"></userTask>
                        <serviceTask id="write" name="Write" flowable:class="%2$s"></serviceTask>
                        <serviceTask id="gate" name="Gate" flowable:class="%3$s"></serviceTask>
                        <boundaryEvent id="routed" attachedToRef="gate">
                          <errorEventDefinition errorRef="ROUTED"></errorEventDefinition>
                        </boundaryEvent>
                        <serviceTask id="route" name="Route" flowable:class="%4$s"></serviceTask>
                        <endEvent id="end"></endEvent>
                        <sequenceFlow id="f1" sourceRef="start" targetRef="review"></sequenceFlow>
                        <sequenceFlow id="f2" sourceRef="review" targetRef="write"></sequenceFlow>
                        <sequenceFlow id="f3" sourceRef="write" targetRef="gate"></sequenceFlow>
                        <sequenceFlow id="f4" sourceRef="gate" targetRef="end"></sequenceFlow>
                        <sequenceFlow id="f5" sourceRef="routed" targetRef="route"></sequenceFlow>
                        <sequenceFlow id="f6" sourceRef="route" targetRef="end"></sequenceFlow>
                      </process>
                    </definitions>
                    """.formatted(
                    PROCESS_KEY, WriteTask.class.getName(), GateTask.class.getName(), RouteTask.class.getName());

    /** What happened, in order: the unit's outcome, the write step, the engine's commit. */
    static final List<String> EVENTS = new CopyOnWriteArrayList<>();

    private static final RecordingUnit UNIT = new RecordingUnit();

    private static ProcessEngine engine;

    /** The records' unit of work, recording its outcome and its steps' failures. */
    static final class RecordingUnit implements RecordsUnitOfWork {

        volatile boolean open;

        @Override
        public <R> R inUnitOfWork(Supplier<R> work) {
            open = true;
            try {
                R result = work.get();
                EVENTS.add("unit committed");
                return result;
            } catch (RuntimeException ex) {
                EVENTS.add("unit rolled back");
                throw ex;
            } finally {
                open = false;
            }
        }

        @Override
        public <R> R inNestedUnitOfWork(Supplier<R> work) {
            try {
                return work.get();
            } catch (RuntimeException ex) {
                EVENTS.add("step taken back");
                throw ex;
            }
        }

        @Override
        public boolean isInUnitOfWork() {
            return open;
        }
    }

    /**
     * The writer: records whether it ran in the unit, and whether the unit was over when the engine
     * committed.
     */
    public static class WriteTask implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            EVENTS.add("write in unit: " + UNIT.open);
            Context.getTransactionContext()
                   .addTransactionListener(TransactionState.COMMITTED,
                           commandContext -> EVENTS.add("engine committed, unit open: " + UNIT.open));
        }
    }

    /** The gate: refuses, or fails into its error boundary, when the completion asks it to. */
    public static class GateTask implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            if (Boolean.TRUE.equals(execution.getVariable("refuse"))) {
                throw new IllegalStateException("refused by the gate");
            }
            if (Boolean.TRUE.equals(execution.getVariable("route"))) {
                throw new BpmnError("ROUTED", "failed into the error route");
            }
        }
    }

    /** The error route's step: records whether it ran in the unit. */
    public static class RouteTask implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            EVENTS.add("route in unit: " + UNIT.open);
        }
    }

    @BeforeAll
    static void startEngine() {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:completion-unit-test;DB_CLOSE_DELAY=-1");
        // The production wiring (BpmFlowableConfig).
        TaskCompletionUnitOfWork.register(configuration, () -> UNIT);
        engine = configuration.buildProcessEngine();
        engine.getRepositoryService()
              .createDeployment()
              .addString("completionUnit.bpmn20.xml", PROCESS_XML)
              .deploy();
    }

    @AfterAll
    static void stopEngine() {
        engine.close();
    }

    @BeforeEach
    void reset() {
        EVENTS.clear();
    }

    @Test
    void aRefusedCompletionTakesBackTheWritesOfTheStepsBeforeTheRefusal() {
        Task task = taskOf(start());

        assertThrows(RuntimeException.class, () -> engine.getTaskService()
                                                         .complete(task.getId(), Map.of("refuse", true)));

        assertEquals(List.of("write in unit: true", "step taken back", "unit rolled back"), EVENTS);
        assertNotNull(engine.getTaskService()
                            .createTaskQuery()
                            .taskId(task.getId())
                            .singleResult(),
                "the refused completion rolled back, so the task is still there");
    }

    @Test
    void anAcceptedCompletionCommitsItsWritesBeforeTheEngineCommits() {
        Task task = taskOf(start());

        engine.getTaskService()
              .complete(task.getId(), Map.of("refuse", false));

        assertEquals(List.of("write in unit: true", "unit committed", "engine committed, unit open: false"), EVENTS);
    }

    @Test
    void aRoutedFailureTakesBackOnlyItsOwnStepAndTheCompletionCommits() {
        ProcessInstance instance = start();
        Task task = taskOf(instance);

        engine.getTaskService()
              .complete(task.getId(), Map.of("route", true));

        assertEquals(List.of("write in unit: true", "step taken back", "route in unit: true", "unit committed",
                "engine committed, unit open: false"), EVENTS);
        assertNull(engine.getRuntimeService()
                         .createProcessInstanceQuery()
                         .processInstanceId(instance.getId())
                         .singleResult(),
                "the error route took the instance to its end");
    }

    @Test
    void anotherCommandRunsNoUnit() {
        start();

        assertEquals(List.of(), EVENTS, "starting an instance is not a completion");
    }

    private static ProcessInstance start() {
        return engine.getRuntimeService()
                     .startProcessInstanceByKey(PROCESS_KEY);
    }

    private static Task taskOf(ProcessInstance instance) {
        return engine.getTaskService()
                     .createTaskQuery()
                     .processInstanceId(instance.getId())
                     .singleResult();
    }
}
