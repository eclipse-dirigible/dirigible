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

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableColumn;
import org.eclipse.dirigible.components.database.DatabaseSystemDeterminer;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The floor of an identity column's generated values (dirigible #9275). The floor is the identity's
 * START value in the database itself: a create emits it ({@code START WITH}), an alter brings a
 * live table's identity to the start its definition declares, and a seed import - which writes keys
 * of its own and then restarts the counter past them - reads it back and never restarts the counter
 * below it. Keeping the floor in the database makes it the one source every writer reads, whichever
 * module imported the rows.
 *
 * <p>
 * H2 and PostgreSQL carry a start value. MSSQL tables get no identity at all (see
 * {@link TableCreateProcessor}), so there is no floor to keep; any other database refuses a
 * declared floor rather than create a counter that starts somewhere else.
 */
public final class IdentityFloors {

    private static final Logger logger = LoggerFactory.getLogger(IdentityFloors.class);

    private static final String START_SQL =
            "SELECT IDENTITY_START FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND COLUMN_NAME = ?";

    private static final String BASE_SQL =
            "SELECT IDENTITY_BASE FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND COLUMN_NAME = ?";

    private static final String SEQUENCE_SQL = "SELECT pg_get_serial_sequence(?, ?)";

    private static final String MAXIMUM_SQL =
            "SELECT COLUMN_NAME, DATA_TYPE, IDENTITY_MAXIMUM FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND IDENTITY_MAXIMUM IS NOT NULL";

    /** The largest value of the H2 types an identity counts in, by the name the catalog reports. */
    private static final Map<String, Long> TYPE_MAXIMUM = Map.of("TINYINT", (long) Byte.MAX_VALUE, "SMALLINT", (long) Short.MAX_VALUE,
            "INTEGER", (long) Integer.MAX_VALUE, "BIGINT", Long.MAX_VALUE);

    private IdentityFloors() {}

