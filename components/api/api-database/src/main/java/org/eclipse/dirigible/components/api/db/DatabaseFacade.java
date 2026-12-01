/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.api.db;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import org.apache.commons.io.output.WriterOutputStream;
import org.eclipse.dirigible.commons.api.helpers.GsonHelper;
import org.eclipse.dirigible.components.base.logging.LoggingExecutor;
import org.eclipse.dirigible.components.data.export.service.DataAsyncExportService;
import org.eclipse.dirigible.components.data.management.service.DatabaseDefinitionService;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.database.DatabaseParameters;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.database.DirigibleConnection;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.eclipse.dirigible.components.database.NamedParameterStatement;
import org.eclipse.dirigible.components.database.ParameterizedStatement;
import org.eclipse.dirigible.components.database.helpers.DatabaseMetadataHelper;
import org.eclipse.dirigible.components.database.helpers.DatabaseResultSetHelper;
import org.eclipse.dirigible.components.database.helpers.FormattingParameters;
import org.eclipse.dirigible.components.database.params.ParametersSetter;
import org.eclipse.dirigible.database.persistence.processors.identity.PersistenceNextValueIdentityProcessor;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.eclipse.dirigible.database.sql.builders.schema.CreateSchemaBuilder;
import org.eclipse.dirigible.database.sql.builders.user.CredentialStatements;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import com.google.gson.JsonElement;
import com.google.gson.JsonSyntaxException;

/**
 * The Class DatabaseFacade.
 */
@Component
public class DatabaseFacade implements InitializingBean {

    private static final String DEFAULT_DB = "DefaultDB";

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(DatabaseFacade.class);

    private static final Set<String> DATA_SOURCES_NOT_SUPPORTING_RETURN_GENERATED_KEYS_FEATURE = new HashSet<>();
    private static final Set<DatabaseSystem> DATABASES_NOT_SUPPORTING_RETURN_GENERATED_KEYS_FEATURE = Set.of(//
            // executeBatch() + getGeneratedKeys() is unsupported in MSSQL,
            // possible refactoring with INSERT … OUTPUT INSERTED
            DatabaseSystem.MSSQL);

    /** The database facade. */
    private static DatabaseFacade INSTANCE;
    /** The database definition service. */
    private final DatabaseDefinitionService databaseDefinitionService;
    /** The data sources manager. */
    private final DataSourcesManager dataSourcesManager;

    private final DataAsyncExportService dataAsyncExportService;

    /**
     * Instantiates a new database facade.
     *
     * @param databaseDefinitionService the database definition service
     * @param dataSourcesManager the data sources manager
     */
    @Autowired
    private DatabaseFacade(DatabaseDefinitionService databaseDefinitionService, DataSourcesManager dataSourcesManager,
            DataAsyncExportService dataAsyncExportService) {
        this.databaseDefinitionService = databaseDefinitionService;
        this.dataSourcesManager = dataSourcesManager;
        this.dataAsyncExportService = dataAsyncExportService;
    }

    /**
     * After properties set.
     */
    @Override
    public void afterPropertiesSet() {
        INSTANCE = this;
    }

    /**
     * Gets the data sources.
     *
     * @return the data sources
     */
    public static String getDataSources() {
        return GsonHelper.toJson(DatabaseFacade.get()
                                               .getDatabaseDefinitionService()
                                               .getDataSourcesNames());
    }

    /**
     * Gets the instance.
     *
     * @return the database facade
     */
    public static DatabaseFacade get() {
        return INSTANCE;
    }

    /**
     * Gets the database definition service.
     *
     * @return the database definition service
     */
    public DatabaseDefinitionService getDatabaseDefinitionService() {
        return databaseDefinitionService;
    }

    /**
     * Gets the default data source.
     *
     * @return the default data source
     */
    public static DirigibleDataSource getDefaultDataSource() {
        return DatabaseFacade.get()
                             .getDataSourcesManager()
                             .getDefaultDataSource();
    }

    /**
     * Gets the data sources manager.
     *
     * @return the data sources manager
     */
    public DataSourcesManager getDataSourcesManager() {
        return dataSourcesManager;
    }

    public DataAsyncExportService getDataAsyncExportService() {
        return dataAsyncExportService;
    }

    /**
     * Gets the metadata.
     *
     * @param datasourceName the datasource name
     * @return the metadata
     * @throws SQLException the SQL exception
     */
    public static String getMetadata(String datasourceName) throws Throwable {
        DataSource dataSource = getDataSource(datasourceName);
        return LoggingExecutor.executeWithException(dataSource, () -> DatabaseMetadataHelper.getMetadataAsJson(dataSource));
    }

    /**
     * Gets the data source.
     *
     * @param datasourceName the datasource name
     * @return the data source
     */
    public static DirigibleDataSource getDataSource(String datasourceName) {
        try {
            boolean defaultDB = datasourceName == null || datasourceName.trim()
                                                                        .isEmpty()
                    || DEFAULT_DB.equals(datasourceName);
            DirigibleDataSource dataSource = defaultDB ? DatabaseFacade.get()
                                                                       .getDataSourcesManager()
                                                                       .getDefaultDataSource()
                    : DatabaseFacade.get()
                                    .getDataSourcesManager()
                                    .getDataSource(datasourceName);

            if (dataSource == null) {
                throw new IllegalArgumentException("DataSource [" + datasourceName + "] not known.");
            }

            return dataSource;
        } catch (RuntimeException ex) {
            logger.error("Failed to get data source with name [{}]", datasourceName, ex); // log it here because the client may handle the
            // exception and hide the details.
            throw ex;
        }
    }

