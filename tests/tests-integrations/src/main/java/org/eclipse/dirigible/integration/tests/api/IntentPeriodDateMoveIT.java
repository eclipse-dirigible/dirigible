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
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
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

import io.restassured.response.Response;

/**
 * A write that moves an {@code immutableInPeriod:} row in time may neither put it into a closed
 * period nor take it out of one, whichever repository path carries it (dirigible #9971).
 *
 * <p>
 * The repository judged the period only on {@code save()}, {@code update()} and
 * {@code updateWithoutEvent()}, and only on the date they store. A targeted write - a transition's
 * prompted answer, a workflow setter, a writer - never asked it, so it could date a row into a
 * closed period or out of one; and {@code update()} let a row leave a closed period. A targeted
 * write that leaves the date alone - a status move - is not stopped by a closed period: a March
 * entry is still approved in April.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentPeriodDateMoveIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "periodmove";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String PERIODS = API + "/fiscalperiod/FiscalPeriodController";
    private static final String ENTRIES = API + "/entry/EntryController";
    private static final String EVENTS = "/services/java/" + PROJECT + "/gen/events/" + PROJECT;
    private static final String MOVES = "/services/java/" + PROJECT + "/custom/EntryMoves";
    private static final long TIMEOUT_SECONDS = 90;
    private static final int CLOSED = 2;
    private static final int APPROVED = 2;

    private static final String INTENT_YAML = """
            name: periodmove
            description: a write that moves a row in time is judged on both dates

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
              - name: EntryStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Entry
                immutableInPeriod: { period: FiscalPeriod, date: bookedOn }
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: bookedOn, type: date }
                  - { name: note,     type: string, length: 200 }
                relations:
                  - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }

            transitions:
              - { name: RebookEntry, forEntity: Entry, from: [1], setStatus: 3, prompt: [ { field: bookedOn, required: true } ] }
              - { name: ApproveEntry, forEntity: Entry, from: [1], setStatus: 2 }

            seeds:
              - name: period-statuses
                entity: PeriodStatus
                rows:
                  - { id: 1, name: OPEN }
                  - { id: 2, name: CLOSED }
              - name: entry-statuses
                entity: EntryStatus
                rows:
                  - { id: 1, name: DRAFT }
                  - { id: 2, name: APPROVED }
                  - { id: 3, name: REBOOKED }
            """;

    /** The writers that reach the repository without a controller: update() and a targeted write. */
    private static final String MOVES_JAVA = """
            package custom;

            import java.time.LocalDate;
            import java.util.Map;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.PathParam;
            import org.eclipse.dirigible.sdk.http.Post;

            import gen.periodmove.data.entry.EntryEntity;
            import gen.periodmove.data.entry.EntryRepository;

            @Controller
            @Component
            public class EntryMoves {

                @Post("/update/{id}/{date}")
                public String update(@PathParam("id") Integer id, @PathParam("date") String date) {
                    EntryRepository entries = new EntryRepository();
                    EntryEntity entry = entries.findById(id);
                    entry.BookedOn = LocalDate.parse(date);
                    entries.update(entry);
                    return "moved";
                }

                @Post("/date/{id}/{date}")
                public String date(@PathParam("id") Integer id, @PathParam("date") String date) {
                    return String.valueOf(new EntryRepository().updateProperties(id, Map.of("BookedOn", LocalDate.parse(date))));
                }

                @Post("/note/{id}")
                public String note(@PathParam("id") Integer id) {
                    return String.valueOf(new EntryRepository().updateProperties(id, Map.of("Note", "O'Brien, checked")));
                }
            }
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
    void a_row_is_neither_moved_into_nor_out_of_a_closed_period_and_a_status_move_inside_one_stands() throws Exception {
        deploy();
        int march = create(PERIODS, "{\"StartDate\":\"2026-03-01\",\"EndDate\":\"2026-03-31\"}");
        create(PERIODS, "{\"StartDate\":\"2026-04-01\",\"EndDate\":\"2026-04-30\"}");
        int marchEntry = create(ENTRIES, "{\"BookedOn\":\"2026-03-15\"}");
        int aprilEntry = create(ENTRIES, "{\"BookedOn\":\"2026-04-15\"}");
        execute("UPDATE \"PERIODMOVE_FISCAL_PERIOD\" SET \"FISCAL_PERIOD_STATUS\" = " + CLOSED + " WHERE \"FISCAL_PERIOD_ID\" = " + march);

        // Into the closed period: a targeted write and a transition's prompted answer.
        assertRefused(send(MOVES + "/date/" + aprilEntry + "/2026-03-20", null), "a targeted write of the date into March");
        assertRefused(rebook(aprilEntry, "2026-03-20"), "a prompted date into March");
        assertEquals("2026-04-15", bookedOn(aprilEntry));

        // Out of the closed period: a transition's prompted answer, a targeted write and update().
        assertRefused(rebook(marchEntry, "2026-04-10"), "a prompted date out of March");
        assertRefused(send(MOVES + "/date/" + marchEntry + "/2026-04-10", null), "a targeted write of the date out of March");
        assertRefused(send(MOVES + "/update/" + marchEntry + "/2026-04-10", null), "update() out of March");
        assertEquals("2026-03-15", bookedOn(marchEntry));

        // A targeted write that leaves the date alone is not stopped by the closed period - the same
        // date written again included, as a task-form writer re-submits it.
        assertEquals(200, send(MOVES + "/date/" + marchEntry + "/2026-03-15", null).statusCode());
        assertEquals(200, send(EVENTS + "/ApproveEntryTransition/run", "{\"id\":" + marchEntry + "}").statusCode());
        assertEquals(String.valueOf(APPROVED), column(marchEntry, "ENTRY_STATUS"), "a March entry is still approved in April");
        assertEquals(200, send(MOVES + "/note/" + marchEntry, null).statusCode());
        assertEquals("O'Brien, checked", column(marchEntry, "ENTRY_NOTE"));

        // Within open periods every path moves the row.
        assertEquals(200, rebook(aprilEntry, "2026-04-20").statusCode());
        assertEquals("2026-04-20", bookedOn(aprilEntry));
        assertEquals(200, send(MOVES + "/date/" + aprilEntry + "/2026-04-22", null).statusCode());
        assertEquals(200, send(MOVES + "/update/" + aprilEntry + "/2026-04-25", null).statusCode());
        assertEquals("2026-04-25", bookedOn(aprilEntry));
    }

    private Response rebook(int entry, String date) {
        return send(EVENTS + "/RebookEntryTransition/run", "{\"id\":" + entry + ",\"values\":{\"BookedOn\":\"" + date + "\"}}");
    }

    private static void assertRefused(Response response, String what) {
        assertNotEquals(200, response.statusCode(), what + " was written: " + response.asString());
        assertEquals(true, response.statusCode() >= 400 && response.statusCode() < 500,
                what + " answered " + response.statusCode() + " " + response.asString());
        assertEquals(true, response.asString()
                                   .contains("checks.recordPeriodClosed"),
                what + " is refused for the closed period: " + response.asString());
    }

    private String bookedOn(int entry) throws Exception {
        return column(entry, "ENTRY_BOOKED_ON");
    }

    private String column(int entry, String column) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement();
                ResultSet row =
                        statement.executeQuery("SELECT \"" + column + "\" FROM \"PERIODMOVE_ENTRY\" WHERE \"ENTRY_ID\" = " + entry)) {
            row.next();
            return String.valueOf(row.getObject(1));
        }
    }

    private void execute(String sql) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement()) {
            assertEquals(1, statement.executeUpdate(sql), sql);
        }
    }

    private Response send(String path, String body) {
        return restAssuredExecutor.executeWithResult(() -> body == null ? given().when()
                                                                                 .post(path)
                : given().contentType("application/json")
                         .body(body)
                         .when()
                         .post(path));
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
        write("custom/EntryMoves.java", MOVES_JAVA);
        write("app.intent", INTENT_YAML);
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(
                given().post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent")
                       .then()
                       .statusCode(200)
                       .extract()
                       .jsonPath()
                       .getList("codeGenerations")));
        for (Map<String, Object> codeGeneration : plan.get()) {
            assertEquals(Boolean.TRUE, codeGeneration.get("generated"),
                    "generating code from " + codeGeneration.get("path") + " failed: " + codeGeneration.get("error"));
        }
        restAssuredExecutor.execute(() -> given().post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void write(String path, String content) {
        IResource existing = repository.getResource(PROJECT_PATH + "/" + path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(PROJECT_PATH + "/" + path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    @AfterEach
    void cleanup() {
        restAssuredExecutor.execute(() -> given().delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200)));
        if (repository.hasCollection(PROJECT_PATH)) {
            repository.removeCollection(PROJECT_PATH);
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
