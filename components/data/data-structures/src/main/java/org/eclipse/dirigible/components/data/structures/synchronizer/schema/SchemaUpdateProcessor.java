/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer.schema;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.View;
import org.eclipse.dirigible.components.data.structures.synchronizer.table.TableAlterProcessor;
import org.eclipse.dirigible.components.data.structures.synchronizer.table.TableCreateProcessor;
import org.eclipse.dirigible.components.data.structures.synchronizer.table.TableForeignKeysCreateProcessor;
import org.eclipse.dirigible.components.data.structures.synchronizer.table.TableForeignKeysDropProcessor;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The Schema Update Processor.
 */
public class SchemaUpdateProcessor {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(SchemaUpdateProcessor.class);

    /**
     * Execute the corresponding statement. A refused table is logged and skipped, the next one starts
     * on a usable connection, and the refused tables are reported once every other table, foreign key
     * and view had its turn (#7766).
     *
     * @param connection the connection of the schema pass
     * @param schemaModel the schema model
     * @throws SQLException naming the refused tables, or when no connection can be acquired
     */
    public static void execute(SchemaPassConnection connection, Schema schemaModel) throws SQLException {
        RefusedStructures refused = new RefusedStructures();
        // the views below create them again
        SchemaViews.dropReadersOfLargeTextsToWiden(connection, schemaModel, schemaModel.getTables());

        for (Table tableModel : schemaModel.getTables()) {
            try {
                if (!SqlFactory.getNative(connection.get())
                               .existsTable(connection.get(), tableModel.getName())) {
                    TableCreateProcessor.execute(connection.get(), tableModel, true);
                } else {
                    TableAlterProcessor.execute(connection.get(), tableModel, true);
                }
            } catch (SQLException | RuntimeException e) {
                logger.error("Failed to create or alter table [{}] of schema [{}]", tableModel.getName(), schemaModel.getName(), e);
                refused.add(tableModel.getName(), e);
                connection.recoverAfterRefusal();
            }
        }

        for (Table tableModel : schemaModel.getTables()) {
            try {
                TableForeignKeysDropProcessor.execute(connection.get(), tableModel);
                TableForeignKeysCreateProcessor.execute(connection.get(), tableModel);
            } catch (SQLException e) {
                if (logger.isErrorEnabled()) {
                    logger.error(e.getMessage(), e);
                }
                connection.recoverAfterRefusal();
            }
        }

        SchemaViews.recreate(connection, schemaModel, schemaModel.getViews(), refused);

        refused.throwIfAny(schemaModel);
    }

    /**
     * Attempts again, on the tables of a created schema, the declared keys, checks and indexes the
     * alter could not add (#8317, #8794, #9488) and the large-text widenings it could not apply
     * (#9981). A view of the schema that reads a column to widen is dropped around the widening and
     * created again, as on the schema's alter.
     *
     * @param connection the connection of the schema pass
     * @param schemaModel the schema model
     * @throws SQLException naming the views refused when they are created again, or when no connection
     *         can be acquired
     */
    public static void retryConstraints(SchemaPassConnection connection, Schema schemaModel) throws SQLException {
        List<Table> pending = new ArrayList<>();
        for (Table table : schemaModel.getTables()) {
            if (!TableAlterProcessor.isReconciled(connection.get(), table)) {
                pending.add(table);
            }
        }
        List<View> dropped = SchemaViews.dropReadersOfLargeTextsToWiden(connection, schemaModel, pending);
        for (Table table : pending) {
            TableAlterProcessor.retryConstraints(connection.get(), table, true);
        }
        if (!dropped.isEmpty()) {
            RefusedStructures refused = new RefusedStructures();
            SchemaViews.recreate(connection, schemaModel, dropped, refused);
            refused.throwIfAny(schemaModel);
        }
    }

}
