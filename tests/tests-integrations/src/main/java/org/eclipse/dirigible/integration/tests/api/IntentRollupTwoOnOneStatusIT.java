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
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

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
 * Two status roll-ups on one status relation of a parent - payments and credit notes on an
 * invoice's status - leave each other's statuses alone (dirigible #9978). They share the parent's
 * one displaced-status column, and each used to take the other's status over and record it as
 * displaced, so the status was whichever handler ran last. The roll-up that holds the status keeps
 * it, and when it hands the status back the other one takes the parent over at once.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentRollupTwoOnOneStatusIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "rolluptwoononestatus";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String INVOICES = "invoice/InvoiceController";
    private static final String PAYMENTS = "payment/PaymentController";
    private static final String CREDIT_NOTES = "credit_note/Credit_NoteController";
    private static final long TIMEOUT_SECONDS = 90;
    /** The roll-ups run off the topics, after the commit. */
    private static final long ROLLUP_TIMEOUT_SECONDS = 30;
    private static final int PAID = 2;
    private static final int DRAFT = 3;
    private static final int PARTIALLY_CREDITED = 6;

    private static final String INTENT_YAML = """
            name: rolluptwoononestatus
            description: payments and credit notes move one invoice status
            entities:
              - name: InvoiceStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Invoice
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: total,    type: decimal, precision: 18, scale: 2 }
                  - { name: paid,     type: decimal, precision: 18, scale: 2 }
                  - { name: credited, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 3 }
              - name: Payment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, required: true }
              - name: Credit_Note
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, required: true }

            rollups:
              - { name: invoicePaid, entity: Payment, via: Invoice, field: paid, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 1 }
              - { name: invoiceCredited, entity: Credit_Note, via: Invoice, field: credited, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 7, statusWhenPartial: 6 }

            seeds:
              - name: invoice-statuses
                entity: InvoiceStatus
                rows:
                  - { id: 1, name: "Partially paid, not yet settled" }
                  - { id: 2, name: Paid }
                  - { id: 3, name: Draft }
                  - { id: 6, name: "Partially credited, customer's claim" }
                  - { id: 7, name: Credited }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void two_status_roll_ups_on_one_status_leave_each_others_statuses_alone() {
        writeIntent();
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int invoice = create(INVOICES, "{\"Total\":100}");
        int payment = create(PAYMENTS, "{\"Amount\":100,\"Invoice\":" + invoice + "}");
        awaitInvoice(invoice, 100.0f, null, PAID, DRAFT);

        // A credit note does not take the paid invoice over, nor record Paid as the status it displaced.
        create(CREDIT_NOTES, "{\"Amount\":30,\"Invoice\":" + invoice + "}");
        awaitInvoice(invoice, 100.0f, 30.0f, PAID, DRAFT);
        assertStays(invoice, PAID, DRAFT);

        // The payment gone, the payments' roll-up hands back the status Paid displaced, and the credit
        // notes' takes the invoice over at once - the credit notes did not move, so no event of theirs
        // would have.
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(API + "/" + PAYMENTS + "/" + payment)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200)),
                TIMEOUT_SECONDS);
        awaitInvoice(invoice, 0.0f, 30.0f, PARTIALLY_CREDITED, DRAFT);

        // And now the credit notes hold it: a payment does not take it over.
        create(PAYMENTS, "{\"Amount\":50,\"Invoice\":" + invoice + "}");
        awaitInvoice(invoice, 50.0f, 30.0f, PARTIALLY_CREDITED, DRAFT);
        assertStays(invoice, PARTIALLY_CREDITED, DRAFT);
    }

    /** Long enough for a take-over that should not happen to land, polled until then. */
    private void assertStays(int invoice, int status, int displaced) {
        long until = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(5);
        while (System.currentTimeMillis() < until) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .get(API + "/" + INVOICES + "/" + invoice)
                                                     .then()
                                                     .statusCode(200)
                                                     .body("Status", equalTo(status))
                                                     .body("DisplacedStatus", equalTo(displaced)));
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(250));
        }
    }

    private void awaitInvoice(int invoice, Float paid, Float credited, int status, Integer displaced) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/" + INVOICES + "/" + invoice)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Paid", equalTo(paid))
                                                 .body("Credited", credited == null ? nullValue() : equalTo(credited))
                                                 .body("Status", equalTo(status))
                                                 .body("DisplacedStatus", displaced == null ? nullValue() : equalTo(displaced)),
                ROLLUP_TIMEOUT_SECONDS);
    }

    private int create(String controller, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(API + "/" + controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void generateProject() {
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
