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
import java.util.List;

import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.service.SchemaService;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A DECIMAL column declared with scale 0 is created with scale 0, and a table that already has it
 * as {@code DECIMAL(5,2)} - written by a release that dropped the 0 - takes the declared scale on
 * the next publish while the column holds whole numbers only, instead of failing the schema as a
 * narrowing on every boot (#9329). A value with a fraction is never cut: the schema is refused.
 */
class DecimalScaleZeroIT extends IntegrationTest {

    private static final String LOCATION = "/decimal-scale-zero-it/units.schema";

    private static final String TABLE = "SCALE_ZERO_UNIT";

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Autowired
    private SchemaService schemaService;

    @Test
    void aDeclaredScaleOfZeroIsCreatedAndAltersCleanly() throws Exception {
        write(schema(false));
        synchronizationProcessor.forceProcessSynchronizers();
        assertSettled();
        assertThat(scale("UNITS")).as("created with the declared scale")
                                  .isZero();

        write(schema(true));
        synchronizationProcessor.forceProcessSynchronizers();
        assertSettled();
        assertThat(scale("UNITS")).isZero();
    }

    @Test
    void aTableCreatedWithTheDefaultScaleTakesTheDeclaredScaleWhileItHoldsWholeNumbers() throws Exception {
        execute("CREATE TABLE \"" + TABLE + "\" (\"ID\" INTEGER NOT NULL PRIMARY KEY, \"UNITS\" DECIMAL(5,2))");
        execute("INSERT INTO \"" + TABLE + "\" VALUES (1, 12.00)");

        write(schema(true));
        synchronizationProcessor.forceProcessSynchronizers();

        assertSettled();
        assertThat(scale("UNITS")).as("the column takes the declared scale")
                                  .isZero();
        assertThat(value("SELECT \"UNITS\" FROM \"" + TABLE + "\" WHERE \"ID\" = 1")).as("and keeps its value")
                                                                                     .isEqualTo("12");
        assertThat(scale("EXTRA")).as("the new column of the same publish is added")
                                  .isZero();
    }

    @Test
    void aValueWithAFractionIsNeverCut() throws Exception {
        execute("CREATE TABLE \"" + TABLE + "\" (\"ID\" INTEGER NOT NULL PRIMARY KEY, \"UNITS\" DECIMAL(5,2))");
        execute("INSERT INTO \"" + TABLE + "\" VALUES (1, 12.50)");

        write(schema(false));
        synchronizationProcessor.forceProcessSynchronizers();

        Schema schema = schema();
        assertThat(schema.getLifecycle()).isEqualTo(ArtefactLifecycle.FAILED);
        assertThat(schema.getError()).contains(
                "Column [UNITS] of table [" + TABLE + "] is DECIMAL(5,2) in the database" + " and is declared DECIMAL(5,0)");
        assertThat(scale("UNITS")).isEqualTo(2);
        assertThat(value("SELECT \"UNITS\" FROM \"" + TABLE + "\" WHERE \"ID\" = 1")).isEqualTo("12.50");
    }

    private static String schema(boolean withExtraColumn) {
        String extra = withExtraColumn
                ? ",\n { \"type\": \"DECIMAL\", \"precision\": \"5\", \"scale\": \"0\", \"nullable\": true, \"name\": \"EXTRA\" }"
                : "";
        return """
                {
                    "schema": {
                        "structures": [
                            {
                                "name": "SCALE_ZERO_UNIT",
                                "type": "TABLE",
                                "columns": [
                                    { "type": "INTEGER", "primaryKey": true, "name": "ID" },
                                    { "type": "DECIMAL", "precision": "5", "scale": "0", "nullable": true, "name": "UNITS" }%s
                                ]
                            }
                        ]
                    }
                }
                """.formatted(extra);
    }

    private void assertSettled() {
        Schema schema = schema();
        assertThat(schema.getLifecycle()).as("the schema settles: %s", schema.getError())
                                         .isIn(ArtefactLifecycle.CREATED, ArtefactLifecycle.UPDATED);
    }

    private Schema schema() {
        List<Schema> schemas = schemaService.findByLocation(LOCATION);
        assertThat(schemas).hasSize(1);
        return schemas.get(0);
    }

    private void write(String content) {
        repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + LOCATION, content.getBytes(StandardCharsets.UTF_8), false,
                "text/plain", true);
    }

    private int scale(String column) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                ResultSet columns = connection.getMetaData()
                                              .getColumns(null, connection.getSchema(), TABLE, column)) {
            assertThat(columns.next()).as("column %s", column)
                                      .isTrue();
            return columns.getInt("DECIMAL_DIGITS");
        }
    }

    private String value(String sql) throws Exception {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(sql)) {
            assertThat(rs.next()).isTrue();
            return rs.getBigDecimal(1)
                     .toPlainString();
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
        String path = IRepositoryStructure.PATH_REGISTRY_PUBLIC + LOCATION;
        if (repository.hasResource(path)) {
            repository.removeResource(path);
        }
        synchronizationProcessor.forceProcessSynchronizers();
        execute("DROP TABLE IF EXISTS \"" + TABLE + "\"");
    }
}
