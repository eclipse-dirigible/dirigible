/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.sources.manager;

import com.zaxxer.hikari.pool.ConnectionActivity;
import com.zaxxer.hikari.pool.LeakedConnectionsDoctor;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.database.DirigibleConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.*;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executor;

class DirigibleConnectionImpl implements DirigibleConnection {

    private static final Logger logger = LoggerFactory.getLogger(DirigibleConnectionImpl.class);

    private final String dataSourceName;
    private final Connection connection;
    private final DatabaseSystem databaseSystem;
    private final ConnectionActivity activity;

    /**
     * The schema the connection was in before this borrower first switched it; null when not switched.
     */
    private String schemaToRestore;

    DirigibleConnectionImpl(String dataSourceName, Connection connection, DatabaseSystem databaseSystem, ConnectionActivity activity) {
        this.dataSourceName = dataSourceName;
        this.connection = connection;
        this.databaseSystem = databaseSystem;
        this.activity = activity;
    }

    @FunctionalInterface
    private interface TransactionEnd {
        void run() throws SQLException;
    }

    private void track(TransactionEnd transactionEnd) throws SQLException {
        activity.<Void, SQLException>track(() -> {
            transactionEnd.run();
            return null;
        });
    }

    @Override
    public Statement createStatement() throws SQLException {
        return TrackedStatement.of(Statement.class, connection.createStatement(), activity);
    }

    @Override
    public PreparedStatement prepareStatement(String sql) throws SQLException {
        return TrackedStatement.of(PreparedStatement.class, connection.prepareStatement(sql), activity);
    }

    @Override
    public CallableStatement prepareCall(String sql) throws SQLException {
        return TrackedStatement.of(CallableStatement.class, connection.prepareCall(sql), activity);
    }

    @Override
    public String nativeSQL(String sql) throws SQLException {
        return connection.nativeSQL(sql);
    }

    @Override
    public boolean getAutoCommit() throws SQLException {
        return connection.getAutoCommit();
    }

    @Override
    public void setAutoCommit(boolean autoCommit) throws SQLException {
        connection.setAutoCommit(autoCommit);
    }

    @Override
    public void commit() throws SQLException {
        track(() -> connection.commit());
    }

    @Override
    public void rollback() throws SQLException {
        track(() -> connection.rollback());
    }

    @Override
    public void close() throws SQLException {
        restoreSchema();
        connection.close();
        LeakedConnectionsDoctor.unregisterConnection(connection);
    }

    @Override
    public boolean isClosed() throws SQLException {
        return connection.isClosed();
    }

    @Override
    public DatabaseMetaData getMetaData() throws SQLException {
        return connection.getMetaData();
    }

    @Override
    public boolean isReadOnly() throws SQLException {
        return connection.isReadOnly();
    }

    @Override
    public void setReadOnly(boolean readOnly) throws SQLException {
        connection.setReadOnly(readOnly);
    }

    @Override
    public String getCatalog() throws SQLException {
        return connection.getCatalog();
    }

    @Override
    public void setCatalog(String catalog) throws SQLException {
        connection.setCatalog(catalog);
    }

    @Override
    public int getTransactionIsolation() throws SQLException {
        return connection.getTransactionIsolation();
    }

    @Override
    public void setTransactionIsolation(int level) throws SQLException {
        connection.setTransactionIsolation(level);
    }

    @Override
    public SQLWarning getWarnings() throws SQLException {
        return connection.getWarnings();
    }

    @Override
    public void clearWarnings() throws SQLException {
        connection.clearWarnings();
    }

    @Override
    public Statement createStatement(int resultSetType, int resultSetConcurrency) throws SQLException {
        return TrackedStatement.of(Statement.class, connection.createStatement(resultSetType, resultSetConcurrency), activity);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int resultSetType, int resultSetConcurrency) throws SQLException {
        return TrackedStatement.of(PreparedStatement.class, connection.prepareStatement(sql, resultSetType, resultSetConcurrency),
                activity);
    }

    @Override
    public CallableStatement prepareCall(String sql, int resultSetType, int resultSetConcurrency) throws SQLException {
        return TrackedStatement.of(CallableStatement.class, connection.prepareCall(sql, resultSetType, resultSetConcurrency), activity);
    }

    @Override
    public Map<String, Class<?>> getTypeMap() throws SQLException {
        return connection.getTypeMap();
    }

    @Override
    public void setTypeMap(Map<String, Class<?>> map) throws SQLException {
        connection.setTypeMap(map);
    }

    @Override
    public int getHoldability() throws SQLException {
        return connection.getHoldability();
    }

    @Override
    public void setHoldability(int holdability) throws SQLException {
        connection.setHoldability(holdability);
    }

    @Override
    public Savepoint setSavepoint() throws SQLException {
        return connection.setSavepoint();
    }

    @Override
    public Savepoint setSavepoint(String name) throws SQLException {
        return connection.setSavepoint(name);
    }

