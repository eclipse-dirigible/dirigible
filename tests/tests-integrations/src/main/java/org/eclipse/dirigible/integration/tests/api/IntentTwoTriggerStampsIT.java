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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
 * Two processes started by one event both keep their stamp on the record (dirigible #9885).
 *
 * <p>
 * The trigger of each process read {@code ProcessIds}, added its own entry and wrote the whole
 * column back. The two listeners of one create event run at the same time, so both read the empty
 * column and the later write replaced the earlier one: the record pointed at one instance only, and
 * everything that finds its instance by the stamp - the cancel on delete first of all - missed the
 * other, which ran on with its task for a record that was gone.
 *
 * <p>
 * The instances of a letter are found here by the locators they were started with, never by the
 * stamp, so an instance whose stamp was lost is counted too.
 *
 * <p>
 * The same holds for two starts of ONE process that both passed its at-most-once guard: the second
 * writer finds the first one's running instance under the lock and cancels its own, where replacing
 * the stamp would orphan the first.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentTwoTriggerStampsIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "twostamps";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String LETTERS = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/letter/LetterController";
    private static final String LETTER_TABLE = "TWOSTAMPS_LETTER";
    private static final String RESTART_URL = "/services/bpm/bpm-processes/restart";
    private static final List<String> PROCESSES = List.of("ApprovalFlow", "FilingFlow");
    private static final int LETTER_COUNT = 30;
    private static final long TIMEOUT_SECONDS = 90;
    private static final long PROCESS_TIMEOUT_SECONDS = 60;

    private static final String INTENT_YAML = """
            name: twostamps
            description: two processes on one event keep both their stamps

            entities:
              - name: LetterStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Letter
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string, length: 200 }
                  - { name: filed,   type: string, length: 10 }
                relations:
                  - { name: Status, kind: manyToOne, to: LetterStatus, function: EntityStatus, init: 1 }

            processes:
              - name: ApprovalFlow
                trigger: { onCreate: Letter }
                steps:
                  - { name: approve,  kind: userTask,    args: { assignee: manager, form: ApproveLetter } }
                  - { name: approved, kind: serviceTask, args: { setRelationField: Status, value: 2 } }
                  - { name: done,     kind: end }
              - name: FilingFlow
                trigger: { onCreate: Letter }
                steps:
                  - { name: fileIt, kind: userTask,    args: { assignee: manager, form: ApproveLetter } }
                  - { name: filed,  kind: serviceTask, args: { setField: filed, value: "yes" } }
                  - { name: done,   kind: end }

            forms:
              - { name: ApproveLetter, forEntity: Letter, fields: [subject] }

            seeds:
              - name: letter-statuses
                entity: LetterStatus
                rows:
                  - { id: 1, name: Draft }
                  - { id: 2, name: Approved }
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
    void every_record_keeps_the_stamps_of_both_processes_its_create_started_and_a_delete_ends_both() throws Exception {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        List<Integer> letters = new ArrayList<>();
        for (int i = 0; i < LETTER_COUNT; i++) {
            letters.add(createLetter("O'Brien, letter " + i));
        }

        // Every create started both flows; wait for all of them before reading a stamp, so a stamp that
        // is still missing below was lost, not late.
        await().atMost(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
               .pollInterval(250, TimeUnit.MILLISECONDS)
               .until(() -> letters.stream()
                                   .allMatch(letter -> runningInstancesOf(letter).size() == PROCESSES.size()));
        Map<Integer, String> missing = new LinkedHashMap<>();
        try {
            await().atMost(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                   .pollInterval(250, TimeUnit.MILLISECONDS)
                   .until(() -> {
                       missing.clear();
                       for (int letter : letters) {
                           String stamps = processIds(letter);
                           if (PROCESSES.stream()
                                        .anyMatch(process -> ProcessStamps.idFor(stamps, process) == null)) {
                               missing.put(letter, stamps);
                           }
                       }
                       return missing.isEmpty();
                   });
        } catch (org.awaitility.core.ConditionTimeoutException e) {
            throw new AssertionError(missing.size() + " of " + LETTER_COUNT + " letters do not carry both stamps: " + missing, e);
        }

        // Each stamp names one of the letter's own running instances.
        int deleted = letters.get(0);
        String stamps = processIds(deleted);
        List<String> running = runningInstancesOf(deleted);
        for (String process : PROCESSES) {
            String stamped = ProcessStamps.idFor(stamps, process);
            assertTrue(running.contains(stamped), process + " stamp [" + stamped + "] is not a running instance of the letter " + running);
        }

        deleteLetter(deleted);
        await().atMost(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
               .pollInterval(250, TimeUnit.MILLISECONDS)
               .until(() -> runningInstancesOf(deleted).isEmpty());
        assertEquals(PROCESSES.size(), runningInstancesOf(letters.get(1)).size(), "a delete ends only the deleted letter's flows");

        // Two starts of the SAME process that both passed the at-most-once guard before either wrote -
        // two operators restarting a cancelled flow at once. The row is held, so both start before
        // either stamps; the second writer then finds the first one's running instance and gives way.
        int restarted = letters.get(1);
        processEngine.getRuntimeService()
                     .deleteProcessInstance(ProcessStamps.idFor(processIds(restarted), "ApprovalFlow"), "cancelled by an operator");
        try (Connection held = dataSourcesManager.getDefaultDataSource()
                                                 .getConnection()) {
            held.setAutoCommit(false);
            try (PreparedStatement lock =
                    held.prepareStatement("SELECT \"LETTER_ID\" FROM \"" + LETTER_TABLE + "\" WHERE \"LETTER_ID\" = ? FOR UPDATE")) {
                lock.setInt(1, restarted);
                try (ResultSet row = lock.executeQuery()) {
                    assertTrue(row.next(), "the letter row to hold must exist");
                }
            }
            CompletableFuture<Integer> first = CompletableFuture.supplyAsync(() -> restart(restarted));
            CompletableFuture<Integer> second = CompletableFuture.supplyAsync(() -> restart(restarted));
            await().atMost(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                   .pollInterval(100, TimeUnit.MILLISECONDS)
                   .until(() -> runningInstancesOf(restarted).size() == PROCESSES.size() + 1);
            held.commit();
            assertEquals(200, first.get(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertEquals(200, second.get(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
        await().atMost(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
               .pollInterval(250, TimeUnit.MILLISECONDS)
               .until(() -> runningInstancesOf(restarted).size() == PROCESSES.size());
        String kept = ProcessStamps.idFor(processIds(restarted), "ApprovalFlow");
        assertTrue(runningInstancesOf(restarted).contains(kept), "the ApprovalFlow stamp [" + kept + "] names the instance left running");
    }

    private int restart(int letter) {
        return restAssuredExecutor.executeWithResult(() -> given().when()
                                                                  .post(RESTART_URL + "?process=ApprovalFlow&id=" + letter))
                                  .statusCode();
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
