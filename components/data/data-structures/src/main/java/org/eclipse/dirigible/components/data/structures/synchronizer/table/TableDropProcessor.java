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
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;

import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The Table Drop Processor.
 */
public class TableDropProcessor {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(TableDropProcessor.class);

    /** The metadata types of a table, which no view, sequence or system table is reported under. */
    private static final Set<String> TABLE_TYPES = Set.of("TABLE", "BASE TABLE", "PARTITIONED TABLE");

    /**
     * Drops the table when it is empty. A table that holds rows stays, and so does one whose rows
     * cannot be counted. Nothing is done where the database holds no table of exactly that name. The
     * drop is never a cascade: a table a view or a foreign key of another table reads is refused by the
     * database.
     *
     * @param connection the connection
     * @param tableModel the table model
     * @return false, if the table stays because it holds rows
     * @throws SQLException the refusal, naming the table and carrying the database's reason
     */
    public static boolean execute(Connection connection, Table tableModel) throws SQLException {
        String name = tableModel.getName();
        logger.info("Processing Drop Table: [{}]", name);
        if (!exists(connection, name)) {
            return true;
        }
        try {
            if (!isEmpty(connection, name)) {
                logger.warn("Table [{}] is not dropped, because it is not empty", name);
                return false;
            }
            dropForeignKeys(connection, name);
            executeUpdate(connection, SqlFactory.getNative(connection)
                                                .drop()
                                                .table(quoted(name))
                                                .build());
            return true;
        } catch (SQLException e) {
            if (!exists(connection, name)) {
                logger.debug("Table [{}] was dropped by another instance meanwhile", name, e);
                return true;
            }
            throw new SQLException("Failed to drop table [" + name + "]: " + e.getMessage(), e);
        }
    }

    private static boolean isEmpty(Connection connection, String name) throws SQLException {
        String sql = SqlFactory.getNative(connection)
                               .select()
                               .column("COUNT(*)")
                               .from(quoted(name))
                               .build();
        logger.info(sql);
        try (PreparedStatement statement = connection.prepareStatement(sql); ResultSet count = statement.executeQuery()) {
            return count.next() && count.getLong(1) == 0;
        }
    }

    /**
     * Drops the foreign keys the table itself has, which hold the tables they refer to: of two removed
     * tables referring to each other neither could be dropped. A refused one is left to the drop of the
     * table, which takes the table's own keys with it.
     */
    private static void dropForeignKeys(Connection connection, String name) throws SQLException {
        for (String foreignKey : TableForeignKeysCreateProcessor.existingForeignKeys(connection, name)) {
            try {
                executeUpdate(connection, SqlFactory.getNative(connection)
                                                    .drop()
                                                    .constraint(quoted(foreignKey))
                                                    .fromTable(quoted(name))
                                                    .build());
            } catch (SQLException e) {
                logger.warn("Foreign key [{}] of table [{}] cannot be dropped", foreignKey, name, e);
            }
        }
    }

    /**
     * Whether the connection's schema holds a table of exactly this name. The metadata lookup takes the
     * name as a pattern, in which an underscore matches any character, so what it finds is compared.
     */
    private static boolean exists(Connection connection, String name) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        boolean caseSensitive = metadata.supportsMixedCaseQuotedIdentifiers();
        try (ResultSet tables = metadata.getTables(null, connection.getSchema(), name, null)) {
            while (tables.next()) {
                String found = tables.getString("TABLE_NAME");
                if (TABLE_TYPES.contains(tables.getString("TABLE_TYPE"))
                        && (caseSensitive ? name.equals(found) : name.equalsIgnoreCase(found))) {
                    return true;
                }
            }
            return false;
        }
    }

    private static String quoted(String name) {
        return "\"" + name + "\"";
    }

    private static void executeUpdate(Connection connection, String sql) throws SQLException {
        logger.info(sql);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.executeUpdate();
        }
    }

}
