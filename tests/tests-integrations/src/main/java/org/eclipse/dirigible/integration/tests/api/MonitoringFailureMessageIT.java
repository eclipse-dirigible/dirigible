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
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.logging.LogsAsserter;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.flowable.engine.ProcessEngine;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import ch.qos.logback.classic.Level;
import io.restassured.http.ContentType;

/**
 * The Monitoring shell is a staff shell: a failure of a job trigger or an issue action answers 500
 * with its message, which the operator troubleshoots from (#9125) - the process restart's is pinned
 * by {@code ProcessTriggerRestartIT}. The Inbox is every user's, and a failure there still answers
 * without it (#9097). Either way the failure is logged at ERROR under the request id the body
 * names.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class MonitoringFailureMessageIT extends IntegrationTest {

    private static final String LOGGER = "org.eclipse.dirigible.components.base.http.request.PlatformErrorAttributes";

    private static final String PROJECT = "monitoring-failure-message-it";

    private static final String JOB = "failing";

    private static final String PROCESS_KEY = "monitoring-failure-message-it-process";

    private static final Duration TIMEOUT = Duration.ofSeconds(90);

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private ProcessEngine processEngine;

    private LogsAsserter logs;

    /** In @BeforeEach: the context start resets logback after the test instance is built. */
    @BeforeEach
    void attachLogs() {
        logs = new LogsAsserter(LOGGER, Level.ERROR);
    }

    @Test
    void a_failing_job_trigger_answers_500_with_its_message() {
        write("/jobs/" + JOB + ".job", """
                {
                  "expression": "0 0 0 1 1 ? 2099",
                  "group": "defined",
                  "handler": "%s/jobs/failing.js",
                  "description": "A job whose run fails",
                  "parameters": []
                }
                """.formatted(PROJECT));
        write("/jobs/failing.js", "throw new Error('the ledger is locked');\n");
        synchronizationProcessor.forceProcessSynchronizers();

        String requestId = restAssuredExecutor.executeWithResult(() -> given().contentType(ContentType.JSON)
                                                                              .body("[]")
                                                                              .when()
                                                                              .post("/services/jobs/trigger/" + JOB)
                                                                              .then()
                                                                              .statusCode(500)
                                                                              .body("message", containsString("Job name [" + JOB + "]"))
                                                                              .body("requestId", notNullValue())
                                                                              .extract()
                                                                              .path("requestId"));

        logs.assertLoggedMessage("Request [" + requestId + "] to [/services/jobs/trigger/" + JOB + "] failed", Level.ERROR);
    }

    @Test
    void a_failing_issue_action_answers_500_with_its_message() {
        Integer issueId = restAssuredExecutor.executeWithResult(() -> given().contentType(ContentType.JSON)
                                                                             .body(Map.of("subject", "Posting fails", "severity", "HIGH"))
                                                                             .when()
                                                                             .post("/services/issues")
                                                                             .then()
                                                                             .statusCode(201)
                                                                             .extract()
                                                                             .path("id"));
        String processInstanceId = restAssuredExecutor.executeWithResult(() -> given().when()
                                                                                      .get("/services/issues/operator/" + issueId)
                                                                                      .then()
                                                                                      .statusCode(200)
                                                                                      .body("processInstanceId", notNullValue())
                                                                                      .extract()
                                                                                      .path("processInstanceId"));
        // the lifecycle lost its instance: the decision has no task to complete
        processEngine.getRuntimeService()
                     .deleteProcessInstance(processInstanceId, "lost");

        String path = "/services/issues/operator/" + issueId + "/decision";
        String requestId = restAssuredExecutor.executeWithResult(() -> given().contentType(ContentType.JSON)
                                                                              .body(Map.of("decision", "CONFIRM"))
                                                                              .when()
                                                                              .post(path)
                                                                              .then()
                                                                              .statusCode(500)
                                                                              .body("message",
                                                                                      equalTo("The process of issue [" + issueId
                                                                                              + "] has no active [triage] task"))
                                                                              .body("requestId", notNullValue())
                                                                              .extract()
                                                                              .path("requestId"));

        logs.assertLoggedMessage("Request [" + requestId + "] to [" + path + "] failed", Level.ERROR);
    }

    @Test
    void a_failing_inbox_task_still_answers_500_without_its_message() {
        write("/process.bpmn", BPMN);
        synchronizationProcessor.forceProcessSynchronizers();
        String instanceId = restAssuredExecutor.executeWithResult(() -> given().contentType(ContentType.JSON)
                                                                               .body(Map.of("processDefinitionKey", PROCESS_KEY,
                                                                                       "businessKey", PROJECT, "parameters", "{}"))
                                                                               .when()
                                                                               .post("/services/bpm/bpm-processes/instance")
                                                                               .then()
                                                                               .statusCode(200)
                                                                               .extract()
                                                                               .asString());
        AtomicReference<Task> task = new AtomicReference<>();
        await().atMost(TIMEOUT)
               .pollInterval(Duration.ofMillis(500))
               .until(() -> {
                   task.set(processEngine.getTaskService()
                                         .createTaskQuery()
                                         .processInstanceId(instanceId)
                                         .singleResult());
                   return task.get() != null;
               });

        String path = "/services/inbox/tasks/" + task.get()
                                                     .getId();
        String requestId = restAssuredExecutor.executeWithResult(() -> given().contentType(ContentType.JSON)
                                                                              .body("{\"action\":\"COMPLETE\"}")
                                                                              .when()
                                                                              .post(path)
                                                                              .then()
                                                                              .statusCode(500)
                                                                              .body("$", not(hasKey("message")))
                                                                              .body("requestId", notNullValue())
                                                                              .extract()
                                                                              .path("requestId"));

        logs.assertLoggedMessage("Request [" + requestId + "] to [" + path + "] failed", Level.ERROR);
    }

    private void write(String path, String content) {
        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + path,
                content.getBytes(StandardCharsets.UTF_8), false, "text/plain", true);
    }

    /** A user task whose next step runs in the completion and fails there: no such bean. */
    private static final String BPMN = """
            <?xml version="1.0" encoding="UTF-8"?>
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                         xmlns:flowable="http://flowable.org/bpmn"
                         targetNamespace="http://www.flowable.org/processdef">
              <process id="%s" name="Monitoring Failure Message IT" isExecutable="true">
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="approve"/>
                <userTask id="approve" name="Approve" flowable:candidateGroups="ADMINISTRATOR"/>
                <sequenceFlow id="f2" sourceRef="approve" targetRef="post"/>
                <serviceTask id="post" name="Post" flowable:expression="${monitoringFailureMessageNoSuchBean.post()}"/>
                <sequenceFlow id="f3" sourceRef="post" targetRef="end"/>
                <endEvent id="end"/>
              </process>
            </definitions>
            """.formatted(PROCESS_KEY);
}
