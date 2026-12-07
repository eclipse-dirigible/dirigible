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
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.flowable.engine.ProcessEngine;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.http.ContentType;

/**
 * The Retry and Skip actions of the Processes perspective act on an instance's failed step - its
 * dead-letter job - and on nothing else (dirigible #8963).
 *
 * <p>
 * Skip marks the instance so the next step that runs is passed over, then retries the dead-letter
 * job. The mark used to be written before the dead-letter job was looked up, so a Skip refused
 * because the instance was merely waiting still armed it, and the instance silently passed over its
 * next {@code ${JavaTask}} step - a posting, a notification - whenever it got there. A mark left
 * behind that way also outlived every Retry, which skipped the failed step again instead of running
 * it.
 *
 * <p>
 * The process: Approve (a user task) - Charge (an asynchronous {@code ${JavaTask}} step that sets
 * {@code charged}, and fails while {@code chargeFails} is {@code yes}, straight into the
 * dead-letter queue) - Confirm (a user task).
 */
// One Dirigible boot for the whole class: every method starts its own instance and cleans up after
// itself, so the per-method context reset inherited from IntegrationTest would only add boot time.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class BpmProcessInstanceSkipIT extends IntegrationTest {

    private static final String PROJECT = "bpm-process-instance-skip-it";
    private static final String PROCESS_KEY = "bpm-process-instance-skip-it-process";
    private static final String DELEGATE_FQN = "com.acme.skipit.Charge";

    private static final String DELEGATE_REGISTRY_PATH =
            IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/" + DELEGATE_FQN.replace('.', '/') + ".java";
    private static final String BPMN_REGISTRY_PATH = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT + "/process.bpmn";

    /** The internal mark the delegates read - BpmService.DIRIGIBLE_BPM_INTERNAL_SKIP_STEP. */
    private static final String SKIP_MARK = "DIRIGIBLE_BPM_INTERNAL_SKIP_STEP";

    private static final Duration TIMEOUT = Duration.ofSeconds(90);

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private ProcessEngine processEngine;

    /** The issue's own steps: Skip on an instance waiting at a user task, then complete the task. */
    @Test
    void a_refused_skip_changes_nothing_and_the_next_java_step_runs() {
        deploy();
        String instanceId = startProcess("{}");
        awaitTask(instanceId, "approve");
        Map<String, Object> before = variables(instanceId);

        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body("{\"action\":\"SKIP\"}")
                                                 .when()
                                                 .post("/services/bpm/bpm-processes/instance/" + instanceId)
                                                 .then()
                                                 .statusCode(allOf(greaterThanOrEqualTo(400), lessThan(500))));
        Map<String, Object> afterRefusal = variables(instanceId);

        completeTask(instanceId, "approve");
        awaitTask(instanceId, "confirm");

        assertThat(variables(instanceId)).describedAs("the Charge step ran after the refused Skip")
                                         .containsEntry("charged", "yes");
        assertThat(afterRefusal).describedAs("the refused Skip left the instance as it was")
                                .isEqualTo(before);
    }

    /** What Skip is for keeps working: the failed step is passed over, once. */
    @Test
    void a_skip_of_a_failed_step_passes_it_over() {
        deploy();
        String instanceId = startProcess("{\\\"chargeFails\\\":\\\"yes\\\"}");
        completeTask(instanceId, "approve");
        awaitDeadLetterJob(instanceId);

        act(instanceId, "SKIP");
        awaitTask(instanceId, "confirm");

        assertThat(variables(instanceId)).doesNotContainKey("charged")
                                         .doesNotContainKey(SKIP_MARK);
    }

    /**
     * An instance a refused Skip marked before the fix recovers with Retry: the failed step is run, not
     * passed over again.
     */
    @Test
    void a_retry_runs_the_failed_step_although_a_stale_skip_mark_is_set() {
        deploy();
        String instanceId = startProcess("{\\\"chargeFails\\\":\\\"yes\\\"}");
        completeTask(instanceId, "approve");
        awaitDeadLetterJob(instanceId);
        processEngine.getRuntimeService()
                     .setVariable(instanceId, "chargeFails", "no");
        processEngine.getRuntimeService()
                     .setVariable(instanceId, SKIP_MARK, "SKIP");

        act(instanceId, "RETRY");
        awaitTask(instanceId, "confirm");

        assertThat(variables(instanceId)).describedAs("the retried Charge step ran")
                                         .containsEntry("charged", "yes")
                                         .doesNotContainKey(SKIP_MARK);
    }

    @AfterEach
    void cleanup() {
        boolean removed = false;
        for (String path : new String[] {BPMN_REGISTRY_PATH, DELEGATE_REGISTRY_PATH}) {
            if (repository.hasResource(path)) {
                repository.removeResource(path);
                removed = true;
            }
        }
        if (removed) {
            // Undeploying the process cascades, dropping the instances the test left behind.
            synchronizationProcessor.forceProcessSynchronizers();
        }
    }

    private void deploy() {
        write(DELEGATE_REGISTRY_PATH, DELEGATE_SOURCE, "text/x-java");
        write(BPMN_REGISTRY_PATH, BPMN, "application/xml");
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void write(String path, String content, String contentType) {
        repository.createResource(path, content.getBytes(StandardCharsets.UTF_8), false, contentType, true);
    }

    private String startProcess(String parameters) {
        String body = "{\"processDefinitionKey\":\"" + PROCESS_KEY + "\",\"businessKey\":\"" + PROJECT + "\",\"parameters\":\"" + parameters
                + "\"}";
        return restAssuredExecutor.executeWithResult(() -> given().contentType(ContentType.JSON)
                                                                  .body(body)
                                                                  .when()
                                                                  .post("/services/bpm/bpm-processes/instance")
                                                                  .then()
                                                                  .statusCode(200)
                                                                  .extract()
                                                                  .asString());
    }

    private void act(String instanceId, String action) {
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body("{\"action\":\"" + action + "\"}")
                                                 .when()
                                                 .post("/services/bpm/bpm-processes/instance/" + instanceId)
                                                 .then()
                                                 .statusCode(200));
    }

    /** Completed through the Inbox, as a person would. */
    private void completeTask(String instanceId, String taskKey) {
        String taskId = awaitTask(instanceId, taskKey);
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body("{\"action\":\"COMPLETE\"}")
                                                 .when()
                                                 .post("/services/inbox/tasks/" + taskId)
                                                 .then()
                                                 .statusCode(200));
    }

    private String awaitTask(String instanceId, String taskKey) {
        await().atMost(TIMEOUT)
               .pollInterval(Duration.ofMillis(500))
               .until(() -> taskId(instanceId, taskKey) != null);
        return taskId(instanceId, taskKey);
    }

    private String taskId(String instanceId, String taskKey) {
        var task = processEngine.getTaskService()
                                .createTaskQuery()
                                .processInstanceId(instanceId)
                                .taskDefinitionKey(taskKey)
                                .singleResult();
        return task == null ? null : task.getId();
    }

    private void awaitDeadLetterJob(String instanceId) {
        await().atMost(TIMEOUT)
               .pollInterval(Duration.ofMillis(500))
               .until(() -> processEngine.getManagementService()
                                         .createDeadLetterJobQuery()
                                         .processInstanceId(instanceId)
                                         .count() == 1);
    }

    private Map<String, Object> variables(String instanceId) {
        return processEngine.getRuntimeService()
                            .getVariables(instanceId);
    }

    private static final String DELEGATE_SOURCE = """
            package com.acme.skipit;
            import org.flowable.engine.delegate.DelegateExecution;
            import org.flowable.engine.delegate.JavaDelegate;
            public class Charge implements JavaDelegate {
                @Override
                public void execute(DelegateExecution execution) {
                    if ("yes".equals(execution.getVariable("chargeFails"))) {
                        throw new IllegalStateException("the charge was declined");
                    }
                    execution.setVariable("charged", "yes");
                }
            }
            """;

    /**
     * Charge is asynchronous, as every intent-generated step is; its retry cycle of one attempt sends a
     * failure straight to the dead-letter queue.
     */
    private static final String BPMN = """
            <?xml version="1.0" encoding="UTF-8"?>
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                         xmlns:flowable="http://flowable.org/bpmn"
                         targetNamespace="http://www.flowable.org/processdef">
              <process id="%s" name="Process Instance Skip IT" isExecutable="true">
                <startEvent id="start"/>
                <sequenceFlow id="f1" sourceRef="start" targetRef="approve"/>
                <userTask id="approve" name="Approve" flowable:candidateGroups="ADMINISTRATOR"/>
                <sequenceFlow id="f2" sourceRef="approve" targetRef="charge"/>
                <serviceTask id="charge" name="Charge" flowable:async="true" flowable:delegateExpression="${JavaTask}">
                  <extensionElements>
                    <flowable:field name="handler">
                      <flowable:string><![CDATA[%s]]></flowable:string>
                    </flowable:field>
                    <flowable:failedJobRetryTimeCycle>R1/PT1S</flowable:failedJobRetryTimeCycle>
                  </extensionElements>
                </serviceTask>
                <sequenceFlow id="f3" sourceRef="charge" targetRef="confirm"/>
                <userTask id="confirm" name="Confirm" flowable:candidateGroups="ADMINISTRATOR"/>
                <sequenceFlow id="f4" sourceRef="confirm" targetRef="end"/>
                <endEvent id="end"/>
              </process>
            </definitions>
            """.formatted(PROCESS_KEY, DELEGATE_FQN);
}
