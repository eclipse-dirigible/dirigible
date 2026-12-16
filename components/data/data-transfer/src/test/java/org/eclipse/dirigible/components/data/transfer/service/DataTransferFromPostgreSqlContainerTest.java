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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringWriter;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import javax.sql.DataSource;

import org.eclipse.dirigible.components.data.transfer.callback.WriterDataTransferCallbackHandler;
import org.eclipse.dirigible.components.data.transfer.domain.DataTransferConfiguration;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * A PostgreSQL schema copied into an empty schema of an H2 and of a PostgreSQL database (#9404):
 * the tables read with the database's native type names ({@code int4}, {@code int8},
 * {@code numeric}, {@code text}, {@code bool}, {@code bytea}, {@code uuid}, {@code timestamptz})
 * are created in the target and their rows copied, the run closes saying how many tables were
 * transferred, a second run over the now non-empty tables skips every one, and a decimal the
 * created column cannot hold fails its table instead of being rounded.
 *
 * <p>
 * A module test tagged {@code testcontainers} (run by {@code mvn test -P testcontainers}) rather
 * than an integration test, so the PostgreSQL containers do not start on every pull request's smoke
 * gate.
 */
@Tag("testcontainers")
@DisabledOnOs(OS.WINDOWS)
class DataTransferFromPostgreSqlContainerTest {

    /** The image, pinned by digest (the multi-architecture index of postgres:16). */
    private static final String IMAGE = "postgres:16@sha256:a58e0deb74f7f4e9241cabc21dc18b9ba9d1e6d311fe099edbfd52fc8692c811";

    private static final String TARGET_SCHEMA = "TRANSFER_TARGET";

    private static GenericContainer<?> sourceContainer;

    private static GenericContainer<?> targetContainer;

    private static DataSource source;

    private static DataSource postgresTarget;

    private final DataTransferService service = new DataTransferService(null);

    /** The databases a copy is made into. */
    enum Target {
        H2(() -> {
            JdbcDataSource dataSource = new JdbcDataSource();
            dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
            return dataSource;
        }), POSTGRESQL(() -> postgresTarget);

        private final Supplier<DataSource> dataSource;

        Target(Supplier<DataSource> dataSource) {
            this.dataSource = dataSource;
        }
    }

    @BeforeAll
    static void startTheDatabases() throws Exception {
        sourceContainer = start();
        targetContainer = start();
        source = awaitConnectable(dataSource(sourceContainer));
        postgresTarget = awaitConnectable(dataSource(targetContainer));
        execute(source,
                "CREATE TABLE customers (id int4 PRIMARY KEY, name text NOT NULL, balance numeric(12,2), active bool, big numeric, precise numeric(10), token uuid, doc jsonb, meta json)");
        execute(source, "CREATE TABLE orders (id int8 PRIMARY KEY, customer_id int4 REFERENCES customers (id), "
                + "placed timestamptz, note varchar(40), payload bytea)");
        execute(source,
                "INSERT INTO customers VALUES (1, 'Ada', 10.50, true, 12345678901234567890.123456789, 1234567890, "
                        + "'123e4567-e89b-12d3-a456-426614174000', '{\"a\": 1}', '{\"b\": 2}'), (2, 'Grace', 99.99, false, 0.5, 1, "
                        + "'223e4567-e89b-12d3-a456-426614174000', '[]', '{}'), (3, 'Nobody', NULL, NULL, NULL, NULL, NULL, NULL, NULL)");
        execute(source, "INSERT INTO orders VALUES (10, 1, '2026-01-02 10:11:12+05', 'first', '\\x0102'), "
                + "(11, 2, now(), 'second', '\\x03'), (12, NULL, NULL, NULL, NULL)");
        execute(source, "CREATE SCHEMA exact");
        execute(source, "CREATE TABLE exact.ratios (id int4 PRIMARY KEY, ratio numeric)");
        execute(source, "INSERT INTO exact.ratios VALUES (1, 1.12345678901234567890)");
        execute(source, "CREATE TABLE exact.labels (id int4 PRIMARY KEY, label text)");
        execute(source, "INSERT INTO exact.labels VALUES (1, 'kept')");
        execute(source, "CREATE SCHEMA unsupported");
        execute(source, "CREATE TABLE unsupported.spans (id int4 PRIMARY KEY, span interval)");
        execute(source, "CREATE TABLE unsupported.clock (id int4 PRIMARY KEY, moment timetz)");
    }

