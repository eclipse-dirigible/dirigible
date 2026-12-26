/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.impl.db.DbSqlSession;
import org.flowable.common.engine.impl.interceptor.CommandContext;

/**
 * Locks the rows that say a process instance is being worked on, in the transaction of an engine
 * command. A running exclusive step holds the row of its process instance, and a completion of a
 * user task that of the task ({@link TaskCompletionLock}), both until they end.
 *
 * <p>
 * Nobody waits here while holding a lock: {@link #tryLock} takes what is free and names a row that
 * is not, and {@link #awaitRow} is for the start of a transaction. So these locks alone never make
 * a deadlock, whatever the order in which the engine writes the same rows.
 */
final class ProcessInstanceRows {

    private static final String EXECUTIONS = "ACT_RU_EXECUTION";
    private static final String TASKS = "ACT_RU_TASK";
    private static final String SQL_SERVER = "mssql";
    /** The SQL states of a lock that was not free in time: H2's and PostgreSQL's. */
    private static final Set<String> LOCK_TIMEOUT_SQL_STATES = Set.of("HYT00", "55P03");

    /**
     * One row.
     *
     * @param table its table
     * @param id its id
     */
    record Row(String table, String id) {
    }

    /** The database gave up waiting for a row, which is still locked. */
    static final class StillLockedException extends FlowableException {

        private static final long serialVersionUID = 1L;

        private StillLockedException(Row row, SQLException cause) {
            super("Row [" + row.id() + "] of [" + row.table() + "] is still locked", cause);
            setLogged(false);
        }
    }

    private ProcessInstanceRows() {}

    /**
     * Holds an instance's row until the command ends, as the engine does for an exclusive step, but
     * before anything of the instance is read. It changes nothing.
     *
     * @param commandContext the running command
     * @param instanceId the process instance
     */
    static void hold(CommandContext commandContext, String instanceId) {
        String sql = "UPDATE " + table(commandContext, EXECUTIONS) + " SET REV_ = REV_ WHERE ID_ = ?";
        try (PreparedStatement statement = connection(commandContext).prepareStatement(sql)) {
            statement.setString(1, instanceId);
            statement.executeUpdate();
        } catch (SQLException ex) {
            throw new FlowableException("Could not lock process instance [" + instanceId + "]", ex);
        }
    }

    /**
     * Waits for a row and locks it. The command must hold no lock yet.
     *
     * @param commandContext the running command
     * @param row the row, which may be gone
     * @throws StillLockedException when the database limits how long it waits
     */
    static void awaitRow(CommandContext commandContext, Row row) {
        try {
            select(commandContext, row.table(), "ID_", List.of(row.id()), Locking.WAIT);
        } catch (SQLException ex) {
            if (LOCK_TIMEOUT_SQL_STATES.contains(ex.getSQLState())) {
                throw new StillLockedException(row, ex);
            }
            throw new FlowableException("Could not lock row [" + row.id() + "] of [" + row.table() + "]", ex);
        }
    }

    /**
     * Locks the rows of the instances and of their user tasks, without waiting.
     *
     * @param commandContext the running command
     * @param instanceIds the process instances
     * @return a row another transaction holds, empty when all are locked now
     */
    static Optional<Row> tryLock(CommandContext commandContext, Collection<String> instanceIds) {
        return tryLock(commandContext, EXECUTIONS, "ID_", instanceIds).or(
                () -> tryLock(commandContext, TASKS, "PROC_INST_ID_", instanceIds));
    }

    private static Optional<Row> tryLock(CommandContext commandContext, String table, String column, Collection<String> values) {
        try {
            Set<String> locked = select(commandContext, table, column, values, Locking.SKIP);
            return select(commandContext, table, column, values, Locking.NONE).stream()
                                                                              .filter(id -> !locked.contains(id))
                                                                              .findFirst()
                                                                              .map(id -> new Row(table, id));
        } catch (SQLException ex) {
            throw new FlowableException("Could not lock the rows of process instances " + values + " in [" + table + "]", ex);
        }
    }

    private enum Locking {

        NONE("", ""), WAIT(" FOR UPDATE", " WITH (UPDLOCK, ROWLOCK)"), SKIP(" FOR UPDATE SKIP LOCKED",
                " WITH (UPDLOCK, ROWLOCK, READPAST)");

        private final String clause;
        /** SQL Server has no such clause but a hint on the table. */
        private final String sqlServerHint;

        Locking(String clause, String sqlServerHint) {
            this.clause = clause;
            this.sqlServerHint = sqlServerHint;
        }
    }

    private static Set<String> select(CommandContext commandContext, String table, String column, Collection<String> values,
            Locking locking) throws SQLException {
        boolean sqlServer = SQL_SERVER.equals(commandContext.getSession(DbSqlSession.class)
                                                            .getDbSqlSessionFactory()
                                                            .getDatabaseType());
        String sql = "SELECT ID_ FROM " + table(commandContext, table) + (sqlServer ? locking.sqlServerHint : "") + " WHERE " + column
                + " IN (" + String.join(", ", Collections.nCopies(values.size(), "?")) + ")" + (sqlServer ? "" : locking.clause);
        try (PreparedStatement statement = connection(commandContext).prepareStatement(sql)) {
            int parameter = 1;
            for (String value : values) {
                statement.setString(parameter++, value);
            }
            Set<String> ids = new HashSet<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    ids.add(rows.getString(1));
                }
            }
            return ids;
        }
    }

    private static Connection connection(CommandContext commandContext) {
        return commandContext.getSession(DbSqlSession.class)
                             .getSqlSession()
                             .getConnection();
    }

    private static String table(CommandContext commandContext, String table) {
        return commandContext.getSession(DbSqlSession.class)
                             .getDbSqlSessionFactory()
                             .getDatabaseTablePrefix()
                + table;
    }
}
