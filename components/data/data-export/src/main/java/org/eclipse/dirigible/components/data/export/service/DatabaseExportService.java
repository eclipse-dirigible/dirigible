/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.export.service;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PipedOutputStream;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.eclipse.dirigible.commons.api.helpers.GsonHelper;
import org.eclipse.dirigible.components.data.management.service.DatabaseExecutionService;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.database.DatabaseParameters;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.eclipse.dirigible.components.database.helpers.DatabaseMetadataHelper;
import org.eclipse.dirigible.database.sql.DataType;
import org.eclipse.dirigible.database.sql.DataTypeUtils;
import org.eclipse.dirigible.database.sql.ISqlDialect;
import org.eclipse.dirigible.database.sql.dialects.SqlDialectFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * The Class DataSourceMetadataService.
 */
@Service
public class DatabaseExportService {

    /**
     * The Constant logger.
     */
    /** The column of a primary key's row that says where the column stands in the key. */
    private static final String JDBC_KEY_SEQUENCE_PROPERTY = "KEY_SEQ";

    private static final Logger logger = LoggerFactory.getLogger(DatabaseExportService.class);

    /**
     * The data sources manager.
     */
    private final DataSourcesManager datasourceManager;

    /** The database execution service. */
    private final DatabaseExecutionService databaseExecutionService;

    /**
     * Instantiates a new data source endpoint.
     *
     * @param datasourceManager the datasource manager
     * @param databaseExecutionService the database execution service
     */
    @Autowired
    public DatabaseExportService(DataSourcesManager datasourceManager, DatabaseExecutionService databaseExecutionService) {
        this.datasourceManager = datasourceManager;
        this.databaseExecutionService = databaseExecutionService;
    }

    /**
     * Export structure.
     *
     * @param datasource the datasource
     * @param schema the schema
     * @param structure the structure
     * @param output the output
     */
    public void exportStructure(String datasource, String schema, String structure, OutputStream output) {
        DirigibleDataSource dataSource = datasourceManager.getDataSource(datasource);
        if (dataSource == null) {
            return;
        }
        String structureName = "\"" + schema + "\".\"" + structure + "\"";
        String sql;
        try (Connection connection = dataSource.getConnection()) {
            ISqlDialect dialect = SqlDialectFactory.getDialect(dataSource);
            if (dataSource.getDatabaseSystem()
                          .isMongoDB()) {
                dialect.exportData(connection, structure, output);
                return;
            }
            sql = dialect.allQuery(structureName) + orderByPrimaryKey(connection, schema, structure);
        } catch (Exception e) {
            // an export whose rows are in no defined order cannot be verified: it fails instead
            throw new IllegalStateException("Could not prepare the export of [" + structure + "] in schema [" + schema + "]", e);
        }

        databaseExecutionService.executeStatement(dataSource, sql, true, false, true, false, output);
    }

    /**
     * The order a table's rows are exported in: by its primary key, every column of it in the key's
     * order and whatever their types, so that the same rows are always written as the same file.
     *
     * @param connection the connection
     * @param schema the schema
     * @param table the table
     * @return the {@code ORDER BY} clause with a leading space, or an empty string for a table without
     *         a primary key
     * @throws SQLException when the key cannot be read
     */
    public static String orderByPrimaryKey(Connection connection, String schema, String table) throws SQLException {
        SortedMap<Short, String> keyColumns = new TreeMap<>();
        try (ResultSet primaryKeys = connection.getMetaData()
                                               .getPrimaryKeys(connection.getCatalog(), schema, table)) {
            while (primaryKeys.next()) {
                keyColumns.put(primaryKeys.getShort(JDBC_KEY_SEQUENCE_PROPERTY),
                        primaryKeys.getString(DatabaseParameters.JDBC_COLUMN_NAME_PROPERTY));
            }
        }
        if (keyColumns.isEmpty()) {
            return "";
        }
        return keyColumns.values()
                         .stream()
                         .map(column -> "\"" + column.replace("\"", "\"\"") + "\"")
                         .collect(Collectors.joining(", ", " ORDER BY ", ""));
    }

    /**
     * Export statement.
     *
     * @param datasource the datasource
     * @param statement the statement
     * @param output the output
     */
    public void exportStatement(String datasource, String statement, OutputStream output) {
        DirigibleDataSource dataSource = datasourceManager.getDataSource(datasource);
        if (dataSource != null) {
            try (Connection connection = dataSource.getConnection()) {
                ISqlDialect dialect = SqlDialectFactory.getDialect(dataSource);
                if (dataSource.getDatabaseSystem()
                              .isMongoDB()) {
                    dialect.exportData(connection, statement, output);
                    return;
                }
            } catch (Exception e) {
                logger.error(e.getMessage(), e);
            }

            databaseExecutionService.executeStatement(dataSource, statement, true, false, true, false, output);
        }

    }

