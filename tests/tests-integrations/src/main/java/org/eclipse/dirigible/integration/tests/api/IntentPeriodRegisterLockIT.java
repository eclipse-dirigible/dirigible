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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import java.util.function.Supplier;

import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.util.TestConditionsChecker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.response.Response;

/**
 * A write judged against a period register waits for a period that closes its date meanwhile -
 * created closed, moved over it, or of another model - and a register write waits for the judged
 * writes in flight (dirigible #9969).
 *
 * <p>
 * The write share-locked only the periods that covered its date when it looked: a period created
 * closed or moved over the date then had nothing to wait for, and a register of another model had
 * no row the writing model could name. The register is now held as a whole: a judged write takes
 * its lock shared, a write that can close a date takes it exclusively. Each race is made
 * deterministic from inside: the test holds the register's lock in a transaction of its own, as an
 * in-flight writer would.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentPeriodRegisterLockIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String JOURNAL = "rljournal";
    private static final String CASH = "rlcash";
    private static final String PERIODS = api(JOURNAL) + "/fiscalperiod/FiscalPeriodController";
    private static final String ENTRIES = api(JOURNAL) + "/entry/EntryController";
    private static final String ORDERS = api(CASH) + "/cashorder/CashOrderController";
    private static final String TRANSITIONS = "/services/java/" + JOURNAL + "/gen/events/" + JOURNAL + "/";
    private static final String REGISTER = JOURNAL + "/FiscalPeriod";
    private static final String PERIOD_TABLE = "RLJOURNAL_FISCAL_PERIOD";
    private static final int CLOSED = 2;
    private static final long TIMEOUT_SECONDS = 90;
    /** Long enough for the racing request to reach the lock it waits on. */
    private static final long READ_MILLIS = 2000;

    private static final String JOURNAL_YAML = """
            name: rljournal
            description: a period register held as a whole

            entities:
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

            transitions:
              - { name: ClosePeriod, forEntity: FiscalPeriod, from: [1], setStatus: 2, label: Close }

            seeds:
              - name: period-statuses
                entity: PeriodStatus
                rows:
                  - { id: 1, name: OPEN }
                  - { id: 2, name: CLOSED }
            """;

    private static final String CASH_YAML = """
            name: rlcash
            description: a record locked by another model's period register

            entities:
              - name: CashOrder
                immutableInPeriod: { period: FiscalPeriod, model: rljournal, date: date }
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Autowired
    private TestConditionsChecker testConditionsChecker;

    @Test
    void a_period_closing_a_date_and_a_write_judged_against_it_take_turns() throws Exception {
        deploy(JOURNAL, JOURNAL_YAML);
        deploy(CASH, CASH_YAML);
        // The first judged write makes the register's lock row - made here as well, so that on code that
        // never takes the lock the race, not a missing table, decides the outcome.
        create(ENTRIES, "{\"BookedOn\":\"2026-01-10\"}");
        // Warm both controllers, so the racing requests reach the lock well inside the hold.
        create(ORDERS, "{\"Date\":\"2026-01-11\"}");
        ensureLockRow();
        int june = create(PERIODS, "{\"StartDate\":\"2026-06-01\",\"EndDate\":\"2026-06-10\"}");
        int august = create(PERIODS, "{\"StartDate\":\"2026-08-01\",\"EndDate\":\"2026-08-31\"}");
        execute("UPDATE \"" + PERIOD_TABLE + "\" SET \"FISCAL_PERIOD_STATUS\" = " + CLOSED + " WHERE \"FISCAL_PERIOD_ID\" = " + june);

        // A period created closed over the date while the write runs.
        assertRefusedAfter("INSERT INTO \"" + PERIOD_TABLE
                + "\" (\"FISCAL_PERIOD_START_DATE\", \"FISCAL_PERIOD_END_DATE\", \"FISCAL_PERIOD_STATUS\") VALUES (DATE '2026-05-01', DATE '2026-05-31', "
                + CLOSED + ")", () -> post(ENTRIES, "{\"BookedOn\":\"2026-05-15\"}"));
        assertEquals(0, count("SELECT COUNT(*) FROM \"RLJOURNAL_ENTRY\" WHERE \"ENTRY_BOOKED_ON\" = DATE '2026-05-15'"));

        // A closed period whose end is moved over the date while the write runs.
        assertRefusedAfter(
                "UPDATE \"" + PERIOD_TABLE + "\" SET \"FISCAL_PERIOD_END_DATE\" = DATE '2026-06-30' WHERE \"FISCAL_PERIOD_ID\" = " + june,
                () -> post(ENTRIES, "{\"BookedOn\":\"2026-06-20\"}"));
        assertEquals(0, count("SELECT COUNT(*) FROM \"RLJOURNAL_ENTRY\" WHERE \"ENTRY_BOOKED_ON\" = DATE '2026-06-20'"));

        // Another model's register: it has no row the cash model can name.
        assertRefusedAfter("INSERT INTO \"" + PERIOD_TABLE
                + "\" (\"FISCAL_PERIOD_START_DATE\", \"FISCAL_PERIOD_END_DATE\", \"FISCAL_PERIOD_STATUS\") VALUES (DATE '2026-07-01', DATE '2026-07-31', "
                + CLOSED + ")", () -> post(ORDERS, "{\"Date\":\"2026-07-15\"}"));
        assertEquals(0, count("SELECT COUNT(*) FROM \"RLCASH_CASH_ORDER\" WHERE \"CASH_ORDER_DATE\" = DATE '2026-07-15'"));

        // A delete is judged by the controller alone, under the same lock.
        int november = create(ENTRIES, "{\"BookedOn\":\"2026-11-15\"}");
        assertRefusedAfter("INSERT INTO \"" + PERIOD_TABLE
                + "\" (\"FISCAL_PERIOD_START_DATE\", \"FISCAL_PERIOD_END_DATE\", \"FISCAL_PERIOD_STATUS\") VALUES (DATE '2026-11-01', DATE '2026-11-30', "
                + CLOSED + ")",
                () -> restAssuredExecutor.executeWithResult(() -> given().when()
                                                                         .delete(ENTRIES + "/" + november)));
        assertEquals(1, count("SELECT COUNT(*) FROM \"RLJOURNAL_ENTRY\" WHERE \"ENTRY_ID\" = " + november));

        // The other way round: while a judged write holds the register, a close and a new period wait.
        assertWaitsFor(() -> post(TRANSITIONS + "ClosePeriodTransition/run", "{\"id\":" + august + "}"));
        assertEquals(String.valueOf(CLOSED), String.valueOf(
                scalar("SELECT \"FISCAL_PERIOD_STATUS\" FROM \"" + PERIOD_TABLE + "\" WHERE \"FISCAL_PERIOD_ID\" = " + august)));
        assertWaitsFor(() -> post(PERIODS, "{\"StartDate\":\"2026-09-01\",\"EndDate\":\"2026-09-30\"}"));

        // An open date stays writable, from both models.
        assertEquals(200, post(ENTRIES, "{\"BookedOn\":\"2026-10-10\"}").statusCode());
        assertEquals(200, post(ORDERS, "{\"Date\":\"2026-10-11\"}").statusCode());
    }

    /**
     * Holds the register as a write that closes a date does, runs that write's statement, lets the
     * judged write reach the lock, and commits: the judged write must then read the close and be
     * refused.
     */
    private void assertRefusedAfter(String closingStatement, Supplier<Response> write) throws Exception {
        CompletableFuture<Response> answer;
        try (Connection other = dataSourcesManager.getDefaultDataSource()
                                                  .getConnection()) {
            other.setAutoCommit(false);
            try {
                holdRegister(other, true);
                try (Statement statement = other.createStatement()) {
                    statement.executeUpdate(closingStatement);
                }
                answer = CompletableFuture.supplyAsync(write);
                TimeUnit.MILLISECONDS.sleep(READ_MILLIS);
                assertFalse(answer.isDone(), "the judged write waits for the register: " + (answer.isDone() ? answer.get()
                                                                                                                    .asString()
                        : ""));
                other.commit();
            } finally {
                other.rollback();
                other.setAutoCommit(true);
            }
        }
        Response response = answer.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertTrue(response.statusCode() == 400 || response.statusCode() == 409,
                "the write answered " + response.statusCode() + " " + response.asString());
        assertTrue(response.asString()
                           .contains("PeriodClosed"),
                "refused for the closed period: " + response.asString());
    }

    /** Holds the register as a judged write does: the register write must wait until it commits. */
    private void assertWaitsFor(Supplier<Response> registerWrite) throws Exception {
        CompletableFuture<Response> answer;
        try (Connection other = dataSourcesManager.getDefaultDataSource()
                                                  .getConnection()) {
            other.setAutoCommit(false);
            try {
                holdRegister(other, false);
                answer = CompletableFuture.supplyAsync(registerWrite);
                TimeUnit.MILLISECONDS.sleep(READ_MILLIS);
                assertFalse(answer.isDone(), "the register write waits for the judged write: " + (answer.isDone() ? answer.get()
                                                                                                                          .asString()
                        : ""));
                other.commit();
            } finally {
                other.rollback();
                other.setAutoCommit(true);
            }
        }
        Response response = answer.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(200, response.statusCode(), response.asString());
    }

    private void ensureLockRow() throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS \"DIRIGIBLE_REGISTER_LOCKS\" (\"LOCK_NAME\" VARCHAR(255) PRIMARY KEY)");
            statement.executeUpdate("INSERT INTO \"DIRIGIBLE_REGISTER_LOCKS\" (\"LOCK_NAME\") SELECT '" + REGISTER
                    + "' WHERE NOT EXISTS (SELECT 1 FROM \"DIRIGIBLE_REGISTER_LOCKS\" WHERE \"LOCK_NAME\" = '" + REGISTER + "')");
        }
    }

    private void holdRegister(Connection connection, boolean exclusive) throws Exception {
        String mode = !exclusive && testConditionsChecker.isPostgresDefaultDB() ? " FOR SHARE" : " FOR UPDATE";
        try (PreparedStatement lock =
                connection.prepareStatement("SELECT \"LOCK_NAME\" FROM \"DIRIGIBLE_REGISTER_LOCKS\" WHERE \"LOCK_NAME\" = ?" + mode)) {
            lock.setString(1, REGISTER);
            try (ResultSet row = lock.executeQuery()) {
                assertTrue(row.next(), "the register's lock row exists");
            }
        }
    }

    private Response post(String path, String body) {
        return restAssuredExecutor.executeWithResult(() -> given().contentType("application/json")
                                                                  .body(body)
                                                                  .when()
                                                                  .post(path));
    }

    private int count(String sql) throws Exception {
        return ((Number) scalar(sql)).intValue();
    }

    private Object scalar(String sql) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement();
                ResultSet row = statement.executeQuery(sql)) {
            row.next();
            return row.getObject(1);
        }
    }

    private void execute(String sql) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement()) {
            assertEquals(1, statement.executeUpdate(sql), sql);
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

    private void deploy(String project, String yaml) {
        String path = projectPath(project) + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(yaml.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, yaml.getBytes(StandardCharsets.UTF_8));
        }
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + project + "&path=app.intent")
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
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + project + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private static String api(String project) {
        return "/services/java/" + project + "/gen/" + project + "/api";
    }

    private static String projectPath(String project) {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + project;
    }

    @AfterEach
    void cleanup() {
        for (String project : List.of(CASH, JOURNAL)) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .delete("/services/ide/publisher/" + WORKSPACE + "/" + project)
                                                     .then()
                                                     .statusCode(greaterThanOrEqualTo(200)));
            if (repository.hasCollection(projectPath(project))) {
                repository.removeCollection(projectPath(project));
            }
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
