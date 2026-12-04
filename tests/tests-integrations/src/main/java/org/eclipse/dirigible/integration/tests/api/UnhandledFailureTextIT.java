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
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.logging.LogsAsserter;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import ch.qos.logback.classic.Level;

/**
 * A failure nobody handled is answered 500 without its text (#9097): the platform once put the
 * exception's message into every such body - here a Java class name and the name the request asked
 * for. The body names the request instead, and the log has the failure under that id.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class UnhandledFailureTextIT extends IntegrationTest {

    private static final String LOGGER = "org.eclipse.dirigible.components.base.http.request.PlatformErrorAttributes";

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    private LogsAsserter logs;

    /** In @BeforeEach: the context start resets logback after the test instance is built. */
    @BeforeEach
    void attachLogs() {
        logs = new LogsAsserter(LOGGER, Level.ERROR);
    }

    @Test
    void an_unhandled_failure_answers_500_without_its_text_and_is_logged_under_the_request_id() {
        AtomicReference<String> requestId = new AtomicReference<>();
        restAssuredExecutor.execute(() -> requestId.set(given().when()
                                                               .get("/services/data/metadata/UnhandledFailureTextNoSuchDataSource")
                                                               .then()
                                                               .statusCode(500)
                                                               .body("message", nullValue())
                                                               .body("error", equalTo("Internal Server Error"))
                                                               .body("requestId", notNullValue())
                                                               .body(not(containsString("missing artefact")))
                                                               .body(not(containsString("DataSourceService")))
                                                               .extract()
                                                               .path("requestId")));

        logs.assertLoggedMessage(
                "Request [" + requestId.get() + "] to [/services/data/metadata/UnhandledFailureTextNoSuchDataSource] failed", Level.ERROR);
    }
}
