/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api.java;

import org.eclipse.dirigible.components.data.csvim.domain.CsvFile;
import org.eclipse.dirigible.components.data.csvim.processor.CsvimProcessor;
import org.eclipse.dirigible.components.data.sources.config.DefaultDataSourceName;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A CSV import into a schema other than the data source's own must leave the pooled connection it
 * borrowed in the schema it found it in (#8960). The import - reached by a .csvim publish and by
 * the schema import process - switched the connection to the target schema and returned it to the
 * DefaultDB pool that way, so the next borrower ran its unqualified SQL in the imported schema.
 */
class CsvimNonDefaultSchemaIT extends IntegrationTest {

    private static final String SCHEMA = "CSVIM_OTHER_SCHEMA";
    private static final String TABLE = "CSVIM_OTHER_T";
    private static final String PROBE = "CSVIM_DEFAULT_PROBE";

    @Autowired
    @DefaultDataSourceName
    private String defaultDataSourceName;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Autowired
    private CsvimProcessor csvimProcessor;

    @Test
    void importIntoAnotherSchemaLeavesThePooledConnectionInItsOwnSchema() throws Exception {
        DirigibleDataSource dataSource = dataSourcesManager.getDefaultDataSource();
        String defaultSchema;
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            defaultSchema = connection.getSchema();
            statement.execute("CREATE SCHEMA \"" + SCHEMA + "\"");
            statement.execute("CREATE TABLE \"" + SCHEMA + "\".\"" + TABLE + "\" (\"ID\" INTEGER PRIMARY KEY, \"NAME\" VARCHAR(10))");
            statement.execute("CREATE TABLE \"" + PROBE + "\" (\"ID\" INTEGER)");
        }
        try {
            CsvFile csvFile = new CsvFile(null, TABLE, SCHEMA, "import", true, true, ",", "\"", null, false, null);
            csvimProcessor.process(csvFile, "ID,NAME\n1,one\n2,two".getBytes(StandardCharsets.UTF_8), defaultDataSourceName);

            // Hikari hands a thread back the connection it returned last, so this is the one the import used
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                assertEquals(defaultSchema, connection.getSchema(), "The import left the pooled connection in its target schema");
                // an unqualified statement must still reach the data source's own schema
                statement.executeQuery("SELECT COUNT(*) FROM \"" + PROBE + "\"")
                         .close();
                try (ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM \"" + SCHEMA + "\".\"" + TABLE + "\"")) {
                    assertTrue(rs.next());
                    assertEquals(2, rs.getInt(1), "The rows must land in the schema the CSV names");
                }
            }
        } finally {
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                statement.execute("DROP TABLE \"" + defaultSchema + "\".\"" + PROBE + "\"");
                statement.execute("DROP SCHEMA \"" + SCHEMA + "\" CASCADE");
            }
        }
    }
}