    /**
     * Gets the metadata.
     *
     * @return the metadata
     * @throws SQLException the SQL exception
     */
    public static String getMetadata() throws Throwable {
        DataSource dataSource = getDataSource(null);
        return LoggingExecutor.executeWithException(dataSource, () -> DatabaseMetadataHelper.getMetadataAsJson(dataSource));
    }

    /**
     * Gets the product name of the database.
     *
     * @param datasourceName the datasource name
     * @return the product name
     * @throws SQLException the SQL exception
     */
    public static String getProductName(String datasourceName) throws Throwable {
        DataSource dataSource = getDataSource(datasourceName);
        return LoggingExecutor.executeWithException(dataSource, () -> DatabaseMetadataHelper.getProductName(dataSource));
    }

    /**
     * Gets the product name of the database.
     *
     * @return the product name
     * @throws SQLException the SQL exception
     */
    public static String getProductName() throws Throwable {
        DataSource dataSource = getDataSource(null);
        return LoggingExecutor.executeWithException(dataSource, () -> DatabaseMetadataHelper.getProductName(dataSource));
    }

    // ============ Query ===========

    /**
     * Executes SQL query.
     *
     * @param sql the sql
     * @param parameters the parameters
     * @return the result of the query as JSON
     * @throws Exception the exception
     */
    public static String query(String sql, String parameters) throws Throwable {
        return query(sql, parameters, null);
    }

    /**
     * Executes SQL query.
     *
     * @param sql the sql
     * @param parameters the sql parameters
     * @param datasourceName the datasource name
     * @return the result of the query as JSON
     * @throws Exception the exception
     */
    public static String query(String sql, String parameters, String datasourceName) throws Throwable {
        return query(sql, parameters, datasourceName, null);
    }

    /**
     * Executes SQL query with formatting support
     *
     * @param sql the sql
     * @param parameters the sql parameters
     * @param datasource the datasource name
     * @param formatting the formatting parameters
     * @return the result of the query as JSON
     * @throws Throwable
     */
    public static String query(String sql, String parameters, String datasource, String formatting) throws Throwable {
        Optional<JsonElement> parametersElement = parseOptionalJson(parameters);
        Optional<FormattingParameters> formattingPatterns = getOptionalFormatting(formatting, FormattingParameters.class);
        DataSource dataSource = getDataSource(datasource);

        return LoggingExecutor.executeWithException(dataSource, () -> {

            try (Connection connection = dataSource.getConnection()) {
                try (PreparedStatement preparedStatement = connection.prepareStatement(sql)) {

                    if (parametersElement.isPresent()) {
                        ParametersSetter.setIndexedParameters(parametersElement.get(), new ParameterizedStatement(preparedStatement));
                    }
                    ResultSet resultSet = preparedStatement.executeQuery();
                    StringWriter sw = new StringWriter();
                    OutputStream output;
                    try {
                        output = WriterOutputStream.builder()
                                                   .setWriter(sw)
                                                   .setCharset(StandardCharsets.UTF_8)
                                                   .get();
                    } catch (IOException e) {
                        throw new Exception(e);
                    }
                    DatabaseResultSetHelper.toJson(resultSet, false, false, output, formattingPatterns);
                    return sw.toString();
                }
            } catch (Exception ex) {
                logger.error("Failed to execute query statement [{}] in data source [{}] with message [{}].", sql, datasource,
                        ex.getMessage());
                throw ex;
            }
        });
    }

    static <T> Optional<T> getOptionalFormatting(String json, Class<T> type) {
        try {
            return Optional.ofNullable(null == json ? null : GsonHelper.fromJson(json, type));
        } catch (JsonSyntaxException ex) {
            throw new IllegalArgumentException("Json: " + json + "] cannot be deserialized to " + type, ex);
        }
    }

    static Optional<JsonElement> parseOptionalJson(String json) {
        try {
            return Optional.ofNullable(null == json ? null : GsonHelper.parseJson(json));
        } catch (JsonSyntaxException ex) {
            throw new IllegalArgumentException("Invalid json: " + json, ex);
        }
    }

    /**
     * Executes SQL query.
     *
     * @param sql the sql
     * @return the result of the query as JSON
     * @throws Exception the exception
     */
    public static String query(String sql) throws Throwable {
        return query(sql, null, null);
    }

    /**
     * Executes named parameters SQL query.
     *
     * @param sql the sql
     * @param parameters the parameters
     * @return the result of the query as JSON
     * @throws Exception the exception
     */
    public static String queryNamed(String sql, String parameters) throws Throwable {
        return queryNamed(sql, parameters, null);
    }

