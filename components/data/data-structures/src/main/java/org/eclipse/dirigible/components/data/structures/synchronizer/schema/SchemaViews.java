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
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.View;
import org.eclipse.dirigible.components.data.structures.synchronizer.table.TableAlterProcessor;
import org.eclipse.dirigible.components.data.structures.synchronizer.view.ViewCreateProcessor;
import org.eclipse.dirigible.components.data.structures.synchronizer.view.ViewDropProcessor;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.database.DirigibleConnection;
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

    /**
     * Each view or materialized view of PostgreSQL that reads one of the given schema: its name, the
     * name of the one it reads, and whether it is in that schema itself.
     */
    private static final String VIEW_DEPENDENCIES =
            "SELECT DISTINCT reader.relname, target.relname, reader.relnamespace = target.relnamespace" + " FROM pg_catalog.pg_depend d" //
                    + " JOIN pg_catalog.pg_rewrite rule ON rule.oid = d.objid" //
                    + " JOIN pg_catalog.pg_class reader ON reader.oid = rule.ev_class" //
                    + " JOIN pg_catalog.pg_class target ON target.oid = d.refobjid" //
                    + " JOIN pg_catalog.pg_namespace n ON n.oid = target.relnamespace" //
                    + " WHERE d.classid = 'pg_catalog.pg_rewrite'::regclass AND d.refclassid = 'pg_catalog.pg_class'::regclass"
                    + " AND reader.oid <> target.oid AND target.relkind = 'v' AND n.nspname = ?";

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
        Set<String> readByOthers = refusals.isEmpty() ? Set.of() : viewsReadByOthers(connection, schemaModel);
        List<View> replaceable = refusals.keySet()
                                         .stream()
                                         .filter(view -> withReaders(schemaModel.getViews(), List.of(view)).stream()
                                                                                                           .map(View::getName)
                                                                                                           .noneMatch(
                                                                                                                   readByOthers::contains))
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
     * The views of the schema file that a view it does not declare reads. PostgreSQL knows them, in any
     * schema and materialized ones too; elsewhere the text of the definitions in the connection's
     * schema is searched for the names.
     */
    private static Set<String> viewsReadByOthers(SchemaPassConnection connection, Schema schemaModel) throws SQLException {
        Set<String> declared = schemaModel.getViews()
                                          .stream()
                                          .map(View::getName)
                                          .collect(Collectors.toSet());
        boolean dependenciesKnown =
                connection.get() instanceof DirigibleConnection current && current.getDatabaseSystem() == DatabaseSystem.POSTGRESQL;
        Set<String> read = new HashSet<>();
        try (PreparedStatement statement = connection.get()
                                                     .prepareStatement(dependenciesKnown ? VIEW_DEPENDENCIES : VIEW_DEFINITIONS)) {
            statement.setString(1, connection.get()
                                             .getSchema());
            try (ResultSet others = statement.executeQuery()) {
                while (others.next()) {
                    if (dependenciesKnown) {
                        if (!others.getBoolean(3) || !declared.contains(others.getString(1))) {
                            read.add(others.getString(2));
                        }
                    } else if (!declared.contains(others.getString(1)) && others.getString(2) != null) {
                        String definition = others.getString(2);
                        declared.stream()
                                .filter(name -> isNamed(name, definition))
                                .forEach(read::add);
                    }
                }
            }
        } catch (SQLException e) {
            logger.debug("The database does not tell which views read others", e);
            connection.recoverAfterRefusal();
        }
        return read;
    }

    private static boolean isNamed(String view, String definition) {
        return Pattern.compile("(?<!\\w)" + Pattern.quote(view) + "(?!\\w)")
                      .matcher(definition)
                      .find();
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
     * Drops the views of the schema that read a column its tables widen to a large text (#9910), and
     * the views reading them, before the tables are altered (#9981): PostgreSQL changes no type under a
     * view. The pass creates them again after the tables. The readers are the database's own
     * dependencies, so this is PostgreSQL only - another database widens under a view, or refuses it
     * without breaking the connection. A table whose column a view the schema does not declare reads
     * gets none of its readers dropped: its widening waits until that view is gone.
     *
     * @param connection the connection
     * @param schemaModel the schema model
     * @param tables the tables the pass alters
     * @return the views dropped, empty when no column has to be freed
     * @throws SQLException if no usable connection can be acquired
     */
    public static List<View> dropReadersOfLargeTextsToWiden(SchemaPassConnection connection, Schema schemaModel, List<Table> tables)
            throws SQLException {
        Map<String, View> declared = new HashMap<>();
        schemaModel.getViews()
                   .forEach(view -> declared.put(view.getName()
                                                     .toUpperCase(Locale.ROOT),
                           view));
        Set<View> readers = new LinkedHashSet<>();
        for (Table table : tables) {
            try {
                Set<String> tableReaders = TableAlterProcessor.viewsReadingLargeTextsToWiden(connection.get(), table);
                if (tableReaders.stream()
                                .allMatch(reader -> declared.containsKey(reader.toUpperCase(Locale.ROOT)))) {
                    tableReaders.forEach(reader -> readers.add(declared.get(reader.toUpperCase(Locale.ROOT))));
                } else {
                    logger.debug("A large text of table [{}] of schema [{}] is read by a view the schema does not declare: {}",
                            table.getName(), schemaModel.getName(), tableReaders);
                }
            } catch (SQLException | RuntimeException e) {
                logger.debug("Table [{}] of schema [{}] is not checked for a large text to widen", table.getName(), schemaModel.getName(),
                        e);
                connection.recoverAfterRefusal();
            }
        }
        if (readers.isEmpty()) {
            return List.of();
        }
        List<View> dropped = withReaders(schemaModel.getViews(), readers);
        dropRetired(connection, dropped);
        return dropped;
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
                 .filter(view -> !affected.contains(view) && isNamed(name, view.getQuery()))
                 .toList()
                 .forEach(affected::add);
        }
        return views.stream()
                    .filter(affected::contains)
                    .toList();
    }

}
