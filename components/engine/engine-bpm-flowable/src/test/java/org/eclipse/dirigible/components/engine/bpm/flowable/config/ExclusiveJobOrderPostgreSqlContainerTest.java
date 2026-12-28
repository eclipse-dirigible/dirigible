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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/** {@link ExclusiveJobOrderEngineTest} on PostgreSQL, whose rows are locked in another way. */
@Tag("testcontainers")
@DisabledOnOs(OS.WINDOWS)
class ExclusiveJobOrderPostgreSqlContainerTest extends ExclusiveJobOrderEngineTest {

    /** The image, pinned by digest (the multi-architecture index of postgres:16). */
    private static final String IMAGE = "postgres:16@sha256:a58e0deb74f7f4e9241cabc21dc18b9ba9d1e6d311fe099edbfd52fc8692c811";
    private static final String USER = "postgres";
    private static final String PASSWORD = "probe";

    private static GenericContainer<?> postgres;

    @BeforeAll
    static void startTheDatabase() {
        postgres = new GenericContainer<>(DockerImageName.parse(IMAGE)).withExposedPorts(5432)
                                                                       .withEnv("POSTGRES_PASSWORD", PASSWORD)
                                                                       // logged once by the init run and once by the server that stays
                                                                       .waitingFor(Wait.forLogMessage(
                                                                               ".*database system is ready to accept connections.*\\n", 2));
        postgres.start();
        // the port may be forwarded only after the server is ready, where Docker runs in a virtual machine
        Awaitility.await()
                  .atMost(Duration.ofMinutes(1))
                  .ignoreExceptions()
                  .until(() -> insertedRows() >= 0);
    }

    /** The tests really ran on this database: the engine writes nowhere else. */
    @AfterAll
    static void stopTheDatabase() throws SQLException {
        if (postgres == null) {
            return;
        }
        try {
            assertTrue(insertedRows() > 0, "rows were written to PostgreSQL");
        } finally {
            postgres.stop();
        }
    }

    private static long insertedRows() throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl(), USER, PASSWORD);
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT tup_inserted FROM pg_stat_database WHERE datname = current_database()")) {
            rows.next();
            return rows.getLong(1);
        }
    }

    private static String jdbcUrl() {
        return "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/postgres";
    }

    @Override
    String url() {
        return jdbcUrl();
    }

    @Override
    String user() {
        return USER;
    }

    @Override
    String password() {
        return PASSWORD;
    }

    @Override
    String emptyDatabase() {
        return "DROP SCHEMA public CASCADE; CREATE SCHEMA public";
    }
}
