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

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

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

    /** The views of a schema with their definitions, in the standard's catalog. */
    private static final String VIEW_DEFINITIONS =
            "SELECT TABLE_NAME, VIEW_DEFINITION FROM INFORMATION_SCHEMA.VIEWS WHERE TABLE_SCHEMA = ?";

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
        report(schemaModel, replaceWithReaders(connection, schemaModel, refusals, refusals.keySet()), refused);
    }

    /**
     * Attempts views the database refused before. The views reading one of them work, and are dropped
     * with it only where it can be: one that a view the schema does not declare reads stays in any case
     * (#9860).
     *
     * @param connection the connection
     * @param schemaModel the schema model
     * @param views the views to create
     * @param refused collects the views the database refused again
     * @throws SQLException if no usable connection can be acquired
     */
    static void retry(SchemaPassConnection connection, Schema schemaModel, List<View> views, RefusedStructures refused)
            throws SQLException {
        Map<View, SQLException> refusals = place(connection, views);
        List<String> others = refusals.isEmpty() ? List.of() : definitionsOfOtherViews(connection, schemaModel);
        List<View> replaceable = refusals.keySet()
                                         .stream()
                                         .filter(view -> withReaders(schemaModel.getViews(), List.of(view)).stream()
                                                                                                           .noneMatch(affected -> isNamed(
                                                                                                                   affected, others)))
                                         .toList();
        report(schemaModel, replaceWithReaders(connection, schemaModel, refusals, replaceable), refused);
    }

    /**
     * Drops views and those reading them, and creates them again.
     *
     * @return the views refused in the end
     */
    private static Map<View, SQLException> replaceWithReaders(SchemaPassConnection connection, Schema schemaModel,
            Map<View, SQLException> refusals, Collection<View> replaceable) throws SQLException {
        Map<View, SQLException> remaining = new LinkedHashMap<>(refusals);
        if (!replaceable.isEmpty()) {
            List<View> affected = withReaders(schemaModel.getViews(), replaceable);
            for (View view : affected.reversed()) {
                try {
                    ViewDropProcessor.execute(connection.get(), view);
                } catch (SQLException e) {
                    logger.debug("View [{}] of schema [{}] cannot be dropped", view.getName(), schemaModel.getName(), e);
                    connection.recoverAfterRefusal();
                }
            }
            affected.forEach(remaining::remove);
            remaining.putAll(place(connection, affected));
        }
        return remaining;
    }

    /**
     * The definitions of the views in the connection's schema that the schema file does not declare.
     */
    private static List<String> definitionsOfOtherViews(SchemaPassConnection connection, Schema schemaModel) throws SQLException {
        Set<String> declared = schemaModel.getViews()
                                          .stream()
                                          .map(View::getName)
                                          .collect(Collectors.toSet());
        List<String> definitions = new ArrayList<>();
        try (PreparedStatement statement = connection.get()
                                                     .prepareStatement(VIEW_DEFINITIONS)) {
            statement.setString(1, connection.get()
                                             .getSchema());
            try (ResultSet views = statement.executeQuery()) {
                while (views.next()) {
                    if (!declared.contains(views.getString(1)) && views.getString(2) != null) {
                        definitions.add(views.getString(2));
                    }
                }
            }
        } catch (SQLException e) {
            logger.debug("The database does not tell the definitions of its views", e);
            connection.recoverAfterRefusal();
        }
        return definitions;
    }

    private static boolean isNamed(View view, List<String> definitions) {
        Pattern name = Pattern.compile("(?<!\\w)" + Pattern.quote(view.getName()) + "(?!\\w)");
        return definitions.stream()
                          .anyMatch(definition -> name.matcher(definition)
                                                      .find());
    }

    private static void report(Schema schemaModel, Map<View, SQLException> refusals, RefusedStructures refused) {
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
