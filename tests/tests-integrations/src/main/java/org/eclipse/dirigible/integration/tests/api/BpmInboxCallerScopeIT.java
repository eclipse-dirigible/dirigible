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
import static org.hamcrest.Matchers.hasSize;

import java.nio.charset.StandardCharsets;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.restassured.http.ContentType;

/**
 * The Inbox answers the caller's own tasks only.
 *
 * <p>
 * Every task of an instance, whoever it is addressed to, is the operator's view
 * ({@code /bpm-processes/instance/{id}/tasks?type=all}, behind the operator role gate). The Inbox
 * listings are open to every signed-in user, so they serve {@code assignee} and {@code groups} and
 * refuse {@code all} with 400.
 */
class BpmInboxCallerScopeIT extends IntegrationTest {

    private static final String PROJECT = "bpm-inbox-caller-scope-it";
    private static final String PROCESS_KEY = "bpm-inbox-caller-scope-it-process";
    private static final String BUSINESS_KEY = "bpm-inbox-caller-scope-it-bk";
    private static final String OTHER_ASSIGNEE = "bpm-inbox-caller-scope-it-assignee";
    private static final String NOBODY = "bpm-inbox-caller-scope-it-nobody";
    private static final String PASSWORD = "bpm-inbox-caller-scope-it-password";
    private static final String BPMN_REGISTRY_PATH = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/process.bpmn";
    private static final long ASSERTION_TIMEOUT_SECONDS = 60;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SecurityUtil securityUtil;

    @AfterEach
    void cleanup() {
        if (repository.hasResource(BPMN_REGISTRY_PATH)) {
            repository.removeResource(BPMN_REGISTRY_PATH);
            synchronizationProcessor.forceProcessSynchronizers();
        }
    }

    @Test
    void a_caller_scoped_listing_refuses_every_task_of_the_tenant() {
        repository.createResource(BPMN_REGISTRY_PATH, BPMN.getBytes(StandardCharsets.UTF_8), false, "application/xml", true);
        synchronizationProcessor.forceProcessSynchronizers();
        startProcess();
        String instanceId = instanceId();
        securityUtil.ensureUserInDefaultTenant(NOBODY, PASSWORD);

        // The operator's instance view lists the task addressed to someone else.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/bpm/bpm-processes/instance/" + instanceId + "/tasks?type=all")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("assignee", contains(OTHER_ASSIGNEE)),
                ASSERTION_TIMEOUT_SECONDS);

        // A signed-in user holding no role is refused "all" by the Inbox...
        refused("/services/inbox/tasks?type=all");
        refused("/services/inbox/tasks?type=all&limit=10");
        refused("/services/inbox/instance/" + instanceId + "/tasks?type=all");

        // ...and still reads their own (empty) task lists.
        own("/services/inbox/tasks?type=assignee");
        own("/services/inbox/tasks?type=groups&limit=10");
        own("/services/inbox/instance/" + instanceId + "/tasks?type=groups");
    }

    private void refused(String url) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(url)
                                                 .then()
                                                 .statusCode(400),
                NOBODY, PASSWORD, ASSERTION_TIMEOUT_SECONDS);
    }

    private void own(String url) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(url)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(0)),
                NOBODY, PASSWORD, ASSERTION_TIMEOUT_SECONDS);
    }

    private void startProcess() {
        String body = "{\"processDefinitionKey\":\"" + PROCESS_KEY + "\",\"businessKey\":\"" + BUSINESS_KEY + "\",\"parameters\":\"{}\"}";
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(body)
                                                 .when()
                                                 .post("/services/bpm/bpm-processes/instance")
                                                 .then()
                                                 .statusCode(200));
    }

    private String instanceId() {
        String[] id = new String[1];
        restAssuredExecutor.execute(() -> id[0] = given().when()
                                                         .get("/services/bpm/bpm-processes/instances?businessKey=" + BUSINESS_KEY)
                                                         .then()
                                                         .statusCode(200)
                                                         .body("businessKey", contains(BUSINESS_KEY))
                                                         .extract()
                                                         .path("id[0]"),
                ASSERTION_TIMEOUT_SECONDS);
        return id[0];
    }

    /** The process parks on a user task assigned to another user. */
    private static final String BPMN = """
            <?xml version="1.0" encoding="UTF-8"?>
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                         xmlns:flowable="http://flowable.org/bpmn"
                         targetNamespace="http://www.flowable.org/processdef">
              <process id="%s" name="Caller Scope" isExecutable="true">
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="approve"/>
                <userTask id="approve" name="Approve" flowable:assignee="%s"/>
                <sequenceFlow id="f2" sourceRef="approve" targetRef="end"/>
                <endEvent id="end"/>
              </process>
            </definitions>
            """.formatted(PROCESS_KEY, OTHER_ASSIGNEE);
}
