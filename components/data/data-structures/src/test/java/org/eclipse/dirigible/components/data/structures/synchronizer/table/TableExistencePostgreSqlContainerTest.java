/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer.table;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * {@link TableExistenceTest} on PostgreSQL, whose catalog is case-exact and folds an unquoted name
 * to lower case.
 */
@Tag("testcontainers")
@DisabledOnOs(OS.WINDOWS)
class TableExistencePostgreSqlContainerTest extends TableExistenceTest {

    /** The image, pinned by digest (the multi-architecture index of postgres:16). */
    private static final String IMAGE = "postgres:16@sha256:a58e0deb74f7f4e9241cabc21dc18b9ba9d1e6d311fe099edbfd52fc8692c811";

    private static GenericContainer<?> postgres;

    @BeforeAll
    static void startTheDatabase() throws Exception {
        postgres = new GenericContainer<>(DockerImageName.parse(IMAGE)).withExposedPorts(5432)
                                                                       .withEnv("POSTGRES_PASSWORD", "probe")
                                                                       // logged once by the init run and once by the server that stays
                                                                       .waitingFor(Wait.forLogMessage(
                                                                               ".*database system is ready to accept connections.*\\n", 2));
        postgres.start();
        awaitConnectable();
    }

    /**
     * The server's log says ready before the port is forwarded where Docker runs in a virtual machine.
     */
    private static void awaitConnectable() throws Exception {
        Instant deadline = Instant.now()
                                  .plus(Duration.ofMinutes(1));
        while (true) {
            try (Connection connection = DriverManager.getConnection(url(), "postgres", "probe")) {
                return;
            } catch (SQLException e) {
                if (Instant.now()
                           .isAfter(deadline)) {
                    throw e;
                }
                Thread.sleep(250);
            }
        }
    }

    private static String url() {
        return "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/postgres";
    }

    @AfterAll
    static void stopTheDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Override
    Connection connect(String name) throws SQLException {
        Connection connection = DriverManager.getConnection(url(), "postgres", "probe");
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + name);
        }
        connection.setSchema(name);
        return connection;
    }
}
