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

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.logging.LogsAsserter;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.h2.tools.Server;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;

import ch.qos.logback.classic.Level;

/**
 * A failure nobody handled is answered 500 without its text (#9097) - except to the staff shells:
 * the Database shell's reader can already run any statement and troubleshoots from the message
 * (#9124), so a failure there keeps it. Either way the body names the request, and the log has the
 * failure under that id. That every other path, the tenant export among them, still answers without
 * the text is pinned by {@code PlatformErrorAttributesTest}: no request reaches an unhandled
 * failure there.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class UnhandledFailureTextIT extends IntegrationTest {

    private static final String LOGGER = "org.eclipse.dirigible.components.base.http.request.PlatformErrorAttributes";

    /** A data source whose database stops after the data source was published. */
    private static final String DOWN = "UnhandledFailureTextDown";

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    private LogsAsserter logs;

    /** In @BeforeEach: the context start resets logback after the test instance is built. */
    @BeforeEach
    void attachLogs() {
        logs = new LogsAsserter(LOGGER, Level.ERROR);
    }

    @Test
    void an_unhandled_failure_of_the_database_shell_answers_500_with_its_message_and_is_logged_under_the_request_id() {
        AtomicReference<String> requestId = new AtomicReference<>();
        restAssuredExecutor.execute(() -> requestId.set(given().when()
                                                               .get("/services/data/metadata/UnhandledFailureTextNoSuchDataSource")
                                                               .then()
                                                               .statusCode(500)
                                                               .body("message", containsString("UnhandledFailureTextNoSuchDataSource"))
                                                               .body("error", equalTo("Internal Server Error"))
                                                               .body("requestId", notNullValue())
                                                               .extract()
                                                               .path("requestId")));

        logs.assertLoggedMessage(
                "Request [" + requestId.get() + "] to [/services/data/metadata/UnhandledFailureTextNoSuchDataSource] failed", Level.ERROR);
    }

    @Test
    void a_statement_against_a_database_that_went_down_answers_with_the_drivers_message() throws SQLException {
        Server database = Server.createTcpServer("-tcpPort", "0", "-ifNotExists")
                                .start();
        try {
            String datasource = """
                    {
                      "name": "%s",
                      "driver": "org.h2.Driver",
                      "url": "jdbc:h2:tcp://localhost:%d/mem:unhandled-failure-text-it",
                      "username": "sa",
                      "password": ""
                    }
                    """.formatted(DOWN, database.getPort());
            repository.createResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/unhandled-failure-text-it/" + DOWN + ".datasource",
                    datasource.getBytes(StandardCharsets.UTF_8), false, "application/json", true);
            synchronizationProcessor.forceProcessSynchronizers();
        } finally {
            database.stop();
        }

        // Refused like any statement the database does not run (#9059), with the driver's own words
        // beside the pool's "Connection is not available" - which alone says nothing about why.
        restAssuredExecutor.execute(() -> given().contentType(MediaType.TEXT_PLAIN_VALUE)
                                                 .accept(MediaType.APPLICATION_JSON_VALUE)
                                                 .body("SELECT 1")
                                                 .when()
                                                 .post("/services/data/" + DOWN + "/query")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("messageKey", equalTo("application-core:refusals.dataManagement.statementFailed"))
                                                 .body("messageParams.reason", containsString("Connection is broken")));
    }
}