    /**
     * The start value of a live identity column - the floor its generated values never go below.
     *
     * @param connection the connection
     * @param schema the table's schema, or null for the connection's current one
     * @param table the table name as the database stores it
     * @param column the column name as the database stores it
     * @return the start value, or null when the column is not an identity or the database keeps no
     *         start value the platform reads
     * @throws SQLException when the catalog cannot be read
     */
    public static Long liveStart(Connection connection, String schema, String table, String column) throws SQLException {
        DatabaseSystem databaseSystem = DatabaseSystemDeterminer.determine(connection);
        if (!databaseSystem.isH2() && !databaseSystem.isPostgreSQL()) {
            return null;
        }
        try (PreparedStatement statement = connection.prepareStatement(START_SQL)) {
            statement.setString(1, schema != null ? schema : connection.getSchema());
            statement.setString(2, table);
            statement.setString(3, column);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                // PostgreSQL reports it as character data, H2 as a number
                String start = resultSet.getString(1);
                return start == null || start.isBlank() ? null : Long.valueOf(start.trim());
            }
        }
    }

    /**
     * The value a live identity column hands out next - where its counter stands (dirigible #9598). A
     * restart below it would hand out again the id of a record deleted since, so every restart takes at
     * least this value.
     *
     * @param connection the connection
     * @param schema the table's schema, or null for the connection's current one
     * @param table the table name as the database stores it
     * @param column the column name as the database stores it
     * @return the next value, or null when the column is not an identity or the database keeps no
     *         counter the platform reads
     * @throws SQLException when the catalog cannot be read
     */
    public static Long liveNext(Connection connection, String schema, String table, String column) throws SQLException {
        DatabaseSystem databaseSystem = DatabaseSystemDeterminer.determine(connection);
        String tableSchema = schema != null ? schema : connection.getSchema();
        if (databaseSystem.isH2()) {
            try (PreparedStatement statement = connection.prepareStatement(BASE_SQL)) {
                statement.setString(1, tableSchema);
                statement.setString(2, table);
                statement.setString(3, column);
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (!resultSet.next()) {
                        return null;
                    }
                    long base = resultSet.getLong(1);
                    return resultSet.wasNull() ? null : base;
                }
            }
        }
        if (databaseSystem.isPostgreSQL()) {
            return postgresNext(connection, tableSchema, table, column);
        }
        return null;
    }

    /**
     * The next value of a PostgreSQL identity's sequence: its last value, plus one once it was used.
     */
    private static Long postgresNext(Connection connection, String schema, String table, String column) throws SQLException {
        String sequence;
        try (PreparedStatement statement = connection.prepareStatement(SEQUENCE_SQL)) {
            statement.setString(1, "\"" + schema.replace("\"", "\"\"") + "\".\"" + table.replace("\"", "\"\"") + "\"");
            statement.setString(2, column);
            try (ResultSet resultSet = statement.executeQuery()) {
                sequence = resultSet.next() ? resultSet.getString(1) : null;
            }
        }
        if (sequence == null) {
            return null;
        }
        // the name pg_get_serial_sequence answers is already quoted where it needs to be
        try (PreparedStatement statement = connection.prepareStatement("SELECT last_value, is_called FROM " + sequence);
                ResultSet resultSet = statement.executeQuery()) {
            if (!resultSet.next()) {
                return null;
            }
            long last = resultSet.getLong(1);
            return resultSet.getBoolean(2) ? last + 1L : last;
        }
    }

    /**
     * Brings the identity of a live table to the floor its definition declares - a floor added to a
     * table that already exists. The start value is changed, and the counter restarted at
     * {@code max(MAX(column) + 1, floor, counter)}, so the next generated value is at or above the
     * floor without meeting a row already there, and never below where the counter stood (dirigible
     * #9598). A column whose start already is the floor is left alone.
     *
     * @param connection the connection
     * @param quotedTableName the table name, quoted
     * @param tableModel the definition
     * @throws SQLException when the database refuses the change, or keeps no start value for a column
     *         that declares a floor
     */
    static void reconcile(Connection connection, String quotedTableName, Table tableModel) throws SQLException {
        DatabaseSystem databaseSystem = null;
        for (TableColumn column : tableModel.getColumns()) {
            Long floor = column.getIdentityStart();
            if (floor == null || !column.isAutoincrement()) {
                continue;
            }
            if (databaseSystem == null) {
                databaseSystem = DatabaseSystemDeterminer.determine(connection);
            }
            if (databaseSystem.isMSSQL()) {
                return;
            }
            Long live = liveStart(connection, null, tableModel.getName(), column.getName());
            if (live == null) {
                throw new SQLException("Column [" + column.getName() + "] of table " + quotedTableName + " declares identityStart [" + floor
                        + "] but the database keeps no identity start for it on " + databaseSystem);
            }
            if (live.equals(floor)) {
                continue;
            }
            String quotedColumn = "\"" + column.getName() + "\"";
            String setStart = databaseSystem.isH2() ? " SET GENERATED BY DEFAULT START WITH " : " SET START WITH ";
            execute(connection, "ALTER TABLE " + quotedTableName + " ALTER COLUMN " + quotedColumn + setStart + floor);
            Long counter = liveNext(connection, null, tableModel.getName(), column.getName());
            long next =
                    Math.max(Math.max(nextAfterRows(connection, quotedTableName, quotedColumn), floor), counter != null ? counter : floor);
            execute(connection, "ALTER TABLE " + quotedTableName + " ALTER COLUMN " + quotedColumn + " RESTART WITH " + next);
            logger.info("Identity [{}] of table {} starts at [{}] (was [{}]); its counter is at [{}]", column.getName(), quotedTableName,
                    floor, live, next);
        }
    }

    /**
     * Gives the identities of a live table the range of their columns' types (#9312). H2 keeps the
     * bounds an identity was created with when its column is widened - an INTEGER identity widened to
     * BIGINT still ends at 2147483647 - and refuses a start or a restart past them, a floor included.
     * An identity that ends below its type's maximum is one widened this way, by this alter or by a
     * release that left the bounds behind, and is given the full range whether or not it declares a
     * floor. One that ends where its type does is left alone, so the change is made once. PostgreSQL
     * widens the identity's sequence with the column.
     *
     * @param connection the connection
     * @param table the table name as the database stores it
     * @throws SQLException when the catalog cannot be read or the database refuses the change
     */
    static void widen(Connection connection, String table) throws SQLException {
        if (!DatabaseSystemDeterminer.determine(connection)
                                     .isH2()) {
            return;
        }
        List<String> columns = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(MAXIMUM_SQL)) {
            statement.setString(1, connection.getSchema());
            statement.setString(2, table);
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    Long typeMaximum = TYPE_MAXIMUM.get(resultSet.getString(2));
                    if (typeMaximum != null && resultSet.getLong(3) < typeMaximum) {
                        columns.add(resultSet.getString(1));
                    }
                }
            }
        }
        for (String column : columns) {
            execute(connection, "ALTER TABLE \"" + table + "\" ALTER COLUMN \"" + column + "\" SET NO MAXVALUE");
            logger.info("Identity [{}] of table [{}] has the range of its type", column, table);
        }
    }

    private static long nextAfterRows(Connection connection, String quotedTableName, String quotedColumn) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT MAX(" + quotedColumn + ") FROM " + quotedTableName);
                ResultSet resultSet = statement.executeQuery()) {
            resultSet.next();
            long max = resultSet.getLong(1);
            return resultSet.wasNull() ? 1L : max + 1L;
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }
}
