/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.transfer.service;

import java.math.BigDecimal;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.sql.DataSource;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.artefact.topology.TopologicalSorter;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.transfer.callback.DataTransferCallbackHandler;
import org.eclipse.dirigible.components.data.transfer.callback.DummyDataTransferCallbackHandler;
import org.eclipse.dirigible.components.data.transfer.domain.DataTransfer;
import org.eclipse.dirigible.components.data.transfer.domain.DataTransferConfiguration;
import org.eclipse.dirigible.database.persistence.model.PersistenceTableModel;
import org.eclipse.dirigible.database.persistence.processors.table.PersistenceCreateTableProcessor;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.eclipse.dirigible.database.sql.builders.records.InsertBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The Class DataTransferManager.
 */
@Component
public class DataTransferService {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(DataTransferService.class);

    /** The Constant DIRIGIBLE_DATABASE_TRANSFER_BATCH_SIZE. */
    private static final String DIRIGIBLE_DATABASE_TRANSFER_BATCH_SIZE = "DIRIGIBLE_DATABASE_TRANSFER_BATCH_SIZE";

    /** The Constant DEFAULT_BATCH_SIZE. */
    private static final int DEFAULT_BATCH_SIZE = 1000;

    /** The batch size. */
    private static int BATCH_SIZE = 1000;


    /** The data sources manager. */
    private final DataSourcesManager dataSourcesManager;

    /**
     * Instantiates a new data transfer service.
     *
     * @param dataSourcesManager the data sources manager
     */
    @Autowired
    public DataTransferService(DataSourcesManager dataSourcesManager) {
        this.dataSourcesManager = dataSourcesManager;

    }

    /**
     * Gets the data sources manager.
     *
     * @return the data sources manager
     */
    public DataSourcesManager getDataSourcesManager() {
        return dataSourcesManager;
    }

    /**
     * Transfer.
     *
     * @param definition the definition
     * @param handler the handler
     * @throws Exception the exception
     */
    public final void transfer(DataTransfer definition, DataTransferCallbackHandler handler) throws Exception {
        DataSource source = getDataSourcesManager().getDataSource(definition.getSource());
        DataSource target = getDataSourcesManager().getDataSource(definition.getTarget());
        transfer(source, target, definition.getConfiguration(), handler);
    }

    /**
     * Transfer.
     *
     * @param source the source
     * @param target the target
     * @param configuration the configuration
     * @param handler the handler
     * @throws Exception the exception
     */
    public final void transfer(DataSource source, DataSource target, DataTransferConfiguration configuration,
            DataTransferCallbackHandler handler) throws Exception {

        if (handler == null) {
            handler = new DummyDataTransferCallbackHandler();
        }

        BATCH_SIZE = Configuration.getAsInt(DIRIGIBLE_DATABASE_TRANSFER_BATCH_SIZE, DEFAULT_BATCH_SIZE);

        handler.transferStarted(configuration);

        try (Connection sourceConnection = source.getConnection()) {

            try (Connection targetConnection = target.getConnection()) {

                List<PersistenceTableModel> tables =
                        DataTransferReverseTableProcessor.reverseTables(source, configuration.getSourceSchema(), handler);
                if (handler.isStopped()) {
                    handler.transferStopped(0, 0, 0, null, 0);
                    return;
                }
                tables = sortTables(tables, handler);
                sourceConnection.setSchema(configuration.getSourceSchema());
                targetConnection.setSchema(configuration.getTargetSchema());
                TransferOutcome outcome = transferDataTables(tables, sourceConnection, targetConnection, handler);
                if (outcome.stopped()) {
                    handler.transferStopped(outcome.transferred(), outcome.failed(), outcome.skipped(), outcome.stoppedTable(),
                            outcome.stoppedRows());
                    return;
                }

                handler.transferFinished(outcome.transferred(), outcome.failed(), outcome.skipped());

            } catch (SQLException e) {
                String error = "Error occured when trying to connect to the target database";
                if (logger.isErrorEnabled()) {
                    logger.error(error, e);
                }
                handler.transferFailed(error);
                throw new Exception(e);
            }

        } catch (SQLException e) {
            String error = "Error occured when trying to connect to the source database";
            if (logger.isErrorEnabled()) {
                logger.error(error, e);
            }
            handler.transferFailed(error);
            throw new Exception(e);
        }

    }

