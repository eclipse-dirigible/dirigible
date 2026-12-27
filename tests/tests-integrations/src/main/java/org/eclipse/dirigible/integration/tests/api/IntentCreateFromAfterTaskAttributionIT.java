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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * What an event-driven create-from makes after a user completed a task names that user (#9889).
 *
 * <p>
 * The step after the task writes the status for the user who completed it, but publishes the
 * {@code -transitioned} event once its transaction commits - after the step, and the user bound for
 * it, are gone. The event carried no user, so the receipt the create-from made was
 * {@code CreatedBy: guest}. One approval is walked down three chains: straight into a create-from,
 * through a posting whose entry a create-from is made of, and through a roll-up that starts another
 * process, whose own step fires the last one. The letter is filed by somebody else, so the user who
 * started the process cannot be mistaken for the one who completed the task.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentCreateFromAfterTaskAttributionIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "aftertask";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String FOLDERS = API + "/folder/FolderController";
    private static final String LETTERS = API + "/letter/LetterController";
    private static final String RECEIPTS = API + "/receipt/ReceiptController";
    private static final String ENTRIES = API + "/entry/EntryController";
    private static final String ENTRY_MEMOS = API + "/entrymemo/EntryMemoController";
    private static final String FOLDER_MEMOS = API + "/foldermemo/FolderMemoController";
    private static final String TASKS = "/services/inbox/tasks";
    private static final long TIMEOUT_SECONDS = 90;
    /** The steps run on the job executor, the handlers off the topics - all after a commit. */
    private static final long ASYNC_TIMEOUT_SECONDS = 60;

    /** Completes the approval. */
    private static final String ADMIN = "admin";
    /** Files the letter, and so starts its process. */
    private static final String CLERK = "after-task-it-clerk";
    private static final String PASSWORD = "after-task-it-password";

    private static final int APPROVED = 2;

    private static final String INTENT_YAML = """
            name: aftertask
            description: what an approval creates down the line names the user who approved

            entities:
              - name: LetterStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Folder
                audit: true
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: title,    type: string, length: 50 }
                  - { name: approved, type: integer, readOnly: true }
                relations:
                  - { name: Status, kind: manyToOne, to: LetterStatus, function: EntityStatus, init: 1 }

              - name: Letter
                audit: true
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string, length: 50 }
                  - { name: amount,  type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Folder, kind: manyToOne, to: Folder }
                  - { name: Status, kind: manyToOne, to: LetterStatus, function: EntityStatus, init: 1 }

              - name: Receipt
                audit: true
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string, length: 50 }
                relations:
                  - { name: Letter, kind: manyToOne, to: Letter }

              - name: Entry
                audit: true
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Letter, kind: manyToOne, to: Letter }

              - name: EntryLine
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Entry, kind: manyToOne, to: Entry, composition: true, required: true }

              - name: EntryMemo
                audit: true
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Entry, kind: manyToOne, to: Entry }

              - name: FolderMemo
                audit: true
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Folder, kind: manyToOne, to: Folder }

            processes:
              - name: ApprovalFlow
                trigger: { onCreate: Letter }
                steps:
                  - { name: approve,  kind: userTask, args: { assignee: manager, form: ApproveLetter } }
                  - { name: approved, kind: serviceTask, args: { setRelationField: Status, value: 2 } }
                  - { name: done,     kind: end }
              - name: FolderFlow
                trigger: { onUpdate: Folder, when: "approved == 1" }
                steps:
                  - { name: close, kind: serviceTask, args: { setRelationField: Status, value: 2 } }
                  - { name: done,  kind: end }

            forms:
              - { name: ApproveLetter, forEntity: Letter, fields: [subject], actions: [approve] }

            rollups:
              - name: folderApproved
                entity: Letter
                via: Folder
                field: approved
                op: count
                where:
                  - { field: Status, op: eq, value: 2 }

            postings:
              - name: letterPosting
                event: { onTransition: Letter, when: "Status == 2" }
                creates: Entry
                backReference: Letter
                items:
                  - { amount: "Amount" }

            generates:
              - name: letterReceipt
                from: Letter
                to: Receipt
                event: { onTransition: Letter, when: "Status == 2" }
                map: { subject: subject, Letter: id }
              - name: entryMemo
                from: Entry
                to: EntryMemo
                event: { onCreate: Entry }
                map: { Entry: id }
              - name: folderMemo
                from: Folder
                to: FolderMemo
                event: { onTransition: Folder, when: "Status == 2" }
                map: { Folder: id }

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
    private SecurityUtil securityUtil;

    @Test
    void what_an_approval_creates_names_the_user_who_completed_the_task() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
        securityUtil.ensureUserInDefaultTenant(CLERK, PASSWORD, PROJECT + ".Letter.LetterFullAccess");

        int folder = create(FOLDERS, "{\"Title\":\"Inbound\"}", ADMIN, ADMIN);
        int letter = create(LETTERS, "{\"Subject\":\"Offer\",\"Amount\":10,\"Folder\":" + folder + "}", CLERK, PASSWORD);
        complete(taskFor(letter), "{\"action\":\"approve\"}");

        restAssuredExecutor.execute(() -> given().when()
                                                 .get(LETTERS + "/" + letter)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("CreatedBy", equalTo(CLERK))
                                                 .body("Status", equalTo(APPROVED))
                                                 .body("UpdatedBy", equalTo(ADMIN)),
                ASYNC_TIMEOUT_SECONDS);
        assertCreatedByApprover(RECEIPTS, "Letter", letter);

        int entry = assertCreatedByApprover(ENTRIES, "Letter", letter);
        assertCreatedByApprover(ENTRY_MEMOS, "Entry", entry);

        assertCreatedByApprover(FOLDER_MEMOS, "Folder", folder);
    }

    /** The single row made of the source, once it is there. */
    private int assertCreatedByApprover(String controller, String reference, int source) {
        String ofSource = "findAll { it." + reference + " == " + source + " }";
        AtomicInteger id = new AtomicInteger();
        AtomicReference<String> createdBy = new AtomicReference<>();
        restAssuredExecutor.execute(() -> {
            var body = given().when()
                              .get(controller)
                              .then()
                              .statusCode(200)
                              .body(ofSource, hasSize(1))
                              .extract()
                              .jsonPath();
            id.set(body.getInt(ofSource + "[0].Id"));
            createdBy.set(body.getString(ofSource + "[0].CreatedBy"));
        }, ASYNC_TIMEOUT_SECONDS);
        assertEquals(ADMIN, createdBy.get(), controller + " made of " + reference + " " + source + " names who approved the letter");
        return id.get();
    }

    private String taskFor(int request) {
        AtomicReference<String> task = new AtomicReference<>();
        restAssuredExecutor.execute(() -> task.set(given().when()
                                                          .get(TASKS + "?type=groups")
                                                          .then()
                                                          .statusCode(200)
                                                          .body("find { it.processInstanceBusinessKey == '" + request + "' }",
                                                                  notNullValue())
                                                          .extract()
                                                          .path("find { it.processInstanceBusinessKey == '" + request + "' }.id")),
                ASYNC_TIMEOUT_SECONDS);
        return task.get();
    }

    private void complete(String task, String data) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"action\":\"COMPLETE\",\"data\":" + data + "}")
                                                 .when()
                                                 .post(TASKS + "/" + task)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    private int create(String controller, String body, String user, String password) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                user, password, TIMEOUT_SECONDS);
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
