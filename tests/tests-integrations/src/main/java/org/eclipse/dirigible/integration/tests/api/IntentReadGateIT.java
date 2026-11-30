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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * What a generated application hands out is gated like the entity it comes from.
 *
 * <p>
 * A field withheld from the caller by {@code visibleTo:} is redacted from every response, and a
 * search or a count may not take a condition on it either: a predicate over the value answers the
 * value. An export no {@code permissions:} entry names hands out the rows of its source, so it
 * demands what the source's own controller demands on a read.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentReadGateIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "readgate";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String CLAIMS = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/claim/ClaimController";
    private static final String EXPORT = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/ClaimNotesExport/download";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String PASSWORD = "read-gate-it-password";
    /** Signed in, holding no role at all. */
    private static final String NOBODY = "read-gate-it-nobody";
    /** Reads and writes claims, without seeing their bonus. */
    private static final String CLERK = "read-gate-it-clerk";
    /** Reads and writes claims, as {@link #CLERK} - its own user, see {@link #deploy()}. */
    private static final String EXPORTER = "read-gate-it-exporter";
    /** Reads and writes claims, their bonus included. */
    private static final String PAYROLL = "read-gate-it-payroll";

    private static final String INTENT_YAML = """
            name: readgate
            description: a generated surface hands out only what the caller may read

            entities:
              - name: Claim
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: note,  type: string, length: 40 }
                  - { name: bonus, type: decimal, precision: 18, scale: 2, visibleTo: [ReadGatePayroll] }
              - name: ExportRun

            permissions:
              - { role: ReadGateClerk, can: [Claim:write] }
              - { role: ReadGatePayroll, can: [Claim:write] }

            exports:
              - name: ClaimNotes
                source: Claim
                format: delimited
                delimiter: ';'
                lineEnding: lf
                ledger: ExportRun
                records:
                  - type: line
                    fields: [{ from: note }]
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private SecurityUtil securityUtil;

    @Test
    void a_withheld_field_takes_no_condition_from_a_caller_it_is_withheld_from() {
        deploy();
        securityUtil.ensureUserInDefaultTenant(CLERK, PASSWORD, "ReadGateClerk");
        securityUtil.ensureUserInDefaultTenant(PAYROLL, PASSWORD, "ReadGatePayroll");

        int claim = create(PAYROLL, "{\"Note\":\"n-1\",\"Bonus\":1234.56}");

        // The clerk reads the claim without its bonus...
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(CLAIMS + "/" + claim)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Note", equalTo("n-1"))
                                                 .body("Bonus", nullValue()),
                CLERK, PASSWORD, TIMEOUT_SECONDS);
        // ...searches and counts it by what they may see...
        filter(CLERK, "/count", "{\"conditions\":[{\"propertyName\":\"Note\",\"operator\":\"EQ\",\"value\":\"n-1\"}]}", 200);
        filter(CLERK, "/search", "{\"equals\":{\"Note\":\"n-1\"}}", 200);
        // ...and may not test a predicate on the bonus, in either form, on either endpoint.
        filter(CLERK, "/count", "{\"conditions\":[{\"propertyName\":\"Id\",\"operator\":\"EQ\",\"value\":" + claim
                + "},{\"propertyName\":\"Bonus\",\"operator\":\"GTE\",\"value\":1000}]}", 403);
        filter(CLERK, "/search", "{\"conditions\":[{\"propertyName\":\"Bonus\",\"operator\":\"EQ\",\"value\":1234.56}]}", 403);
        filter(CLERK, "/search", "{\"equals\":{\"Bonus\":1234.56}}", 403);
        filter(CLERK, "/count", "{\"equals\":{\"Bonus\":1234.56}}", 403);

        // Whoever sees the bonus filters on it.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"conditions\":[{\"propertyName\":\"Bonus\",\"operator\":\"GTE\",\"value\":1000}]}")
                                                 .when()
                                                 .post(CLAIMS + "/count")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("count", equalTo(1)),
                PAYROLL, PASSWORD, TIMEOUT_SECONDS);
    }

    @Test
    void an_export_no_permission_names_demands_the_read_gate_of_its_source() {
        deploy();
        securityUtil.ensureUserInDefaultTenant(NOBODY, PASSWORD);
        securityUtil.ensureUserInDefaultTenant(EXPORTER, PASSWORD, "ReadGateClerk");

        create(EXPORTER, "{\"Note\":\"n-export\"}");

        // No role at all: the claims' controller refuses the caller, and so does the export of claims.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(CLAIMS)
                                                 .then()
                                                 .statusCode(403),
                NOBODY, PASSWORD, TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(EXPORT)
                                                 .then()
                                                 .statusCode(403),
                NOBODY, PASSWORD, TIMEOUT_SECONDS);

        // Whoever reads claims runs it.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(EXPORT)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(containsString("n-export")),
                EXPORTER, PASSWORD, TIMEOUT_SECONDS);
    }

    /**
     * Generate and publish the intent. The authored roles exist once the published {@code .roles} is
     * synchronized, so each test creates its users after this - and only users no other test created:
     * the cleanup's unpublish deletes the roles and their assignments with them, so a user created by
     * an earlier test would sign in holding none.
     */
    private void deploy() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void filter(String user, String endpoint, String body, int expectedStatus) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .post(CLAIMS + endpoint)
                                                 .then()
                                                 .statusCode(expectedStatus),
                user, PASSWORD, TIMEOUT_SECONDS);
    }

    private int create(String user, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(CLAIMS)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                user, PASSWORD, TIMEOUT_SECONDS);
        return id.get();
    }

    private void generateProject() {
        writeIntent();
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

    private void publishProject() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private void writeIntent() {
        String path = PROJECT_PATH + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, INTENT_YAML.getBytes(StandardCharsets.UTF_8));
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
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
