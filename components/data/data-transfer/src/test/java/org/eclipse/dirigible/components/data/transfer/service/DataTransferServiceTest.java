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

import org.eclipse.dirigible.commons.config.Configuration;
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
        execute(source, "CREATE TABLE SRC.TOKENS (ID INTEGER PRIMARY KEY, SPAN INTERVAL YEAR)");
        execute(source, "INSERT INTO SRC.TOKENS VALUES (1, INTERVAL '2' YEAR)");

        run();

        assertEquals("0/1/0", handler.finished);
        assertEquals(1, handler.errors.size());
        String error = handler.errors.get(0);
        assertFalse(error.contains("null"), error);
        assertTrue(error.contains("INTERVAL"), error);
        assertTrue(error.contains("column SPAN of table TOKENS is not supported for transfer"), error);
    }

    @Test
    void aRunTheUserStoppedIsNotReportedAsFinished() throws Exception {
        execute(source, "CREATE TABLE SRC.CUSTOMERS (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
        execute(source, "INSERT INTO SRC.CUSTOMERS VALUES (1, 'Ada')");
        handler.stopWhenDataTransferStarts = true;

        run();

        assertEquals(null, handler.finished, "a stopped run does not claim to have finished");
        assertEquals("0/0/0 in null after 0", handler.stopped);
    }

    @Test
    void aStopRequestedMidTableEndsTheTableWithinOneBatchAndReportsIt() throws Exception {
        Configuration.set("DIRIGIBLE_DATABASE_TRANSFER_BATCH_SIZE", "10");
        try {
            execute(source, "CREATE TABLE SRC.BIG (ID INTEGER PRIMARY KEY)");
            execute(source, "INSERT INTO SRC.BIG SELECT X FROM SYSTEM_RANGE(1, 100)");
            handler.stopAtRow = 25;

            run();

            assertEquals(null, handler.finished, "a stopped run does not claim to have finished");
            assertEquals("0/0/0 in BIG after 30", handler.stopped, "the stop is honoured at the batch boundary after row 25");
            assertEquals(30, count(target, "TGT.BIG"), "the committed batches stay, none is half written");
        } finally {
            Configuration.remove("DIRIGIBLE_DATABASE_TRANSFER_BATCH_SIZE");
        }
    }

    @Test
    void aTableThatFailsPartWayIsTakenBackAndReportedAsSuch() throws Exception {
        Configuration.set("DIRIGIBLE_DATABASE_TRANSFER_BATCH_SIZE", "10");
        try {
            execute(source, "CREATE TABLE SRC.LIMITED (ID INTEGER PRIMARY KEY, V INTEGER)");
            execute(source, "INSERT INTO SRC.LIMITED SELECT X, X FROM SYSTEM_RANGE(1, 100)");
            execute(target, "CREATE TABLE TGT.LIMITED (ID INTEGER PRIMARY KEY, V INTEGER CHECK (V < 45))");

            run();

            assertEquals("0/1/0", handler.finished);
            assertEquals(0, count(target, "TGT.LIMITED"), "no half-filled table is left to be skipped as not empty on the next run");
            assertTrue(handler.errors.get(0)
                                     .contains("The 40 rows copied before it were removed again"),
                    handler.errors.get(0));
        } finally {
            Configuration.remove("DIRIGIBLE_DATABASE_TRANSFER_BATCH_SIZE");
        }
    }

    @Test
    void aFailureInTheFirstBatchLeavesNothingBehind() throws Exception {
        execute(source, "CREATE TABLE SRC.LIMITED (ID INTEGER PRIMARY KEY, V INTEGER)");
        execute(source, "INSERT INTO SRC.LIMITED VALUES (1, 1), (2, 99)");
        execute(target, "CREATE TABLE TGT.LIMITED (ID INTEGER PRIMARY KEY, V INTEGER CHECK (V < 45))");

        run();

        assertEquals("0/1/0", handler.finished);
        assertEquals(0, count(target, "TGT.LIMITED"), "the open batch is rolled back, not committed with the end of the table");
        assertFalse(handler.errors.get(0)
                                  .contains("removed again"));
    }

    @Test
    void anUnsupportedTypeIsRefusedWithoutTheInternalLookupTail() throws Exception {
        execute(source, "CREATE TABLE SRC.TOKENS (ID INTEGER PRIMARY KEY, SPAN INTERVAL YEAR)");

        run();

        assertFalse(handler.errors.get(0)
                                  .contains("DataType not found"),
                handler.errors.get(0));
    }

    @Test
    void oneFailedTableDoesNotStopTheOthers() throws Exception {
        execute(source, "CREATE TABLE SRC.TOKENS (ID INTEGER PRIMARY KEY, SPAN INTERVAL YEAR)");
        execute(source, "CREATE TABLE SRC.CUSTOMERS (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
        execute(source, "INSERT INTO SRC.CUSTOMERS VALUES (1, 'Ada')");

        run();

        assertEquals(1, count(target, "TGT.CUSTOMERS"));
        assertEquals("1/1/0", handler.finished);
    }

    @Test
    void everyTypeIsCopiedExactlyAndANullStaysANull() throws Exception {
        execute(source,
                "CREATE TABLE SRC.ALL_TYPES (ID INTEGER PRIMARY KEY, A INTEGER, B BIGINT, C SMALLINT, D TINYINT, E BOOLEAN, "
                        + "F DECIMAL(38,10), G NUMERIC(12,2), H DOUBLE PRECISION, I REAL, J VARCHAR(20), K CHAR(3), L DATE, M TIME, "
                        + "N TIMESTAMP, O TIMESTAMP WITH TIME ZONE, P VARBINARY(10), Q CLOB, R UUID, S JSON)");
        execute(source,
                "INSERT INTO SRC.ALL_TYPES VALUES (1, 7, 9000000000, 5, 3, TRUE, 12345678901234567890.123456789, 10.50, 2.5, 1.5, "
                        + "'text', 'abc', DATE '2026-01-02', TIME '10:11:12', TIMESTAMP '2026-01-02 10:11:12', "
                        + "TIMESTAMP WITH TIME ZONE '2026-01-02 10:11:12+05:00', X'0102', 'long text', "
                        + "'123e4567-e89b-12d3-a456-426614174000', JSON '{\"a\":1}')");
        execute(source, "INSERT INTO SRC.ALL_TYPES (ID) VALUES (2)");

        run();

        assertEquals("1/0/0", handler.finished);
        assertEquals("12345678901234567890.1234567890", string(target, "SELECT F FROM TGT.ALL_TYPES WHERE ID = 1"));
        assertEquals("9000000000", string(target, "SELECT B FROM TGT.ALL_TYPES WHERE ID = 1"));
        assertEquals("2026-01-02 10:11:12+05", string(target, "SELECT O FROM TGT.ALL_TYPES WHERE ID = 1"));
        assertEquals("123e4567-e89b-12d3-a456-426614174000", string(target, "SELECT R FROM TGT.ALL_TYPES WHERE ID = 1"));
        assertEquals("long text", string(target, "SELECT Q FROM TGT.ALL_TYPES WHERE ID = 1"));
        assertEquals("0102", string(target, "SELECT RAWTOHEX(P) FROM TGT.ALL_TYPES WHERE ID = 1"));
        assertEquals(0,
                count(target,
                        "TGT.ALL_TYPES WHERE ID = 2 AND (A IS NOT NULL OR B IS NOT NULL OR C IS NOT NULL OR D IS NOT NULL"
                                + " OR E IS NOT NULL OR F IS NOT NULL OR G IS NOT NULL OR H IS NOT NULL OR I IS NOT NULL OR J IS NOT NULL"
                                + " OR K IS NOT NULL OR L IS NOT NULL OR M IS NOT NULL OR N IS NOT NULL OR O IS NOT NULL OR P IS NOT NULL"
                                + " OR Q IS NOT NULL OR R IS NOT NULL OR S IS NOT NULL)"),
                "a NULL row stays NULL in every column");
        assertEquals(2, count(target, "TGT.ALL_TYPES"));
    }

    @Test
    void theCauseIsNeverABareNull() {
        assertEquals("IllegalStateException <- boom",
                DataTransferService.describeCause(new IllegalStateException(null, new Exception("boom"))));
    }

    @Test
    void aCauseCycleDoesNotLoopForever() {
        Exception first = new Exception("first");
        Exception second = new Exception("second", first);
        first.initCause(second);

        assertEquals("first <- second", DataTransferService.describeCause(first));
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
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        }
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

        private String stopped;

        private int stopAtRow = -1;

        private boolean stopRequested;

        @Override
        public void recordTransferFinished(String tableName, int i) {
            if (i >= stopAtRow && stopAtRow > 0) {
                stopRequested = true;
            }
        }

        @Override
        public void transferStopped(int transferred, int failed, int skipped, String inProgressTable, int copiedRows) {
            stopped = transferred + "/" + failed + "/" + skipped + " in " + inProgressTable + " after " + copiedRows;
        }

        private boolean stopWhenDataTransferStarts;

        private boolean dataTransferStarted;

        @Override
        public void dataTransferStarted() {
            dataTransferStarted = true;
        }

        @Override
        public boolean isStopped() {
            return stopRequested || (stopWhenDataTransferStarts && dataTransferStarted);
        }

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
