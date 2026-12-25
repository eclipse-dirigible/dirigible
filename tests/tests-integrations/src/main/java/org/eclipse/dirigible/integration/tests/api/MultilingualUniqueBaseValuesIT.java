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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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

import io.restassured.response.Response;

/**
 * A uniqueness or duplicate check of a multilingual entity compares the value written with the
 * other rows' base values, whatever language the writer reads in (dirigible #9596). Read in the
 * writer's language, the other rows were compared as their translations: with {@code bg} a
 * {@code liter} beside a stored {@code Liter} (read {@code Литър}) passed, and a new {@code Литър}
 * - stored nowhere - was refused. Every write here gets the same answer in {@code bg} and in
 * {@code en}.
 */
class MultilingualUniqueBaseValuesIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "langunique";
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String UNITS = API + "/unit/UnitController";
    private static final String ACTIVATE = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/ActivateUnitTransition/run";
    private static final String CONFIRM = "X-Confirm-Warnings";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT = """
            name: langunique
            description: a unique name and a duplicate label of a multilingual entity compare base values
            languages: [en, bg]

            entities:
              - name: UnitStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Unit
                multilingual: true
                checks:
                  - { kind: duplicate, fields: [label], message: "A unit with this label exists: {match}" }
                  - { kind: duplicate, fields: [label], status: ACTIVE, among: [ACTIVE], severity: error,
                      message: "An active unit has this label: {match}" }
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: name,  type: string, required: true, length: 100, unique: { ignoreCase: true } }
                  - { name: label, type: string, length: 100 }
                relations:
                  - { name: Status, kind: manyToOne, to: UnitStatus, function: EntityStatus, init: 1 }

            transitions:
              - { name: ActivateUnit, forEntity: Unit, from: [DRAFT], setStatus: ACTIVE }

            seeds:
              - name: unit-statuses
                entity: UnitStatus
                rows:
                  - { id: 1, name: DRAFT }
                  - { id: 2, name: ACTIVE }
              - name: units
                entity: Unit
                rows:
                  - { id: 1, name: Liter, label: Liter, Status: 2 }
              - name: units-bg
                entity: Unit
                language: bg
                rows:
                  - { id: 1, name: "Литър", label: "Литър" }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_write_gets_the_same_answer_in_every_language() {
        writeResource(projectPath() + "/app.intent", INTENT);
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        for (String language : List.of("bg", "en")) {
            List<Integer> created = new ArrayList<>();

            // unique, ignoring case: the stored Liter in another case is a duplicate, the translated text a new
            // value
            assertEquals(409, post(language, unit("liter", "first-" + language), null).statusCode(), language);
            created.add(create(language, unit("Литър", "second-" + language), null));

            // the duplicate warning: asked for the stored Liter in another case, not for the translated text
            Response asked = post(language, unit("Kilo-" + language, "liter"), null);
            assertEquals(428, asked.statusCode(), language + ": " + asked.asString());
            String code = asked.jsonPath()
                               .getString("warnings[0].code");
            assertNotNull(code, asked.asString());
            created.add(create(language, unit("Gram-" + language, "Литър"), null));

            // the duplicate refused at the gate: the active Liter blocks its case twin, not the translated text
            int twin = create(language, unit("Meter-" + language, "LITER"), code);
            created.add(twin);
            assertEquals(400, activate(language, twin), language);
            int translated = created.get(1);
            assertEquals(200, activate(language, translated), language);

            created.forEach(id -> delete(id));
        }
    }

    private static String unit(String name, String label) {
        return "{\"Name\":\"" + name + "\",\"Label\":\"" + label + "\"}";
    }

    private Response post(String language, String body, String confirm) {
        AtomicReference<Response> response = new AtomicReference<>();
        restAssuredExecutor.execute(() -> {
            var request = given().contentType("application/json")
                                 .header("Accept-Language", language)
                                 .body(body);
            if (confirm != null) {
                request.header(CONFIRM, confirm);
            }
            response.set(request.when()
                                .post(UNITS)
                                .then()
                                .extract()
                                .response());
        }, TIMEOUT_SECONDS);
        return response.get();
    }

    private int create(String language, String body, String confirm) {
        Response response = post(language, body, confirm);
        assertEquals(200, response.statusCode(), language + ": " + response.asString());
        return response.jsonPath()
                       .getInt("Id");
    }

    /** One transition, sent once: a retry would turn a refusal into a pass. */
    private int activate(String language, int id) {
        return restAssuredExecutor.executeWithResult(() -> given().contentType("application/json")
                                                                  .header("Accept-Language", language)
                                                                  .body("{\"id\":" + id + "}")
                                                                  .when()
                                                                  .post(ACTIVATE)
                                                                  .statusCode());
    }

    private void delete(int id) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(UNITS + "/" + id)
                                                 .then()
                                                 .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))),
                TIMEOUT_SECONDS);
    }

    private void generateProject() {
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

    private void writeResource(String path, String content) {
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String projectPath() {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    }

    @AfterEach
    void cleanup() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))));
        if (repository.hasCollection(projectPath())) {
            repository.removeCollection(projectPath());
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
