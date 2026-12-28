/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.shape;

import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.RAN;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.compensate;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.undoneAtItsEnd;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.undoable;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.pathUndoneAtEnd;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.flow;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.eachItem;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.eachItemOfSubProcess;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.handlerStep;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.handlerSubProcess;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.handlerTask;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.path;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.service;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.step;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.subProcess;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.task;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.undo;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.undoAtEnd;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.Setup;
import org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.Step;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.engine.TaskService;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.runtime.ProcessInstance;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The four compensation shapes of #9903, on the engine as the vendor ships it and on the
 * platform's.
 *
 * <p>
 * {@link VendorEngine} holds what is wrong with each shape. A test of it that fails after an update
 * of the engine says the engine now runs that shape, and its message says which rule or correction
 * can go.
 */
class CompensationShapesEngineTest {

    private static final String UNDO_BY_TASK =
            path(step("book") + compensate("book", "undoBook") + handlerTask("undoBook") + undo("undo"), "book", "undo");

    private static final String UNDO_NESTED = path(subProcess("outerPart",
            subProcess("innerPart", step("book") + compensate("book", "undoBook") + handlerStep("undoBook"), "book"), "innerPart")
            + undo("undo"), "outerPart", "undo");

    private static final String TIMER =
            "<boundaryEvent id=\"late\" attachedToRef=\"book\"><timerEventDefinition><timeDuration>PT1H</timeDuration></timerEventDefinition></boundaryEvent>";
    private static final String REST_OF_UNDO_AND_TIMER = handlerStep("undoBook") + undo("undo") + step("remind")
            + ShapeEngine.flow("late", "remind") + ShapeEngine.flow("remind", "end");
    private static final String UNDO_AND_TIMER =
            path(task("book") + compensate("book", "undoBook") + TIMER + REST_OF_UNDO_AND_TIMER, "book", "undo");

    private static final String UNDO_AT_END = undoAtTheEnd(handlerStep("undoBook"));

    private static String undoAtTheEnd(String handler) {
        return "<startEvent id=\"start\"/>\n" + step("book") + compensate("book", "undoBook") + handler + undoAtEnd("end")
                + ShapeEngine.flow("start", "book") + ShapeEngine.flow("book", "end");
    }

    private ShapeEngine engine;

    @AfterEach
    void closeEngine() {
        if (engine != null) {
            engine.close();
            engine = null;
        }
    }

    @Nested
    class VendorEngine {

        private void open() {
            engine = new ShapeEngine(false, configuration -> {
            });
        }

        @Test
        void losesAHandlerThatWaits() {
            open();
            assertThrows(RuntimeException.class, () -> engine.start(UNDO_BY_TASK),
                    "the engine runs a user task as a compensation handler: BpmnShapes.checkWaitingHandlers can go");
        }

        @Test
        void skipsAnActivityTwoSubProcessesDown() {
            open();
            engine.start(UNDO_NESTED);
            assertEquals(List.of("book"), RAN, "the engine compensates nested subprocesses: BpmnShapes.checkNestedActivities can go");
        }

        @Test
        void failsAtATimerDeclaredAfterTheCompensationEvent() {
            open();
            assertThrows(FlowableException.class, () -> engine.start(UNDO_AND_TIMER),
                    "the engine pairs boundary events and executions correctly: BpmnShapeCorrections.moveCompensationLast can go");
        }

        @Test
        void undoesNothingAtAnEndEvent() {
            open();
            engine.start(UNDO_AT_END);
            assertEquals(List.of("book"), RAN,
                    "the engine runs a compensate end event: BpmnShapeCorrections.CompensateEndEventCorrection can go");
        }
    }

    @Nested
    class PlatformEngine {

        private void open() {
            engine = new ShapeEngine(false, BpmnShapeCorrections::register);
        }

        @Test
        void undoesAtAnEndEvent() {
            open();
            ProcessInstance instance = engine.start(UNDO_AT_END);

            assertEquals(List.of("book", "undoBook"), RAN);
            assertFalse(engine.isOpen(instance));
        }

        @Test
        void undoesOnlyTheNamedActivityAtAnEndEvent() {
            open();
            String two = "<startEvent id=\"start\"/>\n" + step("book") + compensate("book", "undoBook") + handlerStep("undoBook")
                    + step("pay") + compensate("pay", "undoPay") + handlerStep("undoPay")
                    + "<endEvent id=\"end\"><compensateEventDefinition activityRef=\"pay\"/></endEvent>" + ShapeEngine.flow("start", "book")
                    + ShapeEngine.flow("book", "pay") + ShapeEngine.flow("pay", "end");
            engine.start(two);

            assertEquals(List.of("book", "pay", "undoPay"), RAN);
        }