    /**
     * Sort tables.
     *
     * @param tables the tables
     * @param handler the handler
     * @return the list
     */
    private List<PersistenceTableModel> sortTables(List<PersistenceTableModel> tables, DataTransferCallbackHandler handler) {

        handler.sortingStarted(tables);

        // Prepare for sorting
        List<DataTransferSortableTableWrapper> list = new ArrayList<DataTransferSortableTableWrapper>();
        Map<String, DataTransferSortableTableWrapper> wrappers = new HashMap<String, DataTransferSortableTableWrapper>();
        for (PersistenceTableModel tableModel : tables) {
            DataTransferSortableTableWrapper wrapper = new DataTransferSortableTableWrapper(tableModel, wrappers);
            list.add(wrapper);
        }

        // Topological sorting by dependencies
        TopologicalSorter<DataTransferSortableTableWrapper> sorter = new TopologicalSorter<>();
        list = sorter.sort(list);

        // Prepare result
        List<PersistenceTableModel> result = new ArrayList<PersistenceTableModel>();
        for (DataTransferSortableTableWrapper wrapper : list) {
            PersistenceTableModel tableModel = wrapper.getTableModel();
            result.add(tableModel);
        }

        handler.sortingFinished(result);

        return result;
    }

    /**
     * Transfer data.
     *
     * <p>
     * The target is written in batches of {@code DIRIGIBLE_DATABASE_TRANSFER_BATCH_SIZE} rows, each its
     * own transaction (so no transaction is held over a whole table), and a stop is honoured at the
     * next batch boundary, where no batch is open: the batches already committed stay, none is half
     * written. A table that fails part-way is made all-or-nothing instead: the target table was empty
     * when the copy began, so the rows of its committed batches are deleted again, and the created,
     * empty table stays. Only when that deletion fails too is the table reported as partially copied
     * with its row count.
     *
     * @param tables the tables
     * @param sourceConnection the source connection
     * @param targetConnection the target connection
     * @param handler the handler
     * @return how many tables were transferred, failed and were skipped, and where a stop interrupted
     */
    private TransferOutcome transferDataTables(List<PersistenceTableModel> tables, Connection sourceConnection, Connection targetConnection,
            DataTransferCallbackHandler handler) {

        handler.dataTransferStarted();

        int transferred = 0;
        int failed = 0;
        int skipped = 0;

        for (PersistenceTableModel tableModel : tables) {
            if (handler.isStopped()) {
                return new TransferOutcome(transferred, failed, skipped, true, null, 0);
            }
            if (logger.isInfoEnabled()) {
                logger.info(String.format("Data transfer of table %s has been started...", tableModel.getTableName()));
            }
            handler.tableTransferStarted(tableModel.getTableName());
            CopiedRows copied = new CopiedRows();
            try {

                SqlFactory targetSql = SqlFactory.getNative(targetConnection);
                if (!targetSql.existsTable(targetConnection, tableModel.getTableName())) {
                    DataTransferColumnTypes.requireSupported(tableModel);
                    PersistenceCreateTableProcessor createTableProcessor = new PersistenceCreateTableProcessor(null);
                    createTableProcessor.create(targetConnection, tableModel);
                } else if (hasRows(targetConnection, targetSql, tableModel.getTableName())) {
                    handler.tableSkipped(tableModel.getTableName(), "table exists and it is not empty");
                    skipped++;
                    continue;
                }

                boolean stopped = copyTable(tableModel, sourceConnection, targetConnection, handler, copied);
                if (stopped) {
                    return new TransferOutcome(transferred, failed, skipped, true, tableModel.getTableName(), copied.committed);
                }

                String message = String.format("Data of table %s has been transferred successfully.", tableModel.getTableName());
                if (logger.isInfoEnabled()) {
                    logger.info(message);
                }

                handler.tableTransferFinished(tableModel.getTableName(), copied.committed);
                transferred++;

            } catch (Exception e) {
                String error = "Error occured while transferring the data for table: " + tableModel.getTableName();
                if (logger.isErrorEnabled()) {
                    logger.error(error, e);
                }
                String reason = e instanceof UnsupportedColumnTypeException ? e.getMessage() : describeCause(e);
                handler.tableTransferFailed(tableModel.getTableName(),
                        error + " -> " + reason + undoPartialCopy(tableModel, targetConnection, copied));
                failed++;
            }
        }

        handler.dataTransferFinished();
        return new TransferOutcome(transferred, failed, skipped, false, null, 0);
    }

