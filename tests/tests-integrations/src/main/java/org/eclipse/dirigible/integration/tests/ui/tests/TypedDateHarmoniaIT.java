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

import static com.codeborne.selenide.Condition.visible;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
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
import org.openqa.selenium.Keys;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;
import com.codeborne.selenide.SelenideElement;

import io.restassured.http.ContentType;

/**
 * #9565: a dotted date typed into a date picker is read day first under every instance Date
 * pattern, on every surface a generated application enters a date in.
 *
 * <p>
 * The reading itself is pinned by {@code HarmoniaDateFormatIT}. What needs a browser is that it
 * runs before the Harmonia picker reads the text, on every picker of the page, and that the picker
 * takes what it is handed and refuses what was left as typed.
 */
class TypedDateHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "typeddateit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/typeddate/index.html#";
    private static final String REPORT = "/services/web/" + PROJECT + "/gen/visitsbyplace/reports/VisitsByPlace/index.html";
    private static final String API = "/services/java/" + PROJECT + "/gen/typeddate/api";

    private static final String INTENT_YAML = """
            name: typeddate
            entities:
              - name: Visit
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: place,     type: string }
                  - { name: visitedOn, type: date }
                  - { name: loggedAt,  type: timestamp }
              - name: Invoice
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: issuedOn, type: date }
              - name: InvoiceItem
                fields:
                  - { name: id,          type: integer, primaryKey: true, generated: true }
                  - { name: deliveredOn, type: date }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
            reports:
              - name: VisitsByPlace
                source: Visit
                dimensions: [place]
                measures: ["count(*)"]
                period: { target: visitedOn, default: last30Days, presets: [last30Days] }
            """;

    /**
     * What a picker holds: the text of its input | the date in its model | whether it refused the text.
     */
    private static final String PICKED = """
            var input = arguments[0];
            var popup = input.parentElement.querySelector('[x-h-date-picker-popup], [x-h-datetime-picker-popup]');
            return input.value + '|' + (popup._x_model.get() || '') + '|' + (input.validity.valid ? 'valid' : 'refused');
            """;

    /** Adds a picker as a page generated before #7083 has it: without a configuration. */
    private static final String ADD_UNCONFIGURED_PICKER =
            """
                    var field = document.createElement('div');
                    field.setAttribute('x-data', "{ day: '' }");
                    field.innerHTML = '<div x-h-date-picker><input type="text" id="unconfigured" /><button x-h-date-picker-trigger aria-label="Day"></button>'
                        + '<div x-h-date-picker-popup x-model="day"></div></div>';
                    document.getElementById('f_VisitedOn').closest('[x-h-field]').after(field);
                    """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @BeforeEach
    void openApplication() {
        generateAndPublish();
        ide.openHomePage();
    }

    @Test
    void a_form_reads_a_dotted_date_day_first_under_every_pattern() {
        openForm(null);
        assertTyped("#f_VisitedOn", "06.09.2026", "2026-09-06|2026-09-06|valid");
        // The day the field already holds, typed the dotted way, is spelled in the pattern too.
        assertTyped("#f_VisitedOn", "6.9.2026", "2026-09-06|2026-09-06|valid");
        assertRefused("31.02.2026");
        assertRefused("6/9/2026");

        openForm("dd.MM.yyyy");
        assertTyped("#f_VisitedOn", "06.09.2026", "06.09.2026|2026-09-06|valid");
        assertRefused("31.02.2026");
        assertRefused("6/9/2026");

        openForm("MM/dd/yyyy");
        assertTyped("#f_VisitedOn", "06.09.2026", "09/06/2026|2026-09-06|valid");
        assertTyped("#f_VisitedOn", "09/07/2026", "09/07/2026|2026-09-07|valid");
        assertRefused("31.02.2026");

        // A pattern no picker can be configured from leaves it the page language's own format.
        openForm("MMMM d, yyyy");
        assertTyped("#f_VisitedOn", "06.09.2026", "9/6/2026|2026-09-06|valid");
        assertRefused("31.02.2026");
    }

    @Test
    void a_dotted_date_is_saved_as_the_day_it_names() {
        openForm(null);
        assertTyped("#f_VisitedOn", "06.09.2026", "2026-09-06|2026-09-06|valid");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_VisitedOn')).save();");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/visit/VisitController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("VisitedOn", equalTo(List.of("2026-09-06"))));
    }

    /** A date-time picker is display-only: a dotted date can not be typed into it at all. */
    @Test
    void a_date_time_input_takes_no_typed_text() {
        openForm(null);
        assertTyped("#f_LoggedAt", "06.09.2026", "||valid");
    }

    /**
     * The shell runtime also serves pages generated before the pickers took a configuration. Such a
     * picker reads the page language's order, so the pattern's 06/09/2026 would be 9 June to it.
     */
    @Test
    void a_picker_generated_without_a_configuration_reads_the_same_day() {
        openForm("dd/MM/yyyy");
        Selenide.executeJavaScript(ADD_UNCONFIGURED_PICKER);
        assertTyped("#unconfigured", "06.09.2026", "9/6/2026|2026-09-06|valid");
    }

    @Test
    void the_line_dialog_reads_a_dotted_date_day_first() {
        AtomicReference<Integer> invoice = new AtomicReference<>();
        restAssuredExecutor.execute(() -> invoice.set(given().contentType(ContentType.JSON)
                                                             .body(Map.of("IssuedOn", "2026-09-01"))
                                                             .when()
                                                             .post(API + "/invoice/InvoiceController")
                                                             .then()
                                                             .statusCode(200)
                                                             .extract()
                                                             .path("Id")));
        browser.openPath(APP + "/Invoice/" + invoice.get() + "/edit");
        Selenide.$("#f_IssuedOn")
                .shouldBe(visible);
        Selenide.$("[\\@click='openRowDialog(null)']")
                .shouldBe(visible)
                .click();
        String deliveredOn = "[x-h-date-picker-popup][x-model='draft[col.name]']";
        assertTyped(Selenide.$(deliveredOn)
                            .parent()
                            .$("input"),
                "06.09.2026", "2026-09-06|2026-09-06|valid");
    }

    @Test
    void a_list_filter_and_a_report_filter_read_a_dotted_date_day_first() {
        browser.openPath(APP + "/Visit");
        String page = "Alpine.$data(document.querySelector('[x-data=\"VisitManageListPage\"]'))";
        Selenide.$("[x-data='VisitManageListPage']")
                .shouldBe(visible);
        // Two steps, as in DateRangeFilterHarmoniaIT: opening the menu resets it to its column list.
        Selenide.executeJavaScript(page + ".filterOpen = true;");
        Selenide.sleep(POLL_INTERVAL_MILLIS);
        Selenide.executeJavaScript(page + ".openFilterEditor('VisitedOn');");
        for (String end : List.of("from", "to")) {
            assertTyped(Selenide.$("[x-h-date-picker-popup][x-model='filterDraft." + end + "']")
                                .parent()
                                .$("input"),
                    "06.09.2026", "2026-09-06|2026-09-06|valid");
        }

        browser.openPath(REPORT);
        assertTyped("#report-param-0", "06.09.2026", "2026-09-06|2026-09-06|valid");
    }

    /** Opens a new visit's form under the user's Date pattern, null being the default one. */
    private void openForm(String datePattern) {
        browser.openPath(APP + "/Visit/create");
        Selenide.executeJavaScript(datePattern == null ? "localStorage.removeItem('codbex.harmonia.format.date');"
                : "localStorage.setItem('codbex.harmonia.format.date', '" + datePattern + "');");
        // The pattern is read when the page renders its pickers; the form must be clean to be left.
        Selenide.refresh();
        Selenide.$("#f_VisitedOn")
                .shouldBe(visible);
    }

    private void assertRefused(String text) {
        // Emptied as a user does it: a refused text leaves the day the field held before in the model.
        assertTyped("#f_VisitedOn", Keys.DELETE.toString(), "||valid");
        assertTyped("#f_VisitedOn", text, text + "||refused");
    }

    private void assertTyped(String input, String text, String expected) {
        assertTyped(Selenide.$(input), text, expected);
    }

    /**
     * Types the text over what the picker's input shows, leaves the field and asserts what it holds.
     */
    private void assertTyped(SelenideElement input, String text, String expected) {
        input.shouldBe(visible)
             .sendKeys(Keys.END);
        input.sendKeys(Keys.chord(Keys.SHIFT, Keys.HOME), text, Keys.TAB);
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value;
        do {
            value = Selenide.executeJavaScript(PICKED, input);
            if (expected.equals(value)) {
                break;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        assertEquals(expected, value, "typed [" + text + "]");
    }

    private void generateAndPublish() {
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
