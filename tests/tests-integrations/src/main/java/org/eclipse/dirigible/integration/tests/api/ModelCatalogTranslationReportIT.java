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
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

/**
 * A Generate reports to the Problems view what a model's change means for its catalog in another
 * language (#9490): a new field without a translation, a label whose English text changed while
 * Bulgarian translates it, and the old key of a renamed field - and, for a renamed model, the
 * catalogs it left behind under its old file name.
 */
class ModelCatalogTranslationReportIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "catalog-report-it";
    private static final String MODEL = "shop";
    private static final String ENGLISH = "i18n/en-US/" + MODEL + ".model.json";
    private static final String BULGARIAN = "i18n/bg-BG/" + MODEL + ".model.json";
    private static final String PROBLEMS = "/services/ide/problems";

    private static final String BEFORE = """
            name: shop
            languages: [en, bg]
            entities:
              - name: Customer
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: name,  type: string,  label: Name }
                  - { name: phone, type: string }
            """;

    /** The label of name changed, phone renamed to mobile, email added. */
    private static final String AFTER = """
            name: shop
            languages: [en, bg]
            entities:
              - name: Customer
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: name,   type: string,  label: Full name }
                  - { name: mobile, type: string }
                  - { name: email,  type: string }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void a_changed_label_a_new_field_and_a_renamed_one_are_reported() {
        write("app.intent", BEFORE);
        generate();
        Map<String, String> before = texts(content(ENGLISH));
        write(BULGARIAN, translated(content(ENGLISH)));

        write("app.intent", AFTER);
        generate();

        Map<String, String> after = texts(content(ENGLISH));
        Set<String> added = new TreeSet<>(after.keySet());
        added.removeAll(before.keySet());
        Set<String> removed = new TreeSet<>(before.keySet());
        removed.removeAll(after.keySet());
        assertEquals(2, added.size(), "mobile and email are new keys: " + added);
        assertEquals(1, removed.size(), "phone's key is gone: " + removed);
        String location = "/" + PROJECT + "/" + MODEL + ".model";
        List<String> causes = causes("Model translations", location);
        assertTrue(causes.stream()
                         .anyMatch(cause -> cause.startsWith(BULGARIAN + " has no translation of 2 keys") && added.stream()
                                                                                                                  .allMatch(
                                                                                                                          key -> cause.contains(
                                                                                                                                  "[" + key
                                                                                                                                          + "]"))),
                "the new keys are reported: " + causes);
        assertTrue(causes.stream()
                         .anyMatch(cause -> cause.startsWith("The English text of 1 key changed since the last Generate")
                                 && cause.contains("(\"Name\" -> \"Full name\")")),
                "the changed label is reported with both texts: " + causes);
        assertTrue(causes.stream()
                         .anyMatch(cause -> cause.startsWith(BULGARIAN + " keeps 1 key the model no longer has: [" + removed.iterator()
                                                                                                                            .next()
                                 + "]")),
                "the renamed field's old key is reported: " + causes);
    }

    @Test
    void a_renamed_model_reports_the_catalog_it_left_behind() {
        write("app.intent", BEFORE);
        generate();
        write(BULGARIAN, translated(content(ENGLISH)));

        write("app.intent", BEFORE.replace("name: shop", "name: store"));
        generate();

        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PROBLEMS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.category == 'Model translations' && it.location == '/" + PROJECT
                                                         + "/i18n' }.cause",
                                                         hasItem(allOf(startsWith(BULGARIAN + " has no model"),
                                                                 containsString("[" + MODEL + "-model]")))));
    }

    private List<String> causes(String category, String location) {
        AtomicReference<List<String>> causes = new AtomicReference<>();
        restAssuredExecutor.execute(() -> causes.set(given().when()
                                                            .get(PROBLEMS)
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .jsonPath()
                                                            .getList("findAll { it.category == '" + category + "' && it.location == '"
                                                                    + location + "' }.cause", String.class)));
        return causes.get();
    }

    /** The catalog's texts under the model's prefix, keyed by their dotted path. */
    private static Map<String, String> texts(String catalog) {
        Map<String, Object> root = new Gson().fromJson(catalog, new TypeToken<Map<String, Object>>() {}.getType());
        Map<String, String> texts = new LinkedHashMap<>();
        collect("", root.get(MODEL + "-model"), texts);
        return texts;
    }

    private static void collect(String path, Object node, Map<String, String> texts) {
        if (node instanceof Map<?, ?> map) {
            map.forEach((key, value) -> collect(path.isEmpty() ? key.toString() : path + "." + key, value, texts));
        } else if (node != null) {
            texts.put(path, node.toString());
        }
    }

    /**
     * The English catalog with every text "translated" - a Bulgarian catalog that translates all of it.
     */
    private static String translated(String english) {
        Map<String, Object> root = new Gson().fromJson(english, new TypeToken<Map<String, Object>>() {}.getType());
        return new GsonBuilder().disableHtmlEscaping()
                                .create()
                                .toJson(translate(root));
    }

    private static Object translate(Object node) {
        if (node instanceof Map<?, ?> map) {
            Map<String, Object> translated = new LinkedHashMap<>();
            map.forEach((key, value) -> translated.put(key.toString(), translate(value)));
            return translated;
        }
        return node instanceof String text ? "БГ " + text : node;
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
