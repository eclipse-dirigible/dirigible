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
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.restassured.path.json.JsonPath;
import io.restassured.response.ValidatableResponse;
import io.restassured.specification.RequestSpecification;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A warning a create-from button asks (issue #9050): a {@code severity: warn} check gated on the
 * status a {@code generates:} action writes is asked on the click. "Generate Invoice" on a month
 * that has not ended is answered 428 with the warning and creates nothing; the same request naming
 * the warning's code in {@code X-Confirm-Warnings} creates the invoice and flips the month; a month
 * that has ended is never asked; a save of the month is never asked either; and a gated check NOT
 * marked warn keeps refusing whatever the request confirms.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentGeneratesConfirmableWarningIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "genwarn";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String MONTHS = API + "/projectmonth/ProjectMonthController";
    private static final String INVOICES = API + "/invoice/InvoiceController";
    private static final String GENERATE = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/GenerateInvoiceGenerate/run";
    private static final String CONFIRM = "X-Confirm-Warnings";
    private static final String NOT_ENDED = "ProjectMonth_runningMonth";
    private static final String NOT_ENDED_MESSAGE = "This month has not ended yet - invoice it anyway?";
    private static final String NO_HOURS_MESSAGE = "A month with no hours cannot be invoiced";
    private static final long TIMEOUT_SECONDS = 90;

    private static final int OPEN = 1;
    private static final int INVOICED = 2;

    private static final String INTENT_YAML = """
            name: genwarn
            description: a create-from asking a confirmable warning before it runs

            entities:
              - name: MonthStatus
                function: Setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }

              - name: ProjectMonth
                checks:
                  - { id: runningMonth, kind: compare, field: periodEnd, op: lt, value: CURRENT_DATE, status: INVOICED, severity: warn,
                      message: "This month has not ended yet - invoice it anyway?" }
                  - { kind: compare, field: hours, op: gt, value: 0, status: INVOICED,
                      message: "A month with no hours cannot be invoiced" }
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: name,      type: string, length: 40 }
                  - { name: periodEnd, type: date }
                  - { name: hours,     type: decimal }
                relations:
                  - { name: Status, kind: manyToOne, to: MonthStatus, function: EntityStatus, init: 1 }

              - name: Invoice
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 40 }
                relations:
                  - { name: Month, kind: manyToOne, to: ProjectMonth }

            generates:
              - name: generate-invoice
                from: ProjectMonth
                to: Invoice
                label: Generate Invoice
                map: { Month: id, note: name }
                sourceStatus: INVOICED

            seeds:
              - name: month-statuses
                entity: MonthStatus
                rows:
                  - { id: 1, name: OPEN }
                  - { id: 2, name: INVOICED }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_running_month_is_invoiced_only_once_the_click_is_confirmed() {
        deploy();

        // The warning is the button's question, never a save's: the month is created and edited unasked.
        int running = create("{\"Name\":\"running\",\"PeriodEnd\":\"2099-12-31\",\"Hours\":8}");
        int ended = create("{\"Name\":\"ended\",\"PeriodEnd\":\"2020-01-31\",\"Hours\":8}");
        int empty = create("{\"Name\":\"empty\",\"PeriodEnd\":\"2099-12-31\",\"Hours\":0}");

        // Unconfirmed: 428 naming the warning, nothing created, the month left where it stood.
        run(running, null, 428).body("errorType", equalTo("ConfirmationRequired"))
                               .body("warnings[0].code", equalTo(NOT_ENDED))
                               .body("warnings[0].message", equalTo(NOT_ENDED_MESSAGE));
        assertEquals(0, countInvoices(), "an unconfirmed create-from must create nothing");
        assertEquals(OPEN, statusOf(running));

        // A confirmation of another code is no confirmation - the check's position included (#9126):
        // a check with an id has one code.
        run(running, "ProjectMonth_compare_hours_gt", 428);
        assertEquals(0, countInvoices());

        // Confirmed: the invoice is created and the month flipped.
        assertEquals(running, monthOf(run(running, NOT_ENDED, 200)));
        assertEquals(1, countInvoices());
        assertEquals(INVOICED, statusOf(running));

        // A month that has ended raises nothing to confirm.
        assertEquals(ended, monthOf(run(ended, null, 200)));
        assertEquals(2, countInvoices());
        assertEquals(INVOICED, statusOf(ended));

        // The gated check NOT marked warn keeps refusing, whatever the request confirms.
        run(empty, NOT_ENDED, 400).body(containsString(NO_HOURS_MESSAGE));
        assertEquals(2, countInvoices());
        assertEquals(OPEN, statusOf(empty));
    }

    /** The run answers its document as text/plain, so the body is parsed rather than matched. */
    private static int monthOf(ValidatableResponse created) {
        return JsonPath.from(created.extract()
                                    .asString())
                       .getInt("Month");
    }

    private ValidatableResponse run(int month, String confirm, int status) {
        AtomicReference<ValidatableResponse> response = new AtomicReference<>();
        restAssuredExecutor.execute(() -> {
            RequestSpecification request = given().contentType("application/json");
            response.set((confirm == null ? request : request.header(CONFIRM, confirm)).body("{\"id\":" + month + "}")
                                                                                       .when()
                                                                                       .post(GENERATE)
                                                                                       .then()
                                                                                       .statusCode(status));
        }, TIMEOUT_SECONDS);
        return response.get();
    }

    private void deploy() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private int create(String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(MONTHS)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private int statusOf(int month) {
        AtomicInteger status = new AtomicInteger();
        restAssuredExecutor.execute(() -> status.set(given().when()
                                                            .get(MONTHS + "/" + month)
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .path("Status")));
        return status.get();
    }

    private int countInvoices() {
        AtomicInteger count = new AtomicInteger();
        restAssuredExecutor.execute(() -> count.set(given().when()
                                                           .get(INVOICES + "/count")
                                                           .then()
                                                           .statusCode(200)
                                                           .extract()
                                                           .jsonPath()
                                                           .getInt("count")));
        return count.get();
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
