/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer.schema;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;

import javax.sql.DataSource;

import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.domain.View;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.database.DirigibleConnection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The views declared inside a {@code .schema}: a changed one replaces the one in the database also
 * when another view of the schema reads it, and one the database refuses fails the schema instead
 * of being logged and forgotten (#9840).
 */
class SchemaViewsTest {

    private static final String URL = "jdbc:h2:mem:schema_views;DB_CLOSE_DELAY=-1";

    private final DataSource dataSource = mock(DataSource.class);

    @BeforeEach
    void setUp() throws SQLException {
        when(dataSource.getConnection()).thenAnswer(invocation -> {
            DirigibleConnection connection = mock(DirigibleConnection.class, delegatesTo(DriverManager.getConnection(URL, "sa", "")));
            doReturn(DatabaseSystem.H2).when(connection)
                                       .getDatabaseSystem();
            return connection;
        });
        execute("CREATE TABLE \"CITY\" (\"ID\" INT, \"SIZE\" INT)");
        execute("INSERT INTO \"CITY\" VALUES (1, 10), (2, 20)");
    }

    @AfterEach
    void tearDown() throws SQLException {
        execute("DROP ALL OBJECTS");
    }

    @Test
    void aViewAnotherViewOfTheSchemaReadsIsReplacedWithItsColumns() throws SQLException {
        update(schema("SELECT \"ID\" FROM \"CITY\"", "SELECT \"ID\" as \"X\" FROM \"CITIES\""));
        assertEquals(3, sumOfReader());

        update(schema("SELECT \"SIZE\" FROM \"CITY\"", "SELECT \"SIZE\" as \"X\" FROM \"CITIES\""));

        assertEquals(30, sumOfReader());
    }

    @Test
    void aRefusedViewFailsTheSchemaUntilItHeals() throws SQLException {
        update(schema("SELECT \"ID\" FROM \"CITY\"", "SELECT \"ID\" as \"X\" FROM \"CITIES\""));
        execute("CREATE VIEW \"FOREIGN_READER\" AS SELECT \"ID\" FROM \"CITIES\"");
        Schema changed = schema("SELECT \"SIZE\" FROM \"CITY\"", "SELECT 1 as \"X\"");

        SQLException refusal = assertThrows(SQLException.class, () -> update(changed));

        assertTrue(refusal.getMessage()
                          .contains("CITIES")
                && refusal.getMessage()
                          .contains("FOREIGN_READER"),
                refusal.getMessage());
        assertEquals(1, sumOfReader(), "the refused view does not cost the schema its other views");
        execute("DROP VIEW \"FOREIGN_READER\"");
        assertDoesNotThrow(() -> create(changed));
    }

    @Test
    void aViewDeclaredBeforeTheOneItReadsIsCreatedToo() throws SQLException {
        Schema schema = schema("SELECT \"ID\" FROM \"LATER\"", "SELECT \"ID\" as \"X\" FROM \"CITIES\"");
        schema.getViews()
              .add(new View("/s.schema", "LATER", "", null, "view", null, "SELECT \"ID\" FROM \"CITY\""));

        create(schema);

        assertEquals(3, sumOfReader());
    }

    private static Schema schema(String cities, String reader) {
        Schema schema = new Schema("/s.schema", "s", "", Set.of());
        schema.getViews()
              .add(new View("/s.schema", "CITIES", "", null, "view", null, cities));
        schema.getViews()
              .add(new View("/s.schema", "READER", "", null, "view", null, reader));
        return schema;
    }

    private void update(Schema schema) throws SQLException {
        try (SchemaPassConnection connection = new SchemaPassConnection(dataSource)) {
            SchemaUpdateProcessor.execute(connection, schema);
        }
    }

    private void create(Schema schema) throws SQLException {
        try (SchemaPassConnection connection = new SchemaPassConnection(dataSource)) {
            SchemaCreateProcessor.execute(connection, schema);
        }
    }

    private static int sumOfReader() throws SQLException {
        try (Connection connection = DriverManager.getConnection(URL, "sa", "");
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT SUM(\"X\") FROM \"READER\"")) {
            rows.next();
            return rows.getInt(1);
        }
    }

    private static void execute(String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(URL, "sa", ""); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
