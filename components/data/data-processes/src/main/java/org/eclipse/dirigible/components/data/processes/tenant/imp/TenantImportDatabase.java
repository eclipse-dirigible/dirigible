/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.imp;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.data.export.service.DatabaseExportService;
import org.eclipse.dirigible.components.data.processes.tenant.export.TenantExportArchives;
import org.eclipse.dirigible.components.data.processes.tenant.export.TenantExportCounters;
import org.eclipse.dirigible.components.data.processes.tenant.export.TenantExportEnabledCondition;
import org.eclipse.dirigible.components.data.processes.tenant.export.TenantExportTables;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.eclipse.dirigible.components.database.TenantSchemaTable;
import org.eclipse.dirigible.components.database.format.CsvTableLoader;
import org.eclipse.dirigible.components.database.helpers.DatabaseResultSetHelper;
import org.eclipse.dirigible.components.tenants.provisioning.external.TenantProvisioningApiEnabledCondition;
import org.eclipse.dirigible.database.persistence.utils.DatabaseMetadataUtil;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * What an import does in the current tenant's schema: it empties the archive's tables, loads them,
 * sets the counters, writes a loaded table again as the export would, and puts this tenant's id
 * where the copy names its tenant.
 * <p>
 * The tenant's tables are the truth. Nothing here creates, alters or drops a table of the
 * application: a table is emptied and filled, on a connection and in a transaction of its own, so
 * that a table is loaded whole or stays empty. The one exception is a table of the platform's own
 * that the archive carries and this tenant has not needed yet: its component makes it first
 * ({@link TenantSchemaTable}), as it would at the tenant's first use.
 */
@Component
@Conditional({TenantProvisioningApiEnabledCondition.class, TenantExportEnabledCondition.class})
class TenantImportDatabase {

    private static final int FETCH_SIZE = 1000;

    private final DataSourcesManager dataSourcesManager;
    private final TenantExportCounters counters;
    private final ObjectProvider<TenantSchemaTable> platformTables;

    TenantImportDatabase(DataSourcesManager dataSourcesManager, TenantExportCounters counters,
            ObjectProvider<TenantSchemaTable> platformTables) {
        this.dataSourcesManager = dataSourcesManager;
        this.counters = counters;
        this.platformTables = platformTables;
    }

    /**
     * Where the current tenant's data is.
     *
     * @param dataSource the data source's name
     * @param schema the tenant's schema in it
     */
    record Target(String dataSource, String schema) {
    }

    /**
     * A table as it was written again.
     *
     * @param rows how many rows the file holds
     * @param checksum the SHA-256 of the file
     */
    record Written(long rows, String checksum) {
    }

    /**
     * The current tenant's data source and schema.
     *
     * @return where an import writes
     * @throws SQLException when the data source cannot be asked
     */
    Target target() throws SQLException {
        String name = DirigibleConfig.DEFAULT_DATA_SOURCE_NAME.getStringValue();
        try (Connection connection = dataSource(name).getConnection()) {
            return new Target(name, connection.getSchema());
        }
    }

    /**
     * Whether the counters of this database can be read and set: an import without them would give
     * numbers out twice.
     *
     * @param target where the tenant's data is
     * @return true on H2 and PostgreSQL
     */
    boolean hasCounters(Target target) {
        return counters.readable(target.dataSource());
    }

    /**
     * Makes the platform's own tables that the archive carries, in their current shape, where the
     * tenant has not needed them yet: a tenant made for the import has none of them, and the tenant the
     * archive came from made each at its first use.
     *
     * @param target where the tenant's data is
     * @param tables the archive's tables
     * @return the platform's tables that were asked for
     * @throws SQLException when a table is missing and cannot be made
     */
    Set<String> ensurePlatformTables(Target target, Collection<String> tables) throws SQLException {
        Set<String> asked = new LinkedHashSet<>();
        List<TenantSchemaTable> owners = platformTables.orderedStream()
                                                       .filter(owner -> tables.contains(owner.tableName()))
                                                       .toList();
        if (owners.isEmpty()) {
            return asked;
        }
        try (Connection connection = dataSource(target.dataSource()).getConnection()) {
            for (TenantSchemaTable owner : owners) {
                owner.ensureTable(connection);
                asked.add(owner.tableName());
            }
        }
        return asked;
    }

    /**
     * The tenant's tables.
     *
     * @param target where the tenant's data is
     * @return their names
     * @throws SQLException when the schema cannot be read
     */
    Set<String> tables(Target target) throws SQLException {
        List<String> tables = DatabaseMetadataUtil.getTablesInSchema(dataSource(target.dataSource()), target.schema());
        // null is the utility's answer for a schema that is not there
        return tables == null ? new LinkedHashSet<>() : new LinkedHashSet<>(tables);
    }

