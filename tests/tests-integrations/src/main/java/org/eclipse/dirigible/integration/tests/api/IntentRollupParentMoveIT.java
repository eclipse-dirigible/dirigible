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
 * A parent that holds money in a status its roll-up leaves alone takes the roll-up's status as soon
 * as an authored move puts it in a status the roll-up may displace (dirigible #9896) - not at the
 * next payment, which may never come. The move is a transition, or a workflow step that sets the
 * status. A move out of the roll-up's own status is the author's and stays.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentRollupParentMoveIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "rollupparentmove";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String EVENTS = "/services/java/" + PROJECT + "/gen/events/" + PROJECT;
    private static final String TASKS = "/services/inbox/tasks";
    private static final long TIMEOUT_SECONDS = 90;
    /** The roll-up runs off the topics, after the commit. */
    private static final long ROLLUP_TIMEOUT_SECONDS = 30;
    private static final int PARTIALLY_PAID = 1;
    private static final int PAID = 2;
    private static final int DRAFT = 3;
    private static final int ISSUED = 4;
    private static final int VOIDED = 5;
    private static final int SHIPPED = 6;
    private static final int DISPUTED = 7;

    private static final String INTENT_YAML = """
            name: rollupparentmove
            description: a parent move into a status the roll-up may displace takes the roll-up's status
            entities:
              - name: InvoiceStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              # The issue's example: a Draft keeps its status under money, Issue lets the roll-up in.
              - name: Invoice
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal, precision: 18, scale: 2 }
                  - { name: paid,  type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 3 }
                lifecycle:
                  edges:
                    - { from: 3, to: [4, 5] }
                    - { from: 4, to: [1, 2, 5] }
                    - { from: 1, to: [2, 5] }
                    - { from: 2, to: [1, 5, 7] }
                    - { from: 7, to: [2, 5] }
              - name: Payment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, required: true }

              # The same lifecycle, moved by an approval step rather than a transition.
              - name: Bill
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: approver, type: string, length: 100 }
                  - { name: total,    type: decimal, precision: 18, scale: 2 }
                  - { name: paid,     type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 3 }
                lifecycle:
                  edges:
                    - { from: 3, to: [4, 5] }
                    - { from: 4, to: [1, 2, 5] }
                    - { from: 1, to: [2, 5] }
                    - { from: 2, to: [1, 5] }
              - name: BillPayment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, required: true }

              # No lifecycle: the voided status is kept by name, and a reopen hands the order back.
              - name: Order
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal, precision: 18, scale: 2 }
                  - { name: paid,  type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 3 }
              - name: Order_Payment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Order, kind: manyToOne, to: Order, required: true }

            rollups:
              - { name: invoicePaid, entity: Payment, via: Invoice, field: paid, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 1 }
              - { name: billPaid, entity: BillPayment, via: Bill, field: paid, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 1 }
              - { name: orderPaid, entity: Order_Payment, via: Order, field: paid, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 1, statusKeeps: [5] }

            processes:
              - name: BillApproval
                trigger: { onCreate: Bill }
                steps:
                  - { name: review, kind: userTask, args: { assignee: approver, form: DecideBill } }
                  - { name: issue,  kind: serviceTask, args: { setRelationField: Status, value: 4 } }
                  - { name: end,    kind: end }

            forms:
              - { name: DecideBill, forEntity: Bill, fields: [approver], editable: [approver], actions: [approve] }

            transitions:
              - { name: IssueInvoice, forEntity: Invoice, from: [3], setStatus: 4 }
              - { name: DisputeInvoice, forEntity: Invoice, from: [2], setStatus: 7 }
              - { name: VoidOrder, forEntity: Order, from: [1, 2, 3], setStatus: 5 }
              - { name: ReopenOrder, forEntity: Order, from: [5], setStatus: 3 }
              - { name: ShipOrder, forEntity: Order, from: [2], setStatus: 6 }

            seeds:
              - name: invoice-statuses
                entity: InvoiceStatus
                rows:
                  - { id: 1, name: "Partially paid, not yet settled" }
                  - { id: 2, name: Paid }
                  - { id: 3, name: Draft }
                  - { id: 4, name: Issued }
                  - { id: 5, name: Voided }
                  - { id: 6, name: Shipped }
                  - { id: 7, name: Disputed }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_parent_moved_out_of_a_kept_status_takes_the_roll_up_status_at_once() {
        writeIntent();
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        // The issue's steps: a prepaid Draft stays Draft, and is Paid as soon as it is Issued.
        String invoices = "invoice/InvoiceController";
        int invoice = create(invoices, "{\"Total\":100}");
        awaitParent(invoices, invoice, null, DRAFT, null);
        create("payment/PaymentController", "{\"Amount\":100,\"Invoice\":" + invoice + "}");
        awaitParent(invoices, invoice, 100.0f, DRAFT, null);
        run("IssueInvoiceTransition", invoice);
        awaitParent(invoices, invoice, 100.0f, PAID, ISSUED);

        // Under the lifecycle a move OUT of the roll-up's own status is the author's too: the disputed
        // invoice stays disputed, although the lifecycle leads an edge from Disputed back into Paid.
        run("DisputeInvoiceTransition", invoice);
        awaitParent(invoices, invoice, 100.0f, DISPUTED, ISSUED);
        assertStays(invoices, invoice, DISPUTED);

        // A workflow step that sets the status is a move too.
        String bills = "bill/BillController";
        int bill = create(bills, "{\"Total\":100}");
        create("billpayment/BillPaymentController", "{\"Amount\":40,\"Bill\":" + bill + "}");
        awaitParent(bills, bill, 40.0f, DRAFT, null);
        complete(taskFor(bill), "{\"action\":\"approve\",\"Approver\":\"Ann\"}");
        awaitParent(bills, bill, 40.0f, PARTIALLY_PAID, ISSUED);

        // A voided order keeps its status while payments move, and takes the roll-up's when reopened.
        String orders = "order/OrderController";
        String orderPayments = "order_payment/Order_PaymentController";
        int order = create(orders, "{\"Total\":100}");
        create(orderPayments, "{\"Amount\":30,\"Order\":" + order + "}");
        awaitParent(orders, order, 30.0f, PARTIALLY_PAID, DRAFT);
        run("VoidOrderTransition", order);
        awaitParent(orders, order, 30.0f, VOIDED, DRAFT);
        create(orderPayments, "{\"Amount\":70,\"Order\":" + order + "}");
        awaitParent(orders, order, 100.0f, VOIDED, DRAFT);
        run("ReopenOrderTransition", order);
        awaitParent(orders, order, 100.0f, PAID, DRAFT);

        // A move out of the roll-up's own status is the author's: the shipped order is not paid again,
        // although the roll-up may take Shipped over when its money moves.
        run("ShipOrderTransition", order);
        awaitParent(orders, order, 100.0f, SHIPPED, DRAFT);
        assertStays(orders, order, SHIPPED);
    }

    /** Long enough for a take-over the move should not have caused to land, polled until then. */
    private void assertStays(String parents, int parent, int status) {
        long until = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(5);
        while (System.currentTimeMillis() < until) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .get(API + "/" + parents + "/" + parent)
                                                     .then()
                                                     .statusCode(200)
                                                     .body("Status", equalTo(status)));
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(250));
        }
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

    /** The review task of this bill's instance, found by the business key the trigger stamped. */
    private String taskFor(int bill) {
        AtomicReference<String> task = new AtomicReference<>();
        restAssuredExecutor.execute(() -> task.set(given().when()
                                                          .get(TASKS + "?type=groups")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .path("find { it.processInstanceBusinessKey == '" + bill + "' }.id")),
                TIMEOUT_SECONDS);
        return task.get();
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

    private void awaitParent(String parents, int parent, Float paid, int status, Integer displaced) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/" + parents + "/" + parent)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Paid", equalTo(paid))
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