    public void exportStatement(String datasource, String statement, Optional<JsonElement> parameters, PipedOutputStream output) {
        DirigibleDataSource dataSource = datasourceManager.getDataSource(datasource);
        if (dataSource != null) {
            databaseExecutionService.executeStatement(dataSource, statement, parameters, true, false, true, false, output);
        }

    }

    /**
     * Get structure type by datasource.
     *
     * @param datasource the datasource
     * @return the string
     */
    public String structureExportType(String datasource) {
        DirigibleDataSource dataSource = datasourceManager.getDataSource(datasource);
        if (dataSource != null) {
            String productName = null;
            try {
                if (dataSource.getDatabaseSystem()
                              .isMongoDB()) {
                    return "json";
                }
            } catch (Exception e) {
                logger.error(e.getMessage(), e);
            }

            return "csv";
        }
        return "error";
    }

    /**
     * Export schema.
     *
     * @param datasource the datasource
     * @param schema the schema
     * @param output the output
     */
    public void exportSchema(String datasource, String schema, OutputStream output) {
        try {
            ZipOutputStream zipOutputStream = null;
            try {
                zipOutputStream = new ZipOutputStream(output);

                DirigibleDataSource dataSource = datasourceManager.getDataSource(datasource);
                if (dataSource != null) {
                    String metadata = DatabaseMetadataHelper.getMetadataAsJson(dataSource);
                    JsonElement database = GsonHelper.parseJson(metadata);
                    JsonArray schemes = database.getAsJsonObject()
                                                .get("schemas")
                                                .getAsJsonArray();
                    for (int i = 0; i < schemes.size(); i++) {
                        JsonObject scheme = schemes.get(i)
                                                   .getAsJsonObject();
                        if (!scheme.get("name")
                                   .getAsString()
                                   .equalsIgnoreCase(schema)) {
                            continue;
                        }
                        JsonArray tables = scheme.get("tables")
                                                 .getAsJsonArray();
                        for (int j = 0; j < tables.size(); j++) {
                            JsonObject table = tables.get(j)
                                                     .getAsJsonObject();
                            String artifact = table.get("name")
                                                   .getAsString();
                            String artifactName = "\"" + schema + "\".\"" + artifact + "\"";
                            String sql = "SELECT * FROM " + artifactName;
                            try {
                                sql = SqlDialectFactory.getDialect(dataSource)
                                                       .allQuery(artifactName);
                                try (Connection connection = dataSource.getConnection()) {
                                    String integerPrimaryKey = getIntegerPrimaryKey(connection, artifact);
                                    if (integerPrimaryKey != null) {
                                        sql += " ORDER BY \"" + integerPrimaryKey + "\"";
                                    }
                                }
                            } catch (Exception e) {
                                logger.error(e.getMessage(), e);
                            }
                            ZipEntry zipEntry = new ZipEntry(schema + "." + artifact + ".csv");
                            zipOutputStream.putNextEntry(zipEntry);
                            databaseExecutionService.executeStatement(dataSource, sql, true, false, true, false, zipOutputStream);
                            zipOutputStream.closeEntry();
                        }
                    }
                }

            } finally {
                if (zipOutputStream != null) {
                    zipOutputStream.finish();
                    zipOutputStream.flush();
                    zipOutputStream.close();
                }
            }

        } catch (IOException | SQLException e) {
            if (logger.isErrorEnabled()) {
                logger.error(e.getMessage());
            }
        }
    }

    public static String getIntegerPrimaryKey(Connection connection, String tableName) {
        String integerPrimaryKey = null;
        try {
            DatabaseMetaData metaData = connection.getMetaData();
            ResultSet primaryKeysResultSet = metaData.getPrimaryKeys(connection.getCatalog(), null, tableName);
            if (primaryKeysResultSet.next()) {
                String columnName = primaryKeysResultSet.getString(DatabaseParameters.JDBC_COLUMN_NAME_PROPERTY);
                ResultSet columns = metaData.getColumns(connection.getCatalog(), null, tableName, columnName);
                if (columns.next()) {
                    String columnType = columns.getString(DatabaseParameters.JDBC_COLUMN_TYPE_PROPERTY);
                    if (DataType.INTEGER.isOfType(DataTypeUtils.getUnifiedDatabaseType(columnType))) {
                        integerPrimaryKey = columnName;
                    }
                }
            }
        } catch (SQLException e) {
            // Do nothing
        }

        return integerPrimaryKey;
    }

}