        @Test
        void undoesInReverseOrderAtTheEndOfASubProcess() {
            open();
            String sub =
                    subProcess("part",
                            step("book") + compensate("book", "undoBook") + handlerStep("undoBook") + step("pay")
                                    + compensate("pay", "undoPay") + handlerStep("undoPay"),
                            "book", "pay").replace("<endEvent id=\"partEnd\"/>", undoAtEnd("partEnd"));
            ProcessInstance instance = engine.start(path(sub + step("after"), "part", "after"));

            assertEquals(List.of("book", "pay", "undoPay", "undoBook", "after"), RAN);
            assertFalse(engine.isOpen(instance));
        }

        /** An instance of an earlier version ends as it did, instead of failing at its last step. */
        @Test
        void leavesAnEndEventAloneWhoseHandlerWaits() {
            open();
            ProcessInstance instance = engine.start(undoAtTheEnd(handlerTask("undoBook")));

            assertEquals(List.of("book"), RAN);
            assertFalse(engine.isOpen(instance));
        }

        @Test
        void aSubProcessAsTheHandlerMayWait() {
            open();
            ProcessInstance instance = engine.start(undoAtTheEnd(handlerSubProcess("undoBook", task("call"), "call")));

            assertEquals(List.of("call"), engine.tasks(instance));
            engine.completeTask(instance, "call");
            assertFalse(engine.isOpen(instance));
        }

        @Test
        void aSubProcessAsTheHandlerMayWaitBehindAnIntermediateEvent() {
            open();
            ProcessInstance instance = engine.start(
                    path(step("book") + compensate("book", "undoBook") + handlerSubProcess("undoBook", task("call"), "call") + undo("undo"),
                            "book", "undo"));

            assertEquals(List.of("call"), engine.tasks(instance));
            engine.completeTask(instance, "call");
            assertFalse(engine.isOpen(instance));
        }

        @Test
        void runsATimerDeclaredAfterTheCompensationEvent() {
            open();
            ProcessInstance instance = engine.start(UNDO_AND_TIMER);

            assertEquals(1, engine.engine()
                                  .getManagementService()
                                  .createTimerJobQuery()
                                  .processInstanceId(instance.getId())
                                  .elementId("late")
                                  .count());
            engine.completeTask(instance, "book");
            assertEquals(List.of("undoBook"), RAN);
            assertFalse(engine.isOpen(instance));
        }

        @Test
        void theTimerDeclaredAfterTheCompensationEventFires() {
            open();
            ProcessInstance instance = engine.start(UNDO_AND_TIMER);
            engine.runJobsOnce(instance);

            assertEquals(List.of("remind"), RAN);
            assertFalse(engine.isOpen(instance));
        }

        /** The two ways out the Problems entry names. */
        @Test
        void undoesANestedActivityFromInsideTheOuterOrByName() {
            open();
            String book = step("book") + compensate("book", "undoBook") + handlerStep("undoBook");
            engine.start(
                    path(subProcess("outerPart", subProcess("innerPart", book, "book") + undo("undo"), "innerPart", "undo"), "outerPart"));
            assertEquals(List.of("book", "undoBook"), RAN);

            RAN.clear();
            engine.start(path(subProcess("outerPart", subProcess("innerPart", book, "book"), "innerPart") + undo("undo", "innerPart"),
                    "outerPart", "undo"));
            assertEquals(List.of("book", "undoBook"), RAN);
        }

        /** A subprocess that is undone is a scope the engine keeps, and the end event ends after it. */
        @Test
        void anInstanceEndsAfterASubProcessWasUndoneAtTheEnd() {
            open();
            String part = subProcess("part", undoable("book"), "book");
            String named = undoAtEnd("end").replace("<compensateEventDefinition/>", "<compensateEventDefinition activityRef=\"part\"/>");

            assertUndoneAndEnded(pathUndoneAtEnd(part, "part"), "book", "undo-book");
            assertUndoneAndEnded(path(part, "part").replace("<endEvent id=\"end\"/>", named), "book", "undo-book");
            assertUndoneAndEnded(pathUndoneAtEnd(part + undoable("pay"), "part", "pay"), "book", "pay", "undo-pay", "undo-book");
            assertUndoneAndEnded(pathUndoneAtEnd(undoable("pay") + part, "pay", "part"), "pay", "book", "undo-book", "undo-pay");
            assertUndoneAndEnded(pathUndoneAtEnd(part + subProcess("other", undoable("pay"), "pay"), "part", "other"), "book", "pay",
                    "undo-pay", "undo-book");
            assertUndoneAndEnded(pathUndoneAtEnd(subProcess("part", undoable("book") + undoable("pay"), "book", "pay"), "part"), "book",
                    "pay", "undo-pay", "undo-book");
            assertUndoneAndEnded(pathUndoneAtEnd(eachItemOfSubProcess(part, true), "part"), "book-a", "book-b", "undo-book-b",
                    "undo-book-a");
            assertUndoneAndEnded(pathUndoneAtEnd(eachItemOfSubProcess(part, false), "part"), "book-a", "book-b", "undo-book-b",
                    "undo-book-a");
        }

