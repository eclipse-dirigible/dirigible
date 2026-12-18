/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.schema.imp.tasks;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.sql.Connection;

import org.eclipse.dirigible.components.data.csvim.processor.CsvimProcessor;
import org.eclipse.dirigible.components.data.export.service.DataImportService;
import org.eclipse.dirigible.components.data.export.service.ImportConfig;
import org.eclipse.dirigible.components.data.export.service.ImportConfigBuilder;
import org.eclipse.dirigible.components.data.processes.schema.export.ExportFilesHelper;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.eclipse.dirigible.components.database.format.CsvTableLoader;
import org.springframework.stereotype.Component;

/**
 * Loads one table of a schema export.
 * <p>
 * The file is read by {@link CsvTableLoader}, which puts back exactly what the export wrote: a
 * {@code NULL} stays {@code NULL} in every type, a text keeps its spaces and its quotes, and a
 * value is bound by its column's type. The table is loaded in one transaction - whole, or not at
 * all - and its identity counters are then moved past the loaded keys, as the CSV import does: a
 * schema export has no counters of its own.
 */
@Component("ImportTableDataTask_ImportSchemaProcess") // used in the bpmn process
class ImportTableDataTask extends BaseImportTask {

    private final DataImportService dataImportService;
    private final DataSourcesManager dataSourcesManager;
    private final CsvimProcessor csvimProcessor;

    ImportTableDataTask(DataImportService dataImportService, DataSourcesManager dataSourcesManager, CsvimProcessor csvimProcessor) {
        this.dataImportService = dataImportService;
        this.dataSourcesManager = dataSourcesManager;
        this.csvimProcessor = csvimProcessor;
    }

    @Override
    protected void execute(ImportProcessContext context) {
        String table = context.getTable();
        String dataSourceName = context.getDataSource();
        String schema = context.getTableSchema();

        String tableDataFilePath = context.getExportPath() + "/" + ExportFilesHelper.createTableDataFilename(table);
        try (InputStream inputStream = new BufferedInputStream(loadDocumentContentAsStream(tableDataFilePath))) {
            DirigibleDataSource dataSource = dataSourcesManager.getDataSource(dataSourceName);
            if (dataSource.getDatabaseSystem()
                          .isMongoDB()) {
                // not a table of rows and columns: its own import
                ImportConfig importConfig = new ImportConfigBuilder().setDistinguishEmptyFromNull(true)
                                                                     .build();
                dataImportService.importData(dataSourceName, schema, table, importConfig, inputStream);
                return;
            }
            load(dataSource, schema, table, inputStream);
        } catch (Exception ex) {
            throw new SchemaImportException(
                    "Failed to import data into table [" + table + "] from document with path [" + tableDataFilePath + "]", ex);
        }
    }

    private void load(DirigibleDataSource dataSource, String schema, String table, InputStream csv) throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                long rows = CsvTableLoader.load(connection, schema, table, csv);
                connection.commit();
                if (rows > 0) {
                    csvimProcessor.restartIdentityColumns(dataSource, connection, schema, table);
                    connection.commit();
                }
            } catch (Exception ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        }
    }

}
