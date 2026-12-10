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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.util.TestConditionsChecker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A generated key's floor (dirigible #9275): {@code generated: { from: 1000000000000 }} with a seed
 * whose keys lie below it. A seed import writes keys of its own and then restarts the identity
 * counter past them, which used to put the next create at {@code MAX(key) + 1} - inside the seeded
 * range, where a later seed row could collide with it. The counter now restarts at
 * {@code max(MAX(key) + 1, floor)}: the first create gets the floor, also after a second seed
 * import, and a later import does not move the counter back.
 *
 * <p>
 * Asserted on the running, generated code: generate, publish, create through the generated
 * controller.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentIdentityFloorIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "identityfloor";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String CITIES = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/city/CityController";
    private static final long FLOOR = 1_000_000_000_000L;
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: identityfloor
            description: seeded keys stay below the floor of the generated ones

            entities:
              - name: City
                fields:
                  - { name: id,   type: long, primaryKey: true, generated: { from: 1000000000000 } }
                  - { name: name, type: string, required: true, length: 100 }

            seeds:
              - name: cities
                entity: City
                rows:
            %s
            """;

    private static final String FIRST_SEED = """
                  - { id: 100068134, name: Sofia }
                  - { id: 100056784, name: Plovdiv }
            """;

    private static final String SECOND_SEED = FIRST_SEED + """
                  - { id: 100010135, name: Varna }
            """;

    private static final String THIRD_SEED = SECOND_SEED + """
                  - { id: 100007079, name: Burgas }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private TestConditionsChecker testConditionsChecker;

    @Test
    void the_next_generated_key_is_at_the_floor_and_stays_there_after_a_second_seed_import() {
        // MSSQL tables get no IDENTITY at all (TableCreateProcessor), so there is no counter to floor.
        assumeTrue(testConditionsChecker.isH2OrPostgresDefaultDB(), "Skipping: no IDENTITY column on MSSQL");

        generateAndPublish(FIRST_SEED);
        // a second import of the seed, with one more row, before any create: it restarts the counter
        // again and must not land it at MAX(key) + 1
        generateAndPublish(SECOND_SEED);

        assertEquals(FLOOR, create("Stara Zagora"), "the first create gets the floor, not the seed's MAX + 1");
        read(100010135L, "Varna");

        generateAndPublish(THIRD_SEED);

        assertEquals(FLOOR + 1, create("Ruse"), "a later seed import leaves the counter at or above the floor");
        read(100007079L, "Burgas");
    }

    private long create(String name) {
        AtomicLong id = new AtomicLong();
        restAssuredExecutor.execute(() -> id.set(((Number) given().contentType("application/json")
                                                                  .body("{\"Name\":\"" + name + "\"}")
                                                                  .when()
                                                                  .post(CITIES)
                                                                  .then()
                                                                  .statusCode(200)
                                                                  .extract()
                                                                  .path("Id")).longValue()),
                TIMEOUT_SECONDS);
        return id.get();
    }

    /** Waits until the seed row is there - the seed import runs on the synchronization pass. */
    private void read(long id, String name) {
        AtomicReference<String> read = new AtomicReference<>();
        restAssuredExecutor.execute(() -> read.set(given().when()
                                                          .get(CITIES + "/" + id)
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .path("Name")),
                TIMEOUT_SECONDS);
        assertEquals(name, read.get());
    }

    private void generateAndPublish(String seedRows) {
        writeResource(PROJECT_PATH + "/app.intent", INTENT_YAML.formatted(seedRows.stripTrailing()));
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
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void writeResource(String path, String content) {
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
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
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
