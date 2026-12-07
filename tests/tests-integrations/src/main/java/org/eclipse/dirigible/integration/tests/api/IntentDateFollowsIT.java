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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.path.json.JsonPath;

/**
 * A date that follows another date plus a number of days is filled by the server only where it
 * arrives empty - dirigible #9210.
 *
 * <p>
 * {@code follows: addDays(issuedOn, Customer.dueDays)} on an invoice's due date: a create that
 * leaves the due date out gets the issue date plus the customer's days, a create that sends one
 * keeps it, and a create without a customer (or a customer without days) leaves the field empty. An
 * update that leaves the due date out keeps the date the row holds - a user's own included - and
 * computes one only for a row that holds none. The days may also be a field of the record itself.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentDateFollowsIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "datefollows";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String CUSTOMERS = API + "/customer/CustomerController";
    private static final String INVOICES = API + "/invoice/InvoiceController";
    private static final String REMINDERS = API + "/reminder/ReminderController";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: datefollows
            description: a due date follows the issue date plus the customer's days until someone sets it

            entities:
              - name: Customer
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: name,    type: string, length: 60 }
                  - { name: dueDays, type: integer }
              - name: Invoice
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: issuedOn, type: date }
                  - { name: due,      type: date, follows: "addDays(issuedOn, Customer.dueDays)" }
                  - { name: note,     type: string, length: 60 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
              - name: Reminder
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: sentOn,    type: date }
                  - { name: graceDays, type: integer }
                  - { name: nextOn,    type: date, follows: "addDays(sentOn, graceDays)" }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_create_without_the_date_gets_the_followed_one_and_a_sent_date_is_kept() {
        deployProject();
        int net30 = create(CUSTOMERS, "{\"Name\":\"Net thirty\",\"DueDays\":30}");
        int noTerms = create(CUSTOMERS, "{\"Name\":\"No terms\"}");

        // Left out: the issue date plus the customer's days, across a month end.
        int followed = create(INVOICES, "{\"Customer\":" + net30 + ",\"IssuedOn\":\"2026-03-10\"}");
        assertDate(INVOICES + "/" + followed, "Due", "2026-04-09");
        // Sent: kept, whatever the formula says.
        int own = create(INVOICES, "{\"Customer\":" + net30 + ",\"IssuedOn\":\"2026-03-10\",\"Due\":\"2026-03-15\"}");
        assertDate(INVOICES + "/" + own, "Due", "2026-03-15");
        // A missing input - no customer, a customer without days, no issue date - leaves it empty.
        assertDate(INVOICES + "/" + create(INVOICES, "{\"IssuedOn\":\"2026-03-10\"}"), "Due", null);
        assertDate(INVOICES + "/" + create(INVOICES, "{\"Customer\":" + noTerms + ",\"IssuedOn\":\"2026-03-10\"}"), "Due", null);
        int undated = create(INVOICES, "{\"Customer\":" + net30 + "}");
        assertDate(INVOICES + "/" + undated, "Due", null);

        // An update that leaves the date out keeps what the row holds: the followed date does not move
        // behind the caller's back, and a user's own date is not replaced.
        update(INVOICES + "/" + followed, "{\"Id\":" + followed + ",\"Customer\":" + net30 + ",\"IssuedOn\":\"2026-05-01\"}");
        assertDate(INVOICES + "/" + followed, "Due", "2026-04-09");
        update(INVOICES + "/" + own, "{\"Id\":" + own + ",\"Customer\":" + net30 + ",\"IssuedOn\":\"2026-05-01\"}");
        assertDate(INVOICES + "/" + own, "Due", "2026-03-15");
        // A row that holds none gets one as soon as its inputs are known.
        update(INVOICES + "/" + undated, "{\"Id\":" + undated + ",\"Customer\":" + net30 + ",\"IssuedOn\":\"2026-12-20\"}");
        assertDate(INVOICES + "/" + undated, "Due", "2027-01-19");
        // A date the update sends is stored.
        update(INVOICES + "/" + undated,
                "{\"Id\":" + undated + ",\"Customer\":" + net30 + ",\"IssuedOn\":\"2026-12-20\",\"Due\":\"2026-12-31\"}");
        assertDate(INVOICES + "/" + undated, "Due", "2026-12-31");
    }

    @Test
    void the_days_may_be_a_field_of_the_record_itself() {
        deployProject();
        int reminder = create(REMINDERS, "{\"SentOn\":\"2028-02-25\",\"GraceDays\":7}");
        assertDate(REMINDERS + "/" + reminder, "NextOn", "2028-03-03");
        assertDate(REMINDERS + "/" + create(REMINDERS, "{\"SentOn\":\"2028-02-25\"}"), "NextOn", null);
        int own = create(REMINDERS, "{\"SentOn\":\"2028-02-25\",\"GraceDays\":7,\"NextOn\":\"2028-02-26\"}");
        assertDate(REMINDERS + "/" + own, "NextOn", "2028-02-26");
    }

    private int create(String url, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(url)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void update(String url, String body) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .put(url)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    /** Asserts the calendar day a record holds for a date property, or that it holds none. */
    private void assertDate(String url, String property, String expected) {
        restAssuredExecutor.execute(() -> {
            String body = given().when()
                                 .get(url)
                                 .then()
                                 .statusCode(200)
                                 .extract()
                                 .asString();
            Object value = JsonPath.from(body)
                                   .get(property);
            String day = value == null ? null
                    : String.valueOf(value)
                            .substring(0, 10);
            assertEquals(expected, day, url + " " + property + " in " + body);
        }, TIMEOUT_SECONDS);
    }

    private void deployProject() {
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
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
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
