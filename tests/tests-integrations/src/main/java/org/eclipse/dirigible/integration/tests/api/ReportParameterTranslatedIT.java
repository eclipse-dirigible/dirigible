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
 * A report parameter on a translated column searches what the column shows (#9610). The column
 * reads the reader's translation (#6544); its parameter was compared with the base value, so a
 * Bulgarian reader who typed what they saw found nothing, and the base text found a row they never
 * saw.
 */
class ReportParameterTranslatedIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "transparam";
    private static final String REPORT = "/services/java/" + PROJECT + "/gen/productsbycategory/api/reports/ProductsByCategoryController";

    private static final String INTENT = """
            name: transparam
            description: a report parameter on a translated column searches the translation
            languages: [en, bg]

            entities:
              - name: Category
                kind: setting
                multilingual: true
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Product
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
                relations:
                  - { name: Category, kind: manyToOne, to: Category }

            reports:
              - name: ProductsByCategory
                source: Product
                dimensions: [name, Category]
                parameters:
                  - { name: category, target: Category.name, op: like }

            seeds:
              - name: categories
                entity: Category
                rows:
                  - { id: 1, name: Fruit }
                  - { id: 2, name: Vegetable }
              - name: categories-bg
                entity: Category
                language: bg
                rows:
                  - { id: 1, name: "Плодове" }
                  - { id: 2, name: "Зеленчуци" }
              - name: products
                entity: Product
                rows:
                  - { id: 1, name: Apple,  Category: 1 }
                  - { id: 2, name: Carrot, Category: 2 }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void the_parameter_finds_the_text_the_reader_sees() {
        writeResource(projectPath() + "/app.intent", INTENT);
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        assertEquals(List.of("Apple"), products("bg", "Плод"), "the Bulgarian reader types the category they see");
        assertEquals(List.of(), products("bg", "Fru"), "the base text is not what the Bulgarian reader sees");
        assertEquals(List.of("Apple"), products("en", "Fru"), "in the base language the base text is what the reader sees");
        assertEquals(List.of(), products("en", "Плод"));
    }

    private List<String> products(String language, String category) {
        AtomicReference<List<String>> names = new AtomicReference<>();
        restAssuredExecutor.execute(() -> names.set(given().header("Accept-Language", language)
                                                           .queryParam("category", category)
                                                           .when()
                                                           .get(REPORT)
                                                           .then()
                                                           .statusCode(200)
                                                           .extract()
                                                           .jsonPath()
                                                           .getList("Name", String.class)),
                60);
        return names.get();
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
                                                 .statusCode(greaterThanOrEqualTo(200)));
        if (repository.hasCollection(projectPath())) {
            repository.removeCollection(projectPath());
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