    /**
     * Executes named parameters SQL query.
     *
     * @param sql the sql
     * @param parametersJson the parameters
     * @param datasourceName the datasource name
     * @return the result of the query as JSON
     * @throws Exception the exception
     */
    public static String queryNamed(String sql, String parametersJson, String datasourceName) throws Throwable {
        DataSource dataSource = getDataSource(datasourceName);
        Optional<JsonElement> parameters = parseOptionalJson(parametersJson);

        return LoggingExecutor.executeWithException(dataSource, () -> {

            try (Connection connection = dataSource.getConnection()) {
                try (NamedParameterStatement preparedStatement = new NamedParameterStatement(connection, sql)) {

                    if (parameters.isPresent()) {
                        ParametersSetter.setNamedParameters(parameters.get(), preparedStatement);
                    }
                    ResultSet resultSet = preparedStatement.executeQuery();
                    StringWriter sw = new StringWriter();
                    OutputStream output;
                    try {
                        output = WriterOutputStream.builder()
                                                   .setWriter(sw)
                                                   .setCharset(StandardCharsets.UTF_8)
                                                   .get();
                    } catch (IOException e) {
                        throw new Exception(e);
                    }
                    DatabaseResultSetHelper.toJson(resultSet, false, false, output);
                    return sw.toString();
                }
            } catch (Exception ex) {
                logger.error("Failed to execute query statement [{}] in data source [{}] with message [{}].", sql, dataSource,
                        ex.getMessage());
                throw ex;
            }
        });
    }

