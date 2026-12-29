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
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.View;
import org.eclipse.dirigible.components.data.structures.synchronizer.table.TableAlterProcessor;
import org.eclipse.dirigible.components.data.structures.synchronizer.table.TableCreateProcessor;
import org.eclipse.dirigible.components.data.structures.synchronizer.table.TableForeignKeysCreateProcessor;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/**
 * The Schema Create Processor.
 */
public class SchemaCreateProcessor {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(SchemaCreateProcessor.class);

    /**
     * Execute the corresponding statement. A refused table is logged and skipped, the next one starts
     * on a usable connection, and the refused tables are reported once every other table, foreign key
     * and view had its turn (#7766).
     *
     * @param connection the connection of the schema pass
     * @param schemaModel the schema model
     * @param declaredViews whether a file declares a view of that name in the schema's data source
     *        (#9875)
     * @throws SQLException naming the refused tables, or when no connection can be acquired
     */
    public static void execute(SchemaPassConnection connection, Schema schemaModel, Predicate<String> declaredViews) throws SQLException {
        RefusedStructures refused = new RefusedStructures();
        createTables(connection, schemaModel, schemaModel.getTables(), refused, declaredViews);
        SchemaViews.recreate(connection, schemaModel, schemaModel.getViews(), refused);
        refused.throwIfAny(schemaModel);
    }

    /**
     * Attempts again only what the database refused before, so a schema that keeps failing costs its
     * other structures nothing (#9860). The views read the tables: once a refused table is accepted,
     * all of them are created again.
     *
     * @param connection the connection of the schema pass
     * @param schemaModel the schema model
     * @param refusedBefore the names of the refused tables and views
     * @param declaredViews whether a file declares a view of that name in the schema's data source
     *        (#9875)
     * @throws SQLException naming what is refused again, or when no connection can be acquired
     */
    public static void retry(SchemaPassConnection connection, Schema schemaModel, Set<String> refusedBefore,
            Predicate<String> declaredViews) throws SQLException {
        RefusedStructures refused = new RefusedStructures(Level.DEBUG);
        List<Table> tables = schemaModel.getTables()
                                        .stream()
                                        .filter(table -> refusedBefore.contains(table.getName()))
                                        .toList();
        createTables(connection, schemaModel, tables, refused, declaredViews);
        boolean tableAccepted = tables.stream()
                                      .anyMatch(table -> !refused.contains(table.getName()));
        List<View> views = tableAccepted ? schemaModel.getViews()
                : schemaModel.getViews()
                             .stream()
                             .filter(view -> refusedBefore.contains(view.getName()))
                             .toList();
        SchemaViews.retry(connection, schemaModel, views, refused);
        refused.throwIfAny(schemaModel);
    }

    private static void createTables(SchemaPassConnection connection, Schema schemaModel, List<Table> tables, RefusedStructures refused,
            Predicate<String> declaredViews) throws SQLException {
        for (Table tableModel : tables) {
            try {
                if (!SqlFactory.getNative(connection.get())
                               .existsTable(connection.get(), tableModel.getName())) {
                    TableCreateProcessor.execute(connection.get(), tableModel, true);
                } else {
                    if (logger.isWarnEnabled()) {
                        logger.warn(String.format("Table [%s] already exists during the create process, hence will be altered.",
                                tableModel.getName()));
                    }
                    TableAlterProcessor.execute(connection.get(), tableModel, declaredViews);
                }
            } catch (SQLException | RuntimeException ex) {
                logger.atLevel(refused.logLevel())
                      .setCause(ex)
                      .log("Failed to create or alter table [{}] of schema [{}]", tableModel.getName(), schemaModel.getName());
                refused.add(tableModel.getName(), ex);
                connection.recoverAfterRefusal();
            }
        }

        for (Table tableModel : tables) {
            try {
                TableForeignKeysCreateProcessor.execute(connection.get(), tableModel);
            } catch (SQLException e) {
                if (logger.isErrorEnabled()) {
                    logger.error(e.getMessage(), e);
                }
                connection.recoverAfterRefusal();
            }
        }
    }

}
