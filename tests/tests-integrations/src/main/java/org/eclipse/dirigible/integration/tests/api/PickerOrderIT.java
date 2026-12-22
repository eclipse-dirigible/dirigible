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
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.hamcrest.Matcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;

/**
 * The order a relation picker reads a page of its target in, asked with a search body's
 * {@code $labelOrder} (dirigible #9622, #9629): by label, ignoring case, with the row called
 * exactly the typed text first and those starting with it next - so a page of a word hundreds of
 * labels contain never leaves out the row that is that word. Over the translated label for a reader
 * in another language, the typed wildcards taken literally, and never by a label the caller may not
 * read. Runs the generated controller on the CI database (H2 or PostgreSQL).
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PickerOrderIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "picker-order";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/pickerorder/api/";
    private static final String CITIES = API + "settings/CityController";
    private static final String GRADES = API + "settings/GradeController";
    private static final String DEPOTS = API + "depot/DepotController";
    private static final String READER = "depot-reader";
    private static final String PASSWORD = "picker-order-it-password";
    private static final long TIMEOUT_SECONDS = 90;

    /** The cities that contain "lahti" without being called so. */
    private static final int BAYS = 220;

    private static final String INTENT = """
            name: pickerorder
            description: the order of a relation picker's page
            languages: [en, bg]

            entities:
              - name: City
                kind: setting
                multilingual: true
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 100 }
              - name: Grade
                kind: setting
                orderBy: [{ field: rank, dir: desc }]
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 100 }
                  - { name: rank, type: integer }
              - name: Depot
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string,  length: 40, visibleTo: [Finance] }

            permissions:
              - { role: Finance, description: Reads the depots' codes, can: [Depot:write], additive: true }

            seeds:
              - name: grades
                entity: Grade
                rows:
                  - { id: 1, name: Fine,      rank: 1 }
                  - { id: 2, name: Very fine, rank: 3 }
                  - { id: 3, name: Finest,    rank: 2 }
                  - { id: 4, name: Coarse,    rank: 4 }
              - name: depots
                entity: Depot
                rows:
                  - { id: 1, code: Zulu }
                  - { id: 2, code: Alpha }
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
    void a_pickers_page_is_ordered_by_label_and_its_search_ranks_the_exact_label_first() {
        generateProject();
        publishProject();

        // The first page: by label, whatever the case and the order of creation.
        assertNames(CITIES, null, page(5, order("Name", true, null)),
                contains("0% Lahti", "1 Lahti", "aaland", "Haapalahti 001", "Haapalahti 002"));
        assertNames(CITIES, "bg", page(5, order("Name", true, null)),
                contains("0% Лахти", "1 Лахти", "аланд", "Залив Лахти 001", "Залив Лахти 002"));

        // More than a page contains the text: the city called so is first, then those starting with it.
        assertNames(CITIES, null, search("LAHTI", 100, order("Name", true, " LAHTI ")), hasSize(100));
        assertNames(CITIES, null, search("LAHTI", 4, order("Name", true, " LAHTI ")),
                contains("Lahti", "lahti East", "Lahti North", "0% Lahti"));
        assertNames(CITIES, "bg", search("ЛАХТИ", 4, order("Name", true, "ЛАХТИ")),
                contains("Лахти", "Лахти Изток", "Лахти Север", "0% Лахти"));

        // A wildcard or a quote the user types is a character, never a pattern or a piece of the query.
        assertNames(CITIES, null, page(1, order("Name", true, "h_apa")), contains("0% Lahti"));
        assertNames(CITIES, null, page(1, order("Name", true, "0%")), contains("0% Lahti"));
        assertNames(CITIES, null, page(1, order("Name", true, "' or 1=1 --")), contains("0% Lahti"));

        // A target listed in its own order keeps it, within the matches as well.
        assertNames(GRADES, null, page(10, order("Name", false, null)), contains("Coarse", "Very fine", "Finest", "Fine"));
        assertNames(GRADES, null, search("fine", 10, order("Name", false, "fine")), contains("Fine", "Finest", "Very fine"));

        // A page of an application that does not ask for an order is answered as before: by key.
        assertNames(CITIES, null, "{\"conditions\":[],\"$limit\":2}", contains("Haapalahti 220", "Haapalahti 219"));

        assertUnknownLabelIsRefused();
        assertWithheldLabelOrdersNothing();
    }

    private void assertUnknownLabelIsRefused() {
        restAssuredExecutor.execute(() -> request(null).body(page(5, order("Name) desc", true, null)))
                                                       .when()
                                                       .post(CITIES + "/search")
                                                       .then()
                                                       .statusCode(400),
                TIMEOUT_SECONDS);
    }

    /** Rows in the order of a code the caller may not read would tell the code. */
    private void assertWithheldLabelOrdersNothing() {
        securityUtil.createUserInDefaultTenant(READER, PASSWORD, PROJECT + ".Depot.DepotReadOnly");
        String body = page(5, order("Code", true, null));
        restAssuredExecutor.execute(() -> request(null).body(body)
                                                       .when()
                                                       .post(DEPOTS + "/search")
                                                       .then()
                                                       .statusCode(200)
                                                       .body("Id", containsInAnyOrder(1, 2)),
                TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> request(null).auth()
                                                       .preemptive()
                                                       .basic(READER, PASSWORD)
                                                       .body(body)
                                                       .when()
                                                       .post(DEPOTS + "/search")
                                                       .then()
                                                       .statusCode(200)
                                                       .body("Id", contains(1, 2)),
                TIMEOUT_SECONDS);
    }

    private static String order(String property, boolean sort, String match) {
        return "{\"propertyName\":\"" + property + "\",\"sort\":" + sort + (match == null ? "" : ",\"match\":\"" + match + "\"") + "}";
    }

    private static String page(int limit, String order) {
        return "{\"conditions\":[],\"$limit\":" + limit + ",\"$labelOrder\":" + order + "}";
    }

    private static String search(String text, int limit, String order) {
        return "{\"conditions\":[{\"propertyName\":\"Name\",\"operator\":\"CONTAINS\",\"value\":\"" + text + "\"}],\"$limit\":" + limit
                + ",\"$labelOrder\":" + order + "}";
    }

    private void assertNames(String controller, String language, String body, Matcher<?> matcher) {
        restAssuredExecutor.execute(() -> request(language).body(body)
                                                           .when()
                                                           .post(controller + "/search")
                                                           .then()
                                                           .statusCode(200)
                                                           .body("Name", matcher),
                TIMEOUT_SECONDS);
    }

    private static RequestSpecification request(String language) {
        RequestSpecification request = given().contentType(ContentType.JSON);
        return language == null ? request : request.header("Accept-Language", language);
    }

    /** The bays are created in reverse, so neither the key nor the order of creation is the labels'. */
    private static String intent() {
        StringBuilder base = new StringBuilder("  - name: cities\n    entity: City\n    rows:\n");
        StringBuilder bg = new StringBuilder("  - name: cities-bg\n    entity: City\n    language: bg\n    rows:\n");
        for (int i = 1; i <= BAYS; i++) {
            row(base, i, String.format("Haapalahti %03d", BAYS + 1 - i));
            row(bg, i, String.format("Залив Лахти %03d", BAYS + 1 - i));
        }
        List<String> others = List.of("Lahti North", "lahti East", "Lahti", "aaland", "1 Lahti", "0% Lahti");
        List<String> othersBg = List.of("Лахти Север", "Лахти Изток", "Лахти", "аланд", "1 Лахти", "0% Лахти");
        for (int i = 0; i < others.size(); i++) {
            row(base, BAYS + 1 + i, others.get(i));
            row(bg, BAYS + 1 + i, othersBg.get(i));
        }
        return INTENT + base + bg;
    }

    private static void row(StringBuilder rows, int id, String name) {
        rows.append("      - { id: ")
            .append(id)
            .append(", name: \"")
            .append(name)
            .append("\" }\n");
    }

    private void generateProject() {
        String path = PROJECT_PATH + "/app.intent";
        repository.createResource(path, intent().getBytes(StandardCharsets.UTF_8));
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
        synchronizationProcessor.forceProcessSynchronizers();
    }

    @AfterEach
    void cleanup() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))));
        if (repository.hasCollection(PROJECT_PATH)) {
            repository.removeCollection(PROJECT_PATH);
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
