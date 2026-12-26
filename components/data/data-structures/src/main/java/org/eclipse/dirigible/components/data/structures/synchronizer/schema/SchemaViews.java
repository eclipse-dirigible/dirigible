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
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.domain.View;
import org.eclipse.dirigible.components.data.structures.synchronizer.view.ViewCreateProcessor;
import org.eclipse.dirigible.components.data.structures.synchronizer.view.ViewDropProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The views of one schema pass.
 */
public final class SchemaViews {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(SchemaViews.class);

    private SchemaViews() {}

    /**
     * Creates views of the schema, in the place of those the database already holds. A view may read
     * another one of the schema: so one that is refused is attempted again as long as another one was
     * placed, and those reading it are dropped when it still is. The other views are never missing.
     *
     * @param connection the connection
     * @param schemaModel the schema model
     * @param views the views to create, all the schema's or some of them
     * @param refused collects the views the database refused in the end
     * @throws SQLException if no usable connection can be acquired
     */
    static void recreate(SchemaPassConnection connection, Schema schemaModel, List<View> views, RefusedStructures refused)
            throws SQLException {
        Map<View, SQLException> refusals = place(connection, views);
        if (!refusals.isEmpty()) {
            List<View> affected = withReaders(schemaModel.getViews(), refusals.keySet());
            for (View view : affected.reversed()) {
                try {
                    ViewDropProcessor.execute(connection.get(), view);
                } catch (SQLException e) {
                    logger.debug("View [{}] of schema [{}] cannot be dropped", view.getName(), schemaModel.getName(), e);
                    connection.recoverAfterRefusal();
                }
            }
            refusals = place(connection, affected);
        }
        refusals.forEach((view, refusal) -> {
            logger.atLevel(refused.logLevel())
                  .setCause(refusal)
                  .log("Failed to create view [{}] of schema [{}]", view.getName(), schemaModel.getName());
            refused.add(view.getName(), refusal);
        });
    }

    /**
     * Drops the views the schema's file no longer declares before its tables are altered: a database
     * refuses to change a column a view reads. A refusal is left to the cleanup of the views, which
     * attempts, records and repeats the drop in every tenant.
     *
     * @param connection the connection
     * @param views the views
     * @throws SQLException if no usable connection can be acquired
     */
    public static void dropRetired(SchemaPassConnection connection, List<View> views) throws SQLException {
        List<View> pending = new ArrayList<>(views);
        boolean progress = true;
        while (progress && !pending.isEmpty()) {
            progress = false;
            for (Iterator<View> remaining = pending.iterator(); remaining.hasNext();) {
                View view = remaining.next();
                try {
                    ViewDropProcessor.execute(connection.get(), view);
                    remaining.remove();
                    progress = true;
                } catch (SQLException e) {
                    logger.debug("View [{}] of [{}] cannot be dropped yet", view.getName(), view.getLocation(), e);
                    connection.recoverAfterRefusal();
                }
            }
        }
    }

    private static Map<View, SQLException> place(SchemaPassConnection connection, List<View> views) throws SQLException {
        List<View> pending = new ArrayList<>(views);
        Map<View, SQLException> refusals = new LinkedHashMap<>();
        boolean progress = true;
        while (progress && !pending.isEmpty()) {
            progress = false;
            refusals.clear();
            for (Iterator<View> remaining = pending.iterator(); remaining.hasNext();) {
                View view = remaining.next();
                try {
                    ViewCreateProcessor.createOrReplace(connection.get(), view);
                    remaining.remove();
                    progress = true;
                } catch (SQLException e) {
                    refusals.put(view, e);
                    connection.recoverAfterRefusal();
                }
            }
        }
        return pending.isEmpty() ? Map.of() : refusals;
    }

    /** The refused views and those naming one of them in their query, directly or not, as declared. */
    private static List<View> withReaders(List<View> views, Collection<View> refused) {
        List<View> affected = new ArrayList<>(refused);
        for (int index = 0; index < affected.size(); index++) {
            String name = affected.get(index)
                                  .getName();
            views.stream()
                 .filter(view -> !affected.contains(view) && view.getQuery()
                                                                 .contains(name))
                 .toList()
                 .forEach(affected::add);
        }
        return views.stream()
                    .filter(affected::contains)
                    .toList();
    }

}
