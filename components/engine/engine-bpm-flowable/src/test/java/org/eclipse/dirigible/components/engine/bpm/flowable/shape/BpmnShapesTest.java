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

import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.path;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.service;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.step;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.twoPaths;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.task;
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

/** What a developer is told about a definition, and what is left alone. */
class BpmnShapesTest {

    private static final String LOCATION = "/orders/orders.bpmn";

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

    private static Finding only(String body) {
        List<Finding> findings = check(body);
        assertEquals(1, findings.size(), findings.toString());
        return findings.get(0);
    }

    private static List<Finding> check(String body) {
        InputStreamSource source = new InputStreamSource(new ByteArrayInputStream(ShapeEngine.definition(body)
                                                                                             .getBytes(StandardCharsets.UTF_8)));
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
