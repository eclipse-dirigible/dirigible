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
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.data.csvim.domain.Csvim;
import org.eclipse.dirigible.components.data.csvim.service.CsvimService;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A CSV row the database refuses is no longer skipped silently (#9098): the Database's data import
 * answers a 400 naming the database's reason and the records imported before it, and a
 * {@code .csvim} with such a row is FAILED with the reason, its refused batch left out entirely.
 */
// One Dirigible boot for the whole class: each method creates and drops its own table.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CsvRecordsRefusedIT extends IntegrationTest {

    /** Quoted everywhere, so H2 (upper-folding) and PostgreSQL (lower-folding) keep the exact case. */
    private static final String IMPORT_TABLE = "CSV_REFUSED_IMPORT";

    private static final String SEED_TABLE = "CSV_REFUSED_SEED";

    private static final String PROJECT = "csv-refused-it";

    /** A second row repeating the first one's primary key, then a row that would be valid. */
    private static final String ROWS = "ID,NAME\n1,first\n1,duplicate\n3,third\n";

    private static String previousCrossRetryCount;

    private static String previousCrossRetryInterval;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private CsvimService csvimService;

    /** A FAILED seed would otherwise hold each pass in the cross-retry loop for 10 x 10 s. */
    @BeforeAll
    static void shortenTheInPassRetry() {
        previousCrossRetryCount = DirigibleConfig.SYNCHRONIZER_CROSS_RETRY_COUNT.getStringValue();
        previousCrossRetryInterval = DirigibleConfig.SYNCHRONIZER_CROSS_RETRY_INTERVAL_MILLIS.getStringValue();
        DirigibleConfig.SYNCHRONIZER_CROSS_RETRY_COUNT.setStringValue("1");
        DirigibleConfig.SYNCHRONIZER_CROSS_RETRY_INTERVAL_MILLIS.setStringValue("500");
    }

    @AfterAll
    static void restoreTheInPassRetry() {
        DirigibleConfig.SYNCHRONIZER_CROSS_RETRY_COUNT.setStringValue(previousCrossRetryCount);
        DirigibleConfig.SYNCHRONIZER_CROSS_RETRY_INTERVAL_MILLIS.setStringValue(previousCrossRetryInterval);
    }

    @BeforeEach
    void createTables() throws Exception {
        execute("CREATE TABLE \"" + IMPORT_TABLE + "\" (\"ID\" INTEGER NOT NULL PRIMARY KEY, \"NAME\" VARCHAR(20))",
                "CREATE TABLE \"" + SEED_TABLE + "\" (\"ID\" INTEGER NOT NULL PRIMARY KEY, \"NAME\" VARCHAR(20))");
    }

    @AfterEach
    void dropTables() throws Exception {
        execute("DROP TABLE IF EXISTS \"" + IMPORT_TABLE + "\"", "DROP TABLE IF EXISTS \"" + SEED_TABLE + "\"");
    }

    /**
     * One record per batch: the first batch is written, the second is refused and stops the import, so
     * the third row - valid as it is - is not written either.
     */
    @Test
    void the_data_import_answers_the_refusal_with_the_records_imported_before_it() throws Exception {
        String previousBatchSize = DirigibleConfig.CSV_DATA_BATCH_SIZE.getStringValue();
        DirigibleConfig.CSV_DATA_BATCH_SIZE.setStringValue("1");
        try {
            String url = "/services/data/import/" + dataSourcesManager.getDefaultDataSource()
                                                                      .getName()
                    + "/" + schema() + "/" + IMPORT_TABLE;
            restAssuredExecutor.execute(() -> given().header("Accept-Language", "bg")
                                                     .multiPart("file", "rows.csv", ROWS.getBytes(StandardCharsets.UTF_8), "text/csv")
                                                     .when()
                                                     .post(url)
                                                     .then()
                                                     .statusCode(400)
                                                     .body("messageKey", equalTo("application-core:refusals.dataImport.recordRefused"))
                                                     .body("messageParams.imported", equalTo(1))
                                                     .body("messageParams.reason", not(emptyOrNullString())));
        } finally {
            DirigibleConfig.CSV_DATA_BATCH_SIZE.setStringValue(previousBatchSize);
        }

        assertEquals(List.of("1|first"), rows(IMPORT_TABLE), "the batch before the refused one stays, nothing after it is written");
    }

    /**
     * One batch: the refused record leaves the whole batch out, and the seed is FAILED with the reason.
     */
    @Test
    void a_csvim_with_a_refused_record_is_failed_with_the_reason() {
        String root = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT;
        repository.createResource(root + "/seed.csv", ROWS.getBytes(StandardCharsets.UTF_8));
        repository.createResource(root + "/seed.csvim", ("""
                {"files": [{"table": "%s", "schema": "PUBLIC", "file": "%s/seed.csv", "header": true, "useHeaderNames": true,
                            "delimField": ",", "delimEnclosing": "\\"", "distinguishEmptyFromNull": true, "version": "1.0"}]}
                """.formatted(SEED_TABLE, PROJECT)).getBytes(StandardCharsets.UTF_8));
        try {
            synchronizationProcessor.forceProcessSynchronizers();

            Csvim seed = csvimService.getAll()
                                     .stream()
                                     .filter(csvim -> ("/" + PROJECT + "/seed.csvim").equals(csvim.getLocation()))
                                     .findFirst()
                                     .orElseThrow(() -> new AssertionError("the seed was not synchronized"));
            assertEquals(ArtefactLifecycle.FAILED, seed.getLifecycle(), "a seed the database refused a record of is FAILED");
            assertTrue(seed.getError() != null && seed.getError()
                                                      .contains("refused a record"),
                    "the seed's error names the refusal, got: " + seed.getError());
            assertEquals(List.of(), rows(SEED_TABLE), "the refused batch is left out entirely");
        } catch (Exception e) {
            throw new AssertionError(e);
        } finally {
            repository.removeCollection(root);
            synchronizationProcessor.forceProcessSynchronizers();
        }
    }

    private String schema() throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            return connection.getSchema();
        }
    }

    private List<String> rows(String table) throws Exception {
        List<String> rows = new ArrayList<>();
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("SELECT \"ID\", \"NAME\" FROM \"" + table + "\" ORDER BY \"ID\"")) {
            while (resultSet.next()) {
                rows.add(resultSet.getInt(1) + "|" + resultSet.getString(2));
            }
        }
        return rows;
    }

    private void execute(String... statements) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.executeUpdate(sql);
            }
        }
    }
}
