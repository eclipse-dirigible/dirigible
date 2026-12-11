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
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A schedule runs a delegate (intent {@code schedules[].delegate}, dirigible #9253): the clock of
 * hand-written code is declared with the rest of the model.
 *
 * <p>
 * Two schedules: a sweep whose job hands every {@code WAITING} request to the hand-written
 * {@code ReviewStateSweep}, its cron read from a configuration key ({@code @config:}), and a
 * heartbeat with no entity whose job calls the hand-written {@code Heartbeat} once per firing. The
 * generated jobs are compiled and run in the published application, and the developer's classes -
 * written before Generate - are kept, not replaced by the scaffolded stubs.
 */
class IntentScheduleDelegateIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "sweeps";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String CRON_KEY = "SWEEPS_REVIEW_CRON";
    private static final String CONFIGURED_CRON = "0 0 4 * * ?";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: sweeps
            description: a sweep hands every waiting request to hand-written code; a heartbeat runs on its own

            entities:
              - name: Request
                fields:
                  - { name: id,         type: integer, primaryKey: true, generated: true }
                  - { name: title,      type: string, length: 100 }
                  - { name: state,      type: string, length: 20 }
                  - { name: reviewNote, type: string, length: 100 }

            schedules:
              - name: reviewStateSweep
                cron: "@config:SWEEPS_REVIEW_CRON"
                entity: Request
                where:
                  - { field: state, op: eq, value: WAITING }
                delegate: custom.requests.ReviewStateSweep

              - name: heartbeat
                cron: "0 0 3 * * ?"
                delegate: custom.requests.Heartbeat
            """;

    private static final String SWEEP_JAVA = """
            package custom.requests;

            import java.util.function.Consumer;

            import org.eclipse.dirigible.sdk.component.Component;

            import gen.sweeps.data.request.RequestEntity;
            import gen.sweeps.data.request.RequestRepository;

            @Component
            public class ReviewStateSweep implements Consumer<RequestEntity> {

                @Override
                public void accept(RequestEntity row) {
                    row.ReviewNote = "swept";
                    new RequestRepository().update(row);
                }
            }
            """;

    private static final String HEARTBEAT_JAVA = """
            package custom.requests;

            import org.eclipse.dirigible.sdk.component.Component;

            import gen.sweeps.data.request.RequestEntity;
            import gen.sweeps.data.request.RequestRepository;

            @Component
            public class Heartbeat implements Runnable {

                @Override
                public void run() {
                    RequestEntity beat = new RequestEntity();
                    beat.Title = "heartbeat";
                    beat.State = "BEAT";
                    new RequestRepository().save(beat);
                }
            }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_schedule_hands_its_rows_or_its_tick_to_hand_written_code() {
        Configuration.set(CRON_KEY, CONFIGURED_CRON);
        writeResource(PROJECT_PATH + "/custom/requests/ReviewStateSweep.java", SWEEP_JAVA);
        writeResource(PROJECT_PATH + "/custom/requests/Heartbeat.java", HEARTBEAT_JAVA);
        generateProject();
        assertEquals(SWEEP_JAVA, read(PROJECT_PATH + "/custom/requests/ReviewStateSweep.java"),
                "Generate scaffolds a delegate only when the project does not have it");
        assertEquals(HEARTBEAT_JAVA, read(PROJECT_PATH + "/custom/requests/Heartbeat.java"));
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        // The cron is the deployment's: the job is registered with the configured expression.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/jobs/search?name=gen.events." + PROJECT + ".ReviewStateSweepJob")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("expression", equalTo(CONFIGURED_CRON)),
                TIMEOUT_SECONDS);

        int waiting = create("{\"Title\":\"Laptop\",\"State\":\"WAITING\"}");
        int done = create("{\"Title\":\"Desk\",\"State\":\"DONE\"}");

        trigger("ReviewStateSweepJob");
        // Only the row the where: selects reached the delegate.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/request/RequestController/" + waiting)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("ReviewNote", equalTo("swept")),
                TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/request/RequestController/" + done)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("ReviewNote", nullValue()),
                TIMEOUT_SECONDS);

        trigger("HeartbeatJob");
        // Without an entity the delegate is called once per firing.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/request/RequestController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.Title == 'heartbeat' }.State", contains("BEAT")),
                TIMEOUT_SECONDS);
    }

    private void trigger(String job) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("[]")
                                                 .when()
                                                 .post("/services/jobs/trigger/gen.events." + PROJECT + "." + job)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    private int create(String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(API + "/request/RequestController")
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void generateProject() {
        writeResource(PROJECT_PATH + "/app.intent", INTENT_YAML);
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

    private String read(String path) {
        return new String(repository.getResource(path)
                                    .getContent(),
                StandardCharsets.UTF_8);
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
