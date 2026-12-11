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

import io.restassured.http.ContentType;

/**
 * #9273: a generated list asks its controller for the page it shows and for the count of the rows
 * it is a page of - never for its whole table. Over 1,200 cities the list opens with ten rows and a
 * pager that names all 1,200; a sort, a search (by a text column and by a relation's label) and the
 * record sheet's Next reach rows that are not on the first page, and a deep link opens a record
 * that is on none of the pages read.
 *
 * <p>
 * The browser runs the generated page against the generated controller: the requests are recorded
 * by wrapping the page's REST client, so the assertions read the {@code $limit} the page sent and
 * the number of rows the server answered.
 */
class ServerPagedListHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final int CITIES = 1200;

    private static final String PROJECT = "pagedlistit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/pagedlist/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/pagedlist/api/";

    private static final String INTENT_YAML = """
            name: pagedlist
            entities:
              - name: Country
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: City
                fields:
                  - { name: id,         type: integer, primaryKey: true, generated: true }
                  - { name: name,       type: string, required: true, length: 100 }
                  - { name: population, type: integer }
                relations:
                  - { name: country, kind: manyToOne, to: Country }
            """;

    private static final String PAGE = "Alpine.$data(document.querySelector('[x-data=\"CityManageListPage\"]'))";

    /**
     * Wraps the page's REST client once: every {@code /search} the page posts to the City controller is
     * recorded as {@code {limit, offset, sort, order, anyOf, rows}}, the rows being how many the server
     * answered.
     */
    private static final String RECORD_REQUESTS = """
            if (!window.__citySearches) {
              window.__citySearches = [];
              const api = App.services.api;
              const post = api.post.bind(api);
              api.post = async (url, body, opts) => {
                const answer = await post(url, body, opts);
                if (/CityController\\/search/.test(url)) {
                  window.__citySearches.push({ limit: body.$limit, offset: body.$offset, sort: body.$sort, order: body.$order,
                    anyOf: body.anyOf || null, rows: Array.isArray(answer) ? answer.length : -1 });
                }
                return answer;
              };
            }
            window.__citySearches.length = 0;
            return '';
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Test
    void a_list_reads_one_page_and_reaches_every_row_through_the_server() throws SQLException {
        generate();
        publish();
        for (String name : List.of("Bulgaria", "Germany", "Austria")) {
            create("country/CountryController", Map.of("Name", name));
        }
        seedCities();

        // The controller itself: the column sort and the search box's anyOf are server conditions.
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(Map.of("$limit", 3, "$sort", "Population", "$order", "desc"))
                                                 .when()
                                                 .post(API + "city/CityController/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("size()", equalTo(3))
                                                 .body("[0].Population", equalTo(CITIES)));
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(Map.of("anyOf",
                                                         List.of(Map.of("propertyName", "Name", "operator", "CONTAINS", "value", "zeta"),
                                                                 Map.of("propertyName", "Population", "operator", "EQ", "value", "7"))))
                                                 .when()
                                                 .post(API + "city/CityController/count")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("count", equalTo(2)));

        ide.openHomePage();
        browser.openPath(APP + "/City");
        poll("var root = document.querySelector('[x-data=\"CityManageListPage\"]');"
                + " if (!root || !window.Alpine) return 'not-rendered';"
                + " var page = Alpine.$data(root); return page.state === 'default' && Object.keys(page.lookups.Country || {}).length === 3"
                + " ? 'ready' : 'pending';", "ready"::equals);

        // Opening the list read one page: ten rows on screen, and no read of the whole table - the
        // whole-collection walk asks for pages of 1,000.
        assertEquals("10 of 1200", evaluate("var page = " + PAGE + "; return page.items.length + ' of ' + page.listTotal;"),
                "the list must hold one page of the rows and the server's count of all of them");
        assertEquals("0",
                evaluate("return String(performance.getEntriesByType('resource')"
                        + ".filter(e => /CityController\\?\\$limit=1000/.test(e.name)).length);"),
                "opening the list must not read its whole table");
        assertTrue(evaluate("return document.body.innerText;").contains("1-10 of 1200"), "the pager must show the server's count");

        // A re-read sends the page size as $limit and gets one page back.
        evaluate(RECORD_REQUESTS);
        evaluate("var page = " + PAGE + "; page.refresh(); return '';");
        assertEquals("limit 10 offset 0 rows 10", lastSearch("limit 10 offset 0 rows 10"::equals),
                "a list must ask the server for one page and get one page back");

        // A sort goes to the server: the most populous city is the last one created, page 120.
        evaluate("var page = " + PAGE + "; page.cycleSort('Population'); return '';");
        lastSearch(s -> s.endsWith("sort Population asc"));
        evaluate("var page = " + PAGE + "; page.cycleSort('Population'); return '';");
        assertEquals("City 1200", firstRowWhen(names -> names.startsWith("City 1200")),
                "sorting must order every row, not just the page on screen");
        assertEquals("limit 10 offset 0 rows 10 sort Population desc", lastSearch(s -> s.contains("desc")),
                "the sort must go to the server as $sort / $order");
        evaluate("var page = " + PAGE + "; page.cycleSort('Population'); return '';");

        // A search goes to the server: one city named unlike the rest, far beyond the first page.
        evaluate("var page = " + PAGE + "; page.searchTerm = 'zeta'; page.onSearchChange(); return '';");
        assertEquals("Zeta Harbour", firstRowWhen("Zeta Harbour"::equals), "the search must find a row beyond the first page");
        assertEquals("1", evaluate("var page = " + PAGE + "; return String(page.listTotal);"), "the count must follow the search");

        // ...and it matches what a relation column shows: the label of the country, not its key.
        evaluate("var page = " + PAGE + "; page.searchTerm = 'austria'; page.onSearchChange(); return '';");
        assertEquals("400", poll("var page = " + PAGE + "; return String(page.listTotal);", "400"::equals),
                "searching a relation's label must find every row that holds it");
        evaluate("var page = " + PAGE + "; page.clearSearch(); return '';");
        poll("var page = " + PAGE + "; return String(page.listTotal);", String.valueOf(CITIES)::equals);

        // Next on the record sheet steps past the page's last row onto the next page.
        evaluate("var page = " + PAGE + "; page.selectRow(page.items[9]); page.stepRecord(1); return '';");
        assertEquals("2 City 0011", poll("var page = " + PAGE + "; return page.currentPage + ' ' + (page.selected && page.selected.Name);",
                "2 City 0011"::equals), "Next on the page's last row must open the first row of the next page");

        // A link to a record on no page read opens it all the same.
        browser.openPath(APP + "/City/1150");
        assertEquals("Zeta Harbour",
                poll("var root = document.querySelector('[x-data=\"CityManageListPage\"]');"
                        + " if (!root) return 'not-rendered'; var page = Alpine.$data(root);"
                        + " return page.detailsOpen && page.selected ? page.selected.Name : 'pending';", "Zeta Harbour"::equals),
                "a deep link must open a record that is not on the first page");
    }

    /** The cities straight into the table: City 0001 .. City 1200, the 1150th renamed Zeta Harbour. */
    private void seedCities() throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                PreparedStatement insert = connection.prepareStatement(
                        "INSERT INTO \"PAGEDLIST_CITY\" (\"CITY_NAME\", \"CITY_POPULATION\", \"CITY_COUNTRY\") VALUES (?, ?, ?)")) {
            for (int i = 1; i <= CITIES; i++) {
                insert.setString(1, i == 1150 ? "Zeta Harbour" : String.format("City %04d", i));
                insert.setInt(2, i);
                insert.setInt(3, 1 + i % 3);
                insert.addBatch();
            }
            insert.executeBatch();
        }
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "city/CityController/count")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("count", equalTo(CITIES)));
    }

    /** The last City search the page posted, once it satisfies {@code settled}. */
    private static String lastSearch(Predicate<String> settled) {
        return poll("var s = window.__citySearches; if (!s || !s.length) return 'pending'; var r = s[s.length - 1];"
                + " return 'limit ' + r.limit + ' offset ' + r.offset + ' rows ' + r.rows + (r.sort ? ' sort ' + r.sort + ' ' + r.order : '');",
                settled);
    }

    /** The name of the first row on screen, once it satisfies {@code settled}. */
    private static String firstRowWhen(Predicate<String> settled) {
        return poll("var page = " + PAGE + "; if (page.filtering || !page.items.length) return 'pending';"
                + " return page.items.map(r => r.Name).join('|');", settled).split("\\|")[0];
    }

    private void create(String controller, Map<String, Object> body) {
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(body)
                                                 .when()
                                                 .post(API + controller)
                                                 .then()
                                                 .statusCode(200));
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
