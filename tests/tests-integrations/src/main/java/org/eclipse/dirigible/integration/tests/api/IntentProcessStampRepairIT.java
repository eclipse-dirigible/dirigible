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
import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;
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
 * The repair of the process stamps puts every running instance back on its record, or cancels it
 * (dirigible #9909).
 *
 * <p>
 * Before #9885 two processes started by one create could leave the record with one stamp, and
 * before #9908 a delete could miss an instance stamped while it ran: an instance nothing on the
 * record points at runs on, and a delete, an abort or a wait never reach it. Those records are
 * simulated here with a direct write - a stamp taken off, a row deleted without its event, a second
 * instance of a process started beside the stamped one - and
 * {@code POST /services/bpm/bpm-processes/repair} finds the instances by the record key they were
 * started with.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentProcessStampRepairIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "stamprepair";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String LETTERS = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/letter/LetterController";
    private static final String LETTER_TABLE = "STAMPREPAIR_LETTER";
    private static final String REPAIR_URL = "/services/bpm/bpm-processes/repair";
    private static final List<String> PROCESSES = List.of("ApprovalFlow", "FilingFlow");
    private static final long TIMEOUT_SECONDS = 90;
    private static final long PROCESS_TIMEOUT_SECONDS = 60;

    private static final String INTENT_YAML = """
            name: stamprepair
            description: running instances are put back on their records

            entities:
              - name: Letter
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string, length: 200 }

            processes:
              - name: ApprovalFlow
                trigger: { onCreate: Letter }
                steps:
                  - { name: approve, kind: userTask, args: { assignee: manager, form: ApproveLetter } }
                  - { name: done,    kind: end }
              - name: FilingFlow
                trigger: { onCreate: Letter }
                steps:
                  - { name: fileIt, kind: userTask, args: { assignee: manager, form: ApproveLetter } }
                  - { name: done,   kind: end }

            forms:
              - { name: ApproveLetter, forEntity: Letter, fields: [subject] }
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
    void a_lost_stamp_is_put_back_and_an_instance_of_a_deleted_record_or_a_duplicate_is_cancelled() throws Exception {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int lostStamp = createLetter("O'Brien, a letter that lost a stamp");
        int deletedRow = createLetter("a letter deleted without its event");
        int duplicated = createLetter("a letter with a second filing");
        int untouched = createLetter("");
        int legacy = createLetter("a letter stamped before ProcessIds");
        List<Integer> letters = List.of(lostStamp, deletedRow, duplicated, untouched, legacy);
        await().atMost(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
               .pollInterval(250, TimeUnit.MILLISECONDS)
               .until(() -> letters.stream()
                                   .allMatch(letter -> runningInstancesOf(letter).size() == PROCESSES.size() && PROCESSES.stream()
                                                                                                                         .allMatch(
                                                                                                                                 process -> ProcessStamps.idFor(
                                                                                                                                         processIds(
                                                                                                                                                 letter),
                                                                                                                                         process) != null)));

        // The records an earlier release left behind.
        String approval = ProcessStamps.idFor(processIds(lostStamp), "ApprovalFlow");
        String lostFiling = ProcessStamps.idFor(processIds(lostStamp), "FilingFlow");
        executeUpdate("UPDATE \"" + LETTER_TABLE + "\" SET \"LETTER_PROCESS_IDS\" = ? WHERE \"LETTER_ID\" = ?",
                ProcessStamps.with(null, "ApprovalFlow", approval), lostStamp);
        executeUpdate("DELETE FROM \"" + LETTER_TABLE + "\" WHERE \"LETTER_ID\" = ?", null, deletedRow);
        String stampedFiling = ProcessStamps.idFor(processIds(duplicated), "FilingFlow");
        ProcessInstance stampedInstance = processEngine.getRuntimeService()
                                                       .createProcessInstanceQuery()
                                                       .processInstanceId(stampedFiling)
                                                       .singleResult();
        String duplicateFiling = processEngine.getRuntimeService()
                                              .startProcessInstanceByKeyAndTenantId("FilingFlow", processEngine.getRuntimeService()
                                                                                                               .getVariables(stampedFiling),
                                                      stampedInstance.getTenantId())
                                              .getId();
        assertEquals(PROCESSES.size() + 1, runningInstancesOf(duplicated).size());
        // a record of a release before ProcessIds: its single ProcessId reads as "every process handled"
        String legacyApproval = ProcessStamps.idFor(processIds(legacy), "ApprovalFlow");
        executeUpdate(
                "UPDATE \"" + LETTER_TABLE + "\" SET \"LETTER_PROCESS_IDS\" = NULL, \"LETTER_PROCESS_ID\" = ? WHERE \"LETTER_ID\" = ?",
                legacyApproval, legacy);

        List<Map<String, Object>> repaired = repair();

        assertEquals("STAMPED", outcomeOf(repaired, lostFiling), "the lost FilingFlow stamp: " + repaired);
        assertEquals(lostFiling, ProcessStamps.idFor(processIds(lostStamp), "FilingFlow"));
        assertEquals(approval, ProcessStamps.idFor(processIds(lostStamp), "ApprovalFlow"), "the stamp the record kept stays");
        assertEquals("CANCELLED", outcomeOf(repaired, duplicateFiling));
        assertEquals(stampedFiling, ProcessStamps.idFor(processIds(duplicated), "FilingFlow"), "the stamped instance stays stamped");
        assertEquals(PROCESSES.size(), runningInstancesOf(duplicated).size());
        assertEquals(List.of(), runningInstancesOf(deletedRow), "the instances of a record that is gone are cancelled");
        assertEquals(PROCESSES.size(), runningInstancesOf(untouched).size());
        for (String instance : runningInstancesOf(legacy)) {
            assertEquals("LEGACY", outcomeOf(repaired, instance), "a legacy record is left as it is: " + repaired);
        }
        assertNull(processIds(legacy), "stamping one process would start the other again");

        // A second repair finds nothing to do.
        List<Map<String, Object>> again = repair();
        for (int letter : List.of(lostStamp, duplicated, untouched)) {
            for (String instance : runningInstancesOf(letter)) {
                assertEquals("KEPT", outcomeOf(again, instance), "nothing left to repair: " + again);
            }
        }

        // The letter carries both instances again, so its delete ends both.
        deleteLetter(lostStamp);
        await().atMost(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
               .pollInterval(250, TimeUnit.MILLISECONDS)
               .until(() -> runningInstancesOf(lostStamp).isEmpty());
        assertNotEquals(List.of(), runningInstancesOf(untouched), "a delete ends only the deleted letter's flows");
    }

    private static String outcomeOf(List<Map<String, Object>> repaired, String processInstanceId) {
        return repaired.stream()
                       .filter(instance -> processInstanceId.equals(instance.get("processInstanceId")))
                       .map(instance -> String.valueOf(instance.get("outcome")))
                       .findFirst()
                       .orElse("not listed");
    }

    private List<Map<String, Object>> repair() {
        AtomicReference<List<Map<String, Object>>> repaired = new AtomicReference<>();
        restAssuredExecutor.execute(() -> repaired.set(given().when()
                                                              .post(REPAIR_URL)
                                                              .then()
                                                              .statusCode(200)
                                                              .extract()
                                                              .jsonPath()
                                                              .getList("$")));
        return repaired.get();
    }

    private void executeUpdate(String sql, String text, int letter) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            int index = 1;
            if (text != null) {
                statement.setString(index++, text);
            }
            statement.setInt(index, letter);
            assertEquals(1, statement.executeUpdate(), sql);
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

    private void deleteLetter(int letter) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(LETTERS + "/" + letter)
                                                 .then()
                                                 .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))));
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
