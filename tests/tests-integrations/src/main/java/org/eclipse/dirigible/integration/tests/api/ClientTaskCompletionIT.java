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
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.base.ProjectUtil;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.flowable.engine.ProcessEngine;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.restassured.http.ContentType;

/**
 * A task completed through the client SDK's {@code Tasks.complete} passes the rules of a completion
 * in the Inbox and records the same completer (issue #9691). The fixture under
 * {@code src/main/resources/ClientTaskCompletionIT} is a client controller that completes a task
 * through the SDK, and a process of a submission and an approval kept apart from it, followed by an
 * asynchronous step that records the user and the language it runs for.
 */
class ClientTaskCompletionIT extends IntegrationTest {

    private static final String PROJECT = "ClientTaskCompletionIT";
    private static final String PROCESS = "client-task-completion";
    private static final String CONTROLLER = "/services/java/" + PROJECT + "/completion/TaskCompletionController";

    private static final String SUBMITTER = "client-task-submitter";
    private static final String APPROVER = "client-task-approver";
    private static final String PASSWORD = "client-task-password";

    private static final long ASSERTION_TIMEOUT_SECONDS = 60;

    @Autowired
    private IRepository repository;

    @Autowired
    private ProjectUtil projectUtil;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SecurityUtil securityUtil;

    @Autowired
    private ProcessEngine processEngine;

    @Test
    void aTaskCompletedThroughTheSdkIsHeldToTheInboxRulesAndRecordsItsCompleter() {
        ClientJavaProjectDeployer.deploy(repository, projectUtil, synchronizationProcessor, PROJECT, PROJECT);
        securityUtil.createUserInDefaultTenant(SUBMITTER, PASSWORD);
        securityUtil.createUserInDefaultTenant(APPROVER, PASSWORD);
        String instanceId = startProcess();

        // The submission: a platform variable sent with it is dropped, the completer is recorded.
        complete(activeTask(instanceId), "{\"__completedBy_submit\":\"someone else\"}", SUBMITTER, "en");
        assertVariable(instanceId, "__completedBy_submit", SUBMITTER);

        // The approval is kept apart from the submission: its submitter is refused, as in the Inbox.
        String approve = activeTask(instanceId);
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body("{}")
                                                 .when()
                                                 .post(CONTROLLER + "/complete/" + approve)
                                                 .then()
                                                 .statusCode(409)
                                                 .body("messageKey", equalTo("application-core:refusals.bpm.separation.authored")),
                SUBMITTER, PASSWORD);

        // Another user approves it in bg. The asynchronous step after it runs for the approver, in the
        // approver's language - not for the submitter, who completed the task before.
        complete(approve, "{}", APPROVER, "bg");
        assertVariable(instanceId, "__completedBy_approve", APPROVER);
        assertVariable(instanceId, "__lastCompletedBy", APPROVER);
        assertVariable(instanceId, "actingUser", APPROVER);
        assertVariable(instanceId, "actingLanguage", "bg");
    }

    private String startProcess() {
        String body = "{\"processDefinitionKey\":\"" + PROCESS + "\",\"businessKey\":\"" + PROCESS + "\",\"parameters\":\"{}\"}";
        return restAssuredExecutor.executeWithResult(() -> given().contentType(ContentType.JSON)
                                                                  .body(body)
                                                                  .when()
                                                                  .post("/services/bpm/bpm-processes/instance")
                                                                  .then()
                                                                  .statusCode(200)
                                                                  .extract()
                                                                  .asString());
    }

    private String activeTask(String instanceId) {
        return processEngine.getTaskService()
                            .createTaskQuery()
                            .processInstanceId(instanceId)
                            .singleResult()
                            .getId();
    }

    private void complete(String taskId, String variables, String user, String language) {
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .header("Accept-Language", language)
                                                 .body(variables)
                                                 .when()
                                                 .post(CONTROLLER + "/complete/" + taskId)
                                                 .then()
                                                 .statusCode(200),
                user, PASSWORD);
    }

    private void assertVariable(String instanceId, String name, String expectedValue) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/bpm/bpm-processes/historic-instances/" + instanceId + "/variables")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("variableName", hasItem(name))
                                                 .body("find { it.variableName == '" + name + "' }.value", equalTo(expectedValue)),
                ASSERTION_TIMEOUT_SECONDS);
    }
}
