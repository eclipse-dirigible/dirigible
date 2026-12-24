/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.sources.manager;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.pool.LeakedConnectionsCheck;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.h2.jdbc.JdbcResultSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The leaked-connection check against a real pool (#9653).
 */
class LeakedConnectionsCheckTest {

    private static final long MAX_IDLE_MILLIS = 1_000;

    private HikariDataSource pool;
    private DirigibleDataSourceImpl dataSource;

    @BeforeEach
    void setUp() throws SQLException {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:leaked-connections;DB_CLOSE_DELAY=-1");
        pool = new HikariDataSource(config);
        dataSource = new DirigibleDataSourceImpl("TestDB", List.of(), pool, DatabaseSystem.H2);
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("DROP ALL OBJECTS");
            statement.execute("CREATE TABLE ENTRIES (ID INT)");
            statement.execute("CREATE ALIAS PAUSE FOR 'java.lang.Thread.sleep(long)'");
        }
    }

    @AfterEach
    void tearDown() {
        pool.close();
    }

    @Test
    void unitThatKeepsExecutingPastTheLimitCommits() throws Exception {
        int written = 0;
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            // one statement executed again and again, as Hibernate writes the lines of a document
            try (PreparedStatement insert = connection.prepareStatement("INSERT INTO ENTRIES VALUES (?)")) {
                long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2 * MAX_IDLE_MILLIS);
                while (System.nanoTime() < end) {
                    insert.setInt(1, written++);
                    insert.addBatch();
                    insert.executeBatch();
                    Thread.sleep(50);
                    LeakedConnectionsCheck.run(MAX_IDLE_MILLIS);
                }
            }
            connection.commit();
        }

        assertEquals(written, countEntries());
    }

    @Test
    void connectionIsKeptWhileOneStatementRunsPastTheLimit() throws Exception {
        try (Connection connection = dataSource.getConnection();
                CallableStatement pause = connection.prepareCall("CALL PAUSE(" + 2 * MAX_IDLE_MILLIS + ")")) {
            CompletableFuture<Void> running = CompletableFuture.runAsync(() -> {
                try {
                    pause.execute();
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            });
            Thread.sleep(MAX_IDLE_MILLIS + MAX_IDLE_MILLIS / 2);
            assertFalse(running.isDone());

            LeakedConnectionsCheck.run(MAX_IDLE_MILLIS);

            running.get(10, TimeUnit.SECONDS);
            assertFalse(connection.isClosed());
        }
    }

    @Test
    void connectionLeftIdleIsClosed() throws Exception {
        Connection leaked = dataSource.getConnection();
        leaked.setAutoCommit(false);
        try (Statement insert = leaked.createStatement()) {
            insert.execute("INSERT INTO ENTRIES VALUES (1)");
        }

        LeakedConnectionsCheck.run(MAX_IDLE_MILLIS);
        assertFalse(leaked.isClosed());

        Thread.sleep(MAX_IDLE_MILLIS + 100);
        LeakedConnectionsCheck.run(MAX_IDLE_MILLIS);

        assertTrue(leaked.isClosed());
        assertEquals(0, pool.getHikariPoolMXBean()
                            .getActiveConnections());
        assertEquals(0, countEntries());
    }

    @ParameterizedTest
    @EnumSource
    void resultReadSteadilyPastTheLimitIsReadToItsEnd(ResultSource source) throws Exception {
        int expected = 2 * (int) MAX_IDLE_MILLIS / 50;
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            try (ResultSet result = source.open(statement, expected)) {
                int read = 0;
                while (read < expected && result.next()) {
                    read++;
                    Thread.sleep(50);
                    LeakedConnectionsCheck.run(MAX_IDLE_MILLIS);
                }
                assertEquals(expected, read);
            }
            assertFalse(connection.isClosed());
        }
    }

    @Test
    void connectionIsKeptWhileOneRowIsFetchedPastTheLimit() throws Exception {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            // H2 then computes a row when the cursor moves to it, as a driver fetching from a slow server does
            statement.execute("SET LAZY_QUERY_EXECUTION 1");
            statement.execute("CREATE ALIAS SLOW_ROW DETERMINISTIC FOR 'java.lang.Thread.sleep(long)'");
            try (ResultSet result = statement.executeQuery("SELECT SLOW_ROW(X * " + 2 * MAX_IDLE_MILLIS + ") FROM SYSTEM_RANGE(1, 1)")) {
                CompletableFuture<Boolean> fetching = CompletableFuture.supplyAsync(() -> {
                    try {
                        return result.next();
                    } catch (SQLException e) {
                        throw new IllegalStateException(e);
                    }
                });
                Thread.sleep(MAX_IDLE_MILLIS + MAX_IDLE_MILLIS / 2);
                assertFalse(fetching.isDone());

                LeakedConnectionsCheck.run(MAX_IDLE_MILLIS);

                assertTrue(fetching.get(10, TimeUnit.SECONDS));
                assertFalse(connection.isClosed());
            }
        }
    }

    @Test
    void connectionLeftIdleWithAnUnreadResultIsClosed() throws Exception {
        try (Connection leaked = dataSource.getConnection();
                Statement statement = leaked.createStatement();
                ResultSet result = statement.executeQuery("SELECT X FROM SYSTEM_RANGE(1, 10)")) {
            assertTrue(result.next());

            Thread.sleep(MAX_IDLE_MILLIS + 100);
            LeakedConnectionsCheck.run(MAX_IDLE_MILLIS);

            assertTrue(leaked.isClosed());
            assertThrows(SQLException.class, result::next);
        }
    }

    @Test
    void resultKnowsItsStatementAndUnwrapsToTheDriver() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("SELECT 1")) {
            assertSame(statement, result.getStatement());
            assertSame(statement.getConnection(), result.getStatement()
                                                        .getConnection());
            assertTrue(result.isWrapperFor(JdbcResultSet.class));
            assertNotNull(result.unwrap(JdbcResultSet.class));
        }
    }

    @Test
    void failureOfAStatementReachesTheCallerUnchanged() throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            SQLException failure = assertThrows(SQLException.class, () -> statement.executeQuery("SELECT * FROM NO_SUCH_TABLE"));

            assertTrue(failure.getMessage()
                              .contains("NO_SUCH_TABLE"));
        }
    }

    /** The ways a borrower gets a result. */
    private enum ResultSource {

        EXECUTE_QUERY {
            @Override
            ResultSet open(Statement statement, int rows) throws SQLException {
                return statement.executeQuery(select(rows));
            }
        },
        GET_RESULT_SET {
            @Override
            ResultSet open(Statement statement, int rows) throws SQLException {
                statement.execute(select(rows));
                return statement.getResultSet();
            }
        },
        GENERATED_KEYS {
            @Override
            ResultSet open(Statement statement, int rows) throws SQLException {
                statement.executeUpdate("INSERT INTO ENTRIES " + select(rows), new String[] {"ID"});
                return statement.getGeneratedKeys();
            }
        },
        METADATA {
            @Override
            ResultSet open(Statement statement, int rows) throws SQLException {
                return statement.getConnection()
                                .getMetaData()
                                .getColumns(null, "INFORMATION_SCHEMA", null, null);
            }
        };

        abstract ResultSet open(Statement statement, int rows) throws SQLException;

        private static String select(int rows) {
            return "SELECT X FROM SYSTEM_RANGE(1, " + rows + ")";
        }
    }

    private int countEntries() throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet count = statement.executeQuery("SELECT COUNT(*) FROM ENTRIES")) {
            count.next();
            return count.getInt(1);
        }
    }
}
