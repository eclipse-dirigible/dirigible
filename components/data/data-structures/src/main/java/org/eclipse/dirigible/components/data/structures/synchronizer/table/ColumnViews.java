/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer.table;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import org.eclipse.dirigible.components.database.DatabaseSystemDeterminer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The views that stand in the way of a change of a column's type (#9875). PostgreSQL refuses to
 * change the type of a column a view reads, and to drop a view another one reads. So the views
 * reading the column, directly or through other views, are dropped before the change and created
 * again after it from the definitions they had, in one transaction: a refused change leaves them as
 * they were. That is done only when a file declares each of them in the connection's data source;
 * otherwise nothing is dropped and the change is refused naming the others. A changed declaration
 * replaces the view later in the same pass, as before. H2 changes the column under its views by
 * itself.
 *
 * @param declared the definitions of the views to drop, by name, in that order; they are created
 *        again in the reverse one
 * @param undeclared the views no file declares, by name, qualified when they are in another schema
 */
record ColumnViews(Map<String, String> declared, List<String> undeclared) {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(ColumnViews.class);

    /**
     * The views and materialized views reading a column of a table in the current schema, directly or
     * through other views: each with its schema, its name, whether it is a view of the current schema,
     * its definition, and how far it is from the column - a view comes after every view it reads. The
     * depth is bounded, as rules between tables can read each other.
     */
    private static final String READERS = """
            WITH RECURSIVE readers(oid, depth) AS (
                SELECT rule.ev_class, 1
                FROM pg_catalog.pg_depend d
                JOIN pg_catalog.pg_rewrite rule ON rule.oid = d.objid
                JOIN pg_catalog.pg_class target ON target.oid = d.refobjid
                JOIN pg_catalog.pg_namespace tn ON tn.oid = target.relnamespace
                JOIN pg_catalog.pg_attribute a ON a.attrelid = target.oid AND a.attnum = d.refobjsubid
                WHERE d.classid = 'pg_catalog.pg_rewrite'::regclass AND d.refclassid = 'pg_catalog.pg_class'::regclass
                AND tn.nspname = current_schema() AND target.relname = ? AND a.attname = ?
                AND rule.ev_class <> target.oid
              UNION
                SELECT rule.ev_class, readers.depth + 1
                FROM readers
                JOIN pg_catalog.pg_depend d ON d.refobjid = readers.oid
                JOIN pg_catalog.pg_rewrite rule ON rule.oid = d.objid
                WHERE d.classid = 'pg_catalog.pg_rewrite'::regclass AND d.refclassid = 'pg_catalog.pg_class'::regclass
                AND rule.ev_class <> readers.oid AND readers.depth < 32)
            SELECT n.nspname, c.relname, c.relkind = 'v' AND n.nspname = current_schema(), pg_catalog.pg_get_viewdef(c.oid),
                MAX(readers.depth)
            FROM readers
            JOIN pg_catalog.pg_class c ON c.oid = readers.oid
            JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
            GROUP BY n.nspname, c.relname, c.relkind, c.oid
            ORDER BY 5 DESC, 2
            """;

    /**
     * The views reading the column.
     *
     * @param connection the connection
     * @param table the table, as the database stores its name
     * @param column the column, as the database stores its name
     * @param declaredViews whether a file declares a view of that name in the connection's data source
     * @return the views, none where the database changes a column under its views
     * @throws SQLException when the catalog cannot be read
     */
    static ColumnViews reading(Connection connection, String table, String column, Predicate<String> declaredViews) throws SQLException {
        Map<String, String> declared = new LinkedHashMap<>();
        List<String> undeclared = new ArrayList<>();
        if (DatabaseSystemDeterminer.determine(connection)
                                    .isPostgreSQL()) {
            try (PreparedStatement statement = connection.prepareStatement(READERS)) {
                statement.setString(1, table);
                statement.setString(2, column);
                try (ResultSet readers = statement.executeQuery()) {
                    while (readers.next()) {
                        String name = readers.getString(2);
                        boolean here = readers.getBoolean(3);
                        if (here && declaredViews.test(name)) {
                            declared.put(name, readers.getString(4));
                        } else {
                            undeclared.add(here ? name : readers.getString(1) + "." + name);
                        }
                    }
                }
            }
        }
        return new ColumnViews(declared, undeclared);
    }

    /**
     * Changes the column, with the declared views dropped before and created again after it.
     *
     * @param connection the connection
     * @param sql the change
     * @throws SQLException the refusal of the change, after which everything is as it was
     */
    void change(Connection connection, String sql) throws SQLException {
        if (declared.isEmpty()) {
            TableAlterProcessor.executeStatement(connection, sql);
            return;
        }
        logger.info("Views {} read the column and are created again after its change", declared.keySet());
        List<String> names = new ArrayList<>(declared.keySet());
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            for (String name : names) {
                TableAlterProcessor.executeStatement(connection, "DROP VIEW " + quoted(name));
            }
            TableAlterProcessor.executeStatement(connection, sql);
            for (String name : names.reversed()) {
                TableAlterProcessor.executeStatement(connection, "CREATE VIEW " + quoted(name) + " AS " + declared.get(name));
            }
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            // a refusal the pool takes for a broken connection closes it, which rolls back as well
            try {
                connection.rollback();
            } catch (SQLException rollback) {
                e.addSuppressed(rollback);
            }
            throw e;
        } finally {
            try {
                connection.setAutoCommit(autoCommit);
            } catch (SQLException closed) {
                logger.debug("The connection is closed after the refused change", closed);
            }
        }
    }

    private static String quoted(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

}