    /**
     * Copies the rows of one table in batches, committing each, and checks for a stop after each one.
     *
     * @return true, if the run was stopped at a batch boundary
     */
    private boolean copyTable(PersistenceTableModel tableModel, Connection sourceConnection, Connection targetConnection,
            DataTransferCallbackHandler handler, CopiedRows copied) throws SQLException {
        String selectSQL = SqlFactory.getNative(sourceConnection)
                                     .select()
                                     .column("*")
                                     .from(tableModel.getTableName())
                                     .build();

        handler.tableSelectSQL(selectSQL);

        boolean autoCommit = targetConnection.getAutoCommit();
        targetConnection.setAutoCommit(false);
        try (PreparedStatement pstmtSource = sourceConnection.prepareStatement(selectSQL); ResultSet rs = pstmtSource.executeQuery()) {
            ResultSetMetaData resultSetMetaData = rs.getMetaData();

            Map<String, NumericLimit> numericLimits = NumericLimit.of(tableModel);
            InsertBuilder insertBuilder = SqlFactory.getNative(targetConnection)
                                                    .insert()
                                                    .into(tableModel.getTableName());
            for (int i = 1; i <= resultSetMetaData.getColumnCount(); i++) {
                insertBuilder.column(resultSetMetaData.getColumnName(i));
            }

            String insertSQL = insertBuilder.build();
            handler.tableInsertSQL(insertSQL);

            try (PreparedStatement pstmtTarget = targetConnection.prepareStatement(insertSQL)) {
                int inBatch = 0;
                while (rs.next()) {
                    for (int i = 1; i <= resultSetMetaData.getColumnCount(); i++) {
                        copyValue(rs, resultSetMetaData, pstmtTarget, i, numericLimits, tableModel.getTableName());
                    }
                    pstmtTarget.addBatch();
                    inBatch++;
                    handler.recordTransferFinished(tableModel.getTableName(), copied.committed + inBatch);
                    if (inBatch == BATCH_SIZE) {
                        commitBatch(pstmtTarget, targetConnection, copied, inBatch);
                        inBatch = 0;
                        if (handler.isStopped()) {
                            return true;
                        }
                    }
                }
                if (inBatch > 0) {
                    commitBatch(pstmtTarget, targetConnection, copied, inBatch);
                }
            }
            return false;
        } catch (SQLException | RuntimeException e) {
            // taken back before the connection returns to autocommit, which would commit the open batch
            targetConnection.rollback();
            throw e;
        } finally {
            targetConnection.setAutoCommit(autoCommit);
        }
    }

    private static void commitBatch(PreparedStatement statement, Connection connection, CopiedRows copied, int rows) throws SQLException {
        statement.executeBatch();
        connection.commit();
        copied.committed += rows;
    }

