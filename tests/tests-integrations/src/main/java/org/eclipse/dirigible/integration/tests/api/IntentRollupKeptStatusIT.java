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
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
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
 *
 * <p>
 * A void that commits while a payment event recomputes the document stays too (#9893): the roll-up
 * reads its parent under the parent's row lock, so it either sees the void or the void waits for
 * it.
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
    private static final String RECEIPTS = API + "/receipt/ReceiptController";
    private static final String RECEIPT_PAYMENTS = API + "/receiptpayment/ReceiptPaymentController";
    private static final String RECEIPT_TABLE = PROJECT.toUpperCase() + "_RECEIPT";
    /**
     * How long the roll-up is given to read the held receipt before the void commits. A slower roll-up
     * only reads the voided row and keeps it, so this can make the test pass on a broken platform,
     * never fail on a working one.
     */
    private static final long READ_MILLIS = 3000;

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

              # The capacity is measured, not enforced: an edit of a payment that keeps its receipt takes no
              # lock on the receipt, so the test can hold the receipt while the edit commits and its
              # roll-up runs.
              - name: Receipt
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal, precision: 18, scale: 2 }
                  - { name: paid,  type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 3 }
              - name: ReceiptPayment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Receipt, kind: manyToOne, to: Receipt, required: true }

            rollups:
              - { name: invoicePaid, entity: Payment, via: Invoice, field: paid, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 1, statusKeeps: [5] }
              - { name: billPaid, entity: BillPayment, via: Bill, field: paid, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 1 }
              - { name: receiptPaid, entity: ReceiptPayment, via: Receipt, field: paid, op: sum, of: amount,
                  capacity: total, enforce: false, status: Status, statusWhenFull: 2, statusWhenPartial: 1,
                  statusKeeps: [5] }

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

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Test
    void a_voided_document_stays_voided_while_its_paid_amount_follows_the_payments() {
        writeIntent();
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        assertVoidStays("invoice/InvoiceController", "payment/PaymentController", "Invoice", "VoidInvoiceTransition");
        assertVoidStays("bill/BillController", "billpayment/BillPaymentController", "Bill", "VoidBillTransition");
    }

    @Test
    void a_void_that_commits_while_a_payment_event_recomputes_the_receipt_stays() throws Exception {
        writeIntent();
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        // Warm: the first event of a handler is slow, and a roll-up slower than READ_MILLIS never meets
        // the held row.
        int warm = create(RECEIPTS, "{\"Total\":100}");
        int warmPayment = create(RECEIPT_PAYMENTS, "{\"Amount\":10,\"Receipt\":" + warm + "}");
        awaitParent("receipt/ReceiptController", warm, 10.0f, PARTIALLY_PAID);
        update(RECEIPT_PAYMENTS + "/" + warmPayment, "{\"Amount\":30,\"Receipt\":" + warm + "}");
        awaitParent("receipt/ReceiptController", warm, 30.0f, PARTIALLY_PAID);

        int receipt = create(RECEIPTS, "{\"Total\":100}");
        int payment = create(RECEIPT_PAYMENTS, "{\"Amount\":20,\"Receipt\":" + receipt + "}");
        awaitParent("receipt/ReceiptController", receipt, 20.0f, PARTIALLY_PAID);
        try (Connection other = dataSourcesManager.getDefaultDataSource()
                                                  .getConnection()) {
            other.setAutoCommit(false);
            try {
                try (PreparedStatement lock =
                        other.prepareStatement("SELECT * FROM \"" + RECEIPT_TABLE + "\" WHERE \"RECEIPT_ID\" = ? FOR UPDATE")) {
                    lock.setInt(1, receipt);
                    lock.executeQuery()
                        .close();
                }
                // The payment grows to the whole total - an edit that keeps its receipt, so its write
                // takes no lock on the held row - and its roll-up, which would move the receipt to
                // Paid, runs while the void below has not committed yet.
                update(RECEIPT_PAYMENTS + "/" + payment, "{\"Amount\":100,\"Receipt\":" + receipt + "}");
                TimeUnit.MILLISECONDS.sleep(READ_MILLIS);
                try (Statement statement = other.createStatement()) {
                    statement.executeUpdate(
                            "UPDATE \"" + RECEIPT_TABLE + "\" SET \"RECEIPT_STATUS\" = " + VOIDED + " WHERE \"RECEIPT_ID\" = " + receipt);
                }
                other.commit();
            } finally {
                other.rollback();
                other.setAutoCommit(true);
            }
        }
        awaitParent("receipt/ReceiptController", receipt, 100.0f, VOIDED);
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

    private void update(String path, String body) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .put(path)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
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
