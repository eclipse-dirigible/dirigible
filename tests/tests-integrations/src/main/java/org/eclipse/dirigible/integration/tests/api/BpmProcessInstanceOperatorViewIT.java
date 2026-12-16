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
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;

import java.nio.charset.StandardCharsets;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.restassured.http.ContentType;

/**
 * What the Processes perspective asks of the engine for one selected instance (issue #9408): the
 * open tasks of an instance waiting at a task offered to a candidate group, and the variables of a
 * finished instance, which only the history holds.
 */
class BpmProcessInstanceOperatorViewIT extends IntegrationTest {

    private static final String PROJECT = "bpm-instance-operator-view-it";
    private static final String WAITING_KEY = "bpm-operator-view-waiting";
    private static final String FINISHED_KEY = "bpm-operator-view-finished";
    private static final String WAITING_BUSINESS_KEY = "bpm-operator-view-waiting-bk";
    private static final String FINISHED_BUSINESS_KEY = "bpm-operator-view-finished-bk";
    private static final String WAITING_BPMN_PATH = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/waiting.bpmn";
    private static final String FINISHED_BPMN_PATH = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/finished.bpmn";
    private static final long ASSERTION_TIMEOUT_SECONDS = 60;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @AfterEach
    void cleanup() {
        boolean removed = false;
        for (String path : new String[] {WAITING_BPMN_PATH, FINISHED_BPMN_PATH}) {
            if (repository.hasResource(path)) {
                repository.removeResource(path);
                removed = true;
            }
        }
        if (removed) {
            synchronizationProcessor.forceProcessSynchronizers();
        }
    }

    @Test
    void the_tasks_of_an_instance_waiting_at_a_candidate_group_task_are_listed() {
        publish(WAITING_BPMN_PATH, WAITING_BPMN);
        start(WAITING_KEY, WAITING_BUSINESS_KEY, "{}");
        String instanceId = runningInstanceId(WAITING_BUSINESS_KEY);
        String tasks = "/services/bpm/bpm-processes/instance/" + instanceId + "/tasks";

        for (String type : new String[] {"all", "groups"}) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .get(tasks + "?type=" + type + "&limit=100")
                                                     .then()
                                                     .statusCode(200)
                                                     .body("name", contains("Approve"))
                                                     .body("candidateGroups", contains("ADMINISTRATOR"))
                                                     .body("processInstanceBusinessKey", contains(WAITING_BUSINESS_KEY))
                                                     .body("processDefinitionName", contains("Waiting")),
                    ASSERTION_TIMEOUT_SECONDS);
        }
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(tasks + "?type=assignee&limit=100")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(0)));
    }

    @Test
    void the_variables_of_a_finished_instance_are_read_from_its_history() {
        publish(FINISHED_BPMN_PATH, FINISHED_BPMN);
        start(FINISHED_KEY, FINISHED_BUSINESS_KEY, "{\\\"orderNumber\\\":\\\"A-17\\\"}");
        String historicId = historicInstanceId();

        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/bpm/bpm-processes/historic-instances/" + historicId + "/variables")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("name", hasItem("orderNumber"))
                                                 .body("value", hasItem("A-17")),
                ASSERTION_TIMEOUT_SECONDS);
    }

    private void publish(String path, String bpmn) {
        repository.createResource(path, bpmn.getBytes(StandardCharsets.UTF_8), false, "application/xml", true);
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void start(String processKey, String businessKey, String parameters) {
        String body = "{\"processDefinitionKey\":\"" + processKey + "\",\"businessKey\":\"" + businessKey + "\",\"parameters\":\""
                + parameters + "\"}";
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(body)
                                                 .when()
                                                 .post("/services/bpm/bpm-processes/instance")
                                                 .then()
                                                 .statusCode(200),
                ASSERTION_TIMEOUT_SECONDS);
    }

    private String runningInstanceId(String businessKey) {
        String[] id = new String[1];
        restAssuredExecutor.execute(() -> id[0] = given().when()
                                                         .get("/services/bpm/bpm-processes/instances?businessKey=" + businessKey)
                                                         .then()
                                                         .statusCode(200)
                                                         .body("businessKey", contains(businessKey))
                                                         .extract()
                                                         .path("id[0]"),
                ASSERTION_TIMEOUT_SECONDS);
        return id[0];
    }

    private String historicInstanceId() {
        String[] id = new String[1];
        restAssuredExecutor.execute(() -> id[0] = given().when()
                                                         .get("/services/bpm/bpm-processes/historic-instances?definitionKey=" + FINISHED_KEY
                                                                 + "&businessKey=" + FINISHED_BUSINESS_KEY)
                                                         .then()
                                                         .statusCode(200)
                                                         .body("businessKey", contains(FINISHED_BUSINESS_KEY))
                                                         .extract()
                                                         .path("id[0]"),
                ASSERTION_TIMEOUT_SECONDS);
        return id[0];
    }

    /** The process parks on a user task offered to a candidate group, assigned to nobody. */
    private static final String WAITING_BPMN = """
            <?xml version="1.0" encoding="UTF-8"?>
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                         xmlns:flowable="http://flowable.org/bpmn"
                         targetNamespace="http://www.flowable.org/processdef">
              <process id="%s" name="Waiting" isExecutable="true">
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="approve"/>
                <userTask id="approve" name="Approve" flowable:candidateGroups="ADMINISTRATOR"/>
                <sequenceFlow id="f2" sourceRef="approve" targetRef="end"/>
                <endEvent id="end"/>
              </process>
            </definitions>
            """.formatted(WAITING_KEY);

    /** The process ends at once, so only the history knows its variables. */
    private static final String FINISHED_BPMN = """
            <?xml version="1.0" encoding="UTF-8"?>
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                         xmlns:flowable="http://flowable.org/bpmn"
                         targetNamespace="http://www.flowable.org/processdef">
              <process id="%s" name="Finished" isExecutable="true">
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="end"/>
                <endEvent id="end"/>
              </process>
            </definitions>
            """.formatted(FINISHED_KEY);
}
