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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.store.java.store.JavaEntityStore;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.logging.LogsAsserter;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import ch.qos.logback.classic.Level;
import io.restassured.response.Response;

/**
 * A generated write that is made the victim of a deadlock is run again by the unit that owns its
 * transaction, and leaves what a write that ran once leaves: one row, one event, one document
 * number, one change-history entry (dirigible #9618).
 *
 * <p>
 * The deadlock is forced, once per write, with no timing in it. A transaction of the test holds a
 * row the write needs late, waits until the write holds a row it took early, and asks for that one:
 * the two wait for each other. H2 rolls back the youngest transaction of a deadlock, which is the
 * write - the test's was open before it. PostgreSQL rolls back the one whose
 * {@code deadlock_timeout} passes first, so the test's transaction is given a long one.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentDeadlockVictimRepeatIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "victim";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String COMPANIES = API + "/company/CompanyController";
    private static final String SUPPLIERS = API + "/supplier/SupplierController";
    private static final String PRODUCTS = API + "/product/ProductController";
    private static final String NOTES = API + "/creditnote/CreditNoteController";
    private static final String LINES = API + "/creditnote/CreditNoteLineController";
    private static final String HEARD = API + "/heard/HeardController";
    private static final String LINE_AMOUNTS = "/services/java/" + PROJECT + "/custom/LineAmountApi/lines/";
    private static final String REPEATED = "A unit of work was rolled back to break a deadlock";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: victim
            description: every generated write made the victim of a deadlock once

            entities:
              - name: NoteStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Company
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 50 }
              - name: Supplier
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 50 }
              - name: Product
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 50 }
              # The gated duplicate gives the note a unit of its own around the reference check, which
              # locks the company and then the supplier.
              - name: CreditNote
                function: Document
                history: true
                checks:
                  - { kind: duplicate, fields: [Supplier, reference], status: APPROVED, among: [APPROVED], severity: error,
                      message: "This credit note is already approved: {match}" }
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: number,    type: string, length: 100, number: { series: Victim Note, stampOn: create } }
                  - { name: reference, type: string, length: 50 }
                  - { name: priority,  type: integer, defaultValue: 5 }
                  - { name: amount,    type: decimal, precision: 18, scale: 2, aggregate: true }
                relations:
                  - { name: Company,  kind: manyToOne, to: Company, required: true }
                  - { name: Supplier, kind: manyToOne, to: Supplier, required: true }
                  - { name: Status,   kind: manyToOne, to: NoteStatus, function: EntityStatus, init: 1 }
              # A document line locks its header first and its product after that.
              - name: CreditNoteLine
                function: DocumentItem
                history: true
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: CreditNote, kind: manyToOne, to: CreditNote, composition: true, required: true }
                  - { name: Product,    kind: manyToOne, to: Product, required: true }
              - name: Heard
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: integer }

            transitions:
              - { name: ApproveNote, forEntity: CreditNote, from: [DRAFT], setStatus: APPROVED }

            seeds:
              - name: note-statuses
                entity: NoteStatus
                rows:
                  - { id: 1, name: DRAFT }
                  - { id: 2, name: APPROVED }
            """;

    private static final String NUMBERS_JSON = """
            {"series": [ {"name": "Victim Note", "prefix": "VN", "size": 8} ]}
            """;

    /** Records every create event of a credit note it hears. */
    private static final String HEARD_JAVA = """
            package custom;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.messaging.ListenerKind;
            import org.eclipse.dirigible.sdk.messaging.MessageHandler;
            import org.eclipse.dirigible.sdk.utils.Json;

            import gen.victim.data.creditnote.CreditNoteEntity;
            import gen.victim.data.heard.HeardEntity;
            import gen.victim.data.heard.HeardRepository;

            @Component
            public class NoteHeard implements MessageHandler {

                @Override
                public String destination() {
                    return "victim-CreditNote-CreditNote";
                }

                @Override
                public ListenerKind kind() {
                    return ListenerKind.TOPIC;
                }

                @Override
                public void onMessage(String message) {
                    HeardEntity heard = new HeardEntity();
                    heard.Note = Json.parse(message, CreditNoteEntity.class).Id;
                    new HeardRepository().save(heard);
                }
            }
            """;

    /** The targeted write a workflow setter makes, on its own. */
    private static final String LINE_AMOUNT_JAVA = """
            package custom;

            import java.math.BigDecimal;
            import java.util.Map;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.PathParam;
            import org.eclipse.dirigible.sdk.http.Post;

            import gen.victim.data.creditnote.CreditNoteLineRepository;

            @Controller
            @Component
            public class LineAmountApi {

                @Post("/lines/{id}/{amount}")
                public String set(@PathParam("id") Integer id, @PathParam("amount") Integer amount) {
                    return String.valueOf(new CreditNoteLineRepository().updateProperties(id, Map.of("Amount", new BigDecimal(amount))));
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

    private int company;

    private int supplier;

    private int otherSupplier;

    private int product;

    @Test
    void a_write_made_the_victim_once_leaves_what_a_write_that_ran_once_leaves() throws Exception {
        deploy();
        company = create(COMPANIES, "{\"Name\":\"Home\"}");
        supplier = create(SUPPLIERS, "{\"Name\":\"ACME\"}");
        otherSupplier = create(SUPPLIERS, "{\"Name\":\"Globex\"}");
        product = create(PRODUCTS, "{\"Name\":\"Bolt\"}");

        int note = createsOneNote();
        int line = createsOneLine(note);
        updatesFromTheRowAsItIsNow(note);
        writesALineAmount(note, line);
        deletesANoteWithItsLine(note, line);
    }

    /**
     * The create of an entity with a gated duplicate check: one row, one number, one event, one trail.
     */
    private int createsOneNote() throws Exception {
        Response created = runAsVictim(new Row("SUPPLIER", supplier), new Row("COMPANY", company), null, () -> post(NOTES, note("CN-1")));

        int note = created.path("Id");
        String number = created.path("Number");
        assertEquals(1, count("SELECT COUNT(*) FROM \"VICTIM_CREDIT_NOTE\""), "one row is stored");
        assertEquals(List.of(number), history("CREATE", "CREDIT_NOTE", note, "Number"), "the trail tells of one create");
        assertEquals(1, count("SELECT COUNT(DISTINCT \"Id\") FROM \"VICTIM_CREDIT_NOTE_HISTORY\""), "and of no other note");

        // The next note is numbered right after it: the attempt that was rolled back spent no number.
        Response next = post(NOTES, note("CN-2"));
        assertEquals(200, next.statusCode(), next.asString());
        assertEquals(digits(number) + 1, digits(next.path("Number")), number + " is followed by " + next.path("Number"));

        // Heard in order, so once the next note is, whatever the first one published was heard too.
        int nextNote = next.path("Id");
        awaitCount(1, "SELECT COUNT(*) FROM \"VICTIM_HEARD\" WHERE \"HEARD_NOTE\" = " + nextNote);
        assertEquals(1, count("SELECT COUNT(*) FROM \"VICTIM_HEARD\" WHERE \"HEARD_NOTE\" = " + note), "one create event is published");
        assertEquals(2, count("SELECT COUNT(*) FROM \"VICTIM_HEARD\""), "and none for the attempt that was rolled back");
        return note;
    }

    /** The create of a document line, which moves its header's total in the same unit. */
    private int createsOneLine(int note) throws Exception {
        Response created = runAsVictim(new Row("PRODUCT", product), new Row("CREDIT_NOTE", note), null,
                () -> post(LINES, "{\"Amount\":10,\"CreditNote\":" + note + ",\"Product\":" + product + "}"));

        int line = created.path("Id");
        assertEquals(1, count("SELECT COUNT(*) FROM \"VICTIM_CREDIT_NOTE_LINE\""), "one line is stored");
        assertEquals(1, count("SELECT COUNT(*) FROM \"VICTIM_CREDIT_NOTE_LINE_HISTORY\" WHERE \"Property\" = 'Amount'"),
                "the trail tells of one line");
        assertAmount(note, 10);
        return line;
    }

    /**
     * An update that leaves a defaulted field out keeps the stored value - the one stored when it is
     * written, not the one its rolled-back attempt read.
     */
    private void updatesFromTheRowAsItIsNow(int note) throws Exception {
        runAsVictim(new Row("SUPPLIER", otherSupplier), new Row("CREDIT_NOTE", note),
                "UPDATE \"VICTIM_CREDIT_NOTE\" SET \"CREDIT_NOTE_PRIORITY\" = 9 WHERE \"CREDIT_NOTE_ID\" = " + note,
                () -> given().contentType("application/json")
                             .body("{\"Id\":" + note + ",\"Reference\":\"CN-1\",\"Company\":" + company + ",\"Supplier\":" + otherSupplier
                                     + "}")
                             .put(NOTES + "/" + note));

        restAssuredExecutor.execute(() -> given().get(NOTES + "/" + note)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Supplier", equalTo(otherSupplier))
                                                 .body("Priority", equalTo(9)));
        assertEquals(List.of(String.valueOf(otherSupplier)), history("UPDATE", "CREDIT_NOTE", note, "Supplier"));
        assertEquals(List.of(), history("UPDATE", "CREDIT_NOTE", note, "Priority"), "the update did not touch the priority");
    }

    /** The targeted write of a line, which moves its header's total in the same unit. */
    private void writesALineAmount(int note, int line) throws Exception {
        runAsVictim(new Row("CREDIT_NOTE", note), new Row("CREDIT_NOTE_LINE", line), null, () -> given().post(LINE_AMOUNTS + line + "/25"));

        assertAmount(note, 25);
        assertEquals(1, history("UPDATE", "CREDIT_NOTE_LINE", line, "Amount").size(), "the trail tells of one change");
    }

    /** The delete of a master, which deletes the lines it owns in the same unit. */
    private void deletesANoteWithItsLine(int note, int line) throws Exception {
        runAsVictim(new Row("CREDIT_NOTE_LINE", line), new Row("CREDIT_NOTE", note), null, () -> given().delete(NOTES + "/" + note));

        assertEquals(0, count("SELECT COUNT(*) FROM \"VICTIM_CREDIT_NOTE\" WHERE \"CREDIT_NOTE_ID\" = " + note));
        assertEquals(0, count("SELECT COUNT(*) FROM \"VICTIM_CREDIT_NOTE_LINE\""));
        assertEquals(1, history("DELETE", "CREDIT_NOTE_LINE", line, "Amount").size(), "the trail tells of one line's delete");
        assertEquals(1, history("DELETE", "CREDIT_NOTE", note, "Number").size(), "and of one note's");
    }

    /**
     * Sends the request and makes its write the victim of a deadlock once.
     *
     * @param late the row the write locks last: held from before the write until the deadlock is broken
     * @param early the row the write locks first: asked for once the write holds it
     * @param change what the test's transaction writes once it is given the early row, or {@code null}
     * @param request the request, sent once
     * @return the answer, a 2xx
     */
    private Response runAsVictim(Row late, Row early, String change, Supplier<Response> request) throws Exception {
        LogsAsserter storeLog = new LogsAsserter(JavaEntityStore.class, Level.DEBUG);
        CompletableFuture<Response> answer;
        try (Connection other = dataSourcesManager.getDefaultDataSource()
                                                  .getConnection()) {
            other.setAutoCommit(false);
            try {
                if (isPostgreSql(other)) {
                    execute(other, "SET LOCAL deadlock_timeout = '60s'");
                }
                lock(other, late, "");
                answer = CompletableFuture.supplyAsync(() -> restAssuredExecutor.executeWithResult(request::get));
                awaitLocked(early);
                lock(other, early, "");
                if (change != null) {
                    execute(other, change);
                }
                other.commit();
            } finally {
                other.rollback();
                other.setAutoCommit(true);
            }
        }
        Response response = answer.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertTrue(response.statusCode() >= 200 && response.statusCode() < 300,
                "the write answered " + response.statusCode() + " " + response.asString());
        assertEquals(1, storeLog.getLoggedMessages()
                                .stream()
                                .filter(message -> message.startsWith(REPEATED))
                                .count(),
                "the write was the victim of one deadlock and was run again once");
        return response;
    }

    /** Waits until another transaction holds the row. */
    private void awaitLocked(Row row) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            try (Connection probe = dataSourcesManager.getDefaultDataSource()
                                                      .getConnection()) {
                probe.setAutoCommit(false);
                try {
                    lock(probe, row, " NOWAIT");
                } catch (SQLException held) {
                    return;
                } finally {
                    probe.rollback();
                    probe.setAutoCommit(true);
                }
            }
            Thread.sleep(20);
        }
        throw new AssertionError("The write never locked " + row);
    }

    /** One stored row, by the table's name without the project's prefix. */
    private record Row(String table, int id) {
    }

    private static void lock(Connection connection, Row row, String wait) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT * FROM \"VICTIM_" + row.table() + "\" WHERE \"" + row.table() + "_ID\" = ? FOR UPDATE" + wait)) {
            statement.setInt(1, row.id());
            try (ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next(), "there is no " + row);
            }
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static boolean isPostgreSql(Connection connection) throws SQLException {
        return connection.getMetaData()
                         .getDatabaseProductName()
                         .equals("PostgreSQL");
    }

    private int count(String sql) {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(sql)) {
            rows.next();
            return rows.getInt(1);
        } catch (SQLException e) {
            throw new IllegalStateException(sql, e);
        }
    }

    private void awaitCount(int expected, String sql) {
        restAssuredExecutor.execute(() -> assertEquals(expected, count(sql), sql), TIMEOUT_SECONDS);
    }

    /** The new values the trail of a row holds for one property and operation. */
    private List<String> history(String operation, String table, int id, String property) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                PreparedStatement statement = connection.prepareStatement("SELECT \"NewValue\" FROM \"VICTIM_" + table
                        + "_HISTORY\" WHERE \"Id\" = ? AND \"Operation\" = ? AND \"Property\" = ?")) {
            statement.setInt(1, id);
            statement.setString(2, operation);
            statement.setString(3, property);
            List<String> values = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    values.add(rows.getString(1));
                }
            }
            return values;
        }
    }

    private void assertAmount(int note, int expected) {
        restAssuredExecutor.execute(() -> given().get(NOTES + "/" + note)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Amount", equalTo((float) expected)));
    }

    private String note(String reference) {
        return "{\"Reference\":\"" + reference + "\",\"Company\":" + company + ",\"Supplier\":" + supplier + "}";
    }

    private static int digits(String number) {
        return Integer.parseInt(number.replaceAll("\\D", ""));
    }

    private Response post(String controller, String body) {
        return restAssuredExecutor.executeWithResult(() -> given().contentType("application/json")
                                                                  .body(body)
                                                                  .post(controller));
    }

    private int create(String controller, String body) {
        AtomicReference<Integer> id = new AtomicReference<>();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .post(controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void deploy() {
        write("custom/NoteHeard.java", HEARD_JAVA);
        write("custom/LineAmountApi.java", LINE_AMOUNT_JAVA);
        write(PROJECT + ".numbers", NUMBERS_JSON);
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
