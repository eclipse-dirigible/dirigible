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
import java.sql.Types;

import org.eclipse.dirigible.components.base.spring.BeanProvider;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.database.sql.DataType;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Where a batched schedule's pass stands (issue #9344): the key of the last row the pass handled,
 * kept in the tenant's {@code DIRIGIBLE_SCHEDULE_CURSORS} table, one row per schedule.
 * <p>
 * A schedule bounded with {@code batch:} handles one key-ordered page of its selection per tick and
 * continues after the stored key on the next one. The cursor lives in the tenant's database so that
 * a restart in the middle of a pass resumes it instead of leaving the rest of the selection to the
 * next cron tick, and so that every instance continues the same pass.
 * <p>
 * {@link #lock(String, Class, String)} takes a row lock on the schedule's cursor and holds it, on a
 * connection of its own, until {@link #close()}: a tick running on another instance waits for it
 * and then reads the key this tick stored, so no batch is handled twice by two instances. The rows
 * of the batch are written in their own units meanwhile; the new position is written by
 * {@link #advance(Number)} or {@link #clear()} and committed by {@link #close()}, after the batch
 * was handled, so a pass interrupted halfway through a batch handles that batch again rather than
 * skipping the rest of it.
 * <p>
 * Usage from a generated job: {@code try (ScheduleCursor cursor = ScheduleCursor.lock(name,
 * ItemEntity.class, "Id")) { ... }}
 */
public final class ScheduleCursor implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(ScheduleCursor.class);

    /** Unquoted table name - used for metadata existence checks and by the DML builders. */
    static final String TABLE_NAME = "DIRIGIBLE_SCHEDULE_CURSORS";

    /** The schedule the row is the cursor of - the fully qualified name of its generated job. */
    static final String COLUMN_SCHEDULE = "SCHEDULE_NAME";

    /** The key of the last row the pass handled; null when no pass is in progress. */
    static final String COLUMN_AFTER = "SCHEDULE_AFTER";

    private final Connection connection;

    private final String schedule;

    private final Class<?> keyType;

    private final Long stored;

    private ScheduleCursor(Connection connection, String schedule, Class<?> keyType, Long stored) {
        this.connection = connection;
        this.schedule = schedule;
        this.keyType = keyType;
        this.stored = stored;
    }

    /**
     * Locks the cursor of a schedule in the current tenant, creating it when the schedule has none.
     *
     * @param schedule the schedule's identity - the fully qualified name of its generated job
     * @param entityClass the entity the schedule selects
     * @param keyProperty the entity's integer key property the selection is ordered by
     * @return the locked cursor; close it to commit what was written and release the lock
     * @throws IllegalStateException if the cursor cannot be read or locked
     */
    public static ScheduleCursor lock(String schedule, Class<?> entityClass, String keyProperty) {
        Class<?> keyType = keyTypeOf(entityClass, keyProperty);
        Connection connection = null;
        try {
            connection = BeanProvider.getBean(DataSourcesManager.class)
                                     .getDefaultDataSource()
                                     .getConnection();
            // The table and the schedule's row are created in autocommit, so that neither the DDL nor a
            // lost duplicate-insert race happens inside the locking transaction (PostgreSQL aborts a
            // transaction on any failed statement).
            createTableIfAbsent(connection);
            insertRowIfAbsent(connection, schedule);
            connection.setAutoCommit(false);
            return new ScheduleCursor(connection, schedule, keyType, selectForUpdate(connection, schedule));
        } catch (SQLException ex) {
            closeQuietly(connection, ex);
            throw new IllegalStateException("Cannot lock the cursor of schedule [" + schedule + "]", ex);
        }
    }

    /**
     * The key the pass continues after.
     *
     * @return the stored key, in the type of the entity's key property; null when no pass is in
     *         progress
     */
    public Object after() {
        if (stored == null) {
            return null;
        }
        if (keyType == Long.class || keyType == long.class) {
            return stored;
        }
        if (keyType == Short.class || keyType == short.class) {
            return stored.shortValue();
        }
        return Math.toIntExact(stored);
    }

    /**
     * Stores the key of the last row of the batch: the next tick continues after it.
     *
     * @param key the key of the last row handled
     */
    public void advance(Number key) {
        write(key.longValue());
    }

    /** Ends the pass: the selection has no rows left after the last batch. */
    public void clear() {
        write(null);
    }

    /**
     * Commits what was written and releases the lock.
     *
     * @throws IllegalStateException if the commit fails
     */
    @Override
    public void close() {
        try {
            connection.commit();
        } catch (SQLException ex) {
            throw new IllegalStateException("Cannot store the cursor of schedule [" + schedule + "]", ex);
        } finally {
            closeQuietly(connection, null);
        }
    }

    private void write(Long after) {
        String sql = SqlFactory.getNative(connection)
                               .update()
                               .table(TABLE_NAME)
                               .set(COLUMN_AFTER, "?")
                               .where(COLUMN_SCHEDULE + " = ?")
                               .build();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            if (after == null) {
                statement.setNull(1, Types.BIGINT);
            } else {
                statement.setLong(1, after);
            }
            statement.setString(2, schedule);
            statement.executeUpdate();
        } catch (SQLException ex) {
            throw new IllegalStateException("Cannot store the cursor of schedule [" + schedule + "]", ex);
        }
    }

    private static Class<?> keyTypeOf(Class<?> entityClass, String keyProperty) {
        try {
            return entityClass.getField(keyProperty)
                              .getType();
        } catch (NoSuchFieldException ex) {
            throw new IllegalArgumentException("Entity [" + entityClass.getName() + "] has no key property [" + keyProperty + "]", ex);
        }
    }

    private static Long selectForUpdate(Connection connection, String schedule) throws SQLException {
        String sql = SqlFactory.getNative(connection)
                               .select()
                               .column(COLUMN_AFTER)
                               .from(TABLE_NAME)
                               .where(COLUMN_SCHEDULE + " = ?")
                               .forUpdate()
                               .build();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, schedule);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new SQLException("The cursor row of schedule [" + schedule + "] is missing");
                }
                long after = resultSet.getLong(1);
                return resultSet.wasNull() ? null : after;
            }
        }
    }

    private static void insertRowIfAbsent(Connection connection, String schedule) throws SQLException {
        String exists = SqlFactory.getNative(connection)
                                  .select()
                                  .column(COLUMN_SCHEDULE)
                                  .from(TABLE_NAME)
                                  .where(COLUMN_SCHEDULE + " = ?")
                                  .build();
        try (PreparedStatement statement = connection.prepareStatement(exists)) {
            statement.setString(1, schedule);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    return;
                }
            }
        }
        String insert = SqlFactory.getNative(connection)
                                  .insert()
                                  .into(TABLE_NAME)
                                  .column(COLUMN_SCHEDULE)
                                  .build();
        try (PreparedStatement statement = connection.prepareStatement(insert)) {
            statement.setString(1, schedule);
            statement.executeUpdate();
        } catch (SQLException duplicate) {
            // Another instance's first tick created the row in the meantime; the lock that follows waits
            // for it like for any other.
            LOGGER.debug("The cursor of schedule [{}] was created concurrently", schedule, duplicate);
        }
    }

    private static void createTableIfAbsent(Connection connection) throws SQLException {
        if (SqlFactory.getNative(connection)
                      .existsTable(connection, TABLE_NAME)) {
            return;
        }
        String sql = SqlFactory.getNative(connection)
                               .create()
                               .table(quoted(TABLE_NAME))
                               .column(quoted(COLUMN_SCHEDULE), DataType.VARCHAR, true, false, false, "(255)")
                               .column(quoted(COLUMN_AFTER), DataType.BIGINT, false, true, false)
                               .build();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.executeUpdate();
            LOGGER.info("Created the schedule cursor table using sql [{}]", sql);
        } catch (SQLException ex) {
            // Another instance's first tick may have created the table in the meantime; tolerate it.
            if (SqlFactory.getNative(connection)
                          .existsTable(connection, TABLE_NAME)) {
                LOGGER.debug("The schedule cursor table was created concurrently", ex);
                return;
            }
            throw ex;
        }
    }

    private static String quoted(String identifier) {
        return "\"" + identifier + "\"";
    }

    private static void closeQuietly(Connection connection, Exception cause) {
        if (connection == null) {
            return;
        }
        try {
            if (!connection.getAutoCommit()) {
                connection.rollback();
                connection.setAutoCommit(true);
            }
            connection.close();
        } catch (SQLException ex) {
            if (cause != null) {
                cause.addSuppressed(ex);
            } else {
                LOGGER.warn("Cannot close the connection of a schedule cursor", ex);
            }
        }
    }
}
