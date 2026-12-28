/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.emptyString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.persistence.entity.ExecutionEntityManager;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.restassured.http.ContentType;

/**
 * Publishes a process for each shape the engine accepts and then runs differently from what the
 * BPMN says (#9899, #9900, #9903): what a developer reads in the Problems view, and what the
 * process does.
 */
@Tag("slow")
class BpmnShapesIT extends IntegrationTest {

    private static final String PROJECT = "/bpmn-shapes-it/";
    private static final long TIMEOUT_SECONDS = 60;
    private static final int INSTANCES = 20;

    private static final String BOOK =
            step("book") + "<boundaryEvent id=\"bookUndo\" attachedToRef=\"book\"><compensateEventDefinition/></boundaryEvent>";
    private static final String LINK = "<association id=\"link\" sourceRef=\"bookUndo\" targetRef=\"undoBook\"/>";
    private static final String UNDO_BOOK =
            "<serviceTask id=\"undoBook\" isForCompensation=\"true\" flowable:class=\"" + Step.class.getName() + "\"/>";
    private static final String UNDO = "<intermediateThrowEvent id=\"undo\"><compensateEventDefinition/></intermediateThrowEvent>";

    /** The steps that ran; an item is named after its step. */
    private static final List<String> RAN = new CopyOnWriteArrayList<>();

    /** Whether the item that is refused passes now. */
    private static volatile boolean repaired;

