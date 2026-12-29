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
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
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
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A process step that moves a status reads the row under its lock, in one unit with the write
 * (dirigible #9963), so a payment's roll-up that settles the row meanwhile is never written over.
 *
 * <p>
 * A setter picks {@code Status} or the roll-up's {@code DisplacedStatus} (#7869) on the row it
 * reads: read without the lock, it chose {@code Status} on the unpaid row and wrote the approval
 * over Paid once the roll-up had committed. A claim moves the status only from the one its unclaim
 * leaves: read without the lock, it moved the row on from the unpaid status over Paid.
 *
 * <p>
 * The roll-up's write is made by the test, on a connection that holds the row while the step runs
 * into it - the write a payment's roll-up makes since #9893, under the same lock - so the step's
 * read always comes before it and its write after it.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentStepStatusLockIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "steplock";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String INVOICES = API + "/invoice/InvoiceController";
    private static final String BILLS = API + "/bill/BillController";
    private static final String TASKS = "/services/inbox/tasks";
    private static final long TIMEOUT_SECONDS = 90;
    /** The task appears once the create event has started the instance. */
    private static final long PROCESS_TIMEOUT_SECONDS = 60;
    /**
     * How long the step is given to read the held row before the roll-up's write commits. A slower step
     * only reads the paid row, so this can make the test pass on a broken platform, never fail on a
     * working one.
     */
    private static final long READ_MILLIS = 3000;
    private static final int DRAFT = 1;
    private static final int APPROVED = 2;
    private static final int PAID = 4;

    private static final String INTENT_YAML = """
            name: steplock
            description: a step's status lands where it belongs while a roll-up settles the row

            entities:
              - name: DocumentStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Invoice
                fields:
                  - { name: id,         type: integer, primaryKey: true, generated: true }
                  - { name: note,       type: string, length: 100 }
                  - { name: remindedAt, type: timestamp }
                  - { name: total,      type: decimal, precision: 18, scale: 2 }
                  - { name: paid,       type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: DocumentStatus, function: EntityStatus, init: 1 }

              - name: InvoicePayment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, required: true }

              - name: Reminder
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: invoice, kind: manyToOne, to: Invoice }

              - name: Bill
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal, precision: 18, scale: 2 }
                  - { name: paid,  type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: DocumentStatus, function: EntityStatus, init: 1 }

              - name: BillPayment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, required: true }

            rollups:
              - { name: invoicePaid, entity: InvoicePayment, via: Invoice, field: paid, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 4, statusWhenPartial: 3 }
              - { name: billPaid, entity: BillPayment, via: Bill, field: paid, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 4, statusWhenPartial: 3 }

            processes:
              # The review has no form: its completion writes nothing to the invoice, so the setter is
              # the first in the completion to touch the row. A set: map, so the status is one member of
              # the write (the single setRelationField is IntentWorkflowStatusIT's).
              - name: InvoiceApproval
                trigger: { onCreate: Invoice }
                steps:
                  - { name: review,  kind: userTask, args: { assignee: approver } }
                  - { name: approve, kind: serviceTask, args: { set: { Status: 2, note: approved } } }
                  - { name: end,     kind: end }

              # Not run: its one-hop setters of the roll-up's status are generated and compiled with the
              # rest, the single member and the set: map with a {now} member.
              - name: InvoiceReminder
                trigger: { onCreate: Reminder }
                steps:
                  - { name: approveInvoice, kind: serviceTask, args: { setRelationField: invoice.Status, value: 2 } }
                  - { name: noteInvoice,    kind: serviceTask,
                      args: { set: { invoice.Status: 2, invoice.note: reminded, invoice.remindedAt: "{now}" } } }
                  - { name: end,            kind: end }

              # A claim moves the bill from Draft to Approved, an unclaim back.
              - name: BillReview
                trigger: { onCreate: Bill }
                steps:
                  - { name: check, kind: userTask, args: { assignee: approver,
                      onClaim: { setRelationField: Status, value: 2 },
                      onUnclaim: { setRelationField: Status, value: 1 } } }
                  - { name: end,   kind: end }

            seeds:
              - name: document-statuses
                entity: DocumentStatus
                rows:
                  - { id: 1, name: Draft }
                  - { id: 2, name: Approved }
                  - { id: 3, name: "Partially paid" }
                  - { id: 4, name: Paid }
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
    void an_approval_whose_invoice_is_settled_while_it_runs_waits_in_the_displaced_status() throws Exception {
        writeIntent();
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int invoice = create(INVOICES);
        String task = taskFor("InvoiceApproval", invoice);
        assertEquals(DRAFT, status("INVOICE", invoice));

        // The approval runs into the held invoice while it is still a Draft, and the payment's roll-up
        // settles it meanwhile: Paid, keeping the Draft it displaced.
        settleWhile("INVOICE", invoice, () -> act(task, "COMPLETE"));

        // Paid stays the roll-up's, and the approval is what the invoice holds once the money goes.
        // Read without the lock, the setter wrote Approved over Paid and the Draft stayed displaced.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(INVOICES + "/" + invoice)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(PAID))
                                                 .body("DisplacedStatus", equalTo(APPROVED))
                                                 .body("Note", equalTo("approved")),
                PROCESS_TIMEOUT_SECONDS);
    }

    @Test
    void a_claim_whose_bill_is_settled_while_it_runs_leaves_the_paid_bill_alone() throws Exception {
        writeIntent();
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int bill = create(BILLS);
        String task = taskFor("BillReview", bill);
        assertEquals(DRAFT, status("BILL", bill));

        // The claim runs into the held bill while it is still a Draft, and the payment's roll-up settles
        // it meanwhile.
        settleWhile("BILL", bill, () -> act(task, "CLAIM"));

        // The claim moves a bill only from Draft, and the bill it reads is Paid. Read without the lock,
        // it moved the Draft it had read to Approved, over Paid.
        assertEquals(PAID, status("BILL", bill));
    }

    /**
     * Holds the row, runs the step into it, and commits the roll-up's write of a full payment while the
     * step waits: Paid, with the Draft it displaced.
     */
    private void settleWhile(String entity, int id, Runnable step) throws Exception {
        String table = PROJECT.toUpperCase() + "_" + entity;
        CompletableFuture<Void> running;
        try (Connection other = dataSourcesManager.getDefaultDataSource()
                                                  .getConnection()) {
            other.setAutoCommit(false);
            try {
                try (PreparedStatement lock =
                        other.prepareStatement("SELECT * FROM \"" + table + "\" WHERE \"" + entity + "_ID\" = ? FOR UPDATE")) {
                    lock.setInt(1, id);
                    lock.executeQuery()
                        .close();
                }
                running = CompletableFuture.runAsync(step);
                TimeUnit.MILLISECONDS.sleep(READ_MILLIS);
                try (Statement statement = other.createStatement()) {
                    statement.executeUpdate("UPDATE \"" + table + "\" SET \"" + entity + "_PAID\" = 100, \"" + entity + "_STATUS\" = "
                            + PAID + ", \"" + entity + "_DISPLACED_STATUS\" = " + DRAFT + " WHERE \"" + entity + "_ID\" = " + id);
                }
                other.commit();
            } finally {
                other.rollback();
                other.setAutoCommit(true);
            }
        }
        running.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private int status(String entity, int id) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                PreparedStatement read = connection.prepareStatement("SELECT \"" + entity + "_STATUS\" FROM \"" + PROJECT.toUpperCase()
                        + "_" + entity + "\" WHERE \"" + entity + "_ID\" = ?")) {
            read.setInt(1, id);
            try (ResultSet row = read.executeQuery()) {
                row.next();
                return row.getInt(1);
            }
        }
    }

    private void act(String task, String action) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"action\":\"" + action + "\",\"data\":{}}")
                                                 .when()
                                                 .post(TASKS + "/" + task)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    /**
     * The open task of the record's instance of the process - both processes number their records from
     * 1.
     */
    private String taskFor(String process, int id) {
        String path = "find { it.processInstanceBusinessKey == '" + id + "' && it.processDefinitionId.contains('" + process + "') }.id";
        AtomicReference<String> task = new AtomicReference<>();
        restAssuredExecutor.execute(() -> task.set(given().when()
                                                          .get(TASKS + "?type=groups")
                                                          .then()
                                                          .statusCode(200)
                                                          .body(path, notNullValue())
                                                          .extract()
                                                          .path(path)),
                PROCESS_TIMEOUT_SECONDS);
        return task.get();
    }

    private int create(String controller) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body("{\"Total\":100}")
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