        private void assertUndoneAndEnded(String body, String... steps) {
            RAN.clear();
            ProcessInstance instance = engine.start(body, Map.of("names", List.of("a", "b")));
            assertEquals(List.of(steps), RAN, body);
            assertEquals(List.of(), engine.executions(instance), body);
            assertFalse(engine.isOpen(instance), body);
        }

        @Test
        void anInstanceEndsAfterAUserTaskAndTheUndoingOfASubProcess() {
            open();
            ProcessInstance instance =
                    engine.start(pathUndoneAtEnd(subProcess("part", undoable("book"), "book") + task("check"), "part", "check"));
            engine.completeTask(instance, "check");

            assertEquals(List.of("book", "undo-book"), RAN);
            assertFalse(engine.isOpen(instance));
        }

        @Test
        void anInstanceEndsAfterAHandlerInASubProcessThatWaits() {
            open();
            String part = subProcess("part", step("book") + compensate("book", "undoBook") + handlerTask("undoBook"), "book");
            ProcessInstance instance = engine.start(pathUndoneAtEnd(part, "part"));
            engine.completeTask(instance, "undoBook");

            assertFalse(engine.isOpen(instance));
        }

        /** The path beside the end event decides when the instance ends, and undoing does not end it. */
        @Test
        void anInstanceEndsWithThePathBesideTheEndEvent() {
            open();
            String body = "<startEvent id=\"start\"/><parallelGateway id=\"fork\"/>" + subProcess("part", undoable("book"), "book")
                    + task("other") + "<endEvent id=\"otherEnd\"/>" + undoAtEnd("end") + flow("start", "fork") + flow("fork", "part")
                    + flow("part", "end") + flow("fork", "other") + flow("other", "otherEnd");
            ProcessInstance instance = engine.start(body);

            assertEquals(List.of("book", "undo-book"), RAN);
            assertEquals(List.of("other"), engine.executions(instance));
            engine.completeTask(instance, "other");
            assertFalse(engine.isOpen(instance));
        }

        @Test
        void twoPathsThatUndoInTheSameMomentBothEnd() {
            open();
            String body = "<startEvent id=\"start\"/><parallelGateway id=\"fork\"/>" + subProcess("part", undoable("book"), "book")
                    + subProcess("other", undoable("pay"), "pay") + undoAtEnd("partDone") + undoAtEnd("otherDone") + flow("start", "fork")
                    + flow("fork", "part") + flow("part", "partDone") + flow("fork", "other") + flow("other", "otherDone");
            ProcessInstance instance = engine.start(body);

            assertEquals(List.of("undo-book", "undo-pay"), RAN.stream()
                                                              .filter(step -> step.startsWith("undo"))
                                                              .sorted()
                                                              .toList());
            assertFalse(engine.isOpen(instance));
        }

        @Test
        void theCallerGoesOnAfterACalledProcessUndidASubProcess() {
            open();
            String called = pathUndoneAtEnd(subProcess("part", undoable("book"), "book"), "part");
            engine.engine()
                  .getRepositoryService()
                  .createDeployment()
                  .addString("called.bpmn20.xml", ShapeEngine.definition(called)
                                                             .replace("id=\"probe\"", "id=\"called\""))
                  .deploy();
            ProcessInstance instance =
                    engine.start(path("<callActivity id=\"call\" calledElement=\"called\"/>" + step("after"), "call", "after"));

            assertEquals(List.of("book", "undo-book", "after"), RAN);
            assertFalse(engine.isOpen(instance));
            assertEquals(0, engine.engine()
                                  .getRuntimeService()
                                  .createProcessInstanceQuery()
                                  .count());
        }

