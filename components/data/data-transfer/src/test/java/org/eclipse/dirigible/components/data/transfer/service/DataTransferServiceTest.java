/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.transfer.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.eclipse.dirigible.components.data.transfer.callback.DummyDataTransferCallbackHandler;
import org.eclipse.dirigible.components.data.transfer.domain.DataTransferConfiguration;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DataTransferServiceTest {

    private final DataTransferService service = new DataTransferService(null);

    private final RecordingHandler handler = new RecordingHandler();

    private DataSource source;

    private DataSource target;

    @BeforeEach
    void createTheTwoDatabases() throws SQLException {
        source = inMemoryDatabase();
        target = inMemoryDatabase();
        execute(source, "CREATE SCHEMA SRC");
        execute(target, "CREATE SCHEMA TGT");
    }

    @Test
    void aTableTheTargetAlreadyHoldsRowsInIsLeftUntouched() throws Exception {
        execute(source, "CREATE TABLE SRC.CUSTOMERS (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
        execute(source, "INSERT INTO SRC.CUSTOMERS VALUES (1, 'Ada'), (2, 'Grace')");
        execute(target, "CREATE TABLE TGT.CUSTOMERS (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
        execute(target, "INSERT INTO TGT.CUSTOMERS VALUES (7, 'Existing')");

        run();

        assertEquals(1, count(target, "TGT.CUSTOMERS"));
        assertEquals("Existing", string(target, "SELECT NAME FROM TGT.CUSTOMERS"));
        assertEquals(List.of("CUSTOMERS"), handler.skipped);
        assertTrue(handler.selects.isEmpty(), "a skipped table is not even read");
        assertEquals("0/0/1", handler.finished);
    }

    @Test
    void anEmptyTargetTableIsFilled() throws Exception {
        execute(source, "CREATE TABLE SRC.CUSTOMERS (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
        execute(source, "INSERT INTO SRC.CUSTOMERS VALUES (1, 'Ada'), (2, 'Grace')");
        execute(target, "CREATE TABLE TGT.CUSTOMERS (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");

        run();

        assertEquals(2, count(target, "TGT.CUSTOMERS"));
        assertEquals("1/0/0", handler.finished);
    }

    @Test
    void aRunWhoseEveryTableFailedCountsTheFailuresAndNamesTheCause() throws Exception {
        execute(source, "CREATE TABLE SRC.TOKENS (ID UUID PRIMARY KEY)");
        execute(source, "INSERT INTO SRC.TOKENS VALUES ('" + UUID.randomUUID() + "')");

        run();

        assertEquals("0/1/0", handler.finished);
        assertEquals(1, handler.errors.size());
        String error = handler.errors.get(0);
        assertFalse(error.contains("null"), error);
        assertTrue(error.contains("UUID"), error);
    }

    @Test
    void oneFailedTableDoesNotStopTheOthers() throws Exception {
        execute(source, "CREATE TABLE SRC.TOKENS (ID UUID PRIMARY KEY)");
        execute(source, "CREATE TABLE SRC.CUSTOMERS (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
        execute(source, "INSERT INTO SRC.CUSTOMERS VALUES (1, 'Ada')");

        run();

        assertEquals(1, count(target, "TGT.CUSTOMERS"));
        assertEquals("1/1/0", handler.finished);
    }

    @Test
    void theCauseIsNeverABareNull() {
        assertEquals("IllegalStateException <- boom",
                DataTransferService.describeCause(new IllegalStateException(null, new Exception("boom"))));
    }

    private void run() throws Exception {
        DataTransferConfiguration configuration = new DataTransferConfiguration();
        configuration.setSourceSchema("SRC");
        configuration.setTargetSchema("TGT");
        service.transfer(source, target, configuration, handler);
    }

    private static DataSource inMemoryDatabase() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        return dataSource;
    }

    private static void execute(DataSource dataSource, String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static long count(DataSource dataSource, String table) throws SQLException {
        return Long.parseLong(string(dataSource, "SELECT COUNT(*) FROM " + table));
    }

    private static String string(DataSource dataSource, String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    private static final class RecordingHandler extends DummyDataTransferCallbackHandler {

        private final List<String> skipped = new ArrayList<>();

        private final List<String> selects = new ArrayList<>();

        private final List<String> errors = new ArrayList<>();

        private String finished;

        @Override
        public void transferFinished(int transferred, int failed, int skipped) {
            finished = transferred + "/" + failed + "/" + skipped;
        }

        @Override
        public void tableSkipped(String table, String reason) {
            skipped.add(table);
        }

        @Override
        public void tableSelectSQL(String selectSQL) {
            selects.add(selectSQL);
        }

        @Override
        public void tableTransferFailed(String table, String error) {
            errors.add(error);
        }

    }

}
