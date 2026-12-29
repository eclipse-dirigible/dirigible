/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.numbering;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.regex.Pattern;

import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.database.TenantSchemaTable;
import org.eclipse.dirigible.database.sql.DataType;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.eclipse.dirigible.database.sql.dialects.DefaultSqlDialect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Per-tenant document-number series store: {@code DIRIGIBLE_DOCUMENT_NUMBERS} in the tenant-routed
 * default datasource, so each tenant owns its series, shapes and counters.
 *
 * <p>
 * One row per (series, partition) - the partition being the value of the intent's {@code per}
 * relation, {@code ""} when the series is not partitioned. The row holds BOTH the shape (prefix,
 * size) and the live counter, because they are one 1:1 fact about one series; every writer touches
 * only its own columns:
 *
 * <ul>
 * <li>the {@code .numbers} synchronizer INSERTS a row that does not exist (never updates one - the
 * counter is live and the shape may have been configured);</li>
 * <li>the management surface writes {@code PREFIX} / {@code SIZE} / the counter reset;</li>
 * <li>allocation writes only {@code COUNTER}, via {@code COUNTER = COUNTER + 1} - with one
 * deliberate exception: the first allocation for a NEW PARTITION of a declared series materializes
 * that partition's row, copying the shape AND the counter from the series' base
 * ({@code ""}-partition) row. Partition values are data (company ids), so no artefact can
 * pre-provision them; the base row is the tenant's configured template they inherit - including the
 * starting point, so seeding the base row's next value BEFORE the first document works (a
 * zero-started partition silently ignored the seed, observed live). The copy happens once, at row
 * birth - it never overwrites anything.</li>
 * </ul>
 *
 * <p>
 * Allocating from an UNDECLARED series (no base row) FAILS - a series must be declared before a
 * document can carry a number in its shape.
 */
@Component
class DocumentNumberStore implements TenantSchemaTable {

    private static final Logger LOGGER = LoggerFactory.getLogger(DocumentNumberStore.class);

    private static final String TABLE_NAME = "DIRIGIBLE_DOCUMENT_NUMBERS";
    private static final String QUOTED_TABLE = "\"DIRIGIBLE_DOCUMENT_NUMBERS\"";
    private static final String COLUMN_SERIES = "DOCUMENT_SERIES";
    private static final String QUOTED_SERIES = "\"DOCUMENT_SERIES\"";
    /**
     * The partition key - the value of the intent's {@code per} relation. Keeps its original column
     * name: the column's ROLE (the counter partition) is unchanged, only what may feed it narrowed from
     * an arbitrary token map to one typed relation, so renaming it would buy nothing and cost a
     * migration.
     */
    private static final String COLUMN_PARTITION = "DOCUMENT_SCOPE";
    private static final String QUOTED_PARTITION = "\"DOCUMENT_SCOPE\"";
    private static final String COLUMN_COUNTER = "DOCUMENT_COUNTER";
    private static final String QUOTED_COUNTER = "\"DOCUMENT_COUNTER\"";
    private static final String COLUMN_PREFIX = "DOCUMENT_PREFIX";
    private static final String QUOTED_PREFIX = "\"DOCUMENT_PREFIX\"";
    private static final String COLUMN_SIZE = "DOCUMENT_SIZE";
    private static final String QUOTED_SIZE = "\"DOCUMENT_SIZE\"";

    private final DataSourcesManager dataSourcesManager;

    private final ObjectProvider<WriteTransaction> writeTransaction;

    DocumentNumberStore(DataSourcesManager dataSourcesManager, ObjectProvider<WriteTransaction> writeTransaction) {
        this.dataSourcesManager = dataSourcesManager;
        this.writeTransaction = writeTransaction;
    }

    /**
     * One series row of the current tenant.
     *
     * @param series the series identity
     * @param partition the partition value ({@code ""} when unpartitioned)
     * @param prefix the literal prefix
     * @param size the total rendered width
     * @param counter the last allocated value
     */
    record Series(String series, String partition, String prefix, int size, long counter) {
    }

    /**
     * One allocation: the value with the shape it was allocated under, read in the same transaction so
     * a number cannot straddle a shape change.
     *
     * @param value the allocated value
     * @param prefix the prefix in force
     * @param size the width in force
     */
    record Allocation(long value, String prefix, int size) {
    }

