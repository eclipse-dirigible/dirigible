/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.store.java.store.JavaEntityStore;
import org.eclipse.dirigible.components.database.TenantSchemaTable;
import org.eclipse.dirigible.database.sql.DataType;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * One lockable row per named register, in every tenant's schema - the lock that stands for a
 * register as a whole rather than for its rows (dirigible #9969). A write judged against a period
 * register takes it shared and holds it until its unit of work commits; a write that can close a
 * date - a period created, its bounds moved, its status changed - takes it exclusively. So the
 * close waits for every judged write in flight, and a judged write that started after the close
 * committed reads it. A row lock cannot do that for a period that did not cover the date when the
 * write looked, nor for a register of another model, whose rows the writing model cannot name.
 *
 * <p>
 * The row of a name is made the first time it is asked for, on a connection of its own, so no
 * insert runs inside the business transaction; the lock is then taken on the unit's own connection.
 */
@Component
class RegisterLocks implements TenantSchemaTable {

    private static final Logger LOGGER = LoggerFactory.getLogger(RegisterLocks.class);

    /** Unquoted table name - used for metadata existence checks. */
    static final String TABLE_NAME = "DIRIGIBLE_REGISTER_LOCKS";

    static final String COLUMN_NAME = "LOCK_NAME";

    /** The longest register name: a model's generated folder, a slash and an entity name. */
    static final int NAME_MAX_LENGTH = 255;

    private static final String QUOTED_TABLE = quoted(TABLE_NAME);

    private static final String SELECT =
            "SELECT " + quoted(COLUMN_NAME) + " FROM " + QUOTED_TABLE + " WHERE " + quoted(COLUMN_NAME) + " = ?";

    /** The registers whose row is known to exist, by tenant - asked once per tenant per node. */
    private final Set<String> prepared = ConcurrentHashMap.newKeySet();

    private final DataSourcesManager dataSourcesManager;

    private final TenantContext tenantContext;

    private final JavaEntityStore store;

    RegisterLocks(DataSourcesManager dataSourcesManager, TenantContext tenantContext, JavaEntityStore store) {
        this.dataSourcesManager = dataSourcesManager;
        this.tenantContext = tenantContext;
        this.store = store;
    }

    /**
     * Locks the register's row until the current unit of work ends.
     *
     * @param name the register, as {@code <model>/<entity>}
     * @param exclusive whether the lock excludes the other share holders - a write that can close a
     *        date - or only the exclusive ones - a write judged against the register. Where the
     *        database has no share lock (H2), both are exclusive
     * @throws IllegalStateException when no unit of work is open on this thread, or the lock cannot be
     *         taken
     */
    void lock(String name, boolean exclusive) {
        if (name == null || name.isBlank() || name.length() > NAME_MAX_LENGTH) {
            throw new IllegalArgumentException("Register lock name [" + name + "] must be 1 to " + NAME_MAX_LENGTH + " characters");
        }
        if (!tryLock(name, exclusive)) {
            // The row went away since this node made it - a tenant's data replaced by an import, its
            // schema made again: made once more, then locked.
            prepared.remove(preparedKey(name));
            if (!tryLock(name, exclusive)) {
                throw new IllegalStateException("The lock row of register [" + name + "] is missing");
            }
        }
    }

    private boolean tryLock(String name, boolean exclusive) {
        prepare(name);
        return store.join(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT + lockClause(connection, exclusive))) {
                statement.setString(1, name);
                try (ResultSet row = statement.executeQuery()) {
                    return row.next();
                }
            }
        })
                    .orElseThrow(() -> new IllegalStateException(
                            "A register lock lasts as long as its transaction - lock [" + name + "] inside a unit of work"));
    }

    @Override
    public String tableName() {
        return TABLE_NAME;
    }

    @Override
    public void ensureTable(Connection connection) throws SQLException {
        if (SqlFactory.getNative(connection)
                      .existsTable(connection, TABLE_NAME)) {
            return;
        }
        String sql = SqlFactory.getNative(connection)
                               .create()
                               .table(QUOTED_TABLE)
                               .column(quoted(COLUMN_NAME), DataType.VARCHAR, true, false, false, "(" + NAME_MAX_LENGTH + ")")
                               .build();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.executeUpdate();
        } catch (SQLException ex) {
            if (SqlFactory.getNative(connection)
                          .existsTable(connection, TABLE_NAME)) {
                LOGGER.debug("Register lock table already exists after a concurrent creation", ex);
                return;
            }
            throw ex;
        }
    }

    /**
     * Makes the table and the register's row, on a connection of its own, the first time they are
     * needed.
     */
    private void prepare(String name) {
        String key = preparedKey(name);
        if (prepared.contains(key)) {
            return;
        }
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            connection.setAutoCommit(true);
            ensureTable(connection);
            if (!exists(connection, name)) {
                insert(connection, name);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("Could not prepare the lock row of register [" + name + "]", ex);
        }
        prepared.add(key);
    }

    private static void insert(Connection connection, String name) throws SQLException {
        try (PreparedStatement statement =
                connection.prepareStatement("INSERT INTO " + QUOTED_TABLE + " (" + quoted(COLUMN_NAME) + ") VALUES (?)")) {
            statement.setString(1, name);
            statement.executeUpdate();
        } catch (SQLException ex) {
            // Two nodes or threads made the same row at once: the other one's insert stands.
            if (exists(connection, name)) {
                LOGGER.debug("The lock row of register [{}] was made concurrently", name, ex);
                return;
            }
            throw ex;
        }
    }

    private static boolean exists(Connection connection, String name) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(SELECT)) {
            statement.setString(1, name);
            try (ResultSet row = statement.executeQuery()) {
                return row.next();
            }
        }
    }

    /** {@code FOR SHARE} where the database has it (PostgreSQL), {@code FOR UPDATE} otherwise. */
    private static String lockClause(Connection connection, boolean exclusive) throws SQLException {
        if (!exclusive && "PostgreSQL".equalsIgnoreCase(connection.getMetaData()
                                                                  .getDatabaseProductName())) {
            return " FOR SHARE";
        }
        return " FOR UPDATE";
    }

    private String preparedKey(String name) {
        return currentTenantKey() + "|" + name;
    }

    private String currentTenantKey() {
        return tenantContext.isNotInitialized() ? ""
                : tenantContext.getCurrentTenant()
                               .getId();
    }

    private static String quoted(String identifier) {
        return "\"" + identifier + "\"";
    }
}
