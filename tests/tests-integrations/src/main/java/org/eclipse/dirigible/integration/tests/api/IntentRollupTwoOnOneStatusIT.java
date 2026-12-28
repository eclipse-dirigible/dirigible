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
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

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
 * Two status roll-ups on one status relation of a parent - payments and credit notes on an
 * invoice's status - decide it together (dirigible #9978). They share the parent's one
 * displaced-status column, and each used to take the other's status over and record it as the one
 * to restore, so the status was whichever handler ran last. The status is now decided from the
 * parent row: a full band before a partial one, then the roll-up declared first, and the authored
 * status back when none is in its band. Two roll-ups may share a seed, a displaced column written
 * before the change that names a roll-up's own status is cleared rather than restored (#9985).
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentRollupTwoOnOneStatusIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "rolluptwoononestatus";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String EVENTS = "/services/java/" + PROJECT + "/gen/events/" + PROJECT;
    private static final String INVOICES = "invoice/InvoiceController";
    private static final String PAYMENTS = "payment/PaymentController";
    private static final String CREDIT_NOTES = "credit_note/Credit_NoteController";
    private static final String BILLS = "bill/BillController";
    private static final String BILL_PAYMENTS = "billpayment/BillPaymentController";
    private static final String BILL_CREDITS = "bill_credit/Bill_CreditController";
    private static final String INVOICE_TABLE = PROJECT.toUpperCase() + "_INVOICE";
    private static final long TIMEOUT_SECONDS = 90;
    /** The roll-ups run off the topics, after the commit. */
    private static final long ROLLUP_TIMEOUT_SECONDS = 30;
    private static final int PARTIALLY_PAID = 1;
    private static final int PAID = 2;
    private static final int DRAFT = 3;
    private static final int VOIDED = 5;
    private static final int PARTIALLY_CREDITED = 6;
    private static final int CREDITED = 7;

    private static final String INTENT_YAML = """
            name: rolluptwoononestatus
            description: payments and credit notes move one invoice status
            entities:
              - name: InvoiceStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              # Measured, not enforced: payments and credit notes together may exceed the total.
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

              # Settled (2) by a full payment or by a full credit: a seed both roll-ups set.
              - name: Bill
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: total,    type: decimal, precision: 18, scale: 2 }
                  - { name: paid,     type: decimal, precision: 18, scale: 2 }
                  - { name: credited, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 3 }
              - name: BillPayment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, required: true }
              - name: Bill_Credit
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, required: true }

            rollups:
              - { name: invoicePaid, entity: Payment, via: Invoice, field: paid, op: sum, of: amount,
                  capacity: total, enforce: false, status: Status, statusWhenFull: 2, statusWhenPartial: 1,
                  statusKeeps: [5] }
              - { name: invoiceCredited, entity: Credit_Note, via: Invoice, field: credited, op: sum, of: amount,
                  capacity: total, enforce: false, status: Status, statusWhenFull: 7, statusWhenPartial: 6,
                  statusKeeps: [5] }
              - { name: billPaid, entity: BillPayment, via: Bill, field: paid, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 1 }
              - { name: billCredited, entity: Bill_Credit, via: Bill, field: credited, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 6 }

            transitions:
              - { name: VoidInvoice, forEntity: Invoice, from: [1, 2, 3, 6, 7], setStatus: 5 }
              - { name: ReopenInvoice, forEntity: Invoice, from: [5], setStatus: 3 }

            seeds:
              - name: invoice-statuses
                entity: InvoiceStatus
                rows:
                  - { id: 1, name: "Partially paid, not yet settled" }
                  - { id: 2, name: Paid }
                  - { id: 3, name: Draft }
                  - { id: 5, name: Voided }
                  - { id: 6, name: "Partially credited, customer's claim" }
                  - { id: 7, name: Credited }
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
    void two_status_roll_ups_on_one_status_decide_it_together() throws Exception {
        writeIntent();
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        // A credit note does not take the paid invoice over, nor record Paid as the status to restore.
        int invoice = create(INVOICES, "{\"Total\":100}");
        int payment = create(PAYMENTS, "{\"Amount\":100,\"Invoice\":" + invoice + "}");
        awaitRow(INVOICES, invoice, 100.0f, null, PAID, DRAFT);
        int creditNote = create(CREDIT_NOTES, "{\"Amount\":30,\"Invoice\":" + invoice + "}");
        awaitRow(INVOICES, invoice, 100.0f, 30.0f, PAID, DRAFT);
        assertStays(INVOICES, invoice, PAID, DRAFT);

        // The payment gone, the credit notes take the invoice in the same recompute - their money did not
        // move, so no event of theirs would have.
        delete(PAYMENTS + "/" + payment);
        awaitRow(INVOICES, invoice, 0.0f, 30.0f, PARTIALLY_CREDITED, DRAFT);

        // Both partial: the payments, declared first.
        create(PAYMENTS, "{\"Amount\":50,\"Invoice\":" + invoice + "}");
        awaitRow(INVOICES, invoice, 50.0f, 30.0f, PARTIALLY_PAID, DRAFT);

        // A full credit goes before a partial payment.
        update(CREDIT_NOTES + "/" + creditNote, "{\"Amount\":100,\"Invoice\":" + invoice + "}");
        awaitRow(INVOICES, invoice, 50.0f, 100.0f, CREDITED, DRAFT);

        // Voided: both roll-ups leave it alone while their money moves, and a reopen hands it back to the
        // status the sums decide.
        run("VoidInvoiceTransition", invoice);
        awaitRow(INVOICES, invoice, 50.0f, 100.0f, VOIDED, DRAFT);
        create(PAYMENTS, "{\"Amount\":10,\"Invoice\":" + invoice + "}");
        awaitRow(INVOICES, invoice, 60.0f, 100.0f, VOIDED, DRAFT);
        run("ReopenInvoiceTransition", invoice);
        awaitRow(INVOICES, invoice, 60.0f, 100.0f, CREDITED, DRAFT);

        // A seed both roll-ups set stays while either sum puts the bill there.
        int bill = create(BILLS, "{\"Total\":100}");
        int billPayment = create(BILL_PAYMENTS, "{\"Amount\":100,\"Bill\":" + bill + "}");
        awaitRow(BILLS, bill, 100.0f, null, PAID, DRAFT);
        int billCredit = create(BILL_CREDITS, "{\"Amount\":100,\"Bill\":" + bill + "}");
        awaitRow(BILLS, bill, 100.0f, 100.0f, PAID, DRAFT);
        delete(BILL_PAYMENTS + "/" + billPayment);
        awaitRow(BILLS, bill, 0.0f, 100.0f, PAID, DRAFT);
        assertStays(BILLS, bill, PAID, DRAFT);
        delete(BILL_CREDITS + "/" + billCredit);
        awaitRow(BILLS, bill, 0.0f, 0.0f, DRAFT, null);

        // Written before #9978: the credit notes took a paid invoice over and recorded Paid as the status
        // to restore. Cleared at the next recompute, never restored with nothing paid (#9985).
        int written = create(INVOICES, "{\"Total\":100}");
        int writtenCredit = create(CREDIT_NOTES, "{\"Amount\":30,\"Invoice\":" + written + "}");
        awaitRow(INVOICES, written, null, 30.0f, PARTIALLY_CREDITED, DRAFT);
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement()) {
            statement.executeUpdate(
                    "UPDATE \"" + INVOICE_TABLE + "\" SET \"INVOICE_DISPLACED_STATUS\" = " + PAID + " WHERE \"INVOICE_ID\" = " + written);
        }
        delete(CREDIT_NOTES + "/" + writtenCredit);
        awaitRow(INVOICES, written, null, 0.0f, PARTIALLY_CREDITED, null);
    }

    /** Long enough for a move that should not happen to land, polled until then. */
    private void assertStays(String parents, int parent, int status, int displaced) {
        long until = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(5);
        while (System.currentTimeMillis() < until) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .get(API + "/" + parents + "/" + parent)
                                                     .then()
                                                     .statusCode(200)
                                                     .body("Status", equalTo(status))
                                                     .body("DisplacedStatus", equalTo(displaced)));
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(250));
        }
    }

    private void awaitRow(String parents, int parent, Float paid, Float credited, int status, Integer displaced) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/" + parents + "/" + parent)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Paid", paid == null ? nullValue() : equalTo(paid))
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

    private void update(String path, String body) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .put(API + "/" + path)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    private void delete(String path) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(API + "/" + path)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200)),
                TIMEOUT_SECONDS);
    }

    private void run(String transition, int id) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + id + "}")
                                                 .when()
                                                 .post(EVENTS + "/" + transition + "/run")
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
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