    /**
     * Takes back what a failed table had copied: its open batch was rolled back by the copy, and the
     * rows of the batches committed before are deleted, so a failure never leaves a half-filled table
     * that the next run would skip as not empty. The created, empty table stays.
     *
     * @return the sentence to append to the table's failure, empty when nothing was committed
     */
    private static String undoPartialCopy(PersistenceTableModel tableModel, Connection targetConnection, CopiedRows copied) {
        if (copied.committed == 0) {
            return "";
        }
        try {
            boolean autoCommit = targetConnection.getAutoCommit();
            targetConnection.setAutoCommit(false);
            try (PreparedStatement delete = targetConnection.prepareStatement(SqlFactory.getNative(targetConnection)
                                                                                        .delete()
                                                                                        .from(tableModel.getTableName())
                                                                                        .build())) {
                delete.executeUpdate();
                targetConnection.commit();
            } finally {
                targetConnection.setAutoCommit(autoCommit);
            }
            return String.format(". The %d rows copied before it were removed again; the empty table stays in the target.",
                    copied.committed);
        } catch (SQLException e) {
            logger.error("The rows copied into table {} before its failure could not be removed", tableModel.getTableName(), e);
            return String.format(". The table is PARTIALLY COPIED: %d rows stay in the target and a new run skips it as not empty until "
                    + "they are removed.", copied.committed);
        }
    }

    /** The rows of the table being copied whose batches are committed. */
    private static final class CopiedRows {
        private int committed;
    }

    /**
     * Copies the value of one column of the current row into the insert statement. The value is read
     * once, a NULL stays a NULL whatever the column's type, a number never passes through a floating
     * point type it does not declare, and a decimal that does not fit the column the target was created
     * with fails the table instead of being rounded.
     *
     * @param rs the source result set, positioned on the row
     * @param metadata the metadata of the result set
     * @param statement the insert statement of the target
     * @param index the 1-based column index
     * @param numericLimits the declared precision and scale of the decimal columns, by upper-case name
     * @param tableName the table being copied
     * @throws SQLException if reading or writing the value fails, or a decimal does not fit
     */
    private static void copyValue(ResultSet rs, ResultSetMetaData metadata, PreparedStatement statement, int index,
            Map<String, NumericLimit> numericLimits, String tableName) throws SQLException {
        int type = metadata.getColumnType(index);
        Object value = readValue(rs, type, metadata.getColumnTypeName(index), index);
        if (value == null || rs.wasNull()) {
            statement.setNull(index, type == Types.OTHER ? Types.NULL : type);
            return;
        }
        if (value instanceof BigDecimal decimal) {
            NumericLimit limit = numericLimits.get(metadata.getColumnName(index)
                                                           .toUpperCase(Locale.ROOT));
            if (limit != null) {
                limit.require(decimal, tableName, metadata.getColumnName(index));
            }
        }
        switch (value) {
            case Long number -> statement.setLong(index, number);
            case Integer number -> statement.setInt(index, number);
            case Short number -> statement.setShort(index, number);
            case Byte number -> statement.setByte(index, number);
            case Boolean flag -> statement.setBoolean(index, flag);
            case Float number -> statement.setFloat(index, number);
            case Double number -> statement.setDouble(index, number);
            case BigDecimal number -> statement.setBigDecimal(index, number);
            case byte[] bytes -> statement.setBytes(index, bytes);
            case String text -> statement.setString(index, text);
            case java.sql.Date date -> statement.setDate(index, date);
            case Time time -> statement.setTime(index, time);
            case Timestamp timestamp -> statement.setTimestamp(index, timestamp);
            case Blob blob -> statement.setBlob(index, blob);
            case Clob clob -> statement.setClob(index, clob);
            case java.sql.Array array -> statement.setArray(index, array);
            default -> statement.setObject(index, value);
        }
    }

