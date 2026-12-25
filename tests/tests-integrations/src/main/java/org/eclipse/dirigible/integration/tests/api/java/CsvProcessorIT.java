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
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

// One Dirigible boot for the whole class: each method cleans up after itself (or creates only
// collision-free state), so the per-method context reset inherited from IntegrationTest would only
// add boot time per test.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
public class CsvProcessorIT extends IntegrationTest {

    /** The default data source name. */
    @Autowired
    @DefaultDataSourceName
    private String defaultDataSourceName;

    /** The data source manager. */
    @Autowired
    private DataSourcesManager dataSourceManager;

    /** The csvim processor. */
    @Autowired
    private CsvimProcessor csvimProcessor;

    /**
     * Import strict.
     *
     * @throws SQLException the SQL exception
     */
    @Test
    public void importStrict() throws SQLException {
        try (Connection connection = dataSourceManager.getDefaultDataSource()
                                                      .getConnection()) {
            connection.createStatement()
                      .execute("CREATE TABLE \"CSV_A\" (\"A1\" INT PRIMARY KEY, \"A2\" VARCHAR(20), \"A3\" VARCHAR(20))");
            try {
                csvimProcessor.setStrictMode(true);
                byte[] content = "A1,A2,A3\n1,a2_1,a3_1\n2,a2_2,a3_2".getBytes();
                CsvFile csvFile = new CsvFile(null, "CSV_A", null, "import", true, true, ",", "\"", null, false, null);
                csvimProcessor.process(csvFile, content, defaultDataSourceName);
                ResultSet rs = connection.createStatement()
                                         .executeQuery("SELECT COUNT(*) FROM \"CSV_A\"");
                if (rs.next()) {
                    int c = rs.getInt(1);
                    assertEquals(2, c, "No data has been imported from CSV file CSV_A.csv");
                } else {
                    fail("No data has been imported from CSV file CSV_A.csv");
                }
            } catch (Exception e) {
                fail(e.getMessage(), e);
            } finally {
                connection.createStatement()
                          .execute("DROP TABLE \"CSV_A\"");
            }

        }
    }

    /**
     * Import strict negative.
     *
     * @throws SQLException the SQL exception
     */
    @Test
    public void importStrictNegative() throws SQLException {
        try (Connection connection = dataSourceManager.getDefaultDataSource()
                                                      .getConnection()) {
            connection.createStatement()
                      .execute("CREATE TABLE \"CSV_A\" (\"A1\" INT PRIMARY KEY, \"A2\" VARCHAR(20), \"A3\" VARCHAR(20))");
            try {
                csvimProcessor.setStrictMode(true);
                byte[] content = "A1,A2\n1,a2_1\n2,a2_2".getBytes();
                CsvFile csvFile = new CsvFile(null, "CSV_A", null, "import", true, true, ",", "\"", null, false, null);
                try {
                    csvimProcessor.process(csvFile, content, defaultDataSourceName);
                } catch (Exception e) {
                    //
                }
                ResultSet rs = connection.createStatement()
                                         .executeQuery("SELECT COUNT(*) FROM \"CSV_A\"");
                if (rs.next()) {
                    int c = rs.getInt(1);
                    assertEquals(0, c, "Data has been imported from CSV file CSV_A.csv in a strict mode and wrong CSV file");
                }
            } catch (Exception e) {
                fail(e.getMessage(), e);
            } finally {
                connection.createStatement()
                          .execute("DROP TABLE \"CSV_A\"");
            }

        }
    }

