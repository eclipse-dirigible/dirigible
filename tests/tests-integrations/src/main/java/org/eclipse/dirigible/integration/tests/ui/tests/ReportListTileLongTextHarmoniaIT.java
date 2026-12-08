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

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Dimension;
import org.openqa.selenium.WebDriver;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;
import com.codeborne.selenide.WebDriverRunner;

/**
 * A dashboard list tile keeps its figures in view (#9184): one long text value - a customer's
 * registered name - is cut with an ellipsis, the whole value in the cell's title, instead of
 * widening its column until the measures leave the tile and the tile scrolls sideways. Numbers are
 * never cut, a short text beside the long one keeps its room, and the report page prints the whole
 * text. Measured in a real browser, at a wide and at a narrow window.
 */
class ReportListTileLongTextHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "listtilelongtextit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/billing/index.html";
    private static final String REPORT_PAGE = "/services/web/" + PROJECT + "/gen/invoicesbycustomer/reports/InvoicesByCustomer/index.html";

    private static final String LONG_NAME =
            "OUTPATIENT INDIVIDUAL PRACTICE FOR OUT-HOSPITAL PRIMARY MEDICAL AID IN DENTAL MEDICINE - BORISOV DENT LTD";

    private static final String INTENT_YAML = """
            name: billing
            entities:
              - name: Customer
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 200 }
              - name: Currency
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Invoice
                list: [number, customer, currency, total]
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string }
                  - { name: total,  type: decimal, precision: 16, scale: 2 }
                  - { name: paid,   type: decimal, precision: 16, scale: 2 }
                relations:
                  - { name: customer, kind: manyToOne, to: Customer }
                  - { name: currency, kind: manyToOne, to: Currency }
            reports:
              - name: InvoicesByCustomer
                source: Invoice
                dimensions: [customer, currency]
                measures: ["count(*)", "sum(total)", "sum(paid)"]
                widget: { kind: list, limit: 5, section: Sales }
            seeds:
              - name: customers
                entity: Customer
                rows:
                  - { id: 1, name: "%s" }
                  - { id: 2, name: Acme }
              - name: currencies
                entity: Currency
                rows:
                  - { id: 1, name: EUR }
              - name: invoices
                entity: Invoice
                rows:
                  - { id: 1, number: INV-1, total: 1234567.89, paid: 1000000.00, customer: 1, currency: 1 }
                  - { id: 2, number: INV-2, total: 100.00,     paid: 0.00,       customer: 1, currency: 1 }
                  - { id: 3, number: INV-3, total: 250.50,     paid: 250.50,     customer: 2, currency: 1 }
            """.formatted(LONG_NAME);

    /**
     * The row of the long name, once the tile (or the report page) has rendered it:
     * {@code <sideways overflow of the scrolling container, px>|<long cell: cut or whole>|<its title>|
     * <other cells of the row that are cut or reach past the container>|<cells of the row>}.
     */
    private static final String ROW_STATE = """
            var name = arguments[0];
            var cell = Array.prototype.find.call(document.querySelectorAll('tbody td'), td => td.textContent.trim() === name);
            if (!cell) return 'pending';
            var box = cell.closest('[data-slot="table-container"]') || cell.closest('table').parentElement;
            var edge = box.getBoundingClientRect().right + 1;
            var others = Array.prototype.filter.call(cell.parentElement.cells, td => td !== cell);
            var hidden = others.filter(td => td.scrollWidth > td.clientWidth || td.getBoundingClientRect().right > edge).length;
            return Math.max(0, box.scrollWidth - box.clientWidth) + '|' + (cell.scrollWidth > cell.clientWidth ? 'cut' : 'whole')
                + '|' + (cell.getAttribute('title') || '') + '|' + hidden + '|' + (others.length + 1);
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @BeforeEach
    void generateAndPublish() {
        String path = PROJECT_PATH + "/app.intent";
        if (repository.hasResource(path)) {
            repository.getResource(path)
                      .setContent(INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        }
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
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    @Test
    void a_long_text_is_cut_in_the_tile_and_whole_on_the_report_page() {
        ide.openHomePage();
        WebDriver driver = WebDriverRunner.getWebDriver();
        Dimension original = driver.manage()
                                   .window()
                                   .getSize();
        try {
            driver.manage()
                  .window()
                  .setSize(new Dimension(1440, 900));
            browser.openPath(APP + "#/");
            // The sign-in redirect drops the fragment, so the dashboard is opened again once the session
            // exists.
            browser.openPath(APP + "#/");
            // A lone tile is as wide as the page, so whether the name fits there is the font's business: the
            // wide window asserts everything but the cut.
            assertEquals("0|" + LONG_NAME + "|0|5", rowState().replaceFirst("\\|(cut|whole)\\|", "|"),
                    "wide window: the tile must not scroll sideways, the name's whole text is in its title, "
                            + "and the currency and the three measures are whole and inside the tile");

            driver.manage()
                  .window()
                  .setSize(new Dimension(820, 900));
            Selenide.sleep(2 * POLL_INTERVAL_MILLIS);
            assertEquals("0|cut|" + LONG_NAME + "|0|5", rowState(),
                    "narrow window: the name is cut, the tile still does not scroll and the figures stay whole and in view");

            driver.manage()
                  .window()
                  .setSize(new Dimension(1440, 900));
            browser.openPath(REPORT_PAGE);
            String[] page = rowState().split("\\|", -1);
            assertEquals("whole", page[1], "the report page prints the whole name");
            assertEquals("", page[2], "nothing is cut on the report page, so no title stands in for the text");
        } finally {
            driver.manage()
                  .window()
                  .setSize(original);
        }
    }

    private String rowState() {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value = "";
        do {
            value = Selenide.executeJavaScript(ROW_STATE, LONG_NAME);
            if (value != null && !"pending".equals(value)) {
                return value;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        return value;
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
