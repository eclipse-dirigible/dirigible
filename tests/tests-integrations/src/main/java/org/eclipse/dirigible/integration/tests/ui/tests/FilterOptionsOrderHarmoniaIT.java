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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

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
 * #9183: the options of a relation in the Filter menu of a generated list follow the rule of the
 * form's picker of the same relation - the target's own {@code orderBy:} when it declares one,
 * otherwise the displayed text, compared ignoring case and reading digits as numbers. "All" stays
 * first. They used to come in ascending key order, which reads as the order of creation.
 *
 * <p>
 * This needs a real browser: the order is made by the generated page over the rows its lookups
 * load, and the assertion reads the options the Filter menu renders.
 */
class FilterOptionsOrderHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "filterorderit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/filterorder/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/filterorder/api/";

    /**
     * Supplier declares no order, so its options sort by name; Category declares one that is neither
     * its names' order nor the order of creation.
     */
    private static final String INTENT_YAML = """
            name: filterorder
            entities:
              - name: Supplier
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Category
                orderBy: [{ field: rank, dir: desc }]
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
                  - { name: rank, type: integer }
              - name: Invoice
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 100 }
                relations:
                  - { name: supplier, kind: manyToOne, to: Supplier }
                  - { name: category, kind: manyToOne, to: Category }
            """;

    private static final String PAGE = "Alpine.$data(document.querySelector('[x-data=\"InvoiceManageListPage\"]'))";

    /**
     * The texts of the options the open Filter menu renders for the relation being edited, joined by
     * {@code |} - read from the DOM, so the leading "All" is part of the answer.
     */
    private static final String RENDERED_OPTIONS = """
            var select = [...document.querySelectorAll('select')].find(s => s.options.length > 1);
            return select ? [...select.options].map(o => o.textContent.trim()).join('|') : 'pending';
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void a_relation_filter_lists_its_options_as_the_form_picker_does() {
        generate();
        publish();
        // Created in an order that is not the one a reader expects, as partners are in real life.
        for (String name : List.of("Sofia Logistics", "rila Coffee", "Item 10", "Alpine Supplies", "Item 2")) {
            create("supplier/SupplierController", Map.of("Name", name));
        }
        create("category/CategoryController", Map.of("Name", "Beta", "Rank", 1));
        create("category/CategoryController", Map.of("Name", "Gamma", "Rank", 3));
        create("category/CategoryController", Map.of("Name", "Alpha", "Rank", 2));
        // Supplier ids follow the order of creation: "Item 2" is the fifth, "Sofia Logistics" the first.
        create("invoice/InvoiceController", Map.of("Title", "first", "Supplier", 5));
        create("invoice/InvoiceController", Map.of("Title", "second", "Supplier", 1));

        ide.openHomePage();
        browser.openPath(APP + "/Invoice");
        poll("var root = document.querySelector('[x-data=\"InvoiceManageListPage\"]');"
                + " if (!root || !window.Alpine) return 'not-rendered';" + " var page = Alpine.$data(root);"
                + " return (page.items.length === 2 && Object.keys(page.lookups.Supplier || {}).length === 5"
                + " && Object.keys(page.lookups.Category || {}).length === 3) ? 'ready' : 'pending';", "ready"::equals);

        assertEquals("All|Alpine Supplies|Item 2|Item 10|rila Coffee|Sofia Logistics", renderedOptionsOf("Supplier"),
                "a relation whose target declares no order must list its options by their text, ignoring case, after All");
        assertEquals("All|Gamma|Alpha|Beta", renderedOptionsOf("Category"),
                "a relation whose target declares orderBy must list its options in that order, after All");

        // The reordered options still filter: picking one asks the server for exactly its rows.
        evaluate("var page = " + PAGE + "; page.filterOpen = true; return '';");
        Selenide.sleep(POLL_INTERVAL_MILLIS);
        evaluate("var page = " + PAGE + "; page.openFilterEditor('Supplier');"
                + " page.filterDraft = page.optionsForFilter('Supplier').find(o => o.text === 'Item 2').value;"
                + " page.applyFilterDraft(); return '';");
        assertEquals(
                "first", poll("var page = " + PAGE + "; if (page.state === 'loading') return 'pending';"
                        + " return page.items.map(r => r.Title)" + ".join('|');", "first"::equals),
                "picking an option must filter the list by that record");
    }

    /** Open the Filter menu on one relation and read the options its editor renders. */
    private static String renderedOptionsOf(String relation) {
        evaluate("var page = " + PAGE + "; page.filterOpen = true; return '';");
        // Opening the menu resets the column it edits (a watcher), so the editor opens a tick later.
        Selenide.sleep(POLL_INTERVAL_MILLIS);
        evaluate("var page = " + PAGE + "; page.openFilterEditor('" + relation + "'); return '';");
        String options = poll(RENDERED_OPTIONS, text -> true);
        evaluate("var page = " + PAGE + "; page.closeFilterMenu(); return '';");
        poll("return document.querySelectorAll('select option').length > 1 ? 'pending' : 'closed';", "closed"::equals);
        return options;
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