        /** Each item of a multi-instance subprocess undoes its own work, whatever the others have done. */
        @Test
        void anItemUndoesNothingOfAnotherItem() {
            for (boolean sequential : new boolean[] {false, true}) {
                open();
                String part = eachItemOfSubProcess(decideToUndo(undoable("book"), "book"), sequential);
                ProcessInstance instance = engine.start(path(part, "part"), Map.of("names", List.of("a", "b")));
                decide(instance, "a", true);
                assertEquals(1, RAN.stream()
                                   .filter("undo-book-a"::equals)
                                   .count());
                assertFalse(RAN.contains("undo-book-b"));
                decide(instance, "b", false);

                assertFalse(RAN.contains("undo-book-b"), RAN.toString());
                assertFalse(engine.isOpen(instance));
                closeEngine();
            }
        }

        /**
         * The engine keeps what a completed subprocess has to undo at the process instance, without the
         * item it was completed for, so nothing is undone rather than another item's work.
         */
        @Test
        void anItemUndoesNoSubProcessInIt() {
            open();
            String part = eachItemOfSubProcess(decideToUndo(subProcess("inner", undoable("book"), "book"), "inner"), false);
            ProcessInstance instance = engine.start(path(part, "part"), Map.of("names", List.of("a", "b")));
            decide(instance, "a", true);
            decide(instance, "b", false);

            assertEquals(List.of("book-a", "book-b"), RAN);
            assertFalse(engine.isOpen(instance));
        }

        /**
         * The subprocess {@code part}: the content, and a decision between two ends, one of which undoes.
         */
        private static String decideToUndo(String content, String id) {
            return "<subProcess id=\"part\"><startEvent id=\"partStart\"/>" + content + task("decide")
                    + "<exclusiveGateway id=\"undo\" default=\"undo_keep\"/><endEvent id=\"keep\"/>" + undoAtEnd("cancel")
                    + flow("partStart", id) + flow(id, "decide") + flow("decide", "undo") + flow("undo", "keep")
                    + "<sequenceFlow id=\"undo_cancel\" sourceRef=\"undo\" targetRef=\"cancel\"><conditionExpression>${cancelled}</conditionExpression></sequenceFlow>"
                    + "</subProcess>";
        }

        private void decide(ProcessInstance instance, String item, boolean cancelled) {
            var task = engine.engine()
                             .getTaskService()
                             .createTaskQuery()
                             .processInstanceId(instance.getId())
                             .list()
                             .stream()
                             .filter(candidate -> item.equals(engine.engine()
                                                                    .getTaskService()
                                                                    .getVariable(candidate.getId(), "item")))
                             .findFirst()
                             .orElseThrow();
            engine.engine()
                  .getTaskService()
                  .complete(task.getId(), Map.of("cancelled", cancelled));
        }

        /** What an event subprocess undoes is beside it, in the scope that is still open. */
        @Test
        void anEventSubProcessUndoesTheNamedActivityBesideIt() {
            open();
            String event =
                    "<subProcess id=\"onCancel\" triggeredByEvent=\"true\"><startEvent id=\"cancelStart\"><timerEventDefinition><timeDuration>PT1H</timeDuration></timerEventDefinition></startEvent>"
                            + "<endEvent id=\"cancelEnd\"><compensateEventDefinition activityRef=\"book\"/></endEvent>"
                            + flow("cancelStart", "cancelEnd") + "</subProcess>";
            ProcessInstance instance = engine.start(path(undoable("book") + task("wait") + event, "book", "wait"));
            engine.runJobsOnce(instance);

            assertEquals(List.of("book", "undo-book"), RAN);
            assertFalse(engine.isOpen(instance));
        }
    }

    /**
     * Whatever is undone at an end event, and wherever, the instance ends as it does on the vendor's
     * engine, once its tasks are completed and its jobs have run.
     */
    @ParameterizedTest
    @MethodSource("processesThatUndoAtAnEnd")
    void anInstanceEndsAsItDoesOnTheVendorsEngine(String body) {
        for (Setup setup : List.<Setup>of(configuration -> {
        }, BpmnShapeCorrections::register)) {
            engine = new ShapeEngine(false, setup);
            ProcessInstance instance = engine.start(body, Map.of("names", List.of("a", "b"), "again", true));
            for (int round = 0; round < 20 && engine.isOpen(instance); round++) {
                engine.tasks(instance)
                      .stream()
                      .findFirst()
                      .ifPresent(task -> completeOne(instance, task));
                engine.runJobsOnce(instance);
            }
            assertEquals(List.of(), engine.executions(instance));
            assertFalse(engine.isOpen(instance));
            closeEngine();
        }
    }

