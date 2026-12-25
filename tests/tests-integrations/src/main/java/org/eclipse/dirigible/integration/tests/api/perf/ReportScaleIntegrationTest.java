/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api.perf;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.awaitility.Awaitility;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.containers.wait.strategy.WaitAllStrategy;
import org.testcontainers.utility.DockerImageName;

import com.google.gson.Gson;

/**
 * The base of a test that reads one generated report over as many rows as a tenant books in years,
 * and asserts how long the answer takes: an intent generated and published on a PostgreSQL 16 of
 * the test's own (Testcontainers), filled by the test in set-based statements.
 *
 * <p>
 * Tagged {@code perf} for what that needs - Docker and a quiet machine - so it runs beside
 * {@link PerformanceBaselineIT} in the nightly job. A subclass disables itself for the release's
 * run ({@code perf.baseline.record}), which records a baseline and gates nothing.
 */
@Tag("perf")
@Import(PerformanceBaselineITConfig.class)
abstract class ReportScaleIntegrationTest extends IntegrationTest {

    private static final Logger LOGGER = LoggerFactory.getLogger(ReportScaleIntegrationTest.class);

    private static final String DATABASE = "testdb";
    private static final String SYSTEM_DATABASE = "systemdb";
    private static final String DATABASE_USER = "testuser";
    private static final String DATABASE_PASSWORD = "testpass";

    private static final String WORKSPACE = "workspace";
    private static final Duration PUBLISH_TIMEOUT = Duration.ofMinutes(5);
    /** The best of this many requests is the answer's time: the others paid for the machine's noise. */
    private static final int REQUESTS = 5;

    private static final Gson GSON = new Gson();

    private static GenericContainer<?> postgres;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @LocalServerPort
    private int port;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    /** A report's answer: its body, its time and the statements the request executed. */
    record Answer(String body, double millis, int statements) {
    }

    /** Runs before the application context starts, which then boots on this database. */
    @BeforeAll
    @SuppressWarnings("resource")
    static void startPostgreSql() throws IOException, InterruptedException {
        postgres = new GenericContainer<>(DockerImageName.parse("postgres:16")).withExposedPorts(5432)
                                                                               .withEnv(Map.of("POSTGRES_DB", DATABASE, "POSTGRES_USER",
                                                                                       DATABASE_USER, "POSTGRES_PASSWORD",
                                                                                       DATABASE_PASSWORD))
                                                                               // The port as well as the log: some Docker hosts forward
                                                                               // it only seconds after the database is ready.
                                                                               .waitingFor(new WaitAllStrategy().withStrategy(
                                                                                       Wait.forLogMessage(
                                                                                               ".*database system is ready to accept connections.*\\s",
                                                                                               2))
                                                                                                                .withStrategy(
                                                                                                                        Wait.forListeningPort()));
        postgres.start();
        ExecResult created =
                postgres.execInContainer("psql", "-U", DATABASE_USER, "-d", DATABASE, "-c", "CREATE DATABASE " + SYSTEM_DATABASE);
        assertEquals(0, created.getExitCode(), "creating the SystemDB failed: " + created.getStderr());

        String host = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/";
        // Runtime values win over the environment, so this holds on a machine that exports its own.
        for (Map.Entry<String, String> source : Map.of("DIRIGIBLE_DATASOURCE_DEFAULT_", DATABASE, "DIRIGIBLE_DATABASE_SYSTEM_",
                SYSTEM_DATABASE)
                                                   .entrySet()) {
            Configuration.set(source.getKey() + "DRIVER", StatementCountingDriver.class.getName());
            Configuration.set(source.getKey() + "URL", host + source.getValue());
            Configuration.set(source.getKey() + "USERNAME", DATABASE_USER);
            Configuration.set(source.getKey() + "PASSWORD", DATABASE_PASSWORD);
        }
    }

    @AfterAll
    static void stopPostgreSql() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    /**
     * Generates and publishes an application, and waits until a path of it answers.
     *
     * @param project the project
     * @param intent the intent's text
     * @param path the path to wait for
     */
    final void deploy(String project, String intent, String path) {
        repository.createResource(IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + project + "/app.intent",
                intent.getBytes(StandardCharsets.UTF_8));
        AtomicReference<List<Map<String, Object>>> generations = new AtomicReference<>();
        restAssuredExecutor.execute(() -> generations.set(given().when()
                                                                 .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                         + project + "&path=app.intent")
                                                                 .then()
                                                                 .statusCode(200)
                                                                 .extract()
                                                                 .jsonPath()
                                                                 .getList("codeGenerations")));
        for (Map<String, Object> generation : generations.get()) {
            assertEquals(Boolean.TRUE, generation.get("generated"),
                    "generating code from " + generation.get("path") + " failed: " + generation.get("error"));
        }
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + project + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(path)
                                                 .then()
                                                 .statusCode(200),
                PUBLISH_TIMEOUT.toSeconds());
    }

    /** Runs statements on the application's database, then refreshes its statistics. */
    final void fill(String... statements) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.executeUpdate(sql);
            }
            statement.execute("ANALYZE");
        }
    }

    /**
     * Posts to a report {@value #REQUESTS} times, one at a time.
     *
     * @param step what the request is, unique in the test - its statements are counted under it
     * @param path the path
     * @param body the request's body
     * @return the answer, with the time of the fastest request
     */
    final Answer read(String step, String path, Map<String, Object> body) throws IOException, InterruptedException {
        DirigibleTestTenant tenant = DirigibleTestTenant.createDefaultTenant();
        String credentials = Base64.getEncoder()
                                   .encodeToString((tenant.getUsername() + ":" + tenant.getPassword()).getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                                         .header("Authorization", "Basic " + credentials)
                                         .header("Content-Type", "application/json")
                                         .header(StatementCountingFilter.STEP_HEADER, step)
                                         .timeout(Duration.ofMinutes(2))
                                         .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body)))
                                         .build();
        double[] millis = new double[REQUESTS];
        String answer = null;
        for (int i = 0; i < REQUESTS; i++) {
            long start = System.nanoTime();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            millis[i] = (System.nanoTime() - start) / 1_000_000.0;
            assertEquals(200, response.statusCode(), step + ": " + response.body());
            answer = response.body();
        }
        Awaitility.await()
                  .atMost(30, TimeUnit.SECONDS)
                  .until(() -> StatementCountingFilter.recorded(step)
                                                      .size() == REQUESTS);
        int statements = StatementCountingFilter.recorded(step)
                                                .stream()
                                                .mapToInt(counts -> counts.values()
                                                                          .stream()
                                                                          .mapToInt(Integer::intValue)
                                                                          .sum())
                                                .min()
                                                .orElseThrow();
        double best = Arrays.stream(millis)
                            .min()
                            .orElseThrow();
        LOGGER.info("{}: {} ms (all {}), {} statements", step, Math.round(best), Arrays.toString(Arrays.stream(millis)
                                                                                                       .mapToLong(Math::round)
                                                                                                       .toArray()),
                statements);
        return new Answer(answer, best, statements);
    }

    /** Asserts that the fastest of an answer's requests stayed within a limit. */
    static void assertAnsweredWithin(Duration limit, String described, Answer answer) {
        assertThat(answer.millis()).as("%s, in milliseconds", described)
                                   .isLessThan(limit.toMillis());
    }
}
