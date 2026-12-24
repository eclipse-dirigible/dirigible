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
import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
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

/**
 * The dates of an intent's seed rows are imported as they are written, quoted or not (#9559). An
 * unquoted one reached the CSV as {@code Nov 2, 2026, 12:00:00 AM}, the import refused the file and
 * the application started without its rows.
 */
class IntentSeedDatesIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "intent-seed-dates";
    private static final String TICKETS = "/services/java/" + PROJECT + "/gen/seeddates/api/ticket/TicketController";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT = """
            name: seeddates
            entities:
              - name: Ticket
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string, length: 100 }
                  - { name: openedOn, type: date }
                  - { name: closedAt, type: timestamp }
            seeds:
              - name: tickets
                entity: Ticket
                rows:
                  - { id: 1, subject: 2026-11-02, openedOn: 2026-11-02,   closedAt: 2026-11-03 23:30:00 }
                  - { id: 2, subject: quoted,     openedOn: "2026-11-02", closedAt: "2026-11-03 23:30:00" }
                  - { id: 3, subject: moment,     openedOn: 2026-02-01,   closedAt: 2026-11-03 23:30:00 +05:00 }
                  - { id: 4, subject: open }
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
    void the_dates_of_a_seed_are_imported_as_written() throws SQLException {
        publish(INTENT);

        restAssuredExecutor.execute(() -> given().when()
                                                 .get(TICKETS + "/1")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Subject", equalTo("2026-11-02"))
                                                 .body("OpenedOn", equalTo("2026-11-02")),
                TIMEOUT_SECONDS);

        LocalDateTime closed = LocalDateTime.of(2026, 11, 3, 23, 30);
        assertTicket(1, LocalDate.of(2026, 11, 2), Timestamp.valueOf(closed));
        assertTicket(2, LocalDate.of(2026, 11, 2), Timestamp.valueOf(closed));
        assertTicket(3, LocalDate.of(2026, 2, 1), Timestamp.from(Instant.parse("2026-11-03T18:30:00Z")));
        assertTicket(4, null, null);
    }

    @Test
    void a_seed_value_that_is_no_date_is_refused_at_generate() {
        writeResource(projectPath() + "/app.intent", INTENT.replace("openedOn: 2026-02-01", "openedOn: 2026-02-30"));
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT
                                                         + "&path=app.intent")
                                                 .then()
                                                 .statusCode(422)
                                                 .body(containsString("seed [tickets] row sets [openedOn] to [2026-02-30]")));
    }

    private void assertTicket(int id, LocalDate openedOn, Timestamp closedAt) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(
                        "SELECT \"TICKET_OPENED_ON\", \"TICKET_CLOSED_AT\" FROM \"SEEDDATES_TICKET\" WHERE \"TICKET_ID\" = " + id)) {
            assertTrue(result.next(), "ticket " + id + " was not imported");
            assertEquals(openedOn, result.getObject(1, LocalDate.class));
            assertEquals(closedAt, result.getTimestamp(2));
        }
    }

    private void publish(String intent) {
        writeResource(projectPath() + "/app.intent", intent);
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

    private void writeResource(String path, String content) {
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String projectPath() {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    }

    @AfterEach
    void cleanup() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))));
        if (repository.hasCollection(projectPath())) {
            repository.removeCollection(projectPath());
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