    /** Records that it ran, and fails for the item the variable {@code refused} names. */
    public static class Step implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            Object item = execution.getVariable("item");
            RAN.add(item == null ? execution.getCurrentActivityId() : execution.getCurrentActivityId() + "-" + item);
            if (item != null && item.equals(execution.getVariable("refused")) && !repaired) {
                throw new IllegalStateException("refused for now");
            }
        }
    }

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private ProcessEngine processEngine;

    @BeforeEach
    void reset() {
        RAN.clear();
        repaired = false;
    }

    @Test
    void stepsThatAreNotExclusiveAreReportedAndEveryInstanceEnds() {
        String notExclusive = "flowable:async=\"true\" flowable:exclusive=\"false\" ";
        publish("beside",
                "<startEvent id=\"start\"/><endEvent id=\"end\"/>" + step("left").replace("flowable:class", notExclusive + "flowable:class")
                        + step("right").replace("flowable:class", notExclusive + "flowable:class") + flow("start", "left")
                        + flow("start", "right") + flow("left", "end") + flow("right", "end"));

        assertProblems("beside", "[left]", "[right]");
        for (int i = 0; i < INSTANCES; i++) {
            start("beside", "{}");
        }
        assertNoInstance("beside");
        assertEquals(2 * INSTANCES, RAN.size(), "every step ran once");
    }

    /** Which item fails decides what the engine did with it, so each of them does in one instance. */
    @Test
    void aFailedItemIsVisibleAndTheProcessWaitsForIt() {
        publish("items",
                "<startEvent id=\"start\"/><endEvent id=\"end\"/><serviceTask id=\"each\" flowable:async=\"true\" flowable:class=\""
                        + Step.class.getName()
                        + "\"><extensionElements><flowable:failedJobRetryTimeCycle>R2/PT1S</flowable:failedJobRetryTimeCycle></extensionElements>"
                        + "<multiInstanceLoopCharacteristics isSequential=\"false\" flowable:collection=\"${names}\" flowable:elementVariable=\"item\"/>"
                        + "</serviceTask><userTask id=\"after\"/>" + flow("start", "each") + flow("each", "after") + flow("after", "end"));
        assertProblems("items");
        List<String> instances = Stream.of("a", "b", "c")
                                       .map(refused -> start("items",
                                               "{\\\"names\\\":[\\\"a\\\",\\\"b\\\",\\\"c\\\"],\\\"refused\\\":\\\"" + refused + "\\\"}"))
                                       .toList();

        for (String instance : instances) {
            // what the Processes page shows as a stuck instance
            restAssuredExecutor.execute(() -> given().when()
                                                     .get("/services/bpm/bpm-processes/instance/" + instance + "/jobs")
                                                     .then()
                                                     .statusCode(200)
                                                     .body("exceptionMessage", contains("refused for now")),
                    2 * TIMEOUT_SECONDS);
        }
        restAssuredExecutor.execute(() -> assertEquals(3 * (2 + 2), RAN.size(), "two items ran once, the refused one twice: " + RAN),
                TIMEOUT_SECONDS);
        for (String instance : instances) {
            assertEquals(0, tasks(instance), "the process went on without the failed item");
        }

        repaired = true;
        for (String instance : instances) {
            restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                     .body("{\"action\":\"RETRY\"}")
                                                     .when()
                                                     .post("/services/bpm/bpm-processes/instance/" + instance)
                                                     .then()
                                                     .statusCode(200));
            restAssuredExecutor.execute(() -> assertEquals(1, tasks(instance)), TIMEOUT_SECONDS);
        }
        assertEquals(3 * (2 + 3), RAN.size(), RAN.toString());
    }

    @Test
    void theCompensationsTheEngineCannotRunAreReported() {
        publish("undo-by-task", path(BOOK + "<userTask id=\"undoBook\" isForCompensation=\"true\"/>" + UNDO, "book", "undo") + LINK);
        assertProblems("undo-by-task", "[undoBook]");

        publish("undo-by-task", path(BOOK + UNDO_BOOK + UNDO, "book", "undo") + LINK);
        assertProblems("undo-by-task");
        start("undo-by-task", "{}");
        assertEquals(List.of("book", "undoBook"), RAN);

        String inner = "<subProcess id=\"innerPart\">" + path(BOOK + UNDO_BOOK, "book").replace("\"start\"", "\"innerStart\"")
                                                                                       .replace("\"end\"", "\"innerEnd\"")
                + LINK + "</subProcess>";
        publish("undo-nested", path("<subProcess id=\"outerPart\"><startEvent id=\"outerStart\"/><endEvent id=\"outerEnd\"/>" + inner
                + flow("outerStart", "innerPart") + flow("innerPart", "outerEnd") + "</subProcess>" + UNDO, "outerPart", "undo"));
        assertProblems("undo-nested", "[undo]");

        removeAndSynchronize("undo-nested");
        assertProblems("undo-nested");
    }

    @Test
    void theCompensationsThePlatformCorrectsRun() {
        publish("undo-and-timer", path(BOOK.replace(step("book"), "<userTask id=\"book\"/>")
                + "<boundaryEvent id=\"late\" attachedToRef=\"book\"><timerEventDefinition><timeDuration>PT1H</timeDuration></timerEventDefinition></boundaryEvent>"
                + UNDO_BOOK + UNDO + flow("late", "end"), "book", "undo") + LINK);
        assertProblems("undo-and-timer");
        String instance = start("undo-and-timer", "{}");

        processEngine.getTaskService()
                     .complete(processEngine.getTaskService()
                                            .createTaskQuery()
                                            .processInstanceId(instance)
                                            .singleResult()
                                            .getId());
        assertEquals(List.of("undoBook"), RAN);
        assertNoInstance("undo-and-timer");

        RAN.clear();
        publish("undo-at-end", "<startEvent id=\"start\"/>" + BOOK + UNDO_BOOK
                + "<endEvent id=\"end\"><compensateEventDefinition/></endEvent>" + flow("start", "book") + flow("book", "end") + LINK);
        assertProblems("undo-at-end");
        start("undo-at-end", "{}");

        assertEquals(List.of("book", "undoBook"), RAN);
        assertNoInstance("undo-at-end");
    }

    @Test
    void anInstanceWithNothingLeftToWaitForIsTold() {
        publish("left-open", path("<userTask id=\"wait\"/>", "wait"));
        String waiting = start("left-open", "{}");
        String leftOpen = start("left-open", "{}");
        // what an earlier version left when two paths ended in the same moment
        processEngine.getManagementService()
                     .executeCommand(context -> {
                         ExecutionEntityManager executions = CommandContextUtil.getExecutionEntityManager(context);
                         executions.findChildExecutionsByParentExecutionId(leftOpen)
                                   .forEach(execution -> executions.deleteExecutionAndRelatedData(execution, null, false));
                         return null;
                     });

        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/bpm/bpm-processes/instances?key=left-open")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.nothingToWaitFor }.id", contains(leftOpen))
                                                 .body("findAll { !it.nothingToWaitFor }.id", contains(waiting)),
                TIMEOUT_SECONDS);
    }

    private void publish(String key, String body) {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\" xmlns:flowable=\"http://flowable.org/bpmn\" "
                + "targetNamespace=\"http://www.flowable.org/processdef\"><process id=\"" + key + "\" name=\"" + key
                + "\" isExecutable=\"true\">" + body + "</process></definitions>";
        String path = IRepositoryStructure.PATH_REGISTRY_PUBLIC + location(key);
        if (repository.hasResource(path)) {
            repository.getResource(path)
                      .setContent(xml.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, xml.getBytes(StandardCharsets.UTF_8), false, "application/xml", true);
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void removeAndSynchronize(String key) {
        repository.removeResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + location(key));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private static String location(String key) {
        return PROJECT + key + ".bpmn";
    }

    /** The Problems entries of a file, each naming the file and one of the elements, in that order. */
    private void assertProblems(String key, String... elements) {
        String ofFile = "findAll { it.location == '" + location(key) + "' }.cause";
        restAssuredExecutor.execute(() -> {
            List<String> causes = given().when()
                                         .get("/services/ide/problems")
                                         .then()
                                         .statusCode(200)
                                         .body(ofFile, hasSize(elements.length))
                                         .extract()
                                         .path(ofFile);
            for (int i = 0; i < elements.length; i++) {
                assertThat(causes.get(i), allOf(containsString("[" + location(key) + "]"), containsString("element " + elements[i])));
            }
        }, TIMEOUT_SECONDS);
    }

    private String start(String key, String parameters) {
        return restAssuredExecutor.executeWithResult(() -> given().contentType(ContentType.JSON)
                                                                  .body("{\"processDefinitionKey\":\"" + key
                                                                          + "\",\"businessKey\":\"\",\"parameters\":\"" + parameters
                                                                          + "\"}")
                                                                  .when()
                                                                  .post("/services/bpm/bpm-processes/instance")
                                                                  .then()
                                                                  .statusCode(200)
                                                                  .body(not(emptyString()))
                                                                  .extract()
                                                                  .asString());
    }

    private void assertNoInstance(String key) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/bpm/bpm-processes/instances?key=" + key)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("", hasSize(0)),
                TIMEOUT_SECONDS);
    }

    private long tasks(String instance) {
        return processEngine.getTaskService()
                            .createTaskQuery()
                            .processInstanceId(instance)
                            .count();
    }

    private static String step(String id) {
        return "<serviceTask id=\"" + id + "\" flowable:class=\"" + Step.class.getName() + "\"/>";
    }

    /** A start event, the content, an end event, and the flows through the given elements. */
    private static String path(String content, String... ids) {
        StringBuilder path = new StringBuilder("<startEvent id=\"start\"/><endEvent id=\"end\"/>").append(content);
        String source = "start";
        for (String id : ids) {
            path.append(flow(source, id));
            source = id;
        }
        return path.append(flow(source, "end"))
                   .toString();
    }

    private static String flow(String from, String to) {
        return "<sequenceFlow id=\"" + from + "_" + to + "\" sourceRef=\"" + from + "\" targetRef=\"" + to + "\"/>";
    }
}
