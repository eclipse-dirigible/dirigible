/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.export;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * The counters of a tenant's schema: for every identity column and every sequence, the value the
 * next insert gets.
 *
 * <p>
 * They are <b>read from the database, never computed from the rows</b>. {@code MAX(column) + 1} is
 * not a table's counter: once its newest rows were deleted, that gives a number out again which the
 * source had already given out - to a document, a printed invoice, another system.
 *
 * <p>
 * Read on H2 and on PostgreSQL. Another database system answers empty: an export that must carry
 * the counters refuses to run there, and one that need not leaves them out.
 */
@Component
@Conditional(TenantExportEnabledCondition.class)
public class TenantExportCounters {

    private static final String H2_IDENTITIES = "SELECT TABLE_NAME, COLUMN_NAME, IDENTITY_BASE FROM INFORMATION_SCHEMA.COLUMNS"
            + " WHERE TABLE_SCHEMA = ? AND IS_IDENTITY = 'YES' ORDER BY TABLE_NAME, COLUMN_NAME";

    private static final String H2_SEQUENCES =
            "SELECT SEQUENCE_NAME, BASE_VALUE FROM INFORMATION_SCHEMA.SEQUENCES WHERE SEQUENCE_SCHEMA = ? ORDER BY SEQUENCE_NAME";

    /**
     * Every sequence of a schema with its step and, when a column owns it (a serial's {@code a}uto
     * dependency, an identity's {@code i}nternal one), that column.
     */
    private static final String POSTGRESQL_SEQUENCES = "SELECT s.relname, q.seqincrement, t.relname, a.attname FROM pg_class s"
            + " JOIN pg_namespace n ON n.oid = s.relnamespace JOIN pg_sequence q ON q.seqrelid = s.oid"
            + " LEFT JOIN pg_depend d ON d.classid = 'pg_class'::regclass AND d.objid = s.oid"
            + " AND d.refclassid = 'pg_class'::regclass AND d.refobjsubid > 0 AND d.deptype IN ('a', 'i')"
            + " LEFT JOIN pg_class t ON t.oid = d.refobjid"
            + " LEFT JOIN pg_attribute a ON a.attrelid = d.refobjid AND a.attnum = d.refobjsubid"
            + " WHERE s.relkind = 'S' AND n.nspname = ? ORDER BY s.relname";

    private final DataSourcesManager dataSourcesManager;

    /**
     * Creates the reader of counters.
     *
     * @param dataSourcesManager the data sources whose counters are read
     */
    public TenantExportCounters(DataSourcesManager dataSourcesManager) {
        this.dataSourcesManager = dataSourcesManager;
    }

    /**
     * The counter of an identity column.
     *
     * @param table the table
     * @param column the column
     * @param next the value the next insert gets
     */
    public record Identity(String table, String column, long next) {
    }

    /**
     * The counter of a sequence no column owns.
     *
     * @param name the sequence
     * @param next the value the next read of it gets
     */
    public record Sequence(String name, long next) {
    }

    /**
     * The counters of a schema.
     *
     * @param identities the identity columns'
     * @param sequences the sequences'
     */
    public record Counters(List<Identity> identities, List<Sequence> sequences) {

        /** Keeps its own copies of the lists. */
        public Counters {
            identities = List.copyOf(identities);
            sequences = List.copyOf(sequences);
        }

        /**
         * The counters of one table's columns.
         *
         * @param table the table
         * @return its counters, none when it has no identity column
         */
        public List<Identity> of(String table) {
            return identities.stream()
                             .filter(identity -> identity.table()
                                                         .equals(table))
                             .toList();
        }
    }

    /**
     * Whether the counters of a data source's database system can be read.
     *
     * @param dataSourceName the data source
     * @return whether {@link #read} answers them
     */
    public boolean readable(String dataSourceName) {
        return readable(dataSourcesManager.getDataSource(dataSourceName)
                                          .getDatabaseSystem());
    }

    private static boolean readable(DatabaseSystem system) {
        return system.isH2() || system.isPostgreSQL();
    }

    /**
     * Reads the counters of a schema.
     *
     * @param dataSourceName the data source
     * @param schema the schema
     * @return the counters, or empty when this database system's counters cannot be read
     * @throws SQLException when the database cannot be read
     */
    public Optional<Counters> read(String dataSourceName, String schema) throws SQLException {
        DirigibleDataSource dataSource = dataSourcesManager.getDataSource(dataSourceName);
        DatabaseSystem system = dataSource.getDatabaseSystem();
        if (!readable(system)) {
            return Optional.empty();
        }
        try (Connection connection = dataSource.getConnection()) {
            return Optional.of(system.isH2() ? readH2(connection, schema) : readPostgreSql(connection, schema));
        }
    }

    /**
     * Reads the counters of a schema of an H2 database: the base value is the value the next insert
     * gets, whatever the sequence has cached.
     *
     * @param connection the connection
     * @param schema the schema
     * @return the counters
     * @throws SQLException when the database cannot be read
     */
    static Counters readH2(Connection connection, String schema) throws SQLException {
        List<Identity> identities = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(H2_IDENTITIES)) {
            statement.setString(1, schema);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    identities.add(new Identity(rows.getString(1), rows.getString(2), rows.getLong(3)));
                }
            }
        }
        List<Sequence> sequences = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(H2_SEQUENCES)) {
            statement.setString(1, schema);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    sequences.add(new Sequence(rows.getString(1), rows.getLong(2)));
                }
            }
        }
        return new Counters(identities, sequences);
    }

    /**
     * Reads the counters of a schema of a PostgreSQL database. The sequence itself is read, not
     * {@code pg_sequences}: that view answers no value for a sequence that was set but not yet read
     * from, which is how an import leaves every one of them.
     *
     * @param connection the connection
     * @param schema the schema
     * @return the counters
     * @throws SQLException when the database cannot be read
     */
    static Counters readPostgreSql(Connection connection, String schema) throws SQLException {
        List<Identity> identities = new ArrayList<>();
        List<Sequence> sequences = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(POSTGRESQL_SEQUENCES)) {
            statement.setString(1, schema);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String sequence = rows.getString(1);
                    long next = nextOfPostgreSqlSequence(connection, schema, sequence, rows.getLong(2));
                    String table = rows.getString(3);
                    if (table == null) {
                        sequences.add(new Sequence(sequence, next));
                    } else {
                        identities.add(new Identity(table, rows.getString(4), next));
                    }
                }
            }
        }
        return new Counters(identities, sequences);
    }

    private static long nextOfPostgreSqlSequence(Connection connection, String schema, String sequence, long increment)
            throws SQLException {
        String sql = "SELECT last_value, is_called FROM " + quoted(schema) + "." + quoted(sequence);
        try (Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery(sql)) {
            if (!row.next()) {
                throw new SQLException("The sequence [" + schema + "." + sequence + "] answered no value");
            }
            long last = row.getLong(1);
            return row.getBoolean(2) ? last + increment : last;
        }
    }

    private static String quoted(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
}
