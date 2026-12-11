/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.ui.tests;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;

/**
 * #8358: a generated list resolves the labels of the relation keys it shows by those keys, and its
 * relation pickers read a bounded first page of the target - never the target table. Over 250
 * countries and 30 cities (each in a country past the first hundred), the City list reads the
 * labels of the ten countries on its page, its Filter menu lists the first hundred countries and
 * finds the rest on the server, and its search box finds a city by a country no page has read.
 */
class BoundedLookupsHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final int COUNTRIES = 250;

    private static final int CITIES = 30;

    private static final String PROJECT = "boundedit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/bounded/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/bounded/api/";

    private static final String INTENT_YAML = """
            name: bounded
            entities:
              - name: Country
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: City
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
                relations:
                  - { name: country, kind: manyToOne, to: Country }
            """;

    private static final String PAGE = "Alpine.$data(document.querySelector('[x-data=\"CityManageListPage\"]'))";

    /**
     * How many requests read the whole Country table: the whole-collection walk asks for pages of
     * 1,000.
     */
    private static final String COUNTRY_TABLE_READS = "return String(performance.getEntriesByType('resource')"
            + ".filter(e => /CountryController\\?\\$limit=1000/.test(e.name)).length);";

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Test
    void a_list_reads_the_labels_it_shows_and_its_pickers_read_one_page() throws SQLException {
        generate();
        publish();
        seed();

        ide.openHomePage();
        browser.openPath(APP + "/City");
        poll("var root = document.querySelector('[x-data=\"CityManageListPage\"]');"
                + " if (!root || !window.Alpine) return 'not-rendered';"
                + " var page = Alpine.$data(root); return page.state === 'default' && Object.keys(page.lookups.Country || {}).length > 0"
                + " ? 'ready' : 'pending';", "ready"::equals);

        // The labels of the countries on the page, and only those: ten cities, ten countries.
        assertEquals("10 Country 0201",
                poll("var page = " + PAGE + "; return Object.keys(page.lookups.Country || {}).length + ' '"
                        + " + page.lookupText('Country', page.items[0].Country);", "10 Country 0201"::equals),
                "a list must read the labels of the relation keys on screen, by those keys");
        assertTrue(evaluate("return document.body.innerText;").contains("Country 0201"), "the cell must show the country's label");

        // The Filter menu's countries: the first page of the target, the rest found on the server.
        evaluate("var page = " + PAGE + "; page.openFilterEditor('Country'); return '';");
        assertEquals("100 false",
                poll("var page = " + PAGE + "; var o = page.lookupOptions.Country;"
                        + " return o ? o.length + ' ' + page.filterOptionsComplete('Country') : 'pending';", "100 false"::equals),
                "a relation filter must list one page of its target and know there is more");
        evaluate("var page = " + PAGE + "; page.searchFilterOptions('Country', '0249'); return '';");
        assertEquals("Country 0249",
                poll("var page = " + PAGE + "; var hit = (page.lookupOptions.Country || []).find(o => o.text === 'Country 0249');"
                        + " return hit ? hit.text : 'pending';", "Country 0249"::equals),
                "a relation filter must find a country beyond its first page on the server");
        evaluate("var page = " + PAGE + "; page.closeFilterMenu && page.closeFilterMenu(); return '';");

        // The search box matches a country's label on the server, past every page read so far.
        evaluate("var page = " + PAGE + "; page.searchTerm = 'Country 0230'; page.onSearchChange(); return '';");
        assertEquals("1 City 30",
                poll("var page = " + PAGE + "; if (page.filtering) return 'pending';"
                        + " return page.listTotal + ' ' + (page.items[0] && page.items[0].Name);", "1 City 30"::equals),
                "searching a relation's label must find a row by a key no page has read");

        assertEquals("0", evaluate(COUNTRY_TABLE_READS), "nothing on the list may read the whole Country table");
    }

    /** Countries 0001 .. 0250, and City 1 .. 30 in Country 0201 .. 0230. */
    private void seed() throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            try (PreparedStatement insert = connection.prepareStatement("INSERT INTO \"BOUNDED_COUNTRY\" (\"COUNTRY_NAME\") VALUES (?)")) {
                for (int i = 1; i <= COUNTRIES; i++) {
                    insert.setString(1, String.format("Country %04d", i));
                    insert.addBatch();
                }
                insert.executeBatch();
            }
            try (PreparedStatement insert =
                    connection.prepareStatement("INSERT INTO \"BOUNDED_CITY\" (\"CITY_NAME\", \"CITY_COUNTRY\") VALUES (?, ?)")) {
                for (int i = 1; i <= CITIES; i++) {
                    insert.setString(1, "City " + i);
                    insert.setInt(2, 200 + i);
                    insert.addBatch();
                }
                insert.executeBatch();
            }
        }
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "country/CountryController/count")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("count", equalTo(COUNTRIES)));
    }

    private static String evaluate(String script) {
        return Selenide.executeJavaScript(script);
    }

    private static String poll(String script, Predicate<String> settled) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value;
        do {
            value = Selenide.executeJavaScript(script);
            if (value != null && !"pending".equals(value) && !"not-rendered".equals(value) && settled.test(value)) {
                return value;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        return value;
    }

    private void write(String path, String content) {
        if (repository.hasResource(path)) {
            repository.getResource(path)
                      .setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void generate() {
        write(PROJECT_PATH + "/app.intent", INTENT_YAML);
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post(GENERATE_URL)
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