    @Override
    public void rollback(Savepoint savepoint) throws SQLException {
        track(() -> connection.rollback(savepoint));
    }

    @Override
    public void releaseSavepoint(Savepoint savepoint) throws SQLException {
        connection.releaseSavepoint(savepoint);
    }

    @Override
    public Statement createStatement(int resultSetType, int resultSetConcurrency, int resultSetHoldability) throws SQLException {
        return TrackedStatement.of(Statement.class, connection.createStatement(resultSetType, resultSetConcurrency, resultSetHoldability),
                activity);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int resultSetType, int resultSetConcurrency, int resultSetHoldability)
            throws SQLException {
        return TrackedStatement.of(PreparedStatement.class,
                connection.prepareStatement(sql, resultSetType, resultSetConcurrency, resultSetHoldability), activity);
    }

    @Override
    public CallableStatement prepareCall(String sql, int resultSetType, int resultSetConcurrency, int resultSetHoldability)
            throws SQLException {
        return TrackedStatement.of(CallableStatement.class,
                connection.prepareCall(sql, resultSetType, resultSetConcurrency, resultSetHoldability), activity);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int autoGeneratedKeys) throws SQLException {
        return TrackedStatement.of(PreparedStatement.class, connection.prepareStatement(sql, autoGeneratedKeys), activity);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, int[] columnIndexes) throws SQLException {
        return TrackedStatement.of(PreparedStatement.class, connection.prepareStatement(sql, columnIndexes), activity);
    }

    @Override
    public PreparedStatement prepareStatement(String sql, String[] columnNames) throws SQLException {
        return TrackedStatement.of(PreparedStatement.class, connection.prepareStatement(sql, columnNames), activity);
    }

    @Override
    public Clob createClob() throws SQLException {
        return connection.createClob();
    }

    @Override
    public Blob createBlob() throws SQLException {
        return connection.createBlob();
    }

    @Override
    public NClob createNClob() throws SQLException {
        return connection.createNClob();
    }

    @Override
    public SQLXML createSQLXML() throws SQLException {
        return connection.createSQLXML();
    }

    @Override
    public boolean isValid(int timeout) throws SQLException {
        return connection.isValid(timeout);
    }

    @Override
    public void setClientInfo(String name, String value) throws SQLClientInfoException {
        connection.setClientInfo(name, value);
    }

    @Override
    public String getClientInfo(String name) throws SQLException {
        return connection.getClientInfo(name);
    }

    @Override
    public Properties getClientInfo() throws SQLException {
        return connection.getClientInfo();
    }

    @Override
    public void setClientInfo(Properties properties) throws SQLClientInfoException {
        connection.setClientInfo(properties);
    }

    @Override
    public Array createArrayOf(String typeName, Object[] elements) throws SQLException {
        return connection.createArrayOf(typeName, elements);
    }

    @Override
    public Struct createStruct(String typeName, Object[] attributes) throws SQLException {
        return connection.createStruct(typeName, attributes);
    }

    @Override
    public String getSchema() throws SQLException {
        return connection.getSchema();
    }

    @Override
    public void setSchema(String schema) throws SQLException {
        if (schemaToRestore == null) {
            schemaToRestore = connection.getSchema();
        }
        connection.setSchema(schema);
    }

    /**
     * Puts the connection back in the schema it was borrowed in. The pool resets a switched schema only
     * when one is configured for it, which the default data source has not, so without this the next
     * borrower - a synchronizer, a generated repository, the event outbox - runs its unqualified SQL in
     * whatever schema a .csvim import or a script switched to (#8960). Pending work is rolled back
     * first, as the pool does on return anyway, so that rollback cannot undo the restore where a schema
     * switch is transactional (PostgreSQL).
     */
    private void restoreSchema() {
        if (schemaToRestore == null) {
            return;
        }
        try {
            if (!connection.getAutoCommit()) {
                connection.rollback();
            }
            connection.setSchema(schemaToRestore);
        } catch (SQLException e) {
            logger.warn("Failed to restore schema [{}] on a connection of data source [{}]", schemaToRestore, dataSourceName, e);
        } finally {
            schemaToRestore = null;
        }
    }

    @Override
    public void abort(Executor executor) throws SQLException {
        connection.abort(executor);
    }

    @Override
    public void setNetworkTimeout(Executor executor, int milliseconds) throws SQLException {
        connection.setNetworkTimeout(executor, milliseconds);
    }

    @Override
    public int getNetworkTimeout() throws SQLException {
        return connection.getNetworkTimeout();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        return connection.unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return connection.isWrapperFor(iface);
    }

    @Override
    public DatabaseSystem getDatabaseSystem() {
        return databaseSystem;
    }

    @Override
    public boolean isOfType(DatabaseSystem databaseSystem) {
        return this.databaseSystem.isOfType(databaseSystem);
    }

    @Override
    public String toString() {
        return "DirigibleConnectionImpl{" + "dataSourceName='" + dataSourceName + '\'' + ", connection=" + connection + ", databaseSystem="
                + databaseSystem + '}';
    }
}
