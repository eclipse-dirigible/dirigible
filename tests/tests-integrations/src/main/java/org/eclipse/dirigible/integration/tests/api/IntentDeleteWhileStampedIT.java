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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.sdk.bpm.ProcessStamps;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.runtime.ProcessInstance;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A delete that runs while a trigger stamps its record ends the instance the stamp names (dirigible
 * #9908).
 *
 * <p>
 * The delete read the row it publishes on {@code -deleted} without a lock, and the DELETE followed
 * at flush. A trigger that locked the row in between wrote its stamp and committed, so the delete
 * removed a row whose payload lacked that stamp, the cancel on delete missed the instance, and it
 * ran on with its task for a record that was gone. The test plays the late trigger: it holds the
 * row, lets the delete start, writes the stamp of a running instance and commits.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentDeleteWhileStampedIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "deletestamped";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String LETTERS = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/letter/LetterController";
    private static final String LETTER_TABLE = PROJECT.toUpperCase() + "_LETTER";
    private static final List<String> PROCESSES = List.of("ApprovalFlow", "FilingFlow");
    private static final long TIMEOUT_SECONDS = 90;
    private static final long PROCESS_TIMEOUT_SECONDS = 60;
    /**
     * How long the delete is given to read the held row before the stamp commits. A slower delete only
     * reads the stamped row and ends both instances, so this can make the test pass on a broken
     * platform, never fail on a working one.
     */
    private static final long READ_MILLIS = 3000;

    private static final String INTENT_YAML = """
            name: deletestamped
            description: a delete ends the instance a trigger stamps while it runs

            entities:
              - name: Letter
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string, length: 200 }
                  - { name: filed,   type: string, length: 10 }

            processes:
              - name: ApprovalFlow
                trigger: { onCreate: Letter }
                steps:
                  - { name: approve, kind: userTask, args: { assignee: manager, form: ReadLetter } }
                  - { name: done,    kind: end }
              - name: FilingFlow
                trigger: { onCreate: Letter }
                steps:
                  - { name: fileIt, kind: userTask,    args: { assignee: manager, form: ReadLetter } }
                  - { name: filed,  kind: serviceTask, args: { setField: filed, value: "yes" } }
                  - { name: done,   kind: end }

            forms:
              - { name: ReadLetter, forEntity: Letter, fields: [subject] }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private ProcessEngine processEngine;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Test
    void a_delete_that_meets_a_late_stamp_ends_the_instance_it_names() throws Exception {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int letter = createLetter("O'Brien, the late stamp");
        await().atMost(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
               .pollInterval(250, TimeUnit.MILLISECONDS)
               .until(() -> PROCESSES.stream()
                                     .allMatch(process -> ProcessStamps.has(processIds(letter), process)));
        String stamps = processIds(letter);
        String approval = ProcessStamps.idFor(stamps, "ApprovalFlow");
        ProcessInstance filing = processEngine.getRuntimeService()
                                              .createProcessInstanceQuery()
                                              .processInstanceId(ProcessStamps.idFor(stamps, "FilingFlow"))
                                              .includeProcessVariables()
                                              .singleResult();
        assertNotNull(filing, "the FilingFlow instance the stamp names is running");

        // FilingFlow starts again and its trigger is about to stamp: the instance runs, the record names
        // only ApprovalFlow's.
        processEngine.getRuntimeService()
                     .deleteProcessInstance(filing.getId(), "restarted by the test");
        String approvalOnly = ProcessStamps.with(null, "ApprovalFlow", approval);
        writeProcessIds(letter, approvalOnly);
        String restarted = processEngine.getRuntimeService()
                                        .startProcessInstanceById(filing.getProcessDefinitionId(),
                                                Map.of("__entityUrl", filing.getProcessVariables()
                                                                            .get("__entityUrl"),
                                                        "__entityId", filing.getProcessVariables()
                                                                            .get("__entityId")))
                                        .getId();
        List<String> running = runningInstancesOf(letter);
        assertTrue(running.contains(approval) && running.contains(restarted),
                "both instances are found by the locators the final check reads: " + running);

        CompletableFuture<Integer> deleted;
        try (Connection trigger = dataSourcesManager.getDefaultDataSource()
                                                    .getConnection()) {
            trigger.setAutoCommit(false);
            try {
                try (PreparedStatement lock =
                        trigger.prepareStatement("SELECT * FROM \"" + LETTER_TABLE + "\" WHERE \"LETTER_ID\" = ? FOR UPDATE")) {
                    lock.setInt(1, letter);
                    lock.executeQuery()
                        .close();
                }
                deleted = CompletableFuture.supplyAsync(() -> restAssuredExecutor.executeWithResult(() -> given().when()
                                                                                                                 .delete(LETTERS + "/"
                                                                                                                         + letter))
                                                                                 .statusCode());
                TimeUnit.MILLISECONDS.sleep(READ_MILLIS);
                try (PreparedStatement stamp = trigger.prepareStatement(
                        "UPDATE \"" + LETTER_TABLE + "\" SET \"LETTER_PROCESS_IDS\" = ? WHERE \"LETTER_ID\" = ?")) {
                    stamp.setString(1, ProcessStamps.with(approvalOnly, "FilingFlow", restarted));
                    stamp.setInt(2, letter);
                    assertEquals(1, stamp.executeUpdate(), "the trigger's stamp write finds the row");
                }
                trigger.commit();
            } finally {
                trigger.rollback();
                trigger.setAutoCommit(true);
            }
        }
        int status = deleted.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertTrue(status >= 200 && status < 300, "the delete answered " + status);

        try {
            await().atMost(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                   .pollInterval(250, TimeUnit.MILLISECONDS)
                   .until(() -> runningInstancesOf(letter).isEmpty());
        } catch (org.awaitility.core.ConditionTimeoutException e) {
            throw new AssertionError("instances still running for the deleted letter: " + runningInstancesOf(letter), e);
        }
    }

    private void writeProcessIds(int letter, String stamps) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "UPDATE \"" + LETTER_TABLE + "\" SET \"LETTER_PROCESS_IDS\" = ? WHERE \"LETTER_ID\" = ?")) {
            statement.setString(1, stamps);
            statement.setInt(2, letter);
            assertEquals(1, statement.executeUpdate(), "the letter row exists");
        }
    }

    /** The ids of the running instances started for the letter, found by their start locators. */
    private List<String> runningInstancesOf(int letter) {
        return processEngine.getRuntimeService()
                            .createProcessInstanceQuery()
                            .variableValueEquals("__entityUrl", LETTERS)
                            .includeProcessVariables()
                            .list()
                            .stream()
                            .filter(instance -> instance.getProcessVariables()
                                                        .get("__entityId") instanceof Number id
                                    && id.intValue() == letter)
                            .map(ProcessInstance::getId)
                            .toList();
    }

    private String processIds(int letter) {
        AtomicReference<String> stamps = new AtomicReference<>();
        restAssuredExecutor.execute(() -> stamps.set(given().when()
                                                            .get(LETTERS + "/" + letter)
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .path("ProcessIds")));
        return stamps.get();
    }

    private int createLetter(String subject) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(Map.of("Subject", subject))
                                                        .when()
                                                        .post(LETTERS)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void generateProject() {
        writeIntent();
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + PROJECT + "&path=app.intent")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        for (Map<String, Object> codeGeneration : plan.get()) {
            assertEquals(Boolean.TRUE, codeGeneration.get("generated"),
                    "generating code from " + codeGeneration.get("path") + " failed: " + codeGeneration.get("error"));
        }
    }

    private void publishProject() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private void writeIntent() {
        String path = PROJECT_PATH + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        }
    }

    @AfterEach
    void cleanup() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200)));
        if (repository.hasCollection(PROJECT_PATH)) {
            repository.removeCollection(PROJECT_PATH);
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
