/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer.table;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableColumn;
import org.eclipse.dirigible.components.data.structures.synchronizer.TablesSynchronizer;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.junit.jupiter.api.Test;

/**
 * Whether a table is created or altered is decided by {@code existsTable}, whose lookup reads the
 * name as a pattern: an underscore matches any one character (#9874). On H2 here, on PostgreSQL in
 * {@link TableExistencePostgreSqlContainerTest}.
 */
class TableExistenceTest {

    /**
     * A connection to a schema of its own.
     *
     * @param name the name of the database or schema
     * @return the connection
     * @throws SQLException the SQL exception
     */
    Connection connect(String name) throws SQLException {
        return DriverManager.getConnection("jdbc:h2:mem:" + name, "sa", "");
    }

    /**
     * ORDERXITEM is no ORDER_ITEM: the table of the model is created, and ORDERXITEM is left as it was.
     */
    @Test
    void aTableThatDiffersAtTheUnderscoreIsNotAltered() throws SQLException {
        try (Connection connection = connect("exists_underscore")) {
            execute(connection, "CREATE TABLE \"ORDERXITEM\" (\"ID\" INTEGER)");

            assertFalse(SqlFactory.getNative(connection)
                                  .existsTable(connection, "ORDER_ITEM"),
                    "ORDERXITEM is taken for ORDER_ITEM");

            new TablesSynchronizer(null, null, null).executeTableUpdate(connection, orderItem());

            execute(connection, "INSERT INTO \"ORDER_ITEM\" (\"ID\", \"NAME\") VALUES (1, 'first')");
            assertEquals(1, columnCount(connection, "ORDERXITEM"), "ORDERXITEM is altered in place of ORDER_ITEM");
        }
    }

    /**
     * A view of the name is no table to alter, and the refusal says that a view holds the name.
     */
    @Test
    void aViewOfTheNameIsReportedAsAView() throws SQLException {
        try (Connection connection = connect("exists_view")) {
            execute(connection, "CREATE TABLE \"ORDERXITEM\" (\"ID\" INTEGER)");
            execute(connection, "CREATE VIEW \"ORDER_ITEM\" AS SELECT \"ID\" FROM \"ORDERXITEM\"");

            assertFalse(SqlFactory.getNative(connection)
                                  .existsTable(connection, "ORDER_ITEM"),
                    "a view is taken for a table");

            SQLException refusal = assertThrows(SQLException.class,
                    () -> new TablesSynchronizer(null, null, null).executeTableUpdate(connection, orderItem()));
            assertEquals("Table [ORDER_ITEM] cannot be created: the schema already holds a VIEW of that name", refusal.getMessage());
        }
    }

    /**
     * A table created unquoted is found by the name as written in either case: the database folds it
     * (H2 to upper case, PostgreSQL to lower case), and the platform's own tables are created so.
     */
    @Test
    void aTableCreatedUnquotedIsFound() throws SQLException {
        try (Connection connection = connect("exists_unquoted")) {
            execute(connection, "CREATE TABLE Order_Line (ID INTEGER)");

            assertTrue(SqlFactory.getNative(connection)
                                 .existsTable(connection, "ORDER_LINE"));
            assertTrue(SqlFactory.getNative(connection)
                                 .existsTable(connection, "order_line"));
        }
    }

    private static Table orderItem() {
        Table table = new Table("ORDER_ITEM");
        table.setSchema(null);
        new TableColumn("ID", "INTEGER", null, false, true, table);
        new TableColumn("NAME", "VARCHAR", "20", table);
        return table;
    }

    private static int columnCount(Connection connection, String table) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT * FROM \"" + table + "\"")) {
            return rows.getMetaData()
                       .getColumnCount();
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
