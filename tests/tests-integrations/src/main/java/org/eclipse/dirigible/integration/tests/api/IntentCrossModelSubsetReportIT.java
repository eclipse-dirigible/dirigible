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
import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

/**
 * dirigible #9161: a report in one model over a multilingual entity of another, reached through a
 * cross-model to-one, selects that entity's {@code kind: subset} column. The schema gives a subset
 * no column in the language table, so the report reads it from the base table - overlaying it from
 * <code>&lt;TABLE&gt;_LANG</code> named a column that does not exist and failed every run - while
 * the entity's label next to it is still read in the caller's language.
 */
class IntentCrossModelSubsetReportIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String OWNER = "xmsubset-schedules";
    private static final String CONSUMER = "xmsubset-bookings";

    private static final String OWNER_INTENT = """
            name: schedules
            description: cross-model subset report fixture - a multilingual entity with a subset
            languages: [en, bg]

            entities:
              - name: PayerType
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 100 }

              - name: Schedule
                multilingual: true
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string,  required: true, length: 100 }
                relations:
                  - { name: payerTypes, kind: subset, to: PayerType }

            seeds:
              - name: payer-types
                entity: PayerType
                rows:
                  - { id: 1, name: Insurer }
                  - { id: 2, name: Patient }
                  - { id: 3, name: Employer }
              - name: schedules
                entity: Schedule
                rows:
                  - { id: 1, title: Morning, payerTypes: "1,3" }
              - name: schedules-bg
                entity: Schedule
                language: bg
                rows:
                  - { id: 1, title: "Сутрин" }
            """;

    private static final String CONSUMER_INTENT = """
            name: bookings
            description: cross-model subset report fixture - a report over the other model's subset

            uses:
              - { model: schedules, project: xmsubset-schedules }

            entities:
              - name: Booking
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string,  length: 100 }
                relations:
                  - { name: Schedule, kind: manyToOne, to: Schedule, model: schedules }

            reports:
              - name: BookingsBySchedule
                source: Booking
                dimensions: [Schedule, Schedule.payerTypes]
                measures: ["count(*)"]
            """;

    @Autowired
    private IRepository repository;
    @Autowired
    private RestAssuredExecutor restAssuredExecutor;
    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    private final String bookings = "/services/java/" + CONSUMER + "/gen/bookings/api/booking/BookingController";
    private final String report = "/services/java/" + CONSUMER + "/gen/bookingsbyschedule/api/reports/BookingsByScheduleController";

    @Test
    void the_report_reads_the_subset_from_the_base_table_and_the_label_in_the_callers_language() {
        writeIntent(OWNER, OWNER_INTENT);
        generateProject(OWNER);
        writeIntent(CONSUMER, CONSUMER_INTENT);
        generateProject(CONSUMER);

        String query = contentOf(CONSUMER, "BookingsBySchedule.report");
        assertTrue(query.contains("_LANG"), "the label is overlaid from the language table: " + query);
        assertFalse(query.contains("_LANG.\\\"PayerTypes\\\""), "a subset has no language column: " + query);

        publishProject(OWNER);
        publishProject(CONSUMER);
        synchronizationProcessor.forceProcessSynchronizers();

        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Note\":\"First\",\"Schedule\":1}")
                                                 .when()
                                                 .post(bookings)
                                                 .then()
                                                 .statusCode(200),
                60);

        assertRow(null, "Morning");
        assertRow("bg", "Сутрин");
    }

    private void assertRow(String language, String title) {
        restAssuredExecutor.execute(() -> {
            var request = given();
            if (language != null) {
                request.header("Accept-Language", language);
            }
            List<Map<String, Object>> rows = request.when()
                                                    .get(report)
                                                    .then()
                                                    .statusCode(200)
                                                    .body("size()", equalTo(1))
                                                    .extract()
                                                    .jsonPath()
                                                    .getList("$");
            Map<String, Object> row = rows.get(0);
            assertEquals(title, row.get("Schedule"), String.valueOf(row));
            assertTrue(row.containsValue("1,3"), "the subset column answers its keys: " + row);
        }, 60);
    }

    private void generateProject(String project) {
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + project + "&path=app.intent")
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

    private void publishProject(String project) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + project + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private void writeIntent(String project, String yaml) {
        String path = projectPath(project) + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(yaml.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, yaml.getBytes(StandardCharsets.UTF_8));
        }
    }

    private String contentOf(String project, String fileName) {
        return new String(repository.getResource(projectPath(project) + "/" + fileName)
                                    .getContent(),
                StandardCharsets.UTF_8);
    }

    private static String projectPath(String project) {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + project;
    }

    @AfterEach
    void cleanup() {
        for (String project : List.of(CONSUMER, OWNER)) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .delete("/services/ide/publisher/" + WORKSPACE + "/" + project)
                                                     .then()
                                                     .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))));
            if (repository.hasCollection(projectPath(project))) {
                repository.removeCollection(projectPath(project));
            }
        }
    }
}
