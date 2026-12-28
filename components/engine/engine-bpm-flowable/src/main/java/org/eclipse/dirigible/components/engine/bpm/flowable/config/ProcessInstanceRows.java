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
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.impl.db.DbSqlSession;
import org.flowable.common.engine.impl.interceptor.CommandContext;

/**
 * The rows that tell whether a process instance is at work: a running exclusive step holds the row
 * of its instance (the engine clears the instance's lock time as the step begins), a completion of
 * a user task that of the task ({@link TaskCompletionLock}), a message to a receive task that of
 * the execution at the task, all until they end.
 *
 * <p>
 * {@link #lock} does not wait for a row: it takes all of them or fails. So it adds no deadlock,
 * whatever the order in which the engine writes the same rows, and no lock or statement timeout of
 * the database plays a part. That is tested on H2 and PostgreSQL only.
 */
final class ProcessInstanceRows {

    private static final String EXECUTIONS = "ACT_RU_EXECUTION";
    private static final String TASKS = "ACT_RU_TASK";
    private static final String SQL_SERVER = "mssql";

    /** The SQL states of a row that is not free: H2's and PostgreSQL's. */
    private static final Set<String> LOCKED_SQL_STATES = Set.of("HYT00", "55P03");
    /** The same as error codes, where the SQL state says less: MySQL's, MariaDB's and SQL Server's. */
    private static final Set<Integer> LOCKED_ERROR_CODES = Set.of(3572, 1205, 1222);
    /** The error code of MySQL and MariaDB for a statement they do not understand. */
    private static final int MYSQL_SYNTAX_ERROR = 1064;

    /** Another transaction holds one of the rows. */
    static final class HeldException extends FlowableException {

        private static final long serialVersionUID = 1L;

        HeldException(String table, SQLException cause) {
            super("A row of [" + table + "] is held by another transaction", cause);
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
     * @throws HeldException when the database gave up waiting for another transaction that holds the
     *         row
     */
    static void hold(CommandContext commandContext, String instanceId) {
        String sql = "UPDATE " + table(commandContext, EXECUTIONS) + " SET REV_ = REV_ WHERE ID_ = ?";
        try (PreparedStatement statement = connection(commandContext).prepareStatement(sql)) {
            statement.setString(1, instanceId);
            statement.executeUpdate();
        } catch (SQLException ex) {
            if (isHeld(ex)) {
                throw new HeldException(EXECUTIONS, ex);
            }
            throw new FlowableException("Could not lock process instance [" + instanceId + "]", ex);
        }
    }

    /**
     * Whether no exclusive job has locked an instance, by the condition under which the engine lets one
     * lock it. Asked of the database, as the engine leaves the lock out of an execution it loads by id.
     *
     * @param commandContext the running command
     * @param instanceId the process instance
     * @param now the current time of the engine
     * @return false also when the instance is gone
     */
    static boolean isFree(CommandContext commandContext, String instanceId, Instant now) {
        String sql = "SELECT ID_ FROM " + table(commandContext, EXECUTIONS) + " WHERE ID_ = ? AND (LOCK_TIME_ IS NULL OR LOCK_TIME_ < ?)";
        try (PreparedStatement statement = connection(commandContext).prepareStatement(sql)) {
            statement.setString(1, instanceId);
            statement.setTimestamp(2, Timestamp.from(now));
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        } catch (SQLException ex) {
            throw new FlowableException("Could not read the lock of process instance [" + instanceId + "]", ex);
        }
    }

    /**
     * Locks the rows of process instances, of all their executions and of their user tasks until the
     * command ends. The executions are among them because a message holds the row of the receive task
     * it continues, and not that of the instance ({@code ReceiveTaskMessages}).
     *
     * @param commandContext the running command
     * @param instanceIds the process instances
     * @return the suspension state of each instance and execution that is still there, by its id
     * @throws HeldException when another transaction holds one of them; the command has to be given up
     */
    static Map<String, Integer> lock(CommandContext commandContext, Collection<String> instanceIds) {
        Map<String, Integer> states = lock(commandContext, EXECUTIONS, "PROC_INST_ID_", instanceIds);
        lock(commandContext, TASKS, "PROC_INST_ID_", instanceIds);
        return states;
    }

    private static Map<String, Integer> lock(CommandContext commandContext, String table, String column, Collection<String> values) {
        boolean sqlServer = SQL_SERVER.equals(commandContext.getSession(DbSqlSession.class)
                                                            .getDbSqlSessionFactory()
                                                            .getDatabaseType());
        // SQL Server has no such clause but a hint on the table
        String sql = "SELECT ID_, SUSPENSION_STATE_ FROM " + table(commandContext, table)
                + (sqlServer ? " WITH (UPDLOCK, ROWLOCK, NOWAIT)" : "") + " WHERE " + column + " IN ("
                + String.join(", ", Collections.nCopies(values.size(), "?")) + ")" + (sqlServer ? "" : " FOR UPDATE NOWAIT");
        try (PreparedStatement statement = connection(commandContext).prepareStatement(sql)) {
            int parameter = 1;
            for (String value : values) {
                statement.setString(parameter++, value);
            }
            Map<String, Integer> states = new HashMap<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    states.put(rows.getString(1), rows.getInt(2));
                }
            }
            return states;
        } catch (SQLException ex) {
            if (isHeld(ex)) {
                throw new HeldException(table, ex);
            }
            if (ex.getErrorCode() == MYSQL_SYNTAX_ERROR) {
                throw new FlowableException(
                        "The database of the process engine cannot lock a row without waiting for it (NOWAIT), which the suspension of a running process instance needs. MySQL can from version 8.0.1 on, MariaDB from 10.3 on.",
                        ex);
            }
            throw new FlowableException("Could not lock the rows of process instances " + values + " in [" + table + "]", ex);
        }
    }

    private static boolean isHeld(SQLException ex) {
        return LOCKED_SQL_STATES.contains(ex.getSQLState()) || LOCKED_ERROR_CODES.contains(ex.getErrorCode());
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
