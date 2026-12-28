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

import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.compensate;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.eachItemOfSubProcess;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.handlerStep;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.handlerSubProcess;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.handlerTask;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.path;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.service;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.step;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.subProcess;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.task;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.twoPaths;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.undo;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.undoAtEnd;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.undoneAtItsEnd;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.eclipse.dirigible.components.engine.bpm.flowable.shape.BpmnShapes.Finding;
import org.flowable.bpmn.converter.BpmnXMLConverter;
import org.flowable.common.engine.impl.util.io.InputStreamSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What a developer is told about a definition, and what is left alone. */
class BpmnShapesTest {

    private static final String LOCATION = "/orders/orders.bpmn";
    private static final String BOOK = step("book") + compensate("book", "undoBook");

    @Test
    void aStepThatIsNotExclusiveBesideAnotherPath() {
        String step = service("left", ShapeEngine.Step.class, "flowable:async=\"true\" flowable:exclusive=\"false\"");

        Finding finding = only(twoPaths(step, step("right"), "left", "right"));

        assertEquals("left", finding.elementId());
        assertNames(finding, LOCATION, "[left]", "[fork]", "exclusive=\"false\"");
        assertTrue(finding.line() > 0, "the line of the element in its file");
    }

    /** Nothing runs beside this step, so the message must not say that something does. */
    @Test
    void aStepThatIsNotExclusiveBeforeThePathsPart() {
        String step = service("first", ShapeEngine.Step.class, "flowable:async=\"true\" flowable:exclusive=\"false\"");
        String reminder =
                "<boundaryEvent id=\"remind\" cancelActivity=\"false\" attachedToRef=\"wait\"><timerEventDefinition><timeDuration>PT1H</timeDuration></timerEventDefinition></boundaryEvent>"
                        + step("mail") + ShapeEngine.flow("remind", "mail");

        Finding finding = only(path(step + task("wait") + reminder, "first", "wait"));

        assertNames(finding, "[first]", "process [probe] has paths that run beside each other (they part at [remind])",
                "runs the steps of such a process one after another");
        assertFalse(finding.message()
                           .contains("Two such steps"),
                finding.message());
    }

    @Test
    void aStepThatIsNotExclusiveOnTheOnlyPathIsLeftAlone() {
        String step = service("only", ShapeEngine.Step.class, "flowable:async=\"true\" flowable:exclusive=\"false\"");

        assertEquals(List.of(),
                check(path(step + "<exclusiveGateway id=\"choice\"/>" + ShapeEngine.flow("choice", "start2") + "<userTask id=\"start2\"/>",
                        "only", "choice")));
    }

    @Test
    void aHandlerThatWaits() {
        Finding finding = only(path(BOOK + handlerTask("undoBook") + undo("undo"), "book", "undo"));

        assertEquals("undoBook", finding.elementId());
        assertNames(finding, LOCATION, "[undoBook]", "[book]", "[undo]", "subprocess with isForCompensation=\"true\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"<receiveTask id=\"undoBook\" isForCompensation=\"true\"/>",
            "<callActivity id=\"undoBook\" calledElement=\"other\" isForCompensation=\"true\"/>",
            "<serviceTask id=\"undoBook\" flowable:async=\"true\" flowable:class=\"x.Y\" isForCompensation=\"true\"/>",
            "<serviceTask id=\"undoBook\" flowable:triggerable=\"true\" flowable:class=\"x.Y\" isForCompensation=\"true\"/>",
            "<serviceTask id=\"undoBook\" flowable:type=\"external-worker\" flowable:topic=\"t\" isForCompensation=\"true\"/>"})
    void everyKindOfHandlerThatWaits(String handler) {
        assertEquals("undoBook", only(path(BOOK + handler + undo("undo"), "book", "undo")).elementId());
    }

    @Test
    void aHandlerThatWaitsAtAnEndEvent() {
        Finding finding = only("<startEvent id=\"start\"/>" + BOOK + handlerTask("undoBook") + undoAtEnd("end")
                + ShapeEngine.flow("start", "book") + ShapeEngine.flow("book", "end"));

        assertNames(finding, "[undoBook]", "[end]", "undoes nothing");
    }

