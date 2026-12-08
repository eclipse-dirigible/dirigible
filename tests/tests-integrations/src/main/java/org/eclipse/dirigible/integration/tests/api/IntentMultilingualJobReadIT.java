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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.logging.LogsAsserter;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import ch.qos.logback.classic.Level;

/**
 * dirigible #9147: a job reading a multilingual entity reads its base values, and logs nothing
 * about it. The generated repository asked {@code User.getLanguage()} for the language on every
 * read, and outside a request that logs "without a valid Session" at ERROR - one false ERROR per
 * read of every scheduled job, route and timer step. It now asks {@code User.findLanguage()}, which
 * answers empty.
 */
class IntentMultilingualJobReadIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "lingo-job";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String VISITS = "/services/java/" + PROJECT + "/gen/lingojob/api/visit/VisitController";

    /** What {@code UserFacade.getLanguage()} logs outside a request. */
    private static final String NO_VALID_REQUEST = "Trying to use HTTP Session Facade without a valid Session (HTTP Request/Response)";

    /** A schedule firing every five seconds reads the multilingual Country and copies its name. */
    private static final String INTENT = """
            name: lingojob
            description: a job reading a multilingual entity
            languages: [en, bg]

            entities:
              - name: Country
                multilingual: true
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 100 }

              - name: Visit
                fields:
                  - { name: id,          type: integer, primaryKey: true, generated: true }
                  - { name: countryName, type: string,  length: 100 }

            seeds:
              - name: countries
                entity: Country
                rows:
                  - { id: 1, name: Bulgaria }
              - name: countries-bg
                entity: Country
                language: bg
                rows:
                  - { id: 1, name: "България" }

            schedules:
              - name: visits
                cron: "0/5 * * * * ?"
                entity: Country
                where:
                  - { field: id, op: eq, value: 1 }
                generate:
                  to: Visit
                  map: { countryName: name }
            """;

    @Autowired
    private IRepository repository;
    @Autowired
    private RestAssuredExecutor restAssuredExecutor;
    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    private LogsAsserter userFacadeLog;

    @BeforeEach
    void attachLog() {
        userFacadeLog = new LogsAsserter(UserFacade.class, Level.ERROR);
    }

    @Test
    void a_job_reads_the_base_values_without_logging_an_error() {
        write(PROJECT_PATH + "/app.intent", INTENT);
        generate();
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();

        // the job read the country - in the base language, there being nobody's language to read it in
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(VISITS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("CountryName", hasItem("Bulgaria"))
                                                 .body("CountryName", not(hasItem("България"))),
                90);
        assertFalse(userFacadeLog.containsMessage(NO_VALID_REQUEST, Level.ERROR),
                "a read without a request logged an error: " + userFacadeLog.getLoggedMessages());
    }

    private void generate() {
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + PROJECT + "&path=app.intent")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        for (Map<String, Object> codeGeneration : plan.get()) {
            assertEquals(Boolean.TRUE, codeGeneration.get("generated"),
                    "generating code from " + codeGeneration.get("path") + " failed: " + codeGeneration.get("error"));
        }
    }

    private void write(String path, String content) {
        if (repository.hasResource(path)) {
            repository.getResource(path)
                      .setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    @AfterEach
    void cleanup() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200)));
        if (repository.hasCollection(PROJECT_PATH)) {
            repository.removeCollection(PROJECT_PATH);
        }
    }
}
