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

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

/**
 * A check without an {@code id:} keeps its translation when the checks before it change (#9492).
 *
 * <p>
 * A check's message used to be translated under its position in the entity's list, so a check
 * inserted first handed every later check the translation of the one before it - a Bulgarian reader
 * was refused for the quantity with the discount's sentence. A check is now keyed by what it is
 * about. This starts from a project translated under the positional keys an earlier version wrote,
 * inserts a check in front, generates again, and each check still refuses with its own translation,
 * which the Generate moved to the check's new key.
 */
class IntentCheckKeysIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "checkkeys-it";
    private static final String MODEL = "checkkeys";
    private static final String ENGLISH = "i18n/en-US/" + MODEL + ".model.json";
    private static final String BULGARIAN = "i18n/bg-BG/" + MODEL + ".model.json";
    private static final String SALES = "/services/java/" + PROJECT + "/gen/" + MODEL + "/api/sale/SaleController";

    private static final String QUANTITY = "{ kind: compare, field: quantity, op: gt, value: 0, message: \"Quantity must be positive\" }";
    private static final String DISCOUNT = "{ kind: compare, field: discount, op: le, value: 100, message: \"Discount is at most 100\" }";
    private static final String PRICE = "{ kind: compare, field: price, op: gt, value: 0, message: \"Price must be positive\" }";

    private static final String INTENT = """
            name: checkkeys
            languages: [en, bg]
            entities:
              - name: Sale
                checks:
            %s
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: quantity, type: integer }
                  - { name: discount, type: decimal, precision: 18, scale: 2 }
                  - { name: price,    type: decimal, precision: 18, scale: 2 }
            """;

    /** The en-US checks as a version before #9492 wrote them: by position. */
    private static final String POSITIONAL_ENGLISH = """
            { "checkkeys-model": { "checks": {
                "Sale_compare_0": "Quantity must be positive",
                "Sale_compare_1": "Discount is at most 100" } } }
            """;

    /** A translator's catalog of that version, under the same keys. */
    private static final String POSITIONAL_BULGARIAN = """
            { "checkkeys-model": { "checks": {
                "Sale_compare_0": "Количеството трябва да е положително",
                "Sale_compare_1": "Отстъпката е най-много 100" } } }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void each_check_keeps_its_own_translation_when_a_check_is_inserted_before_it() {
        write("app.intent", INTENT.formatted(checks(QUANTITY, DISCOUNT)));
        generate();
        write(ENGLISH, POSITIONAL_ENGLISH);
        write(BULGARIAN, POSITIONAL_BULGARIAN);

        write("app.intent", INTENT.formatted(checks(PRICE, QUANTITY, DISCOUNT)));
        generate();

        Map<String, Object> checks = checks(BULGARIAN);
        assertEquals(Map.of("Sale_compare_quantity_gt", "Количеството трябва да е положително", "Sale_compare_discount_le",
                "Отстъпката е най-много 100"), checks, "the translations moved to the keys naming the checks");
        assertFalse(checks.containsKey("Sale_compare_price_gt"), "the new check is the translator's to write");

        publish();
        refused("{\"Quantity\":0,\"Discount\":10,\"Price\":5}", "Количеството трябва да е положително");
        refused("{\"Quantity\":1,\"Discount\":150,\"Price\":5}", "Отстъпката е най-много 100");
        refused("{\"Quantity\":1,\"Discount\":10,\"Price\":0}", "Price must be positive");
    }

    private static String checks(String... checks) {
        StringBuilder lines = new StringBuilder();
        for (String check : checks) {
            lines.append("      - ")
                 .append(check)
                 .append('\n');
        }
        return lines.toString()
                    .stripTrailing();
    }

    private void refused(String body, String message) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .header("Accept-Language", "bg-BG")
                                                 .body(body)
                                                 .when()
                                                 .post(SALES)
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo(message)),
                60);
    }

    private Map<String, Object> checks(String catalog) {
        Map<String, Map<String, Map<String, Object>>> root =
                new Gson().fromJson(content(catalog), new TypeToken<Map<String, Map<String, Map<String, Object>>>>() {}.getType());
        return root.get(MODEL + "-model")
                   .get("checks");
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

    private void publish() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void write(String fileName, String content) {
        String path = projectPath() + "/" + fileName;
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private String content(String fileName) {
        return new String(repository.getResource(projectPath() + "/" + fileName)
                                    .getContent(),
                StandardCharsets.UTF_8);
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
    }
}