    @AfterAll
    static void stopTheDatabases() {
        for (GenericContainer<?> container : new GenericContainer<?>[] {sourceContainer, targetContainer}) {
            if (container != null) {
                container.stop();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    void theTablesAreCreatedAndFilledAndANonEmptyTargetIsLeftAlone(Target kind) throws Exception {
        DataSource target = freshTarget(kind);

        String firstRun = transfer(target, "public");

        assertTrue(firstRun.contains("Transfer has been finished successfully - tables transferred: 2, failed: 0, skipped: 0"), firstRun);
        assertEquals(3, count(target, "customers"));
        assertEquals(3, count(target, "orders"));
        assertTheValues(target);

        String secondRun = transfer(target, "public");

        assertTrue(secondRun.contains("Transfer has been finished successfully - tables transferred: 0, failed: 0, skipped: 2"), secondRun);
        assertEquals(3, count(target, "customers"), "a skipped table is not copied into");
        assertEquals(3, count(target, "orders"));
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    void anUnconstrainedNumericWithMoreDecimalsThanTheTargetHoldsFailsItsTableInsteadOfBeingRounded(Target kind) throws Exception {
        DataSource target = freshTarget(kind);

        String run = transfer(target, "exact");

        assertTrue(run.contains("tables transferred: 1, failed: 1, skipped: 0"), run);
        assertTrue(run.contains("column ratio of table ratios does not fit DECIMAL(38,10)"), run);
        assertEquals(1, count(target, "labels"), "the other table is copied");
    }

    @ParameterizedTest
    @EnumSource(Target.class)
    void aTypeThatCannotBeCopiedFailsItsTableNamingTheColumnAndTheType(Target kind) throws Exception {
        DataSource target = freshTarget(kind);

        String run = transfer(target, "unsupported");

        assertTrue(run.contains("tables transferred: 0, failed: 2, skipped: 0"), run);
        assertTrue(run.contains("The type interval of column span of table spans is not supported for transfer"), run);
        assertTrue(run.contains("The type timetz of column moment of table clock is not supported for transfer"), run);
    }

    private static void assertTheValues(DataSource target) throws SQLException {
        String customer = "SELECT \"%s\" FROM \"" + TARGET_SCHEMA + "\".\"customers\" WHERE \"id\" = %d";
        assertEquals(0,
                new BigDecimal(value(target, customer.formatted("big", 1))).compareTo(new BigDecimal("12345678901234567890.123456789")),
                "an unconstrained numeric arrives whole");
        assertEquals("1234567890", value(target, customer.formatted("precise", 1)));
        assertEquals("123e4567-e89b-12d3-a456-426614174000", value(target, customer.formatted("token", 1)));
        assertTrue(value(target, customer.formatted("doc", 1)).contains("\"a\""));
        assertTrue(value(target, customer.formatted("meta", 1)).contains("\"b\""));
        assertTrue(Set.of("f", "false", "FALSE")
                      .contains(value(target, customer.formatted("active", 2))),
                "false stays false");
        for (String column : new String[] {"balance", "active", "big", "precise", "token", "doc", "meta"}) {
            assertNull(value(target, customer.formatted(column, 3)), "a NULL " + column + " stays NULL");
        }
        String order = "SELECT \"%s\" FROM \"" + TARGET_SCHEMA + "\".\"orders\" WHERE \"id\" = 12";
        for (String column : new String[] {"customer_id", "placed", "note", "payload"}) {
            assertNull(value(target, order.formatted(column)), "a NULL " + column + " stays NULL");
        }
        try (Connection connection = target.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT \"placed\" FROM \"" + TARGET_SCHEMA + "\".\"orders\" WHERE \"id\" = 10")) {
            rs.next();
            assertEquals(Instant.parse("2026-01-02T05:11:12Z"), rs.getObject(1, OffsetDateTime.class)
                                                                  .toInstant(),
                    "the instant is kept");
            String typeName = rs.getMetaData()
                                .getColumnTypeName(1)
                                .toLowerCase();
            assertTrue(typeName.contains("time zone") || typeName.contains("timestamptz"), "the column keeps its time zone: " + typeName);
        }
    }

    private String transfer(DataSource target, String sourceSchema) throws Exception {
        DataTransferConfiguration configuration = new DataTransferConfiguration();
        configuration.setSourceSchema(sourceSchema);
        configuration.setTargetSchema(TARGET_SCHEMA);
        StringWriter log = new StringWriter();
        service.transfer(source, target, configuration, new WriterDataTransferCallbackHandler(log, "transfer-test"));
        return log.toString();
    }

    private static DataSource freshTarget(Target kind) throws SQLException {
        DataSource target = kind.dataSource.get();
        execute(target, "DROP SCHEMA IF EXISTS \"" + TARGET_SCHEMA + "\" CASCADE");
        execute(target, "CREATE SCHEMA \"" + TARGET_SCHEMA + "\"");
        return target;
    }

    @SuppressWarnings("resource")
    private static GenericContainer<?> start() {
        GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse(IMAGE)).withExposedPorts(5432)
                                                                                            .withEnv(Map.of("POSTGRES_DB", "db",
                                                                                                    "POSTGRES_USER", "db",
                                                                                                    "POSTGRES_PASSWORD", "db"))
                                                                                            .waitingFor(Wait.forLogMessage(
                                                                                                    ".*database system is ready to accept connections.*\\s",
                                                                                                    2));
        container.start();
        return container;
    }

    private static DataSource dataSource(GenericContainer<?> container) {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl("jdbc:postgresql://" + container.getHost() + ":" + container.getMappedPort(5432) + "/db");
        dataSource.setUser("db");
        dataSource.setPassword("db");
        return dataSource;
    }

    /**
     * A container's port is forwarded to the host a moment after the database logs that it is ready.
     */
    private static DataSource awaitConnectable(DataSource dataSource) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(30)
                                                    .toNanos();
        while (true) {
            try (Connection ignored = dataSource.getConnection()) {
                return dataSource;
            } catch (SQLException e) {
                if (System.nanoTime() > deadline) {
                    throw e;
                }
                Thread.sleep(250);
            }
        }
    }

    private static long count(DataSource dataSource, String table) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM \"" + TARGET_SCHEMA + "\".\"" + table + "\"")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static String value(DataSource dataSource, String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }

    private static void execute(DataSource dataSource, String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

}
