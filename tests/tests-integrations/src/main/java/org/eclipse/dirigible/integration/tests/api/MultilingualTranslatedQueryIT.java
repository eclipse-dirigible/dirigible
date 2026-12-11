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
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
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
import org.hamcrest.Matcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;

/**
 * A multilingual entity is translated in the query (dirigible #9165): its language table is joined,
 * so a reader in Bulgarian gets the rows ordered by their Bulgarian names - page 1 and page 2 of a
 * list with {@code orderBy: [name]} are the first and second ten in the Bulgarian order, not the
 * English order translated after the fact - and a search finds a row by the value it shows. A read
 * without a language keeps the base values in the base order, a record saved after a Bulgarian read
 * keeps its base values (#8735), and the personal surface's {@code GET .../me} names the person by
 * the translated label. Runs the generated application end to end on the CI database (H2 or
 * PostgreSQL, where the ICU collation of the language orders the page).
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class MultilingualTranslatedQueryIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "multilingual-query";
    private static final String API = "/services/java/" + PROJECT + "/gen/polyglot/api/";
    private static final String COUNTRIES = API + "settings/CountryController";
    private static final String ME = API + "note/NoteMyController/me";
    private static final long TIMEOUT_SECONDS = 90;

    /** The countries in the Bulgarian order, ten to a page. */
    private static final String[] BG_PAGE_1 =
            {"Австрия", "Белгия", "Германия", "Гърция", "Дания", "Естония", "Испания", "Италия", "Кипър", "Латвия"};
    private static final String[] BG_PAGE_2 = {"Литва", "Унгария", "Франция", "Хърватия", "Чехия", "Швеция"};

    /** The same countries in the base (English) order. */
    private static final String[] EN_PAGE_1 =
            {"Austria", "Belgium", "Croatia", "Cyprus", "Czechia", "Denmark", "Estonia", "France", "Germany", "Greece"};
    private static final String[] EN_PAGE_2 = {"Hungary", "Italy", "Latvia", "Lithuania", "Spain", "Sweden"};

    private static final String INTENT = """
            name: polyglot
            description: a multilingual entity is read, ordered, paged and searched in the reader's language
            languages: [en, bg]

            entities:
              - name: Country
                kind: setting
                multilingual: true
                orderBy: [name]
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 100 }
                  - { name: code, type: string,  length: 10, translatable: false }

              - name: Employee
                multilingual: true
                identity: email
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string,  length: 100, unique: true, translatable: false }
                  - { name: name,  type: string,  length: 100 }

              - name: Note
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: text, type: string,  length: 100 }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, required: true, personal: true }

            seeds:
              - name: countries
                entity: Country
                rows:
                  - { id: 1, name: Austria, code: "C1" }
                  - { id: 2, name: Belgium, code: "C2" }
                  - { id: 3, name: Germany, code: "C3" }
                  - { id: 4, name: Greece, code: "C4" }
                  - { id: 5, name: Denmark, code: "C5" }
                  - { id: 6, name: Estonia, code: "C6" }
                  - { id: 7, name: Italy, code: "C7" }
                  - { id: 8, name: Spain, code: "C8" }
                  - { id: 9, name: Cyprus, code: "C9" }
                  - { id: 10, name: Latvia, code: "C10" }
                  - { id: 11, name: Lithuania, code: "C11" }
                  - { id: 12, name: Hungary, code: "C12" }
                  - { id: 13, name: France, code: "C13" }
                  - { id: 14, name: Croatia, code: "C14" }
                  - { id: 15, name: Czechia, code: "C15" }
                  - { id: 16, name: Sweden, code: "C16" }
              - name: countries-bg
                entity: Country
                language: bg
                rows:
                  - { id: 1, name: "Австрия" }
                  - { id: 2, name: "Белгия" }
                  - { id: 3, name: "Германия" }
                  - { id: 4, name: "Гърция" }
                  - { id: 5, name: "Дания" }
                  - { id: 6, name: "Естония" }
                  - { id: 7, name: "Италия" }
                  - { id: 8, name: "Испания" }
                  - { id: 9, name: "Кипър" }
                  - { id: 10, name: "Латвия" }
                  - { id: 11, name: "Литва" }
                  - { id: 12, name: "Унгария" }
                  - { id: 13, name: "Франция" }
                  - { id: 14, name: "Хърватия" }
                  - { id: 15, name: "Чехия" }
                  - { id: 16, name: "Швеция" }
              - name: employees
                entity: Employee
                rows:
                  - { id: 1, email: admin, name: Administrator }
              - name: employees-bg
                entity: Employee
                language: bg
                rows:
                  - { id: 1, name: "Администратор" }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_multilingual_entity_is_ordered_paged_and_searched_in_the_readers_language() {
        writeResource(projectPath() + "/app.intent", INTENT);
        generateProject();
        assertGeneratedCodeTranslatesInTheQuery();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        // GET / reads the ordered page: in Bulgarian, the first and second ten in the Bulgarian order.
        assertList("bg", 0, contains(BG_PAGE_1));
        assertList("bg", 10, contains(BG_PAGE_2));
        // Without a language: the base values, in the base order.
        assertList(null, 0, contains(EN_PAGE_1));
        assertList(null, 10, contains(EN_PAGE_2));

        // POST /search pages the same order, and finds a row by the value the reader sees.
        assertSearch("{\"$limit\": 10, \"$offset\": 10}", "bg", "Name", contains(BG_PAGE_2));
        assertSearch(nameContains("ХЪРВ"), "bg", "Name", contains("Хърватия"));
        assertCount(nameContains("ХЪРВ"), "bg", 1);
        // the reader sees the Bulgarian name, so the English one is not what a Bulgarian search matches
        assertSearch(nameContains("Croat"), "bg", "Id", empty());
        assertSearch(nameContains("Croat"), null, "Name", contains("Croatia"));
        assertCount(nameContains("ХЪРВ"), null, 0);

        // GET /{id} reads one record translated.
        restAssuredExecutor.execute(() -> request("bg").when()
                                                       .get(COUNTRIES + "/14")
                                                       .then()
                                                       .statusCode(200)
                                                       .body("Name", equalTo("Хърватия")),
                TIMEOUT_SECONDS);

        // Saving the record read in Bulgarian keeps its base values; the field the form changed is stored.
        restAssuredExecutor.execute(() -> request("bg").body("{\"Id\": 14, \"Name\": \"Хърватия\", \"Code\": \"HR\"}")
                                                       .when()
                                                       .put(COUNTRIES + "/14")
                                                       .then()
                                                       .statusCode(200),
                TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> request(null).when()
                                                       .get(COUNTRIES + "/14")
                                                       .then()
                                                       .statusCode(200)
                                                       .body("Name", equalTo("Croatia"))
                                                       .body("Code", equalTo("HR")),
                TIMEOUT_SECONDS);

        // The personal surface names the person by the translated label of their identity record.
        assertMe("bg", "Администратор");
        assertMe(null, "Administrator");
    }

    /**
     * The generated repository and controller leave the translation to the query: no in-memory overlay
     * and no id-list detour is generated any more.
     */
    private void assertGeneratedCodeTranslatesInTheQuery() {
        String generated = codeOf("gen/polyglot/data/settings/CountryRepository.java")
                + codeOf("gen/polyglot/api/settings/CountryController.java") + codeOf("gen/polyglot/data/employee/EmployeeRepository.java")
                + codeOf("gen/polyglot/api/note/NoteMyController.java");
        for (String detour : List.of("Translator.translateList", "Translator.translateEntity", "Translator.idsWhere")) {
            assertFalse(generated.contains(detour), "the generated code must not call " + detour);
        }
        String entity = codeOf("gen/polyglot/data/settings/CountryEntity.java");
        assertTrue(entity.contains("@org.eclipse.dirigible.sdk.db.Multilingual(table = \"POLYGLOT_COUNTRY_LANG\")"), entity);
        assertEquals(1, entity.split("@org.eclipse.dirigible.sdk.db.Translatable", -1).length - 1,
                "only the name is translatable - the code is marked translatable: false: " + entity);
    }

    private String codeOf(String path) {
        IResource resource = repository.getResource(projectPath() + "/" + path);
        assertTrue(resource.exists(), "missing generated file " + path);
        return new String(resource.getContent(), StandardCharsets.UTF_8);
    }

    private void assertList(String language, int offset, Matcher<?> matcher) {
        restAssuredExecutor.execute(() -> request(language).when()
                                                           .get(COUNTRIES + "?$limit=10&$offset=" + offset)
                                                           .then()
                                                           .statusCode(200)
                                                           .body("Name", matcher),
                TIMEOUT_SECONDS);
    }

    private void assertMe(String language, String name) {
        restAssuredExecutor.execute(() -> request(language).when()
                                                           .get(ME)
                                                           .then()
                                                           .statusCode(200)
                                                           .body("name", equalTo(name)),
                TIMEOUT_SECONDS);
    }

    private static String nameContains(String text) {
        return "{\"conditions\":[{\"propertyName\":\"Name\",\"operator\":\"CONTAINS\",\"value\":\"" + text + "\"}]}";
    }

    private void assertSearch(String body, String language, String path, Matcher<?> matcher) {
        restAssuredExecutor.execute(() -> request(language).body(body)
                                                           .when()
                                                           .post(COUNTRIES + "/search")
                                                           .then()
                                                           .statusCode(200)
                                                           .body(path, matcher),
                TIMEOUT_SECONDS);
    }

    private void assertCount(String body, String language, int count) {
        restAssuredExecutor.execute(() -> request(language).body(body)
                                                           .when()
                                                           .post(COUNTRIES + "/count")
                                                           .then()
                                                           .statusCode(200)
                                                           .body("count", equalTo(count)),
                TIMEOUT_SECONDS);
    }

    private static RequestSpecification request(String language) {
        RequestSpecification request = given().contentType(ContentType.JSON);
        return language == null ? request : request.header("Accept-Language", language);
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