    /** Ends a loop after its first repetition. */
    public static class OnlyOnce implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            execution.setVariable("again", false);
        }
    }

    private void completeOne(ProcessInstance instance, String elementId) {
        TaskService tasks = engine.engine()
                                  .getTaskService();
        tasks.complete(tasks.createTaskQuery()
                            .processInstanceId(instance.getId())
                            .taskDefinitionKey(elementId)
                            .list()
                            .get(0)
                            .getId());
    }

    static Stream<String> processesThatUndoAtAnEnd() {
        String book = undoable("book");
        String part = subProcess("part", book, "book");
        String waiting = subProcess("part", book + task("check"), "book", "check");
        String queued = subProcess("part",
                service("book", Step.class, "flowable:async=\"true\"") + compensate("book", "undoBook") + handlerStep("undoBook"), "book");
        String handledByTask = subProcess("part", step("book") + compensate("book", "undoBook") + handlerTask("undoBook"), "book");
        String handledBySubProcess =
                step("book") + compensate("book", "undoBook") + handlerSubProcess("undoBook", task("call") + step("note"), "call", "note");
        String inPart = undoneAtItsEnd(part, "part");
        String outer = subProcess("outer", part, "part");
        String timed =
                "<boundaryEvent id=\"late\" attachedToRef=\"part\"><timerEventDefinition><timeDuration>PT1H</timeDuration></timerEventDefinition></boundaryEvent>"
                        + undoAtEnd("lateEnd") + flow("late", "lateEnd");
        String twice = "<startEvent id=\"start\"/>" + part + "<exclusiveGateway id=\"more\" default=\"more_end\"/>"
                + service("once", OnlyOnce.class, "") + undoAtEnd("end") + flow("start", "part") + flow("part", "more")
                + flow("more", "end")
                + "<sequenceFlow id=\"more_once\" sourceRef=\"more\" targetRef=\"once\"><conditionExpression>${again}</conditionExpression></sequenceFlow>"
                + flow("once", "part");
        return Stream.of(pathUndoneAtEnd(book, "book"), //
                pathUndoneAtEnd(handledBySubProcess, "book"), //
                pathUndoneAtEnd(eachItem(step("each"), false) + book, "each", "book"), //
                pathUndoneAtEnd(part, "part"), //
                pathUndoneAtEnd(part + task("t"), "part", "t"), //
                pathUndoneAtEnd(waiting, "part"), //
                pathUndoneAtEnd(waiting + timed, "part"), //
                pathUndoneAtEnd(queued, "part"), //
                pathUndoneAtEnd(handledByTask, "part"), //
                pathUndoneAtEnd(subProcess("part", handledBySubProcess, "book"), "part"), //
                pathUndoneAtEnd(eachItemOfSubProcess(part, true), "part"), //
                pathUndoneAtEnd(eachItemOfSubProcess(waiting, false), "part"), //
                pathUndoneAtEnd(eachItemOfSubProcess(queued, false), "part"), //
                pathUndoneAtEnd(eachItemOfSubProcess(handledByTask, false), "part"), //
                pathUndoneAtEnd(outer, "outer"), //
                pathUndoneAtEnd(eachItemOfSubProcess(outer, false), "outer"), //
                pathUndoneAtEnd(part + compensate("part", "undoPart") + handlerStep("undoPart"), "part"), //
                pathUndoneAtEnd(subProcess("part", step("in"), "in") + compensate("part", "undoPart") + handlerStep("undoPart"), "part"), //
                pathUndoneAtEnd(inPart + step("pay"), "part", "pay"), //
                path(inPart, "part"), //
                path(inPart + task("t"), "part", "t"), //
                path(eachItemOfSubProcess(inPart, true) + task("t"), "part", "t"), //
                path(eachItemOfSubProcess(inPart, false) + task("t"), "part", "t"), //
                path(eachItemOfSubProcess(undoneAtItsEnd(waiting, "part"), false), "part"), //
                path(eachItemOfSubProcess(undoneAtItsEnd(outer, "outer"), false), "outer"), //
                path(undoneAtItsEnd(outer, "outer") + task("t"), "outer", "t"), //
                path(subProcess("outer", inPart, "part") + task("t"), "outer", "t"), //
                path(undoneAtItsEnd(subProcess("part", handledBySubProcess, "book"), "part") + task("t"), "part", "t"), //
                twice);
    }
}