    /**
     * Reads the value of one column once, with the getter its type calls for. A primitive getter
     * answers a default for a NULL, which the caller tells apart with {@code wasNull()}.
     */
    private static Object readValue(ResultSet rs, int type, String typeName, int index) throws SQLException {
        if (type == Types.TIME_WITH_TIMEZONE || "timetz".equalsIgnoreCase(typeName)) {
            throw new SQLException("A time with a time zone cannot be copied: its offset would be lost");
        }
        if (isWithTimeZone(type, typeName)) {
            return rs.getObject(index, OffsetDateTime.class);
        }
        if (type == Types.OTHER && typeName != null && typeName.toLowerCase(Locale.ROOT)
                                                               .startsWith("json")) {
            return rs.getString(index);
        }
        return switch (type) {
            case Types.ARRAY -> rs.getArray(index);
            case Types.BIGINT -> rs.getLong(index);
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY -> rs.getBytes(index);
            case Types.BIT, Types.BOOLEAN -> rs.getBoolean(index);
            case Types.BLOB -> rs.getBlob(index);
            case Types.CLOB -> rs.getClob(index);
            case Types.DATE -> rs.getDate(index);
            case Types.DECIMAL, Types.NUMERIC -> rs.getBigDecimal(index);
            case Types.DOUBLE, Types.FLOAT -> rs.getDouble(index);
            case Types.REAL -> rs.getFloat(index);
            case Types.INTEGER -> rs.getInt(index);
            case Types.SMALLINT -> rs.getShort(index);
            case Types.TINYINT -> rs.getByte(index);
            case Types.TIME -> rs.getTime(index);
            case Types.TIMESTAMP -> rs.getTimestamp(index);
            case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR, Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR, Types.NCLOB -> rs.getString(
                    index);
            default -> rs.getObject(index);
        };
    }

    /**
     * Tells whether the column holds an instant with its offset: JDBC's own type, or PostgreSQL's
     * {@code timestamptz}, which its driver reports as a plain TIMESTAMP.
     *
     * @param type the JDBC type
     * @param typeName the database's name of the type
     * @return true, if the value carries a time zone
     */
    private static boolean isWithTimeZone(int type, String typeName) {
        return type == Types.TIMESTAMP_WITH_TIMEZONE || "timestamptz".equalsIgnoreCase(typeName);
    }

    /**
     * Tells whether a table of the target holds at least one row. The statement is built with the
     * target's own dialect and both the statement and its result set are closed.
     *
     * @param targetConnection the target connection
     * @param targetSql the SQL factory of the target database
     * @param tableName the table name
     * @return true, if the table has rows
     * @throws SQLException if the statement fails
     */
    private static boolean hasRows(Connection targetConnection, SqlFactory targetSql, String tableName) throws SQLException {
        String countSQL = targetSql.select()
                                   .column("count(*)")
                                   .from(tableName)
                                   .build();
        try (PreparedStatement statement = targetConnection.prepareStatement(countSQL); ResultSet rs = statement.executeQuery()) {
            return rs.next() && rs.getLong(1) > 0;
        }
    }

    /**
     * Describes why a table failed: the message of every throwable in the cause chain, or its class
     * name where it carries none, so the reason is never a bare {@code null}.
     *
     * @param failure the failure
     * @return the description
     */
    static String describeCause(Throwable failure) {
        List<String> parts = new ArrayList<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = failure; current != null && seen.add(current); current = current.getCause()) {
            String message = current.getMessage();
            String part = message == null || message.isBlank() ? current.getClass()
                                                                        .getSimpleName()
                    : message;
            if (!parts.contains(part)) {
                parts.add(part);
            }
        }
        return String.join(" <- ", parts);
    }

    /**
     * The tables of a transfer by what became of them.
     *
     * @param transferred the tables copied
     * @param failed the tables that failed
     * @param skipped the tables left alone because the target already held rows
     * @param stopped whether the user stopped the run
     * @param stoppedTable the table a stop interrupted, or null when it came between tables
     * @param stoppedRows the rows of that table committed before the stop
     */
    private record TransferOutcome(int transferred, int failed, int skipped, boolean stopped, String stoppedTable, int stoppedRows) {
    }


}
