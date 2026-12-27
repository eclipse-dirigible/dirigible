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
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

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

import io.restassured.response.Response;

/**
 * The master's lock and the closed period are judged under the lock of the row they read (dirigible
 * #9884). Each write below meets its rule while another transaction holds that row: the write
 * starts, the other transaction moves the row into the locking status and commits, and the write -
 * which read the row before the move - must still be refused with 409 and store nothing. Unfixed,
 * the line was added to, changed in or removed from the approved document, and the entry booked
 * into the closed period.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentWriteUnderLockIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "writelock";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String INVOICES = API + "/invoice/InvoiceController";
    private static final String LINES = API + "/invoice/InvoiceLineController";
    private static final String PERIODS = API + "/fiscalperiod/FiscalPeriodController";
    private static final String ENTRIES = API + "/entry/EntryController";
    private static final long TIMEOUT_SECONDS = 90;
    /**
     * How long the write is given to read the row it is judged by before the other transaction moves
     * it. A slower write only reads the moved row and is refused anyway, so this can make the test pass
     * on a broken platform, never fail on a working one.
     */
    private static final long READ_MILLIS = 2000;
    private static final int APPROVED = 4;
    private static final int CLOSED = 2;

    private static final String INTENT_YAML = """
            name: writelock
            description: the master's lock and the closed period judged under the lock of the row they read

            entities:
              - name: InvoiceStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Invoice
                immutableWhen: "Status == APPROVED"
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 40 }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
              - name: InvoiceLine
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }

              - name: PeriodStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: FiscalPeriod
                period: { start: startDate, end: endDate, closedWhen: "Status == CLOSED" }
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: startDate, type: date, required: true }
                  - { name: endDate,   type: date, required: true }
                relations:
                  - { name: Status, kind: manyToOne, to: PeriodStatus, function: EntityStatus, init: 1 }
              - name: Entry
                immutableInPeriod: { period: FiscalPeriod, date: bookedOn }
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: bookedOn, type: date }
                  - { name: amount,   type: decimal, precision: 18, scale: 2 }

            seeds:
              - name: invoice-statuses
                entity: InvoiceStatus
                rows:
                  - { id: 1, name: DRAFT }
                  - { id: 4, name: APPROVED }
              - name: period-statuses
                entity: PeriodStatus
                rows:
                  - { id: 1, name: OPEN }
                  - { id: 2, name: CLOSED }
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
    void a_write_judged_before_its_master_or_period_was_locked_is_refused() {
        deploy();

        // Each case runs whatever the others answered, so a broken platform shows all four.
        assertAll(this::aLineIsNotAddedToADocumentApprovedMeanwhile, this::aLineIsNotChangedInADocumentApprovedMeanwhile,
                this::aLineIsNotRemovedFromADocumentApprovedMeanwhile, this::nothingIsBookedIntoAPeriodClosedMeanwhile);
    }

    private void aLineIsNotAddedToADocumentApprovedMeanwhile() throws Exception {
        int invoice = create(INVOICES, "{\"Name\":\"O'Neil, create\"}");
        assertRefusedAfter(approve(invoice), () -> send("POST", LINES, line(invoice, 10)));
        assertEquals(0, count("SELECT COUNT(*) FROM \"WRITELOCK_INVOICE_LINE\" WHERE \"INVOICE_LINE_INVOICE\" = " + invoice),
                "no line was added to the approved invoice");
    }

    private void aLineIsNotChangedInADocumentApprovedMeanwhile() throws Exception {
        int invoice = create(INVOICES, "{\"Name\":\"update\"}");
        int changed = create(LINES, line(invoice, 10));
        assertRefusedAfter(approve(invoice),
                () -> send("PUT", LINES + "/" + changed, "{\"Id\":" + changed + ",\"Amount\":99,\"Invoice\":" + invoice + "}"));
        assertEquals(10, count("SELECT \"INVOICE_LINE_AMOUNT\" FROM \"WRITELOCK_INVOICE_LINE\" WHERE \"INVOICE_LINE_ID\" = " + changed),
                "the approved invoice's line kept its amount");
    }

    private void aLineIsNotRemovedFromADocumentApprovedMeanwhile() throws Exception {
        int invoice = create(INVOICES, "{\"Name\":\"delete\"}");
        int removed = create(LINES, line(invoice, 10));
        assertRefusedAfter(approve(invoice), () -> send("DELETE", LINES + "/" + removed, null));
        assertEquals(1, count("SELECT COUNT(*) FROM \"WRITELOCK_INVOICE_LINE\" WHERE \"INVOICE_LINE_ID\" = " + removed),
                "the approved invoice kept its line");
    }

    private void nothingIsBookedIntoAPeriodClosedMeanwhile() throws Exception {
        int march = create(PERIODS, "{\"StartDate\":\"2026-03-01\",\"EndDate\":\"2026-03-31\"}");
        assertRefusedAfter(new Move("FISCAL_PERIOD", march, "\"FISCAL_PERIOD_STATUS\" = " + CLOSED),
                () -> send("POST", ENTRIES, "{\"BookedOn\":\"2026-03-15\",\"Amount\":5}"));
        assertEquals(0, count("SELECT COUNT(*) FROM \"WRITELOCK_ENTRY\""), "nothing was booked into the closed period");
    }

    private static Move approve(int invoice) {
        return new Move("INVOICE", invoice, "\"INVOICE_STATUS\" = " + APPROVED);
    }

    private static String line(int invoice, int amount) {
        return "{\"Amount\":" + amount + ",\"Invoice\":" + invoice + "}";
    }

    /** A row moved into its locking status, by its table's name without the project's prefix. */
    private record Move(String table, int id, String assignment) {
    }

    /**
     * Holds the row, lets the write read it, moves it and commits: the write must then be refused.
     */
    private void assertRefusedAfter(Move move, Supplier<Response> write) throws Exception {
        CompletableFuture<Response> answer;
        try (Connection other = dataSourcesManager.getDefaultDataSource()
                                                  .getConnection()) {
            other.setAutoCommit(false);
            try {
                try (PreparedStatement lock = other.prepareStatement(
                        "SELECT * FROM \"WRITELOCK_" + move.table() + "\" WHERE \"" + move.table() + "_ID\" = ? FOR UPDATE")) {
                    lock.setInt(1, move.id());
                    lock.executeQuery()
                        .close();
                }
                answer = CompletableFuture.supplyAsync(write);
                TimeUnit.MILLISECONDS.sleep(READ_MILLIS);
                try (Statement statement = other.createStatement()) {
                    statement.executeUpdate("UPDATE \"WRITELOCK_" + move.table() + "\" SET " + move.assignment() + " WHERE \""
                            + move.table() + "_ID\" = " + move.id());
                }
                other.commit();
            } finally {
                other.rollback();
                other.setAutoCommit(true);
            }
        }
        Response response = answer.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(409, response.statusCode(), "the write answered " + response.statusCode() + " " + response.asString());
    }

    private Response send(String method, String path, String body) {
        return restAssuredExecutor.executeWithResult(() -> {
            var request = given().contentType("application/json");
            if (body != null) {
                request = request.body(body);
            }
            return request.when()
                          .request(method, path);
        });
    }

    private int count(String sql) {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getInt(1);
        } catch (SQLException e) {
            throw new IllegalStateException(sql, e);
        }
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

    private void deploy() {
        String path = PROJECT_PATH + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        }
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT
                                                         + "&path=app.intent")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
        // Warm: a first call to a controller is slow, and a write slower than READ_MILLIS never meets the
        // lock.
        for (String controller : new String[] {INVOICES, LINES, PERIODS, ENTRIES}) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .get(controller)
                                                     .then()
                                                     .statusCode(200));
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
