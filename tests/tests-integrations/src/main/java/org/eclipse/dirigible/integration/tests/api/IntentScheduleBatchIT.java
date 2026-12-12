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
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A schedule's {@code batch:} bounds one tick (#9327): the generated job selects at most that many
 * rows in key order, and the generated continuation job carries the pass on from the last key until
 * a tick selects fewer rows than the batch. The generated classes are compiled and run by the
 * platform; the ticks are fired through the jobs endpoint, as the scheduler fires them.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentScheduleBatchIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "schedbatch";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String JOB = "/services/jobs/trigger/gen.events." + PROJECT + ".SweepJob";
    private static final String CONTINUATION = "/services/jobs/trigger/gen.events." + PROJECT + ".SweepContinueJob";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: schedbatch
            description: a schedule bounded to two rows a tick

            entities:
              - name: Item
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }

              - name: Reminder
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Item, kind: manyToOne, to: Item }

            schedules:
              - name: sweep
                cron: "0 0 3 1 1 ?"
                entity: Item
                batch: 2
                where: [ { field: name, op: eq, value: due } ]
                generate:
                  to: Reminder
                  unique: [Item]
                  map: { Item: id }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_tick_selects_one_batch_and_the_continuation_carries_the_pass_on() {
        generateAndPublish();
        for (int i = 0; i < 5; i++) {
            create("/item/ItemController", "{\"Name\":\"due\"}");
        }
        create("/item/ItemController", "{\"Name\":\"not due\"}");

        trigger(JOB);
        assertReminders(2);
        trigger(CONTINUATION);
        assertReminders(4);
        trigger(CONTINUATION);
        assertReminders(5);
        // The pass is over: a further continuation finds no cursor and does nothing.
        trigger(CONTINUATION);
        assertReminders(5);
        // A new pass starts from the first key again and, the natural key making a repeated row a no-op,
        // adds nothing.
        trigger(JOB);
        trigger(CONTINUATION);
        trigger(CONTINUATION);
        assertReminders(5);
    }

    private void trigger(String endpoint) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("[]")
                                                 .when()
                                                 .post(endpoint)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    private void assertReminders(int count) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/reminder/ReminderController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("", hasSize(count)),
                TIMEOUT_SECONDS);
    }

    private void create(String controller, String body) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .post(API + controller)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    private void generateAndPublish() {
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
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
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
