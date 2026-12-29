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

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Types;
import java.util.List;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.service.SchemaService;
import org.eclipse.dirigible.components.data.structures.service.TableService;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A re-publish that widens a column type is applied to the existing table (#9274): an
 * {@code integer} key re-declared {@code long} becomes a BIGINT that keeps its rows and its
 * identity counter, and the foreign key column another project's table holds widens by that
 * project's own declaration - after which a stable national code past the INTEGER range
 * ({@code 276011000000}, Berlin) goes into both. A narrowing is refused, naming the table and the
 * column, and the column keeps its type and its values.
 */
class ColumnTypeWideningIT extends IntegrationTest {

    private static final String CITIES_LOCATION = "/column-widening-it-cities/cities.schema";

    private static final String CUSTOMERS_LOCATION = "/column-widening-it-customers/customers.schema";

    private static final String CODES_LOCATION = "/column-widening-it-codes/codes.schema";

    private static final String STOCK_LOCATION = "/column-widening-it-stock/stock.schema";

    private static final String LOTS_LOCATION = "/column-widening-it-lots/lots.table";

    private static final String LOTS_VIEW_LOCATION = "/column-widening-it-lots/lots.view";

    private static final String CITY_TABLE = "WIDENING_CITY";

    private static final String CUSTOMER_TABLE = "WIDENING_CUSTOMER";

    private static final String CODE_TABLE = "WIDENING_CODE";

    private static final String STOCK_TABLE = "WIDENING_STOCK";

    private static final String LOT_TABLE = "WIDENING_LOT";

    private static final long BERLIN = 276011000000L;

    /** Keeps the pass carrying the refused schema short: one in-pass retry a second later. */
    private static final String CROSS_RETRY_COUNT = "1";

    private static final String CROSS_RETRY_INTERVAL_MILLIS = "1000";

    private static String previousCrossRetryCount;

    private static String previousCrossRetryInterval;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Autowired
    private SchemaService schemaService;

    @Autowired
    private TableService tableService;

    @BeforeAll
    static void shortenTheInPassRetry() {
        previousCrossRetryCount = DirigibleConfig.SYNCHRONIZER_CROSS_RETRY_COUNT.getStringValue();
        previousCrossRetryInterval = DirigibleConfig.SYNCHRONIZER_CROSS_RETRY_INTERVAL_MILLIS.getStringValue();
        DirigibleConfig.SYNCHRONIZER_CROSS_RETRY_COUNT.setStringValue(CROSS_RETRY_COUNT);
        DirigibleConfig.SYNCHRONIZER_CROSS_RETRY_INTERVAL_MILLIS.setStringValue(CROSS_RETRY_INTERVAL_MILLIS);
    }

    @AfterAll
    static void restoreTheInPassRetry() {
        DirigibleConfig.SYNCHRONIZER_CROSS_RETRY_COUNT.setStringValue(previousCrossRetryCount);
        DirigibleConfig.SYNCHRONIZER_CROSS_RETRY_INTERVAL_MILLIS.setStringValue(previousCrossRetryInterval);
    }

    @Test
    void anIntegerKeyAndTheForeignKeyInAnotherProjectWidenToLong() throws Exception {
        write(CITIES_LOCATION, citiesSchema("INTEGER"));
        synchronizationProcessor.forceProcessSynchronizers();
        write(CUSTOMERS_LOCATION, customersSchema("INTEGER"));
        synchronizationProcessor.forceProcessSynchronizers();
        execute("INSERT INTO \"" + CITY_TABLE + "\" (\"CITY_NAME\") VALUES ('Sofia')");
        execute("INSERT INTO \"" + CITY_TABLE + "\" (\"CITY_NAME\") VALUES ('Plovdiv')");
        execute("INSERT INTO \"" + CUSTOMER_TABLE + "\" (\"CUSTOMER_ID\", \"CUSTOMER_CITY\") VALUES (1, 1)");

        write(CITIES_LOCATION, citiesSchema("BIGINT"));
        write(CUSTOMERS_LOCATION, customersSchema("BIGINT"));
        synchronizationProcessor.forceProcessSynchronizers();

        assertSettled(CITIES_LOCATION);
        assertSettled(CUSTOMERS_LOCATION);
        assertThat(columnType(CITY_TABLE, "CITY_ID")).as("the key is a BIGINT")
                                                     .isEqualTo(Types.BIGINT);
        assertThat(columnType(CUSTOMER_TABLE, "CUSTOMER_CITY")).as("the foreign key column in the other project is a BIGINT")
                                                               .isEqualTo(Types.BIGINT);
        execute("INSERT INTO \"" + CITY_TABLE + "\" (\"CITY_ID\", \"CITY_NAME\") VALUES (" + BERLIN + ", 'Berlin')");
        execute("INSERT INTO \"" + CUSTOMER_TABLE + "\" (\"CUSTOMER_ID\", \"CUSTOMER_CITY\") VALUES (2, " + BERLIN + ")");
        assertThat(longValue("SELECT \"CUSTOMER_CITY\" FROM \"" + CUSTOMER_TABLE + "\" WHERE \"CUSTOMER_ID\" = 2")).isEqualTo(BERLIN);
        assertThat(longValue("SELECT COUNT(*) FROM \"" + CITY_TABLE + "\"")).as("the rows are kept")
                                                                            .isEqualTo(3);

        execute("INSERT INTO \"" + CITY_TABLE + "\" (\"CITY_NAME\") VALUES ('Varna')");
        assertThat(longValue("SELECT \"CITY_ID\" FROM \"" + CITY_TABLE + "\" WHERE \"CITY_NAME\" = 'Varna'")).as(
                "the key is still an identity, its counter kept")
                                                                                                             .isEqualTo(3);
    }

    @Test
    void aNarrowingIsRefusedNamingTheTableAndTheColumn() throws Exception {
        write(CODES_LOCATION, codesSchema("BIGINT", 50));
        synchronizationProcessor.forceProcessSynchronizers();
        execute("INSERT INTO \"" + CODE_TABLE + "\" VALUES (1, " + BERLIN + ", 'Berlin')");

        write(CODES_LOCATION, codesSchema("INTEGER", 20));
        synchronizationProcessor.forceProcessSynchronizers();

        Schema schema = schema(CODES_LOCATION);
        assertThat(schema.getLifecycle()).as("the narrowing fails the schema")
                                         .isEqualTo(ArtefactLifecycle.FAILED);
        assertThat(schema.getError())
                                     .contains("Column [CODE_VALUE] of table [" + CODE_TABLE
                                             + "] is BIGINT in the database and is declared INTEGER")
                                     .contains("Column [CODE_LABEL] of table [" + CODE_TABLE
                                             + "] is VARCHAR(50) in the database and is declared VARCHAR(20)")
                                     .contains("a narrower type is never applied");
        assertThat(columnType(CODE_TABLE, "CODE_VALUE")).as("the column keeps its type")
                                                        .isEqualTo(Types.BIGINT);
        assertThat(longValue("SELECT \"CODE_VALUE\" FROM \"" + CODE_TABLE + "\" WHERE \"CODE_ID\" = 1")).as("and its value")
                                                                                                        .isEqualTo(BERLIN);
    }

    /**
     * PostgreSQL refuses to change the type of a column a view reads (#9875): the view a schema
     * declares, and the view of a {@code .view} file reading a {@code .table}, are dropped and created
     * again around the widening, and read a value past the INTEGER range afterwards. H2 widens the
     * column under them by itself.
     */
    @Test
    void theDeclaredViewsReadingAWidenedColumnAreCreatedAgain() throws Exception {
        write(STOCK_LOCATION, stockSchema("INTEGER"));
        write(LOTS_LOCATION, lotsTable("INTEGER"));
        write(LOTS_VIEW_LOCATION,
                """
                        { "name": "WIDENING_LOT_TOTAL", "type": "VIEW", "query": "SELECT SUM(\\"LOT_QTY\\") AS \\"TOTAL\\" FROM \\"WIDENING_LOT\\"" }
                        """);
        synchronizationProcessor.forceProcessSynchronizers();
        execute("INSERT INTO \"" + STOCK_TABLE + "\" VALUES (1, 5)");
        execute("INSERT INTO \"" + LOT_TABLE + "\" VALUES (1, 5)");

        write(STOCK_LOCATION, stockSchema("BIGINT"));
        write(LOTS_LOCATION, lotsTable("BIGINT"));
        synchronizationProcessor.forceProcessSynchronizers();

        assertSettled(STOCK_LOCATION);
        assertThat(tableService.findByLocation(LOTS_LOCATION)).singleElement()
                                                              .satisfies(table -> assertThat(
                                                                      table.getLifecycle()).as("%s settles: %s", LOTS_LOCATION,
                                                                              table.getError())
                                                                                           .isIn(ArtefactLifecycle.CREATED,
                                                                                                   ArtefactLifecycle.UPDATED));
        assertThat(columnType(STOCK_TABLE, "STOCK_QTY")).isEqualTo(Types.BIGINT);
        assertThat(columnType(LOT_TABLE, "LOT_QTY")).isEqualTo(Types.BIGINT);
        execute("INSERT INTO \"" + STOCK_TABLE + "\" VALUES (2, " + BERLIN + ")");
        execute("INSERT INTO \"" + LOT_TABLE + "\" VALUES (2, " + BERLIN + ")");
        assertThat(longValue("SELECT \"STOCK_QTY\" FROM \"WIDENING_STOCK_VIEW\" WHERE \"STOCK_ID\" = 2")).isEqualTo(BERLIN);
        assertThat(longValue("SELECT \"TOTAL\" FROM \"WIDENING_LOT_TOTAL\"")).isEqualTo(BERLIN + 5);
    }

    private static String stockSchema(String quantityType) {
        return """
                {
                    "schema": {
                        "structures": [
                            {
                                "name": "WIDENING_STOCK",
                                "type": "TABLE",
                                "columns": [
                                    { "type": "INTEGER", "primaryKey": true, "name": "STOCK_ID" },
                                    { "type": "%s", "nullable": true, "name": "STOCK_QTY" }
                                ]
                            },
                            {
                                "name": "WIDENING_STOCK_VIEW",
                                "type": "VIEW",
                                "columns": [ { "query": "SELECT \\"STOCK_ID\\", \\"STOCK_QTY\\" FROM \\"WIDENING_STOCK\\"" } ]
                            }
                        ]
                    }
                }
                """.formatted(quantityType);
    }

    private static String lotsTable(String quantityType) {
        return """
                {
                    "name": "WIDENING_LOT",
                    "type": "TABLE",
                    "columns": [
                        { "type": "INTEGER", "primaryKey": true, "nullable": false, "name": "LOT_ID" },
                        { "type": "%s", "nullable": true, "name": "LOT_QTY" }
                    ]
                }
                """.formatted(quantityType);
    }

    private static String citiesSchema(String keyType) {
        return """
                {
                    "schema": {
                        "structures": [
                            {
                                "name": "WIDENING_CITY",
                                "type": "TABLE",
                                "columns": [
                                    { "type": "%s", "primaryKey": true, "identity": true, "name": "CITY_ID" },
                                    { "type": "VARCHAR", "length": 50, "nullable": true, "name": "CITY_NAME" }
                                ]
                            }
                        ]
                    }
                }
                """.formatted(keyType);
    }

    private static String customersSchema(String cityType) {
        return """
                {
                    "schema": {
                        "structures": [
                            {
                                "name": "WIDENING_CUSTOMER",
                                "type": "TABLE",
                                "columns": [
                                    { "type": "INTEGER", "primaryKey": true, "name": "CUSTOMER_ID" },
                                    { "type": "%s", "nullable": true, "name": "CUSTOMER_CITY" }
                                ]
                            },
                            {
                                "name": "WideningCustomer_City",
                                "type": "foreignKey",
                                "table": "WIDENING_CUSTOMER",
                                "constraintName": "WideningCustomer_City",
                                "columns": "CUSTOMER_CITY",
                                "referencedTable": "WIDENING_CITY",
                                "referencedColumns": "CITY_ID"
                            }
                        ]
                    }
                }
                """.formatted(cityType);
    }

    private static String codesSchema(String valueType, int labelLength) {
        return """
                {
                    "schema": {
                        "structures": [
                            {
                                "name": "WIDENING_CODE",
                                "type": "TABLE",
                                "columns": [
                                    { "type": "INTEGER", "primaryKey": true, "name": "CODE_ID" },
                                    { "type": "%s", "nullable": true, "name": "CODE_VALUE" },
                                    { "type": "VARCHAR", "length": %d, "nullable": true, "name": "CODE_LABEL" }
                                ]
                            }
                        ]
                    }
                }
                """.formatted(valueType, labelLength);
    }

    private void assertSettled(String location) {
        Schema schema = schema(location);
        assertThat(schema.getLifecycle()).as("%s settles: %s", location, schema.getError())
                                         .isIn(ArtefactLifecycle.CREATED, ArtefactLifecycle.UPDATED);
    }

    private Schema schema(String location) {
        List<Schema> schemas = schemaService.findByLocation(location);
        assertThat(schemas).as("the schema artefact of %s", location)
                           .hasSize(1);
        return schemas.get(0);
    }

    private void write(String location, String content) {
        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + location, content.getBytes(StandardCharsets.UTF_8), false,
                "text/plain", true);
    }

    private int columnType(String table, String column) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                ResultSet columns = connection.getMetaData()
                                              .getColumns(null, connection.getSchema(), table, column)) {
            assertThat(columns.next()).as("column %s of %s", column, table)
                                      .isTrue();
            return columns.getInt(5);
        }
    }

    private long longValue(String sql) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(sql)) {
            assertThat(rs.next()).as("a row for %s", sql)
                                 .isTrue();
            return rs.getLong(1);
        }
    }

    private void execute(String sql) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    @AfterEach
    void cleanup() throws Exception {
        for (String location : List.of(CUSTOMERS_LOCATION, CITIES_LOCATION, CODES_LOCATION, STOCK_LOCATION, LOTS_VIEW_LOCATION,
                LOTS_LOCATION)) {
            String path = IRepositoryStructure.PATH_REGISTRY_PUBLIC + location;
            if (repository.hasResource(path)) {
                repository.removeResource(path);
            }
        }
        synchronizationProcessor.forceProcessSynchronizers();
        // the synchronizer keeps the data of a removed table, so drop the tables for the next run
        execute("DROP TABLE IF EXISTS \"" + CUSTOMER_TABLE + "\"");
        execute("DROP TABLE IF EXISTS \"" + CITY_TABLE + "\"");
        execute("DROP TABLE IF EXISTS \"" + CODE_TABLE + "\"");
        execute("DROP VIEW IF EXISTS \"WIDENING_STOCK_VIEW\"");
        execute("DROP VIEW IF EXISTS \"WIDENING_LOT_TOTAL\"");
        execute("DROP TABLE IF EXISTS \"" + STOCK_TABLE + "\"");
        execute("DROP TABLE IF EXISTS \"" + LOT_TABLE + "\"");
    }
}
