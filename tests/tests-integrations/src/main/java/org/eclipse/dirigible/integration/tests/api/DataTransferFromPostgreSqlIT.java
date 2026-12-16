/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.StringWriter;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Map;

import javax.sql.DataSource;

import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.transfer.callback.WriterDataTransferCallbackHandler;
import org.eclipse.dirigible.components.data.transfer.domain.DataTransferConfiguration;
import org.eclipse.dirigible.components.data.transfer.service.DataTransferService;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * The Transfer view copies a PostgreSQL schema into an empty schema of the instance's own database
 * (H2 on one CI leg, PostgreSQL on the other) (#9404): the tables read with the database's native
 * type names ({@code int4}, {@code int8}, {@code numeric}, {@code text}, {@code bool},
 * {@code bytea}, {@code timestamptz}) are created in the target and their rows copied, the run
 * closes saying how many tables were transferred, and a second run over the now non-empty tables
 * skips every one and leaves their rows as they are.
 */
class DataTransferFromPostgreSqlIT extends IntegrationTest {

    private static final String SOURCE_SCHEMA = "public";

    private static final String TARGET_SCHEMA = "TRANSFER_IT_TARGET";

    private static GenericContainer<?> postgres;

    private static DataSource source;

    @Autowired
    private DataTransferService dataTransferService;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @BeforeAll
    @SuppressWarnings("resource")
    static void startTheSourceDatabase() throws SQLException {
        assumeTrue(DockerClientFactory.instance()
                                      .isDockerAvailable(),
                "Skipping: the source PostgreSQL needs Docker.");
        postgres = new GenericContainer<>(DockerImageName.parse("postgres:16")).withExposedPorts(5432)
                                                                               .withEnv(Map.of("POSTGRES_DB", "source", "POSTGRES_USER",
                                                                                       "source", "POSTGRES_PASSWORD", "source"))
                                                                               .waitingFor(Wait.forLogMessage(
                                                                                       ".*database system is ready to accept connections.*\\s",
                                                                                       2));
        postgres.start();
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl("jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/source");
        dataSource.setUser("source");
        dataSource.setPassword("source");
        source = dataSource;
        await().atMost(Duration.ofSeconds(30))
               .ignoreExceptions()
               .until(() -> {
                   try (Connection ignored = source.getConnection()) {
                       return true;
                   }
               });
        execute(source, "CREATE TABLE customers (id int4 PRIMARY KEY, name text NOT NULL, balance numeric(12,2), active bool)");
        execute(source, "CREATE TABLE orders (id int8 PRIMARY KEY, customer_id int4 REFERENCES customers (id), "
                + "placed timestamptz, note varchar(40), payload bytea)");
        execute(source, "INSERT INTO customers VALUES (1, 'Ada', 10.50, true), (2, 'Grace', 99.99, false)");
        execute(source, "INSERT INTO orders VALUES (10, 1, now(), 'first', '\\x0102'), (11, 2, now(), 'second', '\\x03')");
    }

    @AfterAll
    static void stopTheSourceDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @AfterEach
    void dropTheTargetSchema() throws SQLException {
        execute(dataSourcesManager.getDefaultDataSource(), "DROP SCHEMA IF EXISTS \"" + TARGET_SCHEMA + "\" CASCADE");
    }

    @Test
    void theTablesAreCreatedAndFilledAndANonEmptyTargetIsLeftAlone() throws Exception {
        DataSource target = dataSourcesManager.getDefaultDataSource();
        execute(target, "CREATE SCHEMA \"" + TARGET_SCHEMA + "\"");

        String firstRun = transfer(target);

        assertThat(firstRun).contains("Transfer has been finished successfully - tables transferred: 2, failed: 0, skipped: 0")
                            .doesNotContain("[ERROR]");
        assertThat(count(target, "customers")).isEqualTo(2);
        assertThat(count(target, "orders")).isEqualTo(2);
        assertThat(value(target, "SELECT \"name\" FROM \"" + TARGET_SCHEMA + "\".\"customers\" WHERE \"id\" = 2")).isEqualTo("Grace");
        assertThat(value(target, "SELECT \"balance\" FROM \"" + TARGET_SCHEMA + "\".\"customers\" WHERE \"id\" = 1")).startsWith("10.5");

        String secondRun = transfer(target);

        assertThat(secondRun).contains("Transfer has been finished successfully - tables transferred: 0, failed: 0, skipped: 2");
        assertThat(count(target, "customers")).as("a skipped table is not copied into")
                                              .isEqualTo(2);
        assertThat(count(target, "orders")).isEqualTo(2);
    }

    private String transfer(DataSource target) throws Exception {
        DataTransferConfiguration configuration = new DataTransferConfiguration();
        configuration.setSourceSchema(SOURCE_SCHEMA);
        configuration.setTargetSchema(TARGET_SCHEMA);
        StringWriter log = new StringWriter();
        dataTransferService.transfer(source, target, configuration, new WriterDataTransferCallbackHandler(log, "transfer-it"));
        return log.toString();
    }

    private static long count(DataSource dataSource, String table) throws SQLException {
        return Long.parseLong(value(dataSource, "SELECT COUNT(*) FROM \"" + TARGET_SCHEMA + "\".\"" + table + "\""));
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
