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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.impl.db.DbSqlSession;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * How the answers of the databases to a locking read are told apart; none of them is asked here.
 */
class ProcessInstanceRowsTest {

    @ParameterizedTest
    @CsvSource({"HYT00,50200", "55P03,0", "HY000,3572", "HY000,1205", "40001,1205", "S0051,1222"})
    void aRowThatIsNotFree(String sqlState, int errorCode) {
        assertThrows(ProcessInstanceRows.HeldException.class, () -> lock(new SQLException("held", sqlState, errorCode)));
    }

    @Test
    void aDatabaseThatDoesNotKnowTheClauseIsNamed() {
        assertTrue(failure("42000", 1064).contains("MySQL can from version 8.0.1 on"));
    }

    @ParameterizedTest
    @CsvSource({"42501,0", "42P01,0", "42000,1142", "42S02,1146"})
    void anotherRefusalIsNotTakenForAnOldDatabase(String sqlState, int errorCode) {
        assertTrue(failure(sqlState, errorCode).startsWith("Could not lock the rows"));
    }

    private static String failure(String sqlState, int errorCode) {
        FlowableException failure = assertThrows(FlowableException.class, () -> lock(new SQLException("refused", sqlState, errorCode)));
        assertEquals(FlowableException.class, failure.getClass());
        return failure.getMessage();
    }

    private static void lock(SQLException answer) throws SQLException {
        DbSqlSession session = mock(DbSqlSession.class, RETURNS_DEEP_STUBS);
        Connection connection = mock(Connection.class);
        when(session.getSqlSession()
                    .getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenThrow(answer);
        CommandContext commandContext = mock(CommandContext.class);
        when(commandContext.getSession(DbSqlSession.class)).thenReturn(session);
        ProcessInstanceRows.lock(commandContext, List.of("1"));
    }
}