    /**
     * Allocate the next value of (series, partition) - gap-free per tenant; a concurrent allocation
     * blocks on the increment's row lock until the allocating transaction ends. That transaction is the
     * write transaction open on this thread when there is one (#8113), so the number commits or rolls
     * back with the write it was drawn for; otherwise the allocation commits on its own.
     *
     * @param series the series identity
     * @param partition the partition value ({@code ""} when unpartitioned)
     * @param rows where the numbers of this partition may already be stored, or {@code null}
     * @return the allocation
     * @throws SQLException if the allocation fails
     * @throws IllegalStateException if the series is not declared for this tenant
     */
    Allocation allocate(String series, String partition, NumberedRows rows) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            ensureTableExists(connection);
            // Still in autocommit: a new partition of a declared series materializes its row here,
            // inheriting the tenant's configured shape from the base row. Done OUTSIDE the increment
            // transaction so a lost duplicate-insert race cannot poison it (PostgreSQL aborts a
            // transaction on any failed statement); rows are never deleted, so exists-then-increment
            // cannot un-happen.
            if (!partition.isEmpty() && !exists(connection, series, partition)) {
                materializePartition(connection, series, partition, rows);
            }
            // Inside the write the number is for, when one is open (#8113): a create the database refuses
            // after the number was drawn - a duplicate key, a value its column cannot hold - then rolls
            // the counter back with its row, and a concurrent create waits for that outcome instead of
            // drawing past a number that may yet come back. The DDL and the partition insert above stay
            // outside it: DDL commits an open transaction on some databases.
            WriteTransaction open = writeTransaction.getIfAvailable();
            Optional<Allocation> joined =
                    open == null ? Optional.empty() : open.join(shared -> incrementAndRead(shared, series, partition));
            if (joined.isPresent()) {
                return joined.get();
            }
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                Allocation allocation = incrementAndRead(connection, series, partition);
                connection.commit();
                return allocation;
            } catch (SQLException | IllegalStateException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        }
    }

    /**
     * Every series row of the current tenant.
     *
     * @return the rows
     * @throws SQLException if the read fails
     */
    List<Series> list() throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            // Reads never bootstrap (no DDL on a GET path): the table is created and upgraded by the
            // WRITERS (the synchronizer's provision, the settings writes, the allocator). Before any
            // of them ran there is nothing to list; on a pre-upgrade table the not-yet-added shape
            // columns read as defaults until the first write adds them.
            if (!SqlFactory.getNative(connection)
                           .existsTable(connection, TABLE_NAME)) {
                return List.of();
            }
            String sql = SqlFactory.getNative(connection)
                                   .select()
                                   .column("*")
                                   .from(TABLE_NAME)
                                   .build();
            List<Series> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(sql); ResultSet resultSet = statement.executeQuery()) {
                Set<String> present = presentColumns(resultSet);
                boolean hasShape = present.contains(COLUMN_PREFIX) && present.contains(COLUMN_SIZE);
                while (resultSet.next()) {
                    result.add(new Series(resultSet.getString(COLUMN_SERIES), resultSet.getString(COLUMN_PARTITION),
                            hasShape ? resultSet.getString(COLUMN_PREFIX) : "", hasShape ? resultSet.getInt(COLUMN_SIZE) : 0,
                            resultSet.getLong(COLUMN_COUNTER)));
                }
            }
            return result;
        }
    }

    /** The upper-cased column labels of a result set. */
    private static Set<String> presentColumns(ResultSet resultSet) throws SQLException {
        Set<String> present = new HashSet<>();
        for (int i = 1; i <= resultSet.getMetaData()
                                      .getColumnCount(); i++) {
            present.add(resultSet.getMetaData()
                                 .getColumnLabel(i)
                                 .toUpperCase(Locale.ROOT));
        }
        return present;
    }

    /**
     * Insert a declared series when this tenant has none. An existing row is left ALONE - its counter
     * is live and its shape may have been configured by an administrator; a re-publish must change
     * neither.
     *
     * @param series the series identity
     * @param partition the partition value ({@code ""} when unpartitioned)
     * @param prefix the declared default prefix
     * @param size the declared default width
     * @throws SQLException if the write fails
     */
    void provision(String series, String partition, String prefix, int size) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            ensureTableExists(connection);
            if (exists(connection, series, partition)) {
                return;
            }
            insertRow(connection, series, partition, prefix, size, 0L);
        }
    }

    /**
     * Materializes a NEW partition row of a declared series, inheriting the shape AND the counter of
     * the series' base ({@code ""}-partition) row - the tenant's configured template. The counter is
     * inherited because the base row is the only thing an operator CAN seed before a partition's first
     * allocation (on a fresh tenant nothing marks the series partitioned yet, so the settings page
     * offers the base row's next value): starting the partition at zero instead silently discarded the
     * seed and the first document rendered ...0001. Partition values are data, so this is the only
     * place a partition row can be born.
     *
     * <p>
     * A partition whose numbers are already stored - the series was partitioned differently until now
     * (#9322) - starts from the highest of them instead: the base counter says nothing about THIS
     * partition's rows, and a restart there would issue a number the partition already holds.
     *
     * @param connection the connection (autocommit)
     * @param series the series identity
     * @param partition the new partition value
     * @param rows where the partition's numbers may already be stored, or {@code null} when unknown
     * @throws SQLException if the reads or the insert fail
     * @throws IllegalStateException if the series has no base row - it was never declared
     */
    private void materializePartition(Connection connection, String series, String partition, NumberedRows rows) throws SQLException {
        if (!exists(connection, series, "")) {
            throw new IllegalStateException("Document-number series [" + series + "] partition [" + partition
                    + "] is not declared for this tenant - declare it in a .numbers artefact");
        }
        Allocation base = read(connection, series, "");
        long counter = rows == null ? base.value() : highestStored(connection, rows, partition, base.prefix()).orElse(base.value());
        insertRow(connection, series, partition, base.prefix(), base.size(), counter);
    }

    /**
     * The highest number the partition's stored rows carry: the digits after the series' prefix, read
     * from every row whose partition columns hold the partition's components. A value that is not the
     * prefix followed by digits only - a placeholder a number issued later will replace, a number of an
     * earlier prefix - does not count.
     *
     * @param connection the connection
     * @param rows where the numbers are stored
     * @param partition the partition value, its components joined by
     *        {@link DocumentNumberService#PARTITION_SEPARATOR}
     * @param prefix the series' prefix
     * @return the highest number, empty when the table is absent or holds none for the partition
     * @throws SQLException if the read fails
     */
    private static OptionalLong highestStored(Connection connection, NumberedRows rows, String partition, String prefix)
            throws SQLException {
        String[] components = partition.split(Pattern.quote(DocumentNumberService.PARTITION_SEPARATOR), -1);
        if (components.length != rows.partitionColumns()
                                     .size()
                // a view of the rows is read as well (#9874)
                || DefaultSqlDialect.objectType(connection, connection.getSchema(), rows.table()) == null) {
            return OptionalLong.empty();
        }
        StringBuilder where = new StringBuilder();
        for (int i = 0; i < components.length; i++) {
            where.append(i == 0 ? "" : " AND ")
                 .append(rows.partitionColumns()
                             .get(i))
                 .append(components[i].isEmpty() ? " IS NULL" : " = ?");
        }
        String sql = SqlFactory.getNative(connection)
                               .select()
                               .column(rows.numberColumn())
                               .from(rows.table())
                               .where(where.toString())
                               .build();
        String safePrefix = prefix == null ? "" : prefix;
        long highest = -1;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            int parameter = 1;
            for (String component : components) {
                if (!component.isEmpty()) {
                    bindComponent(statement, parameter++, component);
                }
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    highest = Math.max(highest, sequenceOf(resultSet.getString(1), safePrefix));
                }
            }
        }
        return highest < 0 ? OptionalLong.empty() : OptionalLong.of(highest);
    }

    /**
     * A numeric component binds as a number - PostgreSQL does not compare an integer column to text.
     */
    private static void bindComponent(PreparedStatement statement, int index, String component) throws SQLException {
        if (component.matches("-?\\d{1,18}")) {
            statement.setLong(index, Long.parseLong(component));
        } else {
            statement.setString(index, component);
        }
    }

    /**
     * The sequence of a rendered number: the digits after the prefix, or -1 when it is anything else.
     */
    private static long sequenceOf(String number, String prefix) {
        if (number == null || !number.startsWith(prefix)) {
            return -1;
        }
        String digits = number.substring(prefix.length());
        return digits.matches("\\d{1,18}") ? Long.parseLong(digits) : -1;
    }

    /** Inserts one series row with the given counter, tolerating a concurrent identical insert. */
    private void insertRow(Connection connection, String series, String partition, String prefix, int size, long counter)
            throws SQLException {
        String sql = SqlFactory.getNative(connection)
                               .insert()
                               .into(TABLE_NAME)
                               .column(COLUMN_SERIES)
                               .column(COLUMN_PARTITION)
                               .column(COLUMN_COUNTER)
                               .column(COLUMN_PREFIX)
                               .column(COLUMN_SIZE)
                               .build();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, series);
            statement.setString(2, partition);
            statement.setLong(3, counter);
            statement.setString(4, prefix == null ? "" : prefix);
            statement.setInt(5, size);
            statement.executeUpdate();
            LOGGER.info("Provisioned document-number series [{}] partition [{}] as prefix [{}] size [{}]", series, partition, prefix, size);
        } catch (SQLException duplicate) {
            LOGGER.debug("Series [{}] partition [{}] was provisioned concurrently", series, partition, duplicate);
        }
    }

    /**
     * One partition value with its display label, read from a declared partition source.
     *
     * @param value the partition value (the key column, as a string - partition keys are strings)
     * @param label the display label
     */
    record PartitionValue(String value, String label) {
    }

    /**
     * Every row of a declared partition source: the partition values a series CAN be partitioned by,
     * with their display labels - what lets the management surface label the rows it has and list the
     * values that have not allocated yet. The identifiers were validated to plain SQL identifiers at
     * artefact parse and are quoted verbatim here; the table lives in the tenant-routed default
     * datasource like everything else the numbering engine touches.
     *
     * @param table the partition-source table
     * @param key the column holding the partition value
     * @param label the column holding the display label
     * @return the values in label order (possibly empty; empty also when the table does not exist yet -
     *         the owning module may not be deployed to this tenant)
     * @throws SQLException if the read fails
     */
    List<PartitionValue> readPartitionSource(String table, String key, String label) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            // a view is read as well (#9874)
            if (DefaultSqlDialect.objectType(connection, connection.getSchema(), table) == null) {
                return List.of();
            }
            String sql = SqlFactory.getNative(connection)
                                   .select()
                                   .column(key)
                                   .column(label)
                                   .from(table)
                                   .order(label)
                                   .build();
            List<PartitionValue> values = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(sql); ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    String value = resultSet.getString(1);
                    if (value != null && !value.isBlank()) {
                        values.add(new PartitionValue(value, resultSet.getString(2)));
                    }
                }
            }
            return values;
        }
    }

    /**
     * Materializes the partition's row NOW when it does not exist yet (inheriting the base row's shape,
     * zero counter) - the management surface's write path for a VIRTUAL row: an operator seeds a
     * partition's counter BEFORE its first allocation, so the row must be born on save, exactly as the
     * first allocation would have born it.
     *
     * @param series the series identity
     * @param partition the partition value
     * @throws SQLException if the write fails
     * @throws IllegalStateException if the series has no base row - it was never declared
     */
    void ensurePartition(String series, String partition) throws SQLException {
        if (partition.isEmpty()) {
            return;
        }
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            ensureTableExists(connection);
            if (!exists(connection, series, partition)) {
                materializePartition(connection, series, partition, null);
            }
        }
    }

    /**
     * Set the last-allocated value (the management surface's "next" minus one).
     *
     * @param series the series identity
     * @param partition the partition value
     * @param value the last-allocated value to store
     * @throws SQLException if the write fails
     */
    void setCounter(String series, String partition, long value) throws SQLException {
        update(series, partition, COLUMN_COUNTER, statement -> statement.setLong(1, value));
    }

    /**
     * Set the tenant's shape for a series.
     *
     * @param series the series identity
     * @param partition the partition value
     * @param prefix the literal prefix
     * @param size the total width
     * @throws SQLException if the write fails
     */
    void setShape(String series, String partition, String prefix, int size) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            ensureTableExists(connection);
            String sql = SqlFactory.getNative(connection)
                                   .update()
                                   .table(TABLE_NAME)
                                   .set(COLUMN_PREFIX, "?")
                                   .set(COLUMN_SIZE, "?")
                                   .where(COLUMN_SERIES + " = ? AND " + COLUMN_PARTITION + " = ?")
                                   .build();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, prefix);
                statement.setInt(2, size);
                statement.setString(3, series);
                statement.setString(4, partition);
                statement.executeUpdate();
            }
        }
    }

    /** A single-column update of one series row. */
    private void update(String series, String partition, String column, StatementBinder binder) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            ensureTableExists(connection);
            String sql = SqlFactory.getNative(connection)
                                   .update()
                                   .table(TABLE_NAME)
                                   .set(column, "?")
                                   .where(COLUMN_SERIES + " = ? AND " + COLUMN_PARTITION + " = ?")
                                   .build();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                binder.bind(statement);
                statement.setString(2, series);
                statement.setString(3, partition);
                statement.executeUpdate();
            }
        }
    }

    /** Binds the first parameter of a single-column update. */
    private interface StatementBinder {
        void bind(PreparedStatement statement) throws SQLException;
    }

    private boolean exists(Connection connection, String series, String partition) throws SQLException {
        String sql = SqlFactory.getNative(connection)
                               .select()
                               .column(COLUMN_SERIES)
                               .from(TABLE_NAME)
                               .where(COLUMN_SERIES + " = ? AND " + COLUMN_PARTITION + " = ?")
                               .build();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, series);
            statement.setString(2, partition);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        }
    }

    private Allocation incrementAndRead(Connection connection, String series, String partition) throws SQLException {
        if (increment(connection, series, partition) == 0) {
            // No row: the series was never declared. Refusing is the point - inventing a default here
            // would stamp a number in a shape nobody chose.
            throw new IllegalStateException(
                    "Document-number series [" + series + "]" + (partition.isEmpty() ? "" : " partition [" + partition + "]")
                            + " is not declared for this tenant - declare it in a .numbers artefact");
        }
        return read(connection, series, partition);
    }

    private int increment(Connection connection, String series, String partition) throws SQLException {
        String sql = SqlFactory.getNative(connection)
                               .update()
                               .table(TABLE_NAME)
                               .set(COLUMN_COUNTER, QUOTED_COUNTER + " + 1")
                               .where(COLUMN_SERIES + " = ? AND " + COLUMN_PARTITION + " = ?")
                               .build();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, series);
            statement.setString(2, partition);
            return statement.executeUpdate();
        }
    }

    private Allocation read(Connection connection, String series, String partition) throws SQLException {
        String sql = SqlFactory.getNative(connection)
                               .select()
                               .column(COLUMN_COUNTER)
                               .column(COLUMN_PREFIX)
                               .column(COLUMN_SIZE)
                               .from(TABLE_NAME)
                               .where(COLUMN_SERIES + " = ? AND " + COLUMN_PARTITION + " = ?")
                               .build();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, series);
            statement.setString(2, partition);
            try (ResultSet resultSet = statement.executeQuery()) {
                resultSet.next();
                return new Allocation(resultSet.getLong(1), resultSet.getString(2), resultSet.getInt(3));
            }
        }
    }

    @Override
    public String tableName() {
        return TABLE_NAME;
    }

    @Override
    public void ensureTable(Connection connection) throws SQLException {
        ensureTableExists(connection);
    }

    private void ensureTableExists(Connection connection) throws SQLException {
        if (SqlFactory.getNative(connection)
                      .existsTable(connection, TABLE_NAME)) {
            addMissingColumns(connection);
            return;
        }
        String sql = SqlFactory.getNative(connection)
                               .create()
                               .table(QUOTED_TABLE)
                               .column(QUOTED_SERIES, DataType.VARCHAR, true, false, false, "(255)")
                               .column(QUOTED_PARTITION, DataType.VARCHAR, true, false, false, "(255)")
                               .column(QUOTED_COUNTER, DataType.BIGINT, false, false, false)
                               .column(QUOTED_PREFIX, DataType.VARCHAR, false, true, false, "(64)")
                               .column(QUOTED_SIZE, DataType.INTEGER, false, true, false)
                               .build();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.executeUpdate();
            LOGGER.info("Created per-tenant document-number table using sql [{}]", sql);
        } catch (SQLException ex) {
            if (SqlFactory.getNative(connection)
                          .existsTable(connection, TABLE_NAME)) {
                LOGGER.debug("Document-number table already created concurrently", ex);
            } else {
                throw ex;
            }
        }
    }

    /**
     * Brings a table created before the shape columns existed up to date. The table is created
     * create-if-absent and never dropped, so an existing deployment has only (series, partition,
     * counter); each column is added independently and an "already exists" failure is tolerated, so two
     * nodes racing the upgrade is harmless.
     *
     * @param connection the connection
     * @throws SQLException if the table cannot be inspected
     */
    private void addMissingColumns(Connection connection) throws SQLException {
        Set<String> present = new HashSet<>();
        try (ResultSet columns = connection.getMetaData()
                                           .getColumns(null, null, TABLE_NAME, null)) {
            while (columns.next()) {
                present.add(columns.getString("COLUMN_NAME")
                                   .toUpperCase(Locale.ROOT));
            }
        }
        addColumnIfMissing(connection, present, QUOTED_PREFIX, COLUMN_PREFIX, "VARCHAR(64)");
        addColumnIfMissing(connection, present, QUOTED_SIZE, COLUMN_SIZE, "INTEGER");
    }

    private void addColumnIfMissing(Connection connection, Set<String> present, String quotedColumn, String column, String type) {
        if (present.contains(column)) {
            return;
        }
        String sql = "ALTER TABLE " + QUOTED_TABLE + " ADD COLUMN " + quotedColumn + " " + type;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.executeUpdate();
            LOGGER.info("Added document-number column [{}] using sql [{}]", column, sql);
        } catch (SQLException ex) {
            LOGGER.debug("Could not add document-number column [{}]; assuming a concurrent upgrade", column, ex);
        }
    }
}