    /**
     * A table's columns.
     *
     * @param target where the tenant's data is
     * @param table the table
     * @return their names
     * @throws SQLException when the table cannot be read
     */
    Set<String> columns(Target target, String table) throws SQLException {
        Set<String> columns = new LinkedHashSet<>();
        try (Connection connection = dataSource(target.dataSource()).getConnection();
                ResultSet rows = connection.getMetaData()
                                           .getColumns(connection.getCatalog(), target.schema(), table, "%")) {
            while (rows.next()) {
                // the name is a pattern to the driver: only the table itself is taken
                if (table.equals(rows.getString("TABLE_NAME"))) {
                    columns.add(rows.getString("COLUMN_NAME"));
                }
            }
        }
        return columns;
    }

    /**
     * Empties tables, all of them or none.
     *
     * @param target where the tenant's data is
     * @param tables the tables, one that references another before the one it references
     * @throws SQLException when a table cannot be emptied; nothing is emptied then
     */
    void empty(Target target, List<String> tables) throws SQLException {
        try (Connection connection = dataSource(target.dataSource()).getConnection()) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                for (String table : tables) {
                    statement.executeUpdate("DELETE FROM " + qualified(target.schema(), table));
                }
                connection.commit();
            } catch (SQLException | RuntimeException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        }
    }

    /**
     * Loads a table from its file, in place of the rows it has: the whole file, or the table stays as
     * it was.
     *
     * @param target where the tenant's data is
     * @param table the table
     * @param csv its file, as the export wrote it
     * @return how many rows were loaded
     * @throws SQLException when the database refuses a row
     * @throws IOException when the file cannot be read
     */
    long load(Target target, String table, InputStream csv) throws SQLException, IOException {
        DirigibleDataSource dataSource = dataSource(target.dataSource());
        try (Connection connection = dataSource.getConnection()) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                try (Statement statement = connection.createStatement()) {
                    if (dataSource.getDatabaseSystem()
                                  .isPostgreSQL()) {
                        // a row that references a later row of its own table is checked at the commit,
                        // where the constraint allows it
                        statement.execute("SET CONSTRAINTS ALL DEFERRED");
                    }
                    // a step that runs again starts from an empty table
                    statement.executeUpdate("DELETE FROM " + qualified(target.schema(), table));
                }
                long rows = CsvTableLoader.load(connection, target.schema(), table, csv);
                connection.commit();
                return rows;
            } catch (SQLException | IOException | RuntimeException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        }
    }

    /**
     * Sets every counter to the archive's value: the next insert of a table gets the number it would
     * have got where the archive was made.
     *
     * @param target where the tenant's data is
     * @param manifest the archive's manifest
     * @throws SQLException when a counter cannot be set - it is never guessed instead
     */
    void setCounters(Target target, TenantImportManifest manifest) throws SQLException {
        DirigibleDataSource dataSource = dataSource(target.dataSource());
        DatabaseSystem system = dataSource.getDatabaseSystem();
        if (!system.isH2() && !system.isPostgreSQL()) {
            throw new SQLException("The counters of this database system cannot be set");
        }
        try (Connection connection = dataSource.getConnection()) {
            for (TenantImportManifest.Table table : manifest.tables()) {
                for (TenantImportManifest.Counter counter : table.counters()) {
                    if (system.isH2()) {
                        execute(connection, "ALTER TABLE " + qualified(target.schema(), table.name()) + " ALTER COLUMN "
                                + CsvTableLoader.quoted(counter.column()) + " RESTART WITH " + counter.next());
                    } else {
                        setPostgreSqlSequence(connection, columnSequence(connection, target.schema(), table.name(), counter.column()),
                                counter.next());
                    }
                }
            }
            for (TenantImportManifest.Sequence sequence : manifest.sequences()) {
                if (system.isH2()) {
                    execute(connection,
                            "ALTER SEQUENCE " + qualified(target.schema(), sequence.name()) + " RESTART WITH " + sequence.next());
                } else {
                    setPostgreSqlSequence(connection, qualified(target.schema(), sequence.name()), sequence.next());
                }
            }
        }
    }

    private static String columnSequence(Connection connection, String schema, String table, String column) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT pg_get_serial_sequence(?, ?)")) {
            statement.setString(1, qualified(schema, table));
            statement.setString(2, column);
            try (ResultSet row = statement.executeQuery()) {
                String sequence = row.next() ? row.getString(1) : null;
                if (sequence == null) {
                    throw new SQLException("Column [" + column + "] of table [" + table + "] has no counter here, and the archive has one");
                }
                return sequence;
            }
        }
    }

    private static void setPostgreSqlSequence(Connection connection, String sequence, long next) throws SQLException {
        // not called: the next value the sequence gives is exactly this one
        try (PreparedStatement statement = connection.prepareStatement("SELECT setval(CAST(? AS regclass), ?, false)")) {
            statement.setString(1, sequence);
            statement.setLong(2, next);
            statement.execute();
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    /**
     * The counters of the archive that are not at the archive's value.
     *
     * @param target where the tenant's data is
     * @param manifest the archive's manifest
     * @return the differing counters, by {@code table.column} or by the sequence's name; empty when
     *         every counter is where the archive has it
     * @throws SQLException when the counters cannot be read
     */
    List<String> counterDifferences(Target target, TenantImportManifest manifest) throws SQLException {
        Optional<TenantExportCounters.Counters> read = counters.read(target.dataSource(), target.schema());
        List<String> differences = new ArrayList<>();
        for (TenantImportManifest.Table table : manifest.tables()) {
            for (TenantImportManifest.Counter counter : table.counters()) {
                boolean same = read.isPresent() && read.get()
                                                       .of(table.name())
                                                       .stream()
                                                       .anyMatch(identity -> identity.column()
                                                                                     .equals(counter.column())
                                                               && identity.next() == counter.next());
                if (!same) {
                    differences.add(table.name() + "." + counter.column());
                }
            }
        }
        for (TenantImportManifest.Sequence sequence : manifest.sequences()) {
            boolean same = read.isPresent() && read.get()
                                                   .sequences()
                                                   .stream()
                                                   .anyMatch(actual -> actual.name()
                                                                             .equals(sequence.name())
                                                           && actual.next() == sequence.next());
            if (!same) {
                differences.add(sequence.name());
            }
        }
        return differences;
    }

    /**
     * Writes a table as the export writes it - the same columns in the same order, the rows by the
     * primary key, the same writer - and answers what the manifest says of a table's file.
     *
     * @param target where the tenant's data is
     * @param table the table
     * @param columns the columns of the archive's file, in its order
     * @return the rows and the checksum of the file the table gives now
     * @throws SQLException when the table cannot be read
     * @throws IOException when the file cannot be written
     */
    Written write(Target target, String table, List<String> columns) throws SQLException, IOException {
        File file = Files.createTempFile("tenant-import-verify-", ".csv")
                         .toFile();
        try {
            try (Connection connection = dataSource(target.dataSource()).getConnection()) {
                boolean autoCommit = connection.getAutoCommit();
                // with a fetch size and no auto-commit the rows are streamed, not held in memory
                connection.setAutoCommit(false);
                String selected = columns.isEmpty() ? "*"
                        : columns.stream()
                                 .map(CsvTableLoader::quoted)
                                 .collect(Collectors.joining(", "));
                String sql = "SELECT " + selected + " FROM " + qualified(target.schema(), table)
                        + DatabaseExportService.orderByPrimaryKey(connection, target.schema(), table);
                try (Statement statement = connection.createStatement()) {
                    statement.setFetchSize(FETCH_SIZE);
                    try (ResultSet rows = statement.executeQuery(sql);
                            OutputStream out = new BufferedOutputStream(new FileOutputStream(file))) {
                        DatabaseResultSetHelper.toCsv(rows, false, false, out);
                    }
                } catch (SQLException | IOException ex) {
                    throw ex;
                } catch (Exception ex) {
                    throw new IOException("Table [" + table + "] could not be written again", ex);
                } finally {
                    connection.rollback();
                    connection.setAutoCommit(autoCommit);
                }
            }
            MessageDigest digest = sha256();
            long records;
            try (DigestInputStream in = new DigestInputStream(new BufferedInputStream(new FileInputStream(file)), digest)) {
                records = TenantExportArchives.copyCountingCsvRecords(in, OutputStream.nullOutputStream());
            }
            // the first record is the header
            return new Written(Math.max(0, records - 1), HexFormat.of()
                                                                  .formatHex(digest.digest()));
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    /**
     * Writes this tenant's id where a copied table names the tenant it was copied from.
     *
     * @param target where the tenant's data is
     * @param archiveTables the tables the archive brought
     * @param sourceTenantId the tenant the archive is of
     * @param tenantId this tenant
     * @return how many rows were changed
     * @throws SQLException when a table cannot be changed
     */
    int nameThisTenant(Target target, Collection<String> archiveTables, String sourceTenantId, String tenantId) throws SQLException {
        if (sourceTenantId.equals(tenantId)) {
            return 0;
        }
        int changed = 0;
        try (Connection connection = dataSource(target.dataSource()).getConnection()) {
            for (Map.Entry<String, String> named : TenantExportTables.NAMES_THE_TENANT.entrySet()) {
                if (!archiveTables.contains(named.getKey())) {
                    continue;
                }
                String column = CsvTableLoader.quoted(named.getValue());
                String sql = "UPDATE " + qualified(target.schema(), named.getKey()) + " SET " + column + " = ? WHERE " + column + " = ?";
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    statement.setString(1, tenantId);
                    statement.setString(2, sourceTenantId);
                    changed += statement.executeUpdate();
                }
                if (!connection.getAutoCommit()) {
                    connection.commit();
                }
            }
        }
        return changed;
    }

    private DirigibleDataSource dataSource(String name) {
        return dataSourcesManager.getDataSource(name);
    }

    private static String qualified(String schema, String name) {
        return schema == null ? CsvTableLoader.quoted(name) : CsvTableLoader.quoted(schema) + "." + CsvTableLoader.quoted(name);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

}
