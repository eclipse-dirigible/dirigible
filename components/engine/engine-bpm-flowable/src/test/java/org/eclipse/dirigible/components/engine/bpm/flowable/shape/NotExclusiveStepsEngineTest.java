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
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.subProcess;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.twoPaths;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

import org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.MeetingStep;
import org.flowable.bpmn.model.FlowNode;
import org.junit.jupiter.api.Test;

/** Steps that may end in the same moment, on the vendor's engine and on the platform's (#9899). */
class NotExclusiveStepsEngineTest {

    private static final int INSTANCES = 20;
    private static final Duration LONG_ENOUGH = Duration.ofSeconds(60);
    private static final String NOT_EXCLUSIVE = "flowable:async=\"true\" flowable:exclusive=\"false\"";

    private static final String TWO_ENDS = twoPaths(service("left", MeetingStep.class, NOT_EXCLUSIVE),
            service("right", MeetingStep.class, NOT_EXCLUSIVE), "left", "right");

    /** Fails once an update of the engine ends such instances: the correction can go then. */
    @Test
    void theVendorEngineLeavesInstancesOpen() throws InterruptedException {
        try (ShapeEngine engine = new ShapeEngine(true, configuration -> {
        })) {
            long open = 0;
            for (int round = 0; round < 5 && open == 0; round++) {
                open = openAfterwards(engine, TWO_ENDS);
            }
            assertTrue(open > 0, "the engine ends every instance: BpmnShapeCorrections.runExclusive can go");
        }
    }

    @Test
    void everyInstanceEnds() throws InterruptedException {
        try (ShapeEngine engine = new ShapeEngine(true, BpmnShapeCorrections::register)) {
            assertEquals(0, openAfterwards(engine, TWO_ENDS));
        }
    }

    @Test
    void everyInstanceEndsWhenTheStepsMeetInASubProcess() throws InterruptedException {
        String twoPaths = TWO_ENDS.replace("\"start\"", "\"workStart\"")
                                  .replace("\"end\"", "\"workEnd\"");
        try (ShapeEngine engine = new ShapeEngine(true, BpmnShapeCorrections::register)) {
            assertEquals(0, openAfterwards(engine, path("<subProcess id=\"work\">" + twoPaths + "</subProcess>", "work")));
        }
    }

    /** What has one path only is left as the developer wrote it. */
    @Test
    void aProcessWithOnePathKeepsItsSteps() {
        try (ShapeEngine engine = new ShapeEngine(false, BpmnShapeCorrections::register)) {
            engine.start(path(subProcess("part", service("only", ShapeEngine.Step.class, NOT_EXCLUSIVE), "only"), "part"));

            assertTrue(((FlowNode) engine.engine()
                                         .getRepositoryService()
                                         .getBpmnModel(engine.engine()
                                                             .getRepositoryService()
                                                             .createProcessDefinitionQuery()
                                                             .singleResult()
                                                             .getId())
                                         .getFlowElement("only")).isNotExclusive());
        }
    }

    private static long openAfterwards(ShapeEngine engine, String body) throws InterruptedException {
        engine.start(body);
        for (int i = 1; i < INSTANCES; i++) {
            engine.engine()
                  .getRuntimeService()
                  .startProcessInstanceByKey("probe");
        }
        return engine.awaitQuiet(LONG_ENOUGH);
    }
}
