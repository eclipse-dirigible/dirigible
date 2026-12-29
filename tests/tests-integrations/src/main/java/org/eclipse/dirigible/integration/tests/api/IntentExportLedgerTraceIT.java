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
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.initializers.definition.Definition;
import org.eclipse.dirigible.components.initializers.definition.DefinitionService;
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
 * The normalisation trace of an export ledger is a large-text column and keeps a trace of any
 * length (dirigible #9886), and a ledger whose column was already cut is widened back on the first
 * pass after the upgrade (#9910).
 *
 * <p>
 * The intent declares the ledger's {@code Normalised} property a {@code CLOB}, but the generated
 * entity mapped it with no {@code @Lob}, so entity registration altered the column to the mapping's
 * default {@code VARCHAR(255)}. A run whose trace was longer failed with a 500, and the record of
 * the failure carried the same trace and failed too, so the ledger held no row for the run.
 *
 * <p>
 * The cut column of an installation from before the fix is simulated with an ALTER: the schema
 * update leaves a column alone once the mapping declares no length, so it does not widen it again
 * either. The schema's alter does (#9910): the first pass after the upgrade - simulated by giving
 * the schema's definition the checksum a release before #9910 stored - widens it with its values,
 * and the next run records its trace again.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentExportLedgerTraceIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "ledgertrace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String PARTIES = API + "/party/PartyController";
    private static final String LEDGER = API + "/exportrun/ExportRunController";
    private static final String DOWNLOAD = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/PartyFileExport/download";
    /** The ledger table, EXPORT_RUN behind the project prefix. */
    private static final String LEDGER_TABLE_PATTERN = "%EXPORT_RUN";
    private static final int MAPPING_DEFAULT_LENGTH = 255;
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: ledgertrace
            description: an export ledger keeps a normalisation trace of any length

            entities:
              - name: Party
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 200 }
              - name: ExportRun

            exports:
              - name: PartyFile
                source: Party
                format: delimited
                ledger: ExportRun
                records:
                  - type: line
                    fields:
                      - { from: name, case: upper }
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
    private DefinitionService definitionService;

    @Test
    void a_trace_longer_than_255_characters_is_recorded_and_a_run_that_cannot_be_recorded_still_records_why() throws Exception {
        writeProjectFile("app.intent", INTENT_YAML);
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
        await().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
               .pollInterval(500, TimeUnit.MILLISECONDS)
               .until(this::hasNormalisedColumn);

        String first = "o'brien, " + "a".repeat(141);
        String second = "b".repeat(150);
        create(PARTIES, Map.of("Name", first));
        create(PARTIES, Map.of("Name", second));

        Map<String, Object> run = ledgerRun(Integer.parseInt(download(200).getHeader("X-Export-Run")));
        assertEquals("SUCCEEDED", run.get("Outcome"));
        // Read once the run has written through the entity, so its registration has certainly happened.
        assertLargeText("once the entity is registered");
        String trace = String.valueOf(run.get("Normalised"));
        assertTrue(trace.length() > MAPPING_DEFAULT_LENGTH, "the trace is longer than the mapping default: " + trace);
        assertTrue(trace.contains(first.toUpperCase(Locale.ROOT)) && trace.contains(second.toUpperCase(Locale.ROOT)),
                "the trace names every value as the file carries it: " + trace);

        // An installation whose column was cut before the fix: the run cannot record its trace, and the
        // record of the failure, which carries no trace, is still written with the reason.
        alterNormalised("VARCHAR(" + MAPPING_DEFAULT_LENGTH + ")");
        int before = ledgerRuns().size();
        download(500);
        List<Map<String, Object>> runs = ledgerRuns();
        assertEquals(before + 1, runs.size(), "the failed run is recorded: " + runs);
        Map<String, Object> failed = runs.stream()
                                         .filter(candidate -> "FAILED".equals(candidate.get("Outcome")))
                                         .findFirst()
                                         .orElseThrow(() -> new AssertionError("no FAILED run in " + runs));
        assertTrue(String.valueOf(failed.get("ErrorMessage"))
                         .length() > 0,
                "the failed run says why: " + failed);
        assertNull(failed.get("Normalised"), "a failed run carries no trace of a file it did not deliver");

        // The upgrade: the first pass parses the schema again, and its alter widens the cut column.
        int kept = ((Number) failed.get("Id")).intValue();
        storeChecksumOfAnEarlierRelease();
        synchronizationProcessor.forceProcessSynchronizers();
        assertLargeText("after the first pass after the upgrade");
        assertEquals(String.valueOf(failed.get("ErrorMessage")), String.valueOf(ledgerRun(kept).get("ErrorMessage")),
                "the widened column's table keeps its rows");

        Map<String, Object> again = ledgerRun(Integer.parseInt(download(200).getHeader("X-Export-Run")));
        assertEquals("SUCCEEDED", again.get("Outcome"));
        assertTrue(String.valueOf(again.get("Normalised"))
                         .length() > MAPPING_DEFAULT_LENGTH,
                "the widened column records a trace longer than the cut: " + again);
    }

    /**
     * Gives the project's schema definition the checksum a release before #9910 stored: the file's
     * bytes, followed by the relation-index marker of #9488 when the schema declares a foreign key.
     */
    private void storeChecksumOfAnEarlierRelease() {
        List<Definition> schemas = definitionService.getAll()
                                                    .stream()
                                                    .filter(definition -> definition.getLocation()
                                                                                    .startsWith("/" + PROJECT + "/")
                                                            && definition.getLocation()
                                                                         .endsWith(".schema"))
                                                    .toList();
        assertEquals(1, schemas.size(), "the project publishes one schema: " + schemas);
        Definition definition = schemas.get(0);
        String content = new String(repository.getResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + definition.getLocation())
                                              .getContent(),
                StandardCharsets.UTF_8);
        String asOf9488 = content.contains("\"foreignKey\"") ? content + "\nrelation-indexes:1" : content;
        definition.updateChecksum(asOf9488.getBytes(StandardCharsets.UTF_8));
        definitionService.save(definition);
    }

    private void assertLargeText(String when) throws Exception {
        int size = normalisedSize();
        assertTrue(size > MAPPING_DEFAULT_LENGTH, "the Normalised column is a large-text type " + when + ", not of size " + size);
    }

    private boolean hasNormalisedColumn() throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                ResultSet columns = connection.getMetaData()
                                              .getColumns(null, connection.getSchema(), LEDGER_TABLE_PATTERN, "%NORMALISED")) {
            return columns.next();
        }
    }

    /** The size the database reports for the ledger's Normalised column. */
    private int normalisedSize() throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                ResultSet columns = connection.getMetaData()
                                              .getColumns(null, connection.getSchema(), LEDGER_TABLE_PATTERN, "%NORMALISED")) {
            assertTrue(columns.next(), "the ledger has a Normalised column");
            return columns.getInt("COLUMN_SIZE");
        }
    }

    private void alterNormalised(String type) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            String table;
            String column;
            try (ResultSet columns = connection.getMetaData()
                                               .getColumns(null, connection.getSchema(), LEDGER_TABLE_PATTERN, "%NORMALISED")) {
                assertTrue(columns.next(), "the ledger has a Normalised column");
                table = columns.getString("TABLE_NAME");
                column = columns.getString("COLUMN_NAME");
            }
            try (Statement statement = connection.createStatement()) {
                // A column that was cut holds no longer value: the trace this test already wrote goes.
                statement.execute("UPDATE \"" + table + "\" SET \"" + column + "\" = NULL");
                statement.execute("ALTER TABLE \"" + table + "\" ALTER COLUMN \"" + column + "\" SET DATA TYPE " + type);
            }
        }
    }

    private Map<String, Object> ledgerRun(int id) {
        AtomicReference<Map<String, Object>> run = new AtomicReference<>();
        restAssuredExecutor.execute(() -> run.set(given().when()
                                                         .get(LEDGER + "/" + id)
                                                         .then()
                                                         .statusCode(200)
                                                         .extract()
                                                         .jsonPath()
                                                         .getMap("$")),
                TIMEOUT_SECONDS);
        return run.get();
    }

    private List<Map<String, Object>> ledgerRuns() {
        AtomicReference<List<Map<String, Object>>> runs = new AtomicReference<>();
        restAssuredExecutor.execute(() -> runs.set(given().when()
                                                          .get(LEDGER)
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("$")),
                TIMEOUT_SECONDS);
        return runs.get();
    }

    private Response download(int status) {
        AtomicReference<Response> response = new AtomicReference<>();
        restAssuredExecutor.execute(() -> response.set(given().when()
                                                              .get(DOWNLOAD)
                                                              .then()
                                                              .statusCode(status)
                                                              .extract()
                                                              .response()),
                TIMEOUT_SECONDS);
        return response.get();
    }

    private void create(String url, Map<String, Object> body) {
        restAssuredExecutor.execute(() -> given().contentType("application/json; charset=UTF-8")
                                                 .body(body)
                                                 .when()
                                                 .post(url)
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

    private void writeProjectFile(String relativePath, String content) {
        String path = PROJECT_PATH + "/" + relativePath;
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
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