    /**
     * Executes SQL insert.
     *
     * @param sql the insert statement to be executed
     * @param parametersJson statement parameters
     * @param datasourceName the datasource name
     * @return the generated IDs
     * @throws SQLException if an error occur
     * @throws IllegalArgumentException if the provided datasouce is not found
     * @throws RuntimeException if an error occur
     */
    public static List<Map<String, Object>> insert(String sql, String parametersJson, String datasourceName) throws Throwable {
        DirigibleDataSource dataSource = getDataSource(datasourceName);
        Optional<JsonElement> parameters = parseOptionalJson(parametersJson);

        return LoggingExecutor.executeWithException(dataSource, () -> {

            if (DATA_SOURCES_NOT_SUPPORTING_RETURN_GENERATED_KEYS_FEATURE.contains(dataSource.getName())
                    || DATABASES_NOT_SUPPORTING_RETURN_GENERATED_KEYS_FEATURE.contains(dataSource.getDatabaseSystem())) {
                logger.debug("RETURN_GENERATED_KEYS not supported for data source [{}]. Will execute insert without this option.",
                        dataSource);
                try (Connection connection = dataSource.getConnection()) {
                    insertWithoutResult(sql, parameters, connection);
                    return Collections.emptyList();
                }
            }

            try (Connection connection = dataSource.getConnection()) {
                try (PreparedStatement preparedStatement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {

                    if (parameters.isPresent()) {
                        ParametersSetter.setIndexedParameters(parameters.get(), new ParameterizedStatement(preparedStatement));
                    }

                    preparedStatement.executeUpdate();
                    return createGeneratedKeys(preparedStatement);

                } catch (SQLFeatureNotSupportedException ex) {
                    DATA_SOURCES_NOT_SUPPORTING_RETURN_GENERATED_KEYS_FEATURE.add(dataSource.getName());
                    logger.warn("RETURN_GENERATED_KEYS not supported for data source [{}]. Will execute insert without this option.",
                            dataSource, ex);
                    insertWithoutResult(sql, parameters, connection);
                    return Collections.emptyList();
                }
            } catch (SQLException | RuntimeException ex) {
                logger.error("Failed to execute insert statement [{}] in data source [{}] with message [{}].", sql, datasourceName,
                        ex.getMessage());
                throw ex;
            }
        });
    }

    private static List<Map<String, Object>> createGeneratedKeys(PreparedStatement preparedStatement) throws SQLException {
        List<Map<String, Object>> generatedKeysList = new ArrayList<>();

        try (ResultSet generatedKeys = preparedStatement.getGeneratedKeys()) {
            ResultSetMetaData metaData = generatedKeys.getMetaData();
            int columnCount = metaData.getColumnCount();

            while (generatedKeys.next()) {
                Map<String, Object> keyRow = new LinkedHashMap<>();
                for (int i = 1; i <= columnCount; i++) {
                    String columnName = metaData.getColumnLabel(i);
                    Object value = generatedKeys.getObject(i);
                    keyRow.put(columnName, value);
                }
                generatedKeysList.add(keyRow);
            }

            return generatedKeysList;
        }
    }

    private static void insertWithoutResult(String sql, Optional<JsonElement> parameters, Connection connection) throws SQLException {
        try (PreparedStatement preparedStatement = connection.prepareStatement(sql)) {
            if (parameters.isPresent()) {
                ParametersSetter.setIndexedParameters(parameters.get(), new ParameterizedStatement(preparedStatement));
            }
            preparedStatement.executeUpdate();
        }
    }

    public static List<Map<String, Object>> insertMany(String sql, String parametersJson, String datasourceName) throws Throwable {
        DirigibleDataSource dataSource = getDataSource(datasourceName);
        Optional<JsonElement> parameters = parseOptionalJson(parametersJson);

        return insertMany(sql, parameters, dataSource);
    }

    static List<Map<String, Object>> insertMany(String sql, Optional<JsonElement> parameters, DirigibleDataSource dataSource)
            throws Throwable {
        return LoggingExecutor.executeWithException(dataSource, () -> {

            if (DATA_SOURCES_NOT_SUPPORTING_RETURN_GENERATED_KEYS_FEATURE.contains(dataSource.getName())
                    || DATABASES_NOT_SUPPORTING_RETURN_GENERATED_KEYS_FEATURE.contains(dataSource.getDatabaseSystem())) {
                logger.debug("RETURN_GENERATED_KEYS not supported for data source [{}]. Will execute insert without this option.",
                        dataSource);
                insertManyWithoutResult(sql, parameters, dataSource);
                return Collections.emptyList();
            }

            try (DirigibleConnection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                try (PreparedStatement preparedStatement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {

                    if (parameters.isPresent()) {
                        if (connection.isOfType(DatabaseSystem.SNOWFLAKE)) {
                            ParametersSetter.setManyIndexedParametersForInsert(sql, parameters.get(),
                                    new ParameterizedStatement(preparedStatement));
                        } else {
                            ParametersSetter.setManyIndexedParameters(parameters.get(), new ParameterizedStatement(preparedStatement));
                        }
                    } else {
                        preparedStatement.addBatch();
                    }

                    preparedStatement.executeBatch();

                    List<Map<String, Object>> generatedKeys = createGeneratedKeys(preparedStatement);

                    connection.commit();
                    return generatedKeys;

                } catch (SQLFeatureNotSupportedException ex) {
                    DATA_SOURCES_NOT_SUPPORTING_RETURN_GENERATED_KEYS_FEATURE.add(dataSource.getName());
                    logger.warn("RETURN_GENERATED_KEYS not supported for data source [{}]. Will execute insert without this option.",
                            dataSource, ex);
                    insertManyWithoutResult(sql, parameters, connection);
                    return Collections.emptyList();
                }
            } catch (SQLException | RuntimeException ex) {
                logger.error("Failed to execute insert statement [{}] in data source [{}] with message [{}].", sql, dataSource,
                        ex.getMessage());
                throw ex;
            }
        });
    }

    private static void insertManyWithoutResult(String sql, Optional<JsonElement> parameters, DirigibleDataSource dataSource)
            throws SQLException {
        try (DirigibleConnection connection = dataSource.getConnection()) {
            insertManyWithoutResult(sql, parameters, connection);
        }
    }

    private static void insertManyWithoutResult(String sql, Optional<JsonElement> parameters, DirigibleConnection connection)
            throws SQLException {
        connection.setAutoCommit(false);
        try (PreparedStatement preparedStatement = connection.prepareStatement(sql)) {
            if (parameters.isPresent()) {
                if (connection.isOfType(DatabaseSystem.SNOWFLAKE)) {
                    ParametersSetter.setManyIndexedParametersForInsert(sql, parameters.get(),
                            new ParameterizedStatement(preparedStatement));
                } else {
                    ParametersSetter.setManyIndexedParameters(parameters.get(), new ParameterizedStatement(preparedStatement));
                }
            } else {
                // required for DBs like MSSQL, DBs like H2 and Postgresql doesn't need it
                preparedStatement.addBatch();
            }
            preparedStatement.executeBatch();
            connection.commit();
        }
    }

    // =========== Insert ===========

    /**
     * Executes named SQL insert.
     *
     * @param sql the insert statement to be executed
     * @param parametersJson statement parameters
     * @param datasourceName the datasource name
     * @return the generated IDs
     * @throws SQLException if an error occur
     * @throws IllegalArgumentException if the provided datasouce is not found
     * @throws RuntimeException if an error occur
     */
    public static List<Long> insertNamed(String sql, String parametersJson, String datasourceName) throws Throwable {
        Optional<JsonElement> parameters = parseOptionalJson(parametersJson);
        DataSource dataSource = getDataSource(datasourceName);

        return LoggingExecutor.executeWithException(dataSource, () -> {

            try (Connection connection = dataSource.getConnection();
                    NamedParameterStatement preparedStatement =
                            new NamedParameterStatement(connection, sql, Statement.RETURN_GENERATED_KEYS)) {

                if (parameters.isPresent()) {
                    ParametersSetter.setNamedParameters(parameters.get(), preparedStatement);
                }
                int updatedRows = preparedStatement.executeUpdate();
                List<Long> generatedIds = new ArrayList<>(updatedRows);
                try (ResultSet generatedKeys = preparedStatement.getGeneratedKeys()) {
                    while (generatedKeys.next()) {
                        generatedIds.add(generatedKeys.getLong(1));
                    }
                    return generatedIds;
                }
            } catch (SQLException | RuntimeException ex) {
                logger.error("Failed to execute insert statement [{}] in data source [{}] with message [{}].", sql, datasourceName,
                        ex.getMessage());
                throw ex;
            }
        });

    }

    /**
     * Executes SQL update.
     *
     * @param sql the sql
     * @param parameters the parameters
     * @return the number of the rows that has been changed
     * @throws Exception the exception
     */
    public static int update(String sql, String parameters) throws Throwable {
        return update(sql, parameters, null);
    }

    // =========== Update ===========

    /**
     * Executes SQL update.
     *
     * @param sql the sql
     * @param parametersJson the parameters
     * @param datasourceName the datasource name
     * @return the number of the rows that has been changed
     * @throws Exception the exception
     */
    public static int update(String sql, String parametersJson, String datasourceName) throws Throwable {
        Optional<JsonElement> parameters = parseOptionalJson(parametersJson);
        DataSource dataSource = getDataSource(datasourceName);

        return LoggingExecutor.executeWithException(dataSource, () -> {

            try (Connection connection = dataSource.getConnection()) {
                try (PreparedStatement preparedStatement = connection.prepareStatement(sql)) {

                    if (parameters.isPresent()) {
                        ParametersSetter.setIndexedParameters(parameters.get(), new ParameterizedStatement(preparedStatement));
                    }
                    return preparedStatement.executeUpdate();
                }
            } catch (Exception ex) {
                logger.error("Failed to execute update statement [{}] in data source [{}] with message [{}].", sql, datasourceName,
                        ex.getMessage());
                throw ex;
            }
        });
    }

    /**
     * Executes SQL update.
     *
     * @param sql the sql
     * @return the number of the rows that has been changed
     * @throws Exception the exception
     */
    public static int update(String sql) throws Throwable {
        return update(sql, null, null);
    }

    /**
     * Executes named SQL update.
     *
     * @param sql the sql
     * @param parameters the parameters
     * @return the number of the rows that has been changed
     * @throws Exception the exception
     */
    public static int updateNamed(String sql, String parameters) throws Throwable {
        return updateNamed(sql, parameters, null);
    }

    /**
     * Executes named SQL update.
     *
     * @param sql the sql
     * @param parametersJson the parameters
     * @param datasourceName the datasource name
     * @return the number of the rows that has been changed
     * @throws Exception the exception
     */
    public static int updateNamed(String sql, String parametersJson, String datasourceName) throws Throwable {
        Optional<JsonElement> parameters = parseOptionalJson(parametersJson);
        DataSource dataSource = getDataSource(datasourceName);

        return LoggingExecutor.executeWithException(dataSource, () -> {

            try (Connection connection = dataSource.getConnection()) {
                try (NamedParameterStatement preparedStatement = new NamedParameterStatement(connection, sql)) {
                    if (parameters.isPresent()) {
                        ParametersSetter.setNamedParameters(parameters.get(), preparedStatement);
                    }
                    return preparedStatement.executeUpdate();
                }
            } catch (Exception ex) {
                logger.error("Failed to execute update statement [{}] in data source [{}] with message [{}].", sql, datasourceName,
                        ex.getMessage());
                throw ex;
            }
        });

    }

    /**
     * Executes named SQL update.
     *
     * @param sql the sql
     * @return the number of the rows that has been changed
     * @throws Exception the exception
     */
    public static int updateNamed(String sql) throws Throwable {
        return updateNamed(sql, null, null);
    }

    /**
     * Gets the connection.
     *
     * @return the connection
     * @throws SQLException the SQL exception
     */
    public static DirigibleConnection getConnection() throws Throwable {
        return getConnection(null);
    }

    /**
     * Gets the connection.
     *
     * @param datasourceName the datasource name
     * @return the connection
     * @throws SQLException the SQL exception
     */
    public static DirigibleConnection getConnection(String datasourceName) throws Throwable {
        DirigibleDataSource dataSource = getDataSource(datasourceName);

        return LoggingExecutor.executeWithException(dataSource, () -> {

            try {
                return dataSource.getConnection();
            } catch (RuntimeException | SQLException ex) {
                throw new SQLException("Failed to get connection from datasource: " + datasourceName, ex);
            }
        });
    }

    /**
     * Nextval.
     *
     * @param sequence the sequence
     * @return the long
     * @throws SQLException the SQL exception
     */
    public static long nextval(String sequence) throws Throwable {
        return nextval(sequence, null, null);
    }

    // ========= Sequence ===========

    /**
     * Nextval.
     *
     * @param sequence the sequence
     * @param datasourceName the datasource name
     * @param tableName the table name
     * @return the nextval
     * @throws SQLException the SQL exception
     */
    public static long nextval(String sequence, String datasourceName, String tableName) throws Throwable {
        DataSource dataSource = getDataSource(datasourceName);

        return LoggingExecutor.executeWithException(dataSource, () -> {

            try (Connection connection = dataSource.getConnection()) {
                try {
                    return getNextVal(sequence, connection);
                } catch (SQLException e) {
                    // assuming the sequence does not exists first time, hence create it implicitly
                    logger.warn("Implicitly creating a Sequence [{}] due to: [{}]", sequence, e.getMessage());
                    createSequenceInternal(sequence, null, connection, tableName);
                    return getNextVal(sequence, connection);
                } catch (IllegalStateException e) {
                    // assuming the sequence objects are not supported by the underlying database
                    PersistenceNextValueIdentityProcessor persistenceNextValueIdentityProcessor =
                            new PersistenceNextValueIdentityProcessor(null);
                    return persistenceNextValueIdentityProcessor.nextval(connection, tableName);
                }
            }
        });

    }

    /**
     * Gets the next val.
     *
     * @param sequence the sequence
     * @param connection the connection
     * @return the next val
     * @throws SQLException the SQL exception
     */
    private static long getNextVal(String sequence, Connection connection) throws SQLException {
        String sql = SqlFactory.getNative(connection)
                               .nextval(sequence)
                               .build();
        try (PreparedStatement preparedStatement = connection.prepareStatement(sql)) {
            ResultSet resultSet = preparedStatement.executeQuery();
            if (resultSet.next()) {
                return resultSet.getLong(1);
            }
            throw new SQLException("ResultSet is empty while getting next value of the Sequence: " + sequence);
        }

    }

    /**
     * Creates the sequence internal.
     *
     * @param sequence the sequence
     * @param seqStart the sequence start
     * @param connection the connection
     * @param tableName the table name
     * @throws SQLException the SQL exception
     */
    private static void createSequenceInternal(String sequence, final Integer seqStart, Connection connection, String tableName)
            throws SQLException {
        Integer sequenceStart = seqStart;
        Integer sequenceMaxStart = seqStart;
        Integer sequenceCountStart = seqStart;

        if (sequenceStart == null && tableName != null) {
            try {

                ResultSet primaryKeysResultSet = connection.getMetaData()
                                                           .getPrimaryKeys(connection.getCatalog(), null, tableName);
                if (primaryKeysResultSet.next()) {
                    String columnName = primaryKeysResultSet.getString(DatabaseParameters.JDBC_COLUMN_NAME_PROPERTY);
                    String maxSql = SqlFactory.getNative(connection)
                                              .select()
                                              .column("max(" + columnName + ")")
                                              .from(tableName)
                                              .build();
                    try (PreparedStatement countPreparedStatement = connection.prepareStatement(maxSql)) {
                        ResultSet rs = countPreparedStatement.executeQuery();
                        if (rs.next()) {
                            sequenceMaxStart = rs.getInt(1);
                            sequenceMaxStart++;
                        }
                    } catch (SQLException e) {
                        // Do nothing
                    }
                }
            } catch (SQLException e) {
                // Do nothing, fall back to the count approach
            }
            String countSql = SqlFactory.getNative(connection)
                                        .select()
                                        .column("count(*)")
                                        .from(tableName)
                                        .build();
            try (PreparedStatement countPreparedStatement = connection.prepareStatement(countSql)) {
                ResultSet rs = countPreparedStatement.executeQuery();
                if (rs.next()) {
                    sequenceCountStart = rs.getInt(1);
                    sequenceCountStart++;
                }
            } catch (SQLException e) {
                // Do nothing
            }
        }

        if (sequenceStart == null || sequenceMaxStart > sequenceStart) {
            sequenceStart = sequenceMaxStart;
        }
        if (sequenceStart == null || sequenceCountStart > sequenceStart) {
            sequenceStart = sequenceCountStart;
        }

        String sql = SqlFactory.getNative(connection)
                               .create()
                               .sequence(sequence)
                               .start(sequenceStart)
                               .build();
        try (PreparedStatement preparedStatement = connection.prepareStatement(sql)) {
            preparedStatement.executeUpdate();
        }

    }

    /**
     * Nextval.
     *
     * @param sequence the sequence
     * @param datasourceName the datasource name
     * @return the long
     * @throws SQLException the SQL exception
     */
    public static long nextval(String sequence, String datasourceName) throws Throwable {
        return nextval(sequence, datasourceName, null);
    }

    /**
     * Creates the sequence.
     *
     * @param sequence the sequence
     * @param start the start
     * @throws SQLException the SQL exception
     */
    public static void createSequence(String sequence, Integer start) throws Throwable {
        createSequence(sequence, start, null);
    }

    /**
     * Creates the sequence.
     *
     * @param sequence the sequence
     * @param start the start
     * @param datasourceName the datasource name
     * @throws SQLException the SQL exception
     */
    public static void createSequence(String sequence, Integer start, String datasourceName) throws Throwable {
        DataSource dataSource = getDataSource(datasourceName);

        LoggingExecutor.executeNoResultWithException(dataSource, () -> {

            try (Connection connection = dataSource.getConnection()) {
                createSequenceInternal(sequence, start, connection, null);

            } catch (Exception ex) {
                logger.error("Failed to create sequence [{}] in data source [{}] with message [{}].", sequence, datasourceName,
                        ex.getMessage());
                throw ex;
            }
        });
    }

    /**
     * Creates the sequence.
     *
     * @param sequence the sequence
     * @throws SQLException the SQL exception
     */
    public static void createSequence(String sequence) throws Throwable {
        createSequence(sequence, null, null);
    }

    /**
     * Drop sequence.
     *
     * @param sequence the sequence
     * @throws SQLException the SQL exception
     */
    public static void dropSequence(String sequence) throws Throwable {
        dropSequence(sequence, null);
    }

    /**
     * Drop sequence.
     *
     * @param sequence the sequence
     * @param datasourceName the datasource name
     * @throws SQLException the SQL exception
     */
    public static void dropSequence(String sequence, String datasourceName) throws Throwable {
        DataSource dataSource = getDataSource(datasourceName);

        LoggingExecutor.executeNoResultWithException(dataSource, () -> {

            try (Connection connection = dataSource.getConnection()) {
                String sql = SqlFactory.getNative(connection)
                                       .drop()
                                       .sequence(sequence)
                                       .build();
                try (PreparedStatement preparedStatement = connection.prepareStatement(sql)) {
                    preparedStatement.executeUpdate();
                }
            } catch (Exception ex) {
                logger.error("Failed to drop sequence [{}] in data source [{}] with message [{}].", sequence, datasourceName,
                        ex.getMessage());
                throw ex;
            }
        });
    }

    // =========== Users and schemas ===========

    /**
     * Creates a database user in the default data source.
     *
     * @param userId the user id
     * @param password the password
     * @throws Throwable the throwable
     */
    public static void createUser(String userId, String password) throws Throwable {
        createUser(userId, password, null);
    }

    /**
     * Creates a database user.
     *
     * @param userId the user id
     * @param password the password
     * @param datasourceName the datasource name
     * @throws Throwable the throwable
     */
    public static void createUser(String userId, String password, String datasourceName) throws Throwable {
        DataSource dataSource = getDataSource(datasourceName);

        LoggingExecutor.executeNoResultWithException(dataSource, () -> {

            try (Connection connection = dataSource.getConnection()) {
                String sql = SqlFactory.getNative(connection)
                                       .create()
                                       .user(userId, password)
                                       .build();
                CredentialStatements.execute(connection, sql, password, "create user [" + userId + "]");
            } catch (Exception ex) {
                logger.error("Failed to create user [{}] in data source [{}].", userId, datasourceName, ex);
                throw ex;
            }
        });
    }

    /**
     * Sets the password of an existing database user in the default data source.
     *
     * @param userId the user id
     * @param password the new password
     * @throws Throwable the throwable
     */
    public static void setUserPassword(String userId, String password) throws Throwable {
        setUserPassword(userId, password, null);
    }

    /**
     * Sets the password of an existing database user.
     *
     * @param userId the user id
     * @param password the new password
     * @param datasourceName the datasource name
     * @throws Throwable the throwable
     */
    public static void setUserPassword(String userId, String password, String datasourceName) throws Throwable {
        DataSource dataSource = getDataSource(datasourceName);

        LoggingExecutor.executeNoResultWithException(dataSource, () -> {

            try (Connection connection = dataSource.getConnection()) {
                String sql = SqlFactory.getNative(connection)
                                       .alter()
                                       .user(userId, password)
                                       .build();
                CredentialStatements.execute(connection, sql, password, "set the password of user [" + userId + "]");
            } catch (Exception ex) {
                logger.error("Failed to set the password of user [{}] in data source [{}].", userId, datasourceName, ex);
                throw ex;
            }
        });
    }

    /**
     * Drops a database user from the default data source.
     *
     * @param userId the user id
     * @throws Throwable the throwable
     */
    public static void dropUser(String userId) throws Throwable {
        dropUser(userId, null);
    }

    /**
     * Drops a database user.
     *
     * @param userId the user id
     * @param datasourceName the datasource name
     * @throws Throwable the throwable
     */
    public static void dropUser(String userId, String datasourceName) throws Throwable {
        DataSource dataSource = getDataSource(datasourceName);

        LoggingExecutor.executeNoResultWithException(dataSource, () -> {

            try (Connection connection = dataSource.getConnection()) {
                String sql = SqlFactory.getNative(connection)
                                       .drop()
                                       .user(userId)
                                       .build();
                executeStatements(connection, sql);
            } catch (Exception ex) {
                logger.error("Failed to drop user [{}] in data source [{}].", userId, datasourceName, ex);
                throw ex;
            }
        });
    }

    /**
     * Whether a database user exists in the default data source.
     *
     * @param userId the user id
     * @return true, if the user exists
     * @throws Throwable the throwable
     */
    public static boolean existsUser(String userId) throws Throwable {
        return existsUser(userId, null);
    }

    /**
     * Whether a database user exists.
     *
     * @param userId the user id
     * @param datasourceName the datasource name
     * @return true, if the user exists
     * @throws Throwable the throwable
     */
    public static boolean existsUser(String userId, String datasourceName) throws Throwable {
        DataSource dataSource = getDataSource(datasourceName);

        return LoggingExecutor.executeWithException(dataSource, () -> {

            try (Connection connection = dataSource.getConnection()) {
                return SqlFactory.getNative(connection)
                                 .existsUser(connection, userId);
            } catch (Exception ex) {
                logger.error("Failed to check whether user [{}] exists in data source [{}].", userId, datasourceName, ex);
                throw ex;
            }
        });
    }

    /**
     * Creates a schema in the default data source.
     *
     * @param schema the schema
     * @param owner the user to own the schema, or null to leave ownership to the database
     * @throws Throwable the throwable
     */
    public static void createSchema(String schema, String owner) throws Throwable {
        createSchema(schema, owner, null);
    }

    /**
     * Creates a schema.
     *
     * @param schema the schema
     * @param owner the user to own the schema, or null to leave ownership to the database
     * @param datasourceName the datasource name
     * @throws Throwable the throwable
     */
    public static void createSchema(String schema, String owner, String datasourceName) throws Throwable {
        DataSource dataSource = getDataSource(datasourceName);

        LoggingExecutor.executeNoResultWithException(dataSource, () -> {

            try (Connection connection = dataSource.getConnection()) {
                CreateSchemaBuilder builder = SqlFactory.getNative(connection)
                                                        .create()
                                                        .schema(schema);
                if (null != owner) {
                    builder.authorization(owner);
                }
                executeStatements(connection, builder.build());
            } catch (Exception ex) {
                logger.error("Failed to create schema [{}] in data source [{}].", schema, datasourceName, ex);
                throw ex;
            }
        });
    }

    /**
     * Drops a schema from the default data source.
     *
     * @param schema the schema
     * @param cascade whether to drop the objects the schema contains as well
     * @throws Throwable the throwable
     */
    public static void dropSchema(String schema, boolean cascade) throws Throwable {
        dropSchema(schema, cascade, null);
    }

    /**
     * Drops a schema.
     *
     * @param schema the schema
     * @param cascade whether to drop the objects the schema contains as well
     * @param datasourceName the datasource name
     * @throws Throwable the throwable
     */
    public static void dropSchema(String schema, boolean cascade, String datasourceName) throws Throwable {
        DataSource dataSource = getDataSource(datasourceName);

        LoggingExecutor.executeNoResultWithException(dataSource, () -> {

            try (Connection connection = dataSource.getConnection()) {
                String sql = SqlFactory.getNative(connection)
                                       .drop()
                                       .schema(schema)
                                       .cascade(cascade)
                                       .build();
                executeStatements(connection, sql);
            } catch (Exception ex) {
                logger.error("Failed to drop schema [{}] in data source [{}].", schema, datasourceName, ex);
                throw ex;
            }
        });
    }

    /**
     * Whether a schema exists in the default data source.
     *
     * @param schema the schema
     * @return true, if the schema exists
     * @throws Throwable the throwable
     */
    public static boolean existsSchema(String schema) throws Throwable {
        return existsSchema(schema, null);
    }

    /**
     * Whether a schema exists.
     *
     * @param schema the schema
     * @param datasourceName the datasource name
     * @return true, if the schema exists
     * @throws Throwable the throwable
     */
    public static boolean existsSchema(String schema, String datasourceName) throws Throwable {
        DataSource dataSource = getDataSource(datasourceName);

        return LoggingExecutor.executeWithException(dataSource, () -> {

            try (Connection connection = dataSource.getConnection()) {
                return SqlFactory.getNative(connection)
                                 .existsSchema(connection, schema);
            } catch (Exception ex) {
                logger.error("Failed to check whether schema [{}] exists in data source [{}].", schema, datasourceName, ex);
                throw ex;
            }
        });
    }

    /**
     * Executes what a builder produced, which on some dialects is more than one statement - creating a
     * user on MSSQL is a server login and a database user, and dropping it removes both.
     *
     * @param connection the connection
     * @param sql the generated statement, or several separated by a semicolon
     * @throws SQLException the SQL exception
     */
    private static void executeStatements(Connection connection, String sql) throws SQLException {
        for (String statement : sql.split(";")) {
            if (!statement.isBlank()) {
                try (PreparedStatement preparedStatement = connection.prepareStatement(statement.trim())) {
                    preparedStatement.executeUpdate();
                }
            }
        }
    }

    // =========== SQL ===========

    /**
     * Gets the default SQL factory.
     *
     * @return the default SQL factory
     */
    public static SqlFactory getDefault() {
        return SqlFactory.getDefault();
    }

    /**
     * Gets a native SQL factory.
     *
     * @param connection the connection
     * @return a native SQL factory
     */
    public static SqlFactory getNative(Connection connection) {
        return SqlFactory.getNative(connection);
    }

    /**
     * Read blob value.
     *
     * @param resultSet the result set
     * @param index the index
     * @return the byte[]
     */
    public static byte[] readBlobValue(ResultSet resultSet, Integer index) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        InputStream input;
        try {
            input = resultSet.getBinaryStream(index);
            readByteStream(baos, input);
        } catch (Exception e) {
            logger.error("Failed to retreive a BLOB value of [{}].", index, e);
        }
        return baos.toByteArray();
    }

    /**
     * Read byte stream.
     *
     * @param baos the baos
     * @param input the input
     * @throws IOException Signals that an I/O exception has occurred.
     */
    public static void readByteStream(ByteArrayOutputStream baos, InputStream input) throws IOException {
        byte[] buffer = new byte[1024];
        int bytesRead;
        while ((bytesRead = input.read(buffer)) > 0) {
            baos.write(buffer, 0, bytesRead);
        }
    }

    /**
     * Read blob value.
     *
     * @param resultSet the result set
     * @param column the column
     * @return the byte[]
     */
    public static byte[] readBlobValue(ResultSet resultSet, String column) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        InputStream input;
        try {
            input = resultSet.getBinaryStream(column);
            readByteStream(baos, input);
        } catch (Exception e) {
            logger.error("Failed to retreive a BLOB value of [{}].", column, e);
        }
        return baos.toByteArray();
    }

    public static void toJson(ResultSet resultSet, boolean limited, boolean stringify, OutputStream output) throws Exception {
        DatabaseResultSetHelper.toJson(resultSet, limited, stringify, output);
    }

    public static void exportToCsv(String sql, String parametersJson, String datasourceName, String fileName) throws SQLException {
        if (datasourceName == null || datasourceName.trim()
                                                    .isEmpty()) {
            datasourceName = DEFAULT_DB;
        }
        Optional<JsonElement> parameters = parseOptionalJson(parametersJson);
        DatabaseFacade.get()
                      .getDataAsyncExportService()
                      .exportStatement(datasourceName, sql, parameters, Optional.of(fileName));
    }

}