    /**
     * Import strict negative.
     *
     * @throws SQLException the SQL exception
     */
    @Test
    public void importNonStrictMode() throws SQLException {
        try (Connection connection = dataSourceManager.getDefaultDataSource()
                                                      .getConnection()) {
            connection.createStatement()
                      .execute("CREATE TABLE \"CSV_A\" (\"A1\" INT PRIMARY KEY, \"A2\" VARCHAR(20), \"A3\" VARCHAR(20))");
            try {
                csvimProcessor.setStrictMode(false);
                byte[] content = "A1,A2\n1,a2_1\n2,a2_2".getBytes();
                CsvFile csvFile = new CsvFile(null, "CSV_A", null, "import", true, true, ",", "\"", null, false, null);
                try {
                    csvimProcessor.process(csvFile, content, defaultDataSourceName);
                } catch (Exception e) {
                    //
                }
                ResultSet rs = connection.createStatement()
                                         .executeQuery("SELECT COUNT(*) FROM \"CSV_A\"");
                if (rs.next()) {
                    int c = rs.getInt(1);
                    assertEquals(2, c, "No data has been imported from CSV file CSV_A.csv");
                } else {
                    fail("No data has been imported from CSV file CSV_A.csv");
                }
            } catch (Exception e) {
                fail(e.getMessage(), e);
            } finally {
                connection.createStatement()
                          .execute("DROP TABLE \"CSV_A\"");
            }

        }
    }

    /**
     * Import strict negative.
     *
     * @throws SQLException the SQL exception
     */
    @Test
    public void importNonStrictModeScrumbled() throws SQLException {
        try (Connection connection = dataSourceManager.getDefaultDataSource()
                                                      .getConnection()) {
            connection.createStatement()
                      .execute("CREATE TABLE \"CSV_A\" (\"A1\" INT PRIMARY KEY, \"A2\" VARCHAR(20), \"A3\" VARCHAR(20))");
            try {
                csvimProcessor.setStrictMode(false);
                byte[] content = "A1,A3,A2,A4\n1,a3_1,a2_1,a4_1\n2,a3_2,a2_3,a4_1".getBytes();
                CsvFile csvFile = new CsvFile(null, "CSV_A", null, "import", true, true, ",", "\"", null, false, null);
                try {
                    csvimProcessor.process(csvFile, content, defaultDataSourceName);
                } catch (Exception e) {
                    //
                }
                ResultSet rs = connection.createStatement()
                                         .executeQuery("SELECT COUNT(*) FROM \"CSV_A\"");
                if (rs.next()) {
                    int c = rs.getInt(1);
                    assertEquals(2, c, "No data has been imported from CSV file CSV_A.csv");

                    rs = connection.createStatement()
                                   .executeQuery("SELECT * FROM \"CSV_A\"");
                    if (rs.next()) {
                        assertEquals("a2_1", rs.getString("A2"));
                        assertEquals("a3_1", rs.getString("A3"));
                    }
                } else {
                    fail("No data has been imported from CSV file CSV_A.csv");
                }
            } catch (Exception e) {
                fail(e.getMessage(), e);
            } finally {
                connection.createStatement()
                          .execute("DROP TABLE \"CSV_A\"");
            }

        }
    }

    /**
     * A timestamp with an offset is stored as the moment it names, whichever form it is written in.
     *
     * @throws Exception if the import or the read fails
     */
    @Test
    public void importTimestampsWithAnOffset() throws Exception {
        try (Connection connection = dataSourceManager.getDefaultDataSource()
                                                      .getConnection();
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE \"CSV_T\" (\"T1\" INT PRIMARY KEY, \"T2\" TIMESTAMP)");
            try {
                csvimProcessor.setStrictMode(true);
                byte[] content = ("T1,T2\n1,2026-11-02T10:30:00+02:00\n2,2026-11-02 10:30:00 +0200\n"
                        + "3,2026/11/02 10:30:00 +0200\n4,2026-11-02 10:30:00").getBytes(StandardCharsets.UTF_8);
                CsvFile csvFile = new CsvFile(null, "CSV_T", null, "import", true, true, ",", "\"", null, false, null);
                csvimProcessor.process(csvFile, content, defaultDataSourceName);

                List<Timestamp> stored = new ArrayList<>();
                try (ResultSet rs = statement.executeQuery("SELECT \"T2\" FROM \"CSV_T\" ORDER BY \"T1\"")) {
                    while (rs.next()) {
                        stored.add(rs.getTimestamp(1));
                    }
                }
                Timestamp moment = Timestamp.from(Instant.parse("2026-11-02T08:30:00Z"));
                assertEquals(List.of(moment, moment, moment, Timestamp.valueOf("2026-11-02 10:30:00")), stored);
            } finally {
                statement.execute("DROP TABLE \"CSV_T\"");
            }
        }
    }
}
