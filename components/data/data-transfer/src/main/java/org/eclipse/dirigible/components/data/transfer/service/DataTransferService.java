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

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
                    return;
                }
                tables = sortTables(tables, handler);
                sourceConnection.setSchema(configuration.getSourceSchema());
                targetConnection.setSchema(configuration.getTargetSchema());
                TransferOutcome outcome = transferDataTables(tables, sourceConnection, targetConnection, handler);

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
     * @param tables the tables
     * @param sourceConnection the source connection
     * @param targetConnection the target connection
     * @param handler the handler
     * @return how many tables were transferred, failed and were skipped
     */
    private TransferOutcome transferDataTables(List<PersistenceTableModel> tables, Connection sourceConnection, Connection targetConnection,
            DataTransferCallbackHandler handler) {

        handler.dataTransferStarted();

        int transferred = 0;
        int failed = 0;
        int skipped = 0;

        for (PersistenceTableModel tableModel : tables) {
            if (handler.isStopped()) {
                return new TransferOutcome(transferred, failed, skipped);
            }
            if (logger.isInfoEnabled()) {
                logger.info(String.format("Data transfer of table %s has been started...", tableModel.getTableName()));
            }
            handler.tableTransferStarted(tableModel.getTableName());
            try {

                SqlFactory targetSql = SqlFactory.getNative(targetConnection);
                if (!targetSql.existsTable(targetConnection, tableModel.getTableName())) {
                    PersistenceCreateTableProcessor createTableProcessor = new PersistenceCreateTableProcessor(null);
                    createTableProcessor.create(targetConnection, tableModel);
                } else if (hasRows(targetConnection, targetSql, tableModel.getTableName())) {
                    handler.tableSkipped(tableModel.getTableName(), "table exists and it is not empty");
                    skipped++;
                    continue;
                }

                String selectSQL = SqlFactory.getNative(sourceConnection)
                                             .select()
                                             .column("*")
                                             .from(tableModel.getTableName())
                                             .build();

                handler.tableSelectSQL(selectSQL);

                int transferedRecords = 0;

                try (PreparedStatement pstmtSource = sourceConnection.prepareStatement(selectSQL)) {
                    try (ResultSet rs = pstmtSource.executeQuery()) {
                        ResultSetMetaData resultSetMetaData = rs.getMetaData();

                        InsertBuilder insertBuilder = SqlFactory.getNative(targetConnection)
                                                                .insert()
                                                                .into(tableModel.getTableName());
                        for (int i = 1; i <= resultSetMetaData.getColumnCount(); i++) {
                            String columnName = resultSetMetaData.getColumnName(i);
                            insertBuilder.column(columnName);
                        }

                        String insertSQL = insertBuilder.build();
                        handler.tableInsertSQL(insertSQL);

                        try (PreparedStatement pstmtTarget = targetConnection.prepareStatement(insertSQL)) {
                            while (rs.next()) {
                                if (handler.isStopped()) {
                                    return new TransferOutcome(transferred, failed, skipped);
                                }
                                for (int i = 1; i <= resultSetMetaData.getColumnCount(); i++) {
                                    copyValue(rs, resultSetMetaData, pstmtTarget, i);
                                }
                                handler.recordTransferFinished(tableModel.getTableName(), ++transferedRecords);
                                pstmtTarget.addBatch();
                                if (transferedRecords % BATCH_SIZE == 0) {
                                    pstmtTarget.executeBatch();
                                }
                            }
                            if (transferedRecords % BATCH_SIZE != 0) {
                                pstmtTarget.executeBatch();
                            }
                        }
                    }
                }

                String message = String.format("Data of table %s has been transferred successfully.", tableModel.getTableName());
                if (logger.isInfoEnabled()) {
                    logger.info(message);
                }

                handler.tableTransferFinished(tableModel.getTableName(), transferedRecords);
                transferred++;

            } catch (Exception e) {
                String error = "Error occured while transferring the data for table: " + tableModel.getTableName();
                if (logger.isErrorEnabled()) {
                    logger.error(error, e);
                }
                handler.tableTransferFailed(tableModel.getTableName(), error + " -> " + describeCause(e));
                failed++;
            }
        }

        handler.dataTransferFinished();
        return new TransferOutcome(transferred, failed, skipped);
    }

    /**
     * Copies the value of one column of the current row into the insert statement. A NULL stays a NULL
     * whatever the column's type, and a number never passes through a floating point type it does not
     * declare.
     *
     * @param rs the source result set, positioned on the row
     * @param metadata the metadata of the result set
     * @param statement the insert statement of the target
     * @param index the 1-based column index
     * @throws SQLException if reading or writing the value fails
     */
    private static void copyValue(ResultSet rs, ResultSetMetaData metadata, PreparedStatement statement, int index) throws SQLException {
        int type = metadata.getColumnType(index);
        String typeName = metadata.getColumnTypeName(index);
        if (rs.getObject(index) == null) {
            statement.setNull(index, type == Types.OTHER ? Types.NULL : type);
            return;
        }
        if (isWithTimeZone(type, typeName)) {
            statement.setObject(index, rs.getObject(index, OffsetDateTime.class));
            return;
        }
        if (type == Types.OTHER && typeName != null && typeName.toLowerCase(Locale.ROOT)
                                                               .startsWith("json")) {
            statement.setString(index, rs.getString(index));
            return;
        }
        switch (type) {
            case Types.ARRAY -> statement.setArray(index, rs.getArray(index));
            case Types.BIGINT -> statement.setLong(index, rs.getLong(index));
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY -> statement.setBytes(index, rs.getBytes(index));
            case Types.BIT, Types.BOOLEAN -> statement.setBoolean(index, rs.getBoolean(index));
            case Types.BLOB -> statement.setBlob(index, rs.getBlob(index));
            case Types.CLOB -> statement.setClob(index, rs.getClob(index));
            case Types.DATE -> statement.setDate(index, rs.getDate(index));
            case Types.DECIMAL, Types.NUMERIC -> statement.setBigDecimal(index, rs.getBigDecimal(index));
            case Types.DOUBLE, Types.FLOAT -> statement.setDouble(index, rs.getDouble(index));
            case Types.REAL -> statement.setFloat(index, rs.getFloat(index));
            case Types.INTEGER -> statement.setInt(index, rs.getInt(index));
            case Types.SMALLINT -> statement.setShort(index, rs.getShort(index));
            case Types.TINYINT -> statement.setByte(index, rs.getByte(index));
            case Types.TIME, Types.TIME_WITH_TIMEZONE -> statement.setTime(index, rs.getTime(index));
            case Types.TIMESTAMP -> statement.setTimestamp(index, rs.getTimestamp(index));
            case Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR, Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR, Types.NCLOB -> statement.setString(
                    index, rs.getString(index));
            default -> statement.setObject(index, rs.getObject(index));
        }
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
        for (Throwable current = failure; current != null; current = current.getCause() == current ? null : current.getCause()) {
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
     */
    private record TransferOutcome(int transferred, int failed, int skipped) {
    }


}
