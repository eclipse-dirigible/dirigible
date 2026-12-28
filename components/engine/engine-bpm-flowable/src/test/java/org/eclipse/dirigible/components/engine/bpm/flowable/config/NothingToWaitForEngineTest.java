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

import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.compensate;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.eachItem;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.eachItemOfSubProcess;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.handlerStep;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.path;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.service;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.step;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.subProcess;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.task;
import static org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.twoPaths;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine;
import org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.FailingStep;
import org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.MeetingStep;
import org.eclipse.dirigible.components.engine.bpm.flowable.shape.ShapeEngine.Step;
import org.eclipse.dirigible.repository.api.IRepository;
import org.flowable.engine.runtime.ProcessInstance;
import org.junit.jupiter.api.Test;

/** Which open instances are told apart as having nothing left to wait for (#9899). */
class NothingToWaitForEngineTest {

    private static final String NOT_EXCLUSIVE = "flowable:async=\"true\" flowable:exclusive=\"false\"";
    private static final String MEETING = twoPaths(service("left", MeetingStep.class, NOT_EXCLUSIVE),
            service("right", MeetingStep.class, NOT_EXCLUSIVE), "left", "right");

    /** The vendor's engine without the platform's correction makes them, as an earlier version did. */
    @Test
    void theInstancesTheEngineLeftOpen() throws InterruptedException {
        assertLeftOpenAreFound(MEETING);
    }

    @Test
    void theInstancesTheEngineLeftOpenInASubProcess() throws InterruptedException {
        String content = MEETING.replace("\"start\"", "\"workStart\"")
                                .replace("\"end\"", "\"workEnd\"");
        assertLeftOpenAreFound(path("<subProcess id=\"work\">" + content + "</subProcess>", "work"));
    }

    private static void assertLeftOpenAreFound(String body) throws InterruptedException {
        try (ShapeEngine engine = new ShapeEngine(true, configuration -> {
        })) {
            Set<String> open = new HashSet<>();
            for (int round = 0; round < 5 && open.isEmpty(); round++) {
                for (int i = 0; i < 20; i++) {
                    engine.start(body);
                }
                engine.awaitQuiet(Duration.ofSeconds(60));
                open.addAll(ids(engine));
            }

            assertTrue(!open.isEmpty(), "the engine left no instance open");
            assertEquals(open, found(engine));
        }
    }

    /** Every kind of wait, at every point between two jobs: an instance that goes on is never found. */
    @Test
    void anInstanceThatWaitsIsNotFound() {
        Map<String, Object> names = Map.of("names", List.of("a", "b"));
        String async = "flowable:async=\"true\"";
        String part = subProcess("part", step("in"), "in");
        List<String> bodies = List.of(path(task("wait"), "wait"), //
                path("<receiveTask id=\"wait\"/>", "wait"), //
                path(service("job", Step.class, async), "job"), //
                path(service("job", Step.class, "flowable:asyncLeave=\"true\""), "job"), //
                path("<intermediateCatchEvent id=\"timer\"><timerEventDefinition><timeDuration>PT1H</timeDuration></timerEventDefinition></intermediateCatchEvent>",
                        "timer"), //
                path("<adHocSubProcess id=\"free\"><userTask id=\"any\"/></adHocSubProcess>", "free"), //
                path(part.replace("id=\"part\"", "id=\"part\" " + async), "part"), //
                path(part.replace("id=\"part\"", "id=\"part\" flowable:asyncLeave=\"true\""), "part"), //
                path(subProcess("part", task("in"), "in"), "part"), //
                path(eachItemOfSubProcess(subProcess("part", task("in"), "in"), false), "part"), //
                path(eachItemOfSubProcess(part.replace("id=\"part\"", "id=\"part\" " + async), false), "part"), //
                path(eachItemOfSubProcess(part.replace("id=\"part\"", "id=\"part\" " + async), true), "part"), //
                path(eachItem(service("job", Step.class, async), false), "job"), //
                path(eachItem(service("job", Step.class, async), true), "job"), //
                path(subProcess("part", step("book") + compensate("book", "undoBook") + handlerStep("undoBook"), "book") + task("wait"),
                        "part", "wait"));
        for (String body : bodies) {
            try (ShapeEngine engine = new ShapeEngine(false, configuration -> {
            })) {
                ProcessInstance instance = engine.start(body, names);
                assertTrue(engine.isOpen(instance), body);
                for (int round = 0; round < 10 && engine.isOpen(instance); round++) {
                    assertEquals(Set.of(), found(engine), "round " + round + " of " + body);
                    engine.runJobsOnce(instance);
                }
            }
        }
    }