    @Test
    void anActivityTwoSubProcessesDown() {
        String inner = subProcess("innerPart", BOOK + handlerStep("undoBook"), "book");

        Finding finding = only(path(subProcess("outerPart", inner, "innerPart") + undo("undo"), "outerPart", "undo"));

        assertEquals("undo", finding.elementId());
        assertNames(finding, LOCATION, "[undo]", "[book]", "[innerPart]", "[outerPart]", "activityRef=\"innerPart\"");
    }

    @Test
    void aSubProcessUndoneAtTheEndOfTheOneAroundIt() {
        String inner = subProcess("innerPart", BOOK + handlerStep("undoBook"), "book");
        String outer = undoneAtItsEnd(subProcess("outerPart", inner, "innerPart"), "outerPart");

        for (String around : List.of(outer, eachItemOfSubProcess(outer, false))) {
            Finding finding = only(path(around, "outerPart"));

            assertEquals("outerPartEnd", finding.elementId());
            assertNames(finding, LOCATION, "it undoes nothing", "[innerPart]", "[outerPart]", "intermediate event");
        }
    }

    @Test
    void aHandlerOfASubProcess() {
        String part = subProcess("part", step("in"), "in") + compensate("part", "undoPart") + handlerTask("undoPart");

        Finding finding = only(path(part + undo("undo"), "part", "undo"));

        assertEquals("undoPart", finding.elementId());
        assertNames(finding, LOCATION, "it never runs", "[part]");
    }

    @Test
    void whatTheEngineRunsIsLeftAlone() {
        String undone = BOOK + handlerStep("undoBook");
        assertEquals(List.of(), check(path(undone + undo("undo"), "book", "undo")), "a handler that completes at once");
        assertEquals(List.of(), check(path(subProcess("part", undone, "book") + undo("undo"), "part", "undo")), "one subprocess down");
        assertEquals(List.of(), check(path(BOOK + handlerSubProcess("undoBook", task("call"), "call") + undo("undo"), "book", "undo")),
                "a subprocess as the handler");
        assertEquals(List.of(), check(path(subProcess("part", BOOK + handlerTask("undoBook"), "book") + undo("undo"), "part", "undo")),
                "a handler that waits in a subprocess of its own");
        assertEquals(List.of(),
                check(path(eachItemOfSubProcess(undoneAtItsEnd(subProcess("part", undone, "book"), "part"), false), "part")),
                "an item that undoes its own steps");
        assertEquals(List.of(), check(path(BOOK + handlerTask("undoBook"), "book")), "nothing throws the compensation");
    }

    @Test
    void aReceiveTaskThatNamesAnUndeclaredMessage() {
        Finding finding = only(receive("messageRef=\"paid\""));

        assertEquals("wait", finding.elementId());
        assertNames(finding, LOCATION, "[wait]", "[paid]", "<message id=\"paid\"");
        assertTrue(finding.line() > 0, "the line of the element in its file");
    }

    @Test
    void aReceiveTaskWithADeclaredMessageOrNoneIsLeftAlone() {
        assertEquals(List.of(), check(receive("")));
        for (String messageRef : List.of("paid", "tns:paid")) {
            String declared = ShapeEngine.definition(receive("messageRef=\"" + messageRef + "\""))
                                         .replaceFirst("<process ",
                                                 "<message id=\"paid\" name=\"Paid\"/><process xmlns:tns=\"http://www.flowable.org/processdef\" ");
            assertEquals(List.of(), checkFile(declared), messageRef);
        }
    }

    private static String receive(String attributes) {
        return path("<receiveTask id=\"wait\" " + attributes + "/>", "wait");
    }

    private static Finding only(String body) {
        List<Finding> findings = check(body);
        assertEquals(1, findings.size(), findings.toString());
        return findings.get(0);
    }

    private static List<Finding> check(String body) {
        return checkFile(ShapeEngine.definition(body));
    }

    private static List<Finding> checkFile(String xml) {
        InputStreamSource source = new InputStreamSource(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        return BpmnShapes.check(LOCATION, new BpmnXMLConverter().convertToBpmnModel(source, true, true));
    }

    private static void assertNames(Finding finding, String... parts) {
        for (String part : parts) {
            assertTrue(finding.message()
                              .contains(part),
                    finding.message());
        }
    }
}
