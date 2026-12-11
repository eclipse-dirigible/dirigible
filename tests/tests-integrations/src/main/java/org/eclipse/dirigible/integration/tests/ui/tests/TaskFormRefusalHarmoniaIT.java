/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.ui.tests;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;

import io.restassured.http.ContentType;

/**
 * #9111: a task form tells the person who pressed the button why the server refused the completion.
 * The record's {@code checks:} gate refuses the transition the completion drives, the Inbox answers
 * that as a 400 in the refusal body, and the form shows the body's sentence - "Submit failed:
 * Invoice needs at least one line before it can be approved" - not its own generic "The task could
 * not be submitted.".
 *
 * <p>
 * This needs a real browser: in 15.39.0 the endpoint answered the sentence as plain text while the
 * form had moved to reading the JSON body only, and every test that asked the endpoint alone stayed
 * green.
 */
class TaskFormRefusalHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    private static final String PROJECT = "taskformrefusalit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String INVOICES = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/invoice/InvoiceController";
    private static final String TASKS = "/services/inbox/tasks";
    private static final String FORM = "/services/web/" + PROJECT + "/gen/DecideInvoice/forms/DecideInvoice/index.html";
    private static final String REFUSAL = "Invoice needs at least one line before it can be approved";

    private static final String INTENT_YAML = """
            name: taskformrefusalit
            entities:
              - name: InvoiceStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Invoice
                checks:
                  - { kind: itemsMin, count: 1, status: 2, message: "Invoice needs at least one line before it can be approved" }
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 200 }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }

              - name: InvoiceItem
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: quantity, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }

            processes:
              - name: InvoiceApproval
                trigger: { onCreate: Invoice }
                steps:
                  - { name: review,   kind: userTask, args: { assignee: approver, form: DecideInvoice } }
                  - { name: activate, kind: serviceTask, args: { setRelationField: Status, value: 2, next: done } }
                  - { name: done,     kind: end }

            forms:
              - { name: DecideInvoice, forEntity: Invoice, fields: [note], actions: [approve] }

            permissions:
              - { role: Approver, description: Approver, can: [Invoice:read] }

            seeds:
              - name: invoice-statuses
                entity: InvoiceStatus
                rows:
                  - { id: 1, name: Draft }
                  - { id: 2, name: Approved }
            """;

    /** The form's Approve button, once the form has rendered. */
    private static final String APPROVE_BUTTON = "[...document.querySelectorAll('button')].find(b => b.innerText.trim() === 'Approve')";

    /**
     * The message the form shows. The default language renders from the labels baked into the page, so
     * there is no catalog to wait for.
     */
    private static final String MESSAGE = "return (window.Alpine && Alpine.$data(document.body).message) || null;";

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void a_task_form_shows_why_the_completion_was_refused() {
        generate();
        publish();
        int invoice = createInvoice();
        String task = taskFor(invoice);

        ide.openHomePage();

        assertEquals("Submit failed: " + REFUSAL, approve(task), "the form must show the sentence the completion was refused with");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(INVOICES + "/" + invoice)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(1)));
        assertEquals(task, taskFor(invoice), "the refused completion rolled back, so the task is still open");
    }

    /**
     * Opens the task form of the given task, presses its Approve button and returns what it reports.
     */
    private String approve(String task) {
        browser.openPath(FORM + "?taskId=" + task);
        // Selenide's driver is bound to this thread, so the condition is polled on it.
        await().pollInSameThread()
               .atMost(TIMEOUT)
               .until(() -> Selenide.executeJavaScript("return !!(window.Alpine && " + APPROVE_BUTTON + ");"));
        Selenide.executeJavaScript(APPROVE_BUTTON + ".click();");
        AtomicReference<String> message = new AtomicReference<>();
        await().pollInSameThread()
               .atMost(TIMEOUT)
               .until(() -> {
                   message.set(Selenide.executeJavaScript(MESSAGE));
                   return message.get() != null;
               });
        return message.get();
    }

    private int createInvoice() {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType(ContentType.JSON)
                                                        .body(Map.of("Note", "no lines"))
                                                        .when()
                                                        .post(INVOICES)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT.toSeconds());
        return id.get();
    }

    /** The review task of this invoice's instance, found by the business key the trigger stamped. */
    private String taskFor(int invoice) {
        String match = "find { it.processInstanceBusinessKey == '" + invoice + "' }.id";
        AtomicReference<String> task = new AtomicReference<>();
        restAssuredExecutor.execute(() -> task.set(given().when()
                                                          .get(TASKS + "?type=groups")
                                                          .then()
                                                          .statusCode(200)
                                                          .body(match, notNullValue())
                                                          .extract()
                                                          .path(match)),
                TIMEOUT.toSeconds());
        return task.get();
    }

    private void generate() {
        repository.createResource(PROJECT_PATH + "/app.intent", INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post(GENERATE_URL)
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

    private void publish() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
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
