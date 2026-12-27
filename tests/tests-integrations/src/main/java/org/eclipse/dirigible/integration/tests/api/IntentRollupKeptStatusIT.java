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

/**
 * A roll-up's {@code status:} displaces only the statuses it may (dirigible #9883): a voided
 * invoice stays voided when one of its payments is deleted, and when a payment is handled after the
 * void, while the paid amount keeps following the payments. Two ways to say which statuses those
 * are: {@code statusKeeps:} on the roll-up, and a {@code lifecycle:} on the parent that declares no
 * edge from the voided status into the roll-up's own.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentRollupKeptStatusIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "rollupkeeps";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String EVENTS = "/services/java/" + PROJECT + "/gen/events/" + PROJECT;
    private static final long TIMEOUT_SECONDS = 90;
    /** The roll-up runs off the child's topics, after the commit. */
    private static final long ROLLUP_TIMEOUT_SECONDS = 30;
    private static final int PARTIALLY_PAID = 1;
    private static final int DRAFT = 3;
    private static final int VOIDED = 5;

    private static final String INTENT_YAML = """
            name: rollupkeeps
            description: a roll-up status displaces only what it may
            entities:
              - name: InvoiceStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              # No lifecycle: the roll-up names the status it leaves alone.
              - name: Invoice
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal, precision: 18, scale: 2 }
                  - { name: paid,  type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 3 }
              - name: Payment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, required: true }

              # A lifecycle: the roll-up moves the status only along an edge into its own statuses.
              - name: Bill
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal, precision: 18, scale: 2 }
                  - { name: paid,  type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 3 }
                lifecycle:
                  edges:
                    - { from: 3, to: [1, 2, 5] }
                    - { from: 1, to: [2, 5] }
                    - { from: 2, to: [5] }
              - name: BillPayment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, required: true }

            rollups:
              - { name: invoicePaid, entity: Payment, via: Invoice, field: paid, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 1, statusKeeps: [5] }
              - { name: billPaid, entity: BillPayment, via: Bill, field: paid, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 1 }

            transitions:
              - { name: VoidInvoice, forEntity: Invoice, from: [1, 2, 3], setStatus: 5 }
              - { name: VoidBill, forEntity: Bill, from: [1, 2, 3], setStatus: 5 }

            seeds:
              - name: invoice-statuses
                entity: InvoiceStatus
                rows:
                  - { id: 1, name: "Partially paid" }
                  - { id: 2, name: Paid }
                  - { id: 3, name: Draft }
                  - { id: 5, name: Voided }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_voided_document_stays_voided_while_its_paid_amount_follows_the_payments() {
        writeIntent();
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        assertVoidStays("invoice/InvoiceController", "payment/PaymentController", "Invoice", "VoidInvoiceTransition");
        assertVoidStays("bill/BillController", "billpayment/BillPaymentController", "Bill", "VoidBillTransition");
    }

    private void assertVoidStays(String parents, String children, String parentProperty, String voidTransition) {
        int parent = create(API + "/" + parents, "{\"Total\":100}");
        awaitParent(parents, parent, null, DRAFT);
        int first = create(API + "/" + children, "{\"Amount\":20,\"" + parentProperty + "\":" + parent + "}");
        int second = create(API + "/" + children, "{\"Amount\":30,\"" + parentProperty + "\":" + parent + "}");
        awaitParent(parents, parent, 50.0f, PARTIALLY_PAID);

        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + parent + "}")
                                                 .when()
                                                 .post(EVENTS + "/" + voidTransition + "/run")
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
        awaitParent(parents, parent, 50.0f, VOIDED);

        delete(API + "/" + children + "/" + first);
        awaitParent(parents, parent, 30.0f, VOIDED);

        // A payment event handled after the void moves the amount, not the status.
        int third = create(API + "/" + children, "{\"Amount\":10,\"" + parentProperty + "\":" + parent + "}");
        awaitParent(parents, parent, 40.0f, VOIDED);

        // Back at zero the roll-up restores only a status it set itself, and the void is not one.
        delete(API + "/" + children + "/" + second);
        delete(API + "/" + children + "/" + third);
        awaitParent(parents, parent, 0.0f, VOIDED);
    }

    private void delete(String path) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(path)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200)),
                TIMEOUT_SECONDS);
    }

    private void awaitParent(String parents, int parent, Float paid, int status) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/" + parents + "/" + parent)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Paid", equalTo(paid))
                                                 .body("Status", equalTo(status)),
                ROLLUP_TIMEOUT_SECONDS);
    }

    private int create(String controller, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(controller)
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
