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
 * A roll-up's status and a process setter work with a status entity keyed by {@code long}
 * (dirigible #9897). The foreign key is then a {@code Long}, and the generated code compared it
 * with the seed ids as {@code int}s, which never held: the roll-up never saw its own status, and
 * the setter never saw a settled row.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentRollupLongStatusKeyIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "rolluplongkey";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String INVOICES = API + "/invoice/InvoiceController";
    private static final String PAYMENTS = API + "/invoice/InvoicePaymentController";
    private static final String MEMBERS = API + "/member/MemberController";
    private static final String BOOKINGS = API + "/booking/BookingController";
    private static final String TASKS = "/services/inbox/tasks";
    private static final long TIMEOUT_SECONDS = 90;
    /** The roll-up runs off the payment's topics, and the review task appears once the trigger ran. */
    private static final long ASYNC_TIMEOUT_SECONDS = 60;
    private static final int DRAFT = 1;
    private static final int APPROVED = 2;
    private static final int PARTIAL = 3;
    private static final int PAID = 4;

    private static final String INTENT_YAML = """
            name: rolluplongkey
            description: a roll-up status over a long-keyed status entity

            entities:
              - name: InvoiceStatus
                kind: setting
                fields:
                  - { name: id,   type: long, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Invoice
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: approver, type: string, length: 100 }
                  - { name: total,    type: decimal, precision: 18, scale: 2 }
                  - { name: paid,     type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }

              - name: InvoicePayment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }

              # An aggregate guard's reject outcome files the row with a status of the same entity.
              - name: Member
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
              - name: Booking
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: days, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Member, kind: manyToOne, to: Member, required: true }
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
                checks:
                  - { kind: guard, aggregate: memberDays, minimum: 0, outcome: reject, setStatus: 3, message: No days left }
              - name: MemberDays
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: remaining, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Member, kind: manyToOne, to: Member, required: true }

            aggregates:
              - { name: memberDays, of: Booking, op: sum, sum: days, by: [Member], into: MemberDays, field: remaining }

            rollups:
              - { name: invoicePaid, entity: InvoicePayment, via: Invoice, field: paid, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 4, statusWhenPartial: 3 }

            processes:
              - name: InvoiceApproval
                trigger: { onCreate: Invoice }
                steps:
                  - { name: review,  kind: userTask, args: { assignee: approver, form: DecideInvoice } }
                  - { name: approve, kind: serviceTask, args: { setRelationField: Status, value: 2 } }
                  - { name: end,     kind: end }

            forms:
              - { name: DecideInvoice, forEntity: Invoice, fields: [approver], editable: [approver], actions: [approve] }

            seeds:
              - name: invoice-statuses
                entity: InvoiceStatus
                rows:
                  - { id: 1, name: Draft }
                  - { id: 2, name: Approved }
                  - { id: 3, name: "Partially paid, so far" }
                  - { id: 4, name: Paid }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_long_keyed_status_is_restored_at_a_zero_sum_and_kept_from_a_setter_while_settled() {
        writeIntent();
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        // Partial, then full: the second move is from the roll-up's own status, so the status it
        // displaced stays the Draft the first one found - not the partial status it set itself.
        int invoice = create(INVOICES, "{\"Total\":100}");
        awaitInvoice(invoice, DRAFT, null);
        int first = create(PAYMENTS, "{\"Invoice\":" + invoice + ",\"Amount\":40}");
        awaitInvoice(invoice, PARTIAL, DRAFT);
        int second = create(PAYMENTS, "{\"Invoice\":" + invoice + ",\"Amount\":60}");
        awaitInvoice(invoice, PAID, DRAFT);

        // The approval completes while the invoice is settled: Paid stays, Approved waits under it.
        complete(taskFor(invoice), "{\"action\":\"approve\",\"Approver\":\"Ann\"}");
        awaitInvoice(invoice, PAID, APPROVED);

        // The money goes: the roll-up lets go and restores what the flow reached.
        delete(PAYMENTS + "/" + first);
        awaitInvoice(invoice, PARTIAL, APPROVED);
        delete(PAYMENTS + "/" + second);
        awaitInvoice(invoice, APPROVED, null);

        // The reject outcome writes its seed into the long-keyed status, and a row within the guard keeps
        // its initial one.
        int member = create(MEMBERS, "{\"Name\":\"O'Brien, Ann\"}");
        int within = create(BOOKINGS, "{\"Member\":" + member + ",\"Days\":2}");
        int rejected = create(BOOKINGS, "{\"Member\":" + member + ",\"Days\":-5}");
        assertBookingStatus(within, DRAFT);
        assertBookingStatus(rejected, PARTIAL);
    }

    private void assertBookingStatus(int booking, int status) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(BOOKINGS + "/" + booking)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(status)),
                TIMEOUT_SECONDS);
    }

    private void awaitInvoice(int invoice, int status, Integer displaced) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(INVOICES + "/" + invoice)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(status))
                                                 .body("DisplacedStatus", displaced == null ? nullValue() : equalTo(displaced)),
                ASYNC_TIMEOUT_SECONDS);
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

    /** The review task of this invoice's instance, found by the business key the trigger stamped. */
    private String taskFor(int invoice) {
        AtomicReference<String> task = new AtomicReference<>();
        restAssuredExecutor.execute(() -> task.set(given().when()
                                                          .get(TASKS + "?type=groups")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .path("find { it.processInstanceBusinessKey == '" + invoice + "' }.id")),
                ASYNC_TIMEOUT_SECONDS);
        return task.get();
    }

    private void delete(String path) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(path)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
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
