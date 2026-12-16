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
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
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
 * A schedule's {@code batch:} bounds one tick (#9327): the generated job selects at most that many
 * rows in key order, and the generated continuation job carries the pass on from the last key until
 * a tick selects fewer rows than the batch. Where the pass stands is kept in the tenant's database
 * (#9344), so the continuation is proved to read it from there by moving it under the job. The
 * generated classes are compiled and run by the platform; the ticks are fired through the jobs
 * endpoint, as the scheduler fires them.
 *
 * <p>
 * The continuation job is a real job that fires at the top of every minute, on the same cursor. The
 * test takes it off the scheduler first, so every tick it asserts on is one it fired itself
 * (#9455): a tick of the scheduler between a trigger and the read that follows it would move the
 * cursor on.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentScheduleBatchIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "schedbatch";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String JOB = "/services/jobs/trigger/gen.events." + PROJECT + ".SweepJob";
    private static final String CONTINUATION = "/services/jobs/trigger/gen.events." + PROJECT + ".SweepContinueJob";
    private static final String DISABLE_CONTINUATION = "/services/jobs/disable/gen.events." + PROJECT + ".SweepContinueJob";
    private static final long TIMEOUT_SECONDS = 90;
    private static final String CURSOR_TABLE = "DIRIGIBLE_SCHEDULE_CURSORS";
    private static final String CURSOR_NAME = "gen.events." + PROJECT + ".SweepJob";

    private static final String INTENT_YAML = """
            name: schedbatch
            description: a schedule bounded to two rows a tick

            entities:
              - name: Item
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }

              - name: Reminder
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Item, kind: manyToOne, to: Item }

            schedules:
              - name: sweep
                cron: "0 0 3 1 1 ?"
                entity: Item
                batch: 2
                where: [ { field: name, op: eq, value: due } ]
                generate:
                  to: Reminder
                  unique: [Item]
                  map: { Item: id }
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
    void a_tick_selects_one_batch_and_the_continuation_carries_the_pass_on_from_the_stored_cursor() {
        generateAndPublish();
        disableTheScheduledContinuation();
        for (int i = 0; i < 5; i++) {
            create("/item/ItemController", "{\"Name\":\"due\"}");
        }
        create("/item/ItemController", "{\"Name\":\"not due\"}");
        List<Integer> due = dueItemKeys();
        assertEquals(5, due.size());

        // The cron tick handles the first batch and stores where the pass stands in the database.
        trigger(JOB);
        assertRemindedItems(due.get(0), due.get(1));
        assertEquals(Long.valueOf(due.get(1)), storedCursor());

        // The continuation reads that cursor, not a field of the job instance: moved on in the database
        // (as a tick of another instance, or of this one before a restart, would leave it), the pass
        // resumes after the stored key - only the fifth row is left, a short batch, which ends the pass.
        storeCursor(due.get(3));
        trigger(CONTINUATION);
        assertRemindedItems(due.get(0), due.get(1), due.get(4));
        assertNull(storedCursor(), "a short batch ends the pass");

        // The pass is over: a further continuation finds no cursor and does nothing.
        trigger(CONTINUATION);
        assertRemindedItems(due.get(0), due.get(1), due.get(4));

        // A new cron tick starts from the first key again (a repeated row is a no-op through the natural
        // key) and its continuations reach the rows the previous pass skipped.
        trigger(JOB);
        assertEquals(Long.valueOf(due.get(1)), storedCursor());
        trigger(CONTINUATION);
        assertRemindedItems(due.toArray(Integer[]::new));
        assertEquals(Long.valueOf(due.get(3)), storedCursor());
        trigger(CONTINUATION);
        assertNull(storedCursor());
        assertRemindedItems(due.toArray(Integer[]::new));
    }

    private List<Integer> dueItemKeys() {
        AtomicReference<List<Integer>> keys = new AtomicReference<>();
        restAssuredExecutor.execute(() -> keys.set(given().when()
                                                          .get(API + "/item/ItemController")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("findAll { it.Name == 'due' }.Id", Integer.class)),
                TIMEOUT_SECONDS);
        return keys.get()
                   .stream()
                   .sorted()
                   .toList();
    }

    private Long storedCursor() {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "SELECT \"SCHEDULE_AFTER\" FROM \"" + CURSOR_TABLE + "\" WHERE \"SCHEDULE_NAME\" = ?")) {
            statement.setString(1, CURSOR_NAME);
            try (ResultSet resultSet = statement.executeQuery()) {
                assertTrue(resultSet.next(), "the schedule has no cursor row");
                long after = resultSet.getLong(1);
                return resultSet.wasNull() ? null : after;
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Cannot read the cursor of " + CURSOR_NAME, ex);
        }
    }

    private void storeCursor(int after) {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "UPDATE \"" + CURSOR_TABLE + "\" SET \"SCHEDULE_AFTER\" = ? WHERE \"SCHEDULE_NAME\" = ?")) {
            statement.setLong(1, after);
            statement.setString(2, CURSOR_NAME);
            assertEquals(1, statement.executeUpdate());
        } catch (SQLException ex) {
            throw new IllegalStateException("Cannot write the cursor of " + CURSOR_NAME, ex);
        }
    }

    /**
     * Takes the continuation job off the scheduler; a disabled job still runs when it is triggered.
     * Disabling is repeatable, so this is also what waits for the published job to be registered.
     */
    private void disableTheScheduledContinuation() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(DISABLE_CONTINUATION)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    /** Fires one tick, once: a repeated tick is not a retry, it moves the cursor on again. */
    private void trigger(String endpoint) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("[]")
                                                 .when()
                                                 .post(endpoint)
                                                 .then()
                                                 .statusCode(200));
    }

    private void assertRemindedItems(Integer... items) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/reminder/ReminderController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Item", containsInAnyOrder(items)),
                TIMEOUT_SECONDS);
    }

    private void create(String controller, String body) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .post(API + controller)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    private void generateAndPublish() {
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