    /**
     * The engine keeps the execution of a finished item, without a path, until the last one is done.
     */
    @Test
    void anInstanceWithAFinishedItemIsNotFound() {
        Map<String, Object> names = Map.of("names", List.of("a", "b"), "failing", "b");
        String inner = eachItemOfSubProcess(subProcess("part", task("in"), "in"), false);
        String failing =
                eachItemOfSubProcess(subProcess("part", service("fails", FailingStep.class, "flowable:async=\"true\""), "fails"), false);
        try (ShapeEngine engine = new ShapeEngine(false, configuration -> {
        })) {
            for (String body : List.of(path(inner, "part"), path(subProcess("outer", inner, "part"), "outer"),
                    path(eachItemOfSubProcess(subProcess("outer", inner, "part"), false), "outer"))) {
                ProcessInstance instance = engine.start(body, names);
                while (engine.isOpen(instance)) {
                    assertEquals(Set.of(), found(engine), engine.executions(instance) + " of " + body);
                    completeOneTask(engine, instance);
                }
            }
            ProcessInstance instance = engine.start(path(failing, "part"), names);
            for (int round = 0; round < 10 && engine.deadLetterJobs(instance) == 0; round++) {
                engine.runJobsOnce(instance);
                assertEquals(Set.of(), found(engine), "round " + round);
            }
            assertEquals(1, engine.deadLetterJobs(instance));
        }
    }

    private static void completeOneTask(ShapeEngine engine, ProcessInstance instance) {
        engine.engine()
              .getTaskService()
              .complete(engine.engine()
                              .getTaskService()
                              .createTaskQuery()
                              .processInstanceId(instance.getId())
                              .list()
                              .get(0)
                              .getId());
    }

    /** The job that ends a called process like this one belongs to the caller. */
    @Test
    void aCalledProcessThatIsStillToReportItsEndIsNotFound() {
        try (ShapeEngine engine = new ShapeEngine(false, configuration -> {
        })) {
            engine.engine()
                  .getRepositoryService()
                  .createDeployment()
                  .addString("called.bpmn20.xml", ShapeEngine.definition(path(step("in"), "in"))
                                                             .replace("id=\"probe\"", "id=\"called\""))
                  .deploy();
            ProcessInstance caller =
                    engine.start(path("<callActivity id=\"call\" calledElement=\"called\" flowable:completeAsync=\"true\"/>"
                            + service("after", FailingStep.class, ""), "call", "after"), Map.of("failing", "after"));
            assertEquals(2, ids(engine).size());
            for (int round = 0; round < 10 && engine.deadLetterJobs(caller) == 0; round++) {
                assertEquals(Set.of(), found(engine), "round " + round);
                engine.runJobsOnce(caller);
            }
            assertEquals(1, engine.deadLetterJobs(caller));
            assertEquals(2, ids(engine).size());
            assertEquals(Set.of(), found(engine));
        }
    }

    private static Set<String> found(ShapeEngine engine) {
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn("");
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        return new BpmProviderFlowable(mock(IRepository.class), tenantContext, mock(FlowableArtefactsValidator.class),
                engine.engine()).getProcessInstancesWithNothingToWaitFor(list(engine));
    }

    private static Set<String> ids(ShapeEngine engine) {
        return list(engine).stream()
                           .map(ProcessInstance::getId)
                           .collect(Collectors.toSet());
    }

    private static List<ProcessInstance> list(ShapeEngine engine) {
        return engine.engine()
                     .getRuntimeService()
                     .createProcessInstanceQuery()
                     .list();
    }
}
