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
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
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

import io.restassured.http.ContentType;

/**
 * A multilingual, historized entity with a {@code long} key keeps its translations and its change
 * trail for a key past the INTEGER range (dirigible #9280): the {@code Id} column of its
 * <code>&lt;TABLE&gt;_LANG</code> and <code>&lt;TABLE&gt;_HISTORY</code> tables, which holds the
 * base row's key, is typed as that key. The intent is generated and published, and the generated
 * application is driven over HTTP: a translation seeded for the key, the row created and updated,
 * and both read back. A project published with an {@code integer} key and republished with a
 * {@code long} one has both columns widened by that publish, its earlier rows kept.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class LongKeyLanguageHistoryIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "long-key-language-history";
    private static final long TIMEOUT_SECONDS = 90;

    /** Berlin's stable code (#9279), past the INTEGER range. */
    private static final long BERLIN = 276011000000L;

    /**
     * The intent, by model name and key type. Each test uses a model of its own: an unpublished project
     * leaves its tables behind, so a second test on the same tables would start from the first one's.
     */
    private static final String INTENT = """
            name: %s
            description: a long-keyed multilingual, historized entity
            languages: [en, bg]

            entities:
              - name: City
                kind: setting
                multilingual: true
                history: true
                fields:
                  - { name: id,         type: %s, primaryKey: true }
                  - { name: name,       type: string, required: true, length: 100 }
                  - { name: population, type: integer }
            """;

    /**
     * The Bulgarian name of the long-keyed row, seeded into the language table before the row exists.
     */
    private static final String BERLIN_TRANSLATION = """

            seeds:
              - name: cities-bg
                entity: City
                language: bg
                rows:
                  - { id: 276011000000, name: "Берлин" }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Test
    void a_long_key_past_the_integer_range_has_its_translation_and_its_history() throws SQLException {
        deploy(INTENT.formatted("places", "long") + BERLIN_TRANSLATION);

        assertKeyColumns("PLACES", Types.BIGINT);
        createUpdateAndReadBerlin(cities("places"));
    }

    @Test
    void a_republish_with_a_long_key_widens_the_language_and_history_ids() throws SQLException {
        String cities = cities("towns");
        deploy(INTENT.formatted("towns", "integer"));
        assertKeyColumns("TOWNS", Types.INTEGER);
        // A row with a trail of its own, to be carried over by the widening.
        post(cities, "{\"Id\":1,\"Name\":\"Sofia\",\"Population\":1200000}");
        put(cities, 1, "{\"Id\":1,\"Name\":\"Sofia\",\"Population\":1300000}");

        deploy(INTENT.formatted("towns", "long") + BERLIN_TRANSLATION);

        assertKeyColumns("TOWNS", Types.BIGINT);
        createUpdateAndReadBerlin(cities);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(cities + "/1/history")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.Property == 'Population' }.NewValue", hasItem("1300000")),
                TIMEOUT_SECONDS);
    }

    private static String cities(String model) {
        return "/services/java/" + PROJECT + "/gen/" + model + "/api/settings/CityController";
    }

    private void createUpdateAndReadBerlin(String cities) {
        post(cities, "{\"Id\":" + BERLIN + ",\"Name\":\"Berlin\",\"Population\":3600000}");
        put(cities, BERLIN, "{\"Id\":" + BERLIN + ",\"Name\":\"Berlin\",\"Population\":3700000}");

        // The translation, by the long key: on the single read and on the list.
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "bg")
                                                 .when()
                                                 .get(cities + "/" + BERLIN)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Id", equalTo(BERLIN))
                                                 .body("Name", equalTo("Берлин"))
                                                 .body("Population", equalTo(3700000)),
                TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "bg")
                                                 .when()
                                                 .get(cities)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("find { it.Id == " + BERLIN + "L }.Name", equalTo("Берлин")),
                TIMEOUT_SECONDS);
        // The base value stays the default language's.
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "en")
                                                 .when()
                                                 .get(cities + "/" + BERLIN)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Name", equalTo("Berlin")),
                TIMEOUT_SECONDS);

        // The trail, by the long key: the create and the update, with both sides of the change.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(cities + "/" + BERLIN + "/history")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.Operation == 'CREATE' && it.Property == 'Name' }.NewValue",
                                                         hasItem("Berlin"))
                                                 .body("findAll { it.Operation == 'UPDATE' && it.Property == 'Population' }.OldValue",
                                                         hasItem("3600000"))
                                                 .body("findAll { it.Operation == 'UPDATE' && it.Property == 'Population' }.NewValue",
                                                         hasItem("3700000")),
                TIMEOUT_SECONDS);
    }

    private void assertKeyColumns(String model, int expected) throws SQLException {
        assertEquals(expected, columnType(model + "_CITY", "CITY_ID"), "the base key");
        assertEquals(expected, columnType(model + "_CITY_LANG", "Id"), "the language table's reference to the base row");
        assertEquals(expected, columnType(model + "_CITY_HISTORY", "Id"), "the history table's reference to the base row");
    }

    private int columnType(String table, String column) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                ResultSet columns = connection.getMetaData()
                                              .getColumns(null, connection.getSchema(), table, column)) {
            if (!columns.next()) {
                throw new AssertionError("No column [" + column + "] in [" + table + "]");
            }
            return columns.getInt("DATA_TYPE");
        }
    }

    /** Not retried: a second attempt of a create that went through would only meet its own key. */
    private void post(String cities, String body) {
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(body)
                                                 .when()
                                                 .post(cities)
                                                 .then()
                                                 .statusCode(200));
    }

    private void put(String cities, long id, String body) {
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(body)
                                                 .when()
                                                 .put(cities + "/" + id)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    private void deploy(String intent) {
        writeResource(projectPath() + "/app.intent", intent);
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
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
