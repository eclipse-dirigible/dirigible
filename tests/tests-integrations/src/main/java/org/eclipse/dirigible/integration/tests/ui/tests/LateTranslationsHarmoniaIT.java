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
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;

import io.restassured.http.ContentType;

/**
 * A page whose data arrives before the translations ends up in the chosen language without a reload
 * (issue #9898).
 *
 * <p>
 * The chart of a report kept its measure names, its Yes / No axis and its legend in English,
 * because the page stored their text when the rows arrived; a new task in the bell stayed "New
 * task: ..." until the tasks were read again. The same shape kept the Home crumb of Documents, a
 * booked slot without a title and the reason an option cannot be picked in English.
 *
 * <p>
 * The order of the two answers is decided by the test: the locales request is held until the page
 * shows its data in English, then let go. This needs a real browser, since the texts follow through
 * Alpine's reactivity.
 */
class LateTranslationsHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;
    private static final long POLL_INTERVAL_MILLIS = 100;

    private static final String PROJECT = "latetranslationsit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String GEN = "/services/web/" + PROJECT + "/gen/";
    private static final String APP = GEN + PROJECT + "/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/";
    private static final String BAR_REPORT = GEN + "salesbypaid/reports/SalesByPaid/index.html";
    private static final String PIE_REPORT = GEN + "sharebypaid/reports/ShareByPaid/index.html";

    private static final String LOCALES = "/services/platform/extensions/locales";
    private static final String LANGUAGE_KEY = "codbex.harmonia.language";

    private static final String INTENT_YAML = """
            name: latetranslationsit
            languages: [en, bg]
            entities:
              - name: Sale
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: paid, type: boolean }
                  - { name: net,  type: decimal, precision: 18, scale: 2 }
              - name: InvoiceStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 40 }
              - name: Invoice
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: note,   type: string, length: 100 }
                  - { name: number, type: string, length: 100, number: { series: Late Invoice, stampOn: issue } }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
              - name: Booking
                view: slots
                slots: { start: startsAt, open: "09:00", close: "12:00", step: 60 }
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: startsAt, type: timestamp, required: true }
              - name: Customer
                fields:
                  - { name: id,                 type: integer, primaryKey: true, generated: true }
                  - { name: name,               type: string, length: 60 }
                  - { name: registrationNumber, type: string, length: 20 }
              - name: Contract
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 60 }
                relations:
                  - name: Customer
                    kind: manyToOne
                    to: Customer
                    pickable: { when: [registrationNumber != null], message: Registration number missing }
            processes:
              - name: InvoiceIssue
                trigger: { onCreate: Invoice }
                steps:
                  - { name: issue,          kind: userTask,    args: { assignee: issuer, form: IssueInvoice, next: generateNumber } }
                  - { name: generateNumber, kind: serviceTask, args: { delegate: gen.events.InvoiceNumberStamp, next: markIssued } }
                  - { name: markIssued,     kind: serviceTask, args: { setRelationField: Status, value: 2, next: done } }
                  - { name: done,           kind: end }
            forms:
              - { name: IssueInvoice, forEntity: Invoice, fields: [note], actions: [issue] }
            reports:
              - name: SalesByPaid
                source: Sale
                dimensions: [paid]
                measures: ["sum(net)", "count(*)"]
                chart: bar
              - name: ShareByPaid
                source: Sale
                dimensions: [paid]
                measures: ["sum(net)"]
                chart: pie
            seeds:
              - name: invoice-statuses
                entity: InvoiceStatus
                rows:
                  - { id: 1, name: Draft }
                  - { id: 2, name: Issued }
              - name: sales
                entity: Sale
                rows:
                  - { id: 1, paid: true,  net: 1500 }
                  - { id: 2, paid: true,  net: 750 }
                  - { id: 3, paid: false, net: 750 }
              - name: customers
                entity: Customer
                rows:
                  - { id: 1, name: Incomplete Ltd }
            """;

    private static final String SALES_BY_PAID_BG = """
            { "SalesByPaid-report": { "t": { "SalesByPaid": "Продажби по плащане", "SumNet": "Сума нето", "Count": "Брой" } } }
            """;

    private static final String SHARE_BY_PAID_BG = """
            { "ShareByPaid-report": { "t": { "ShareByPaid": "Дял по плащане", "SumNet": "Сума нето" } } }
            """;

    private static final String MODEL_BG = """
            {
              "latetranslationsit-model": {
                "t": { "LATETRANSLATIONSIT_BOOKING": "Резервация" },
                "checks": { "Contract_Customer_pickable": "Липсва регистрационен номер" },
                "processes": { "InvoiceIssue": "Издаване на фактура", "issue": "Издаване" }
              }
            }
            """;

    /**
     * Everything the chart says, in one line: the texts it draws (axis, legend, figures), then the
     * caption and the headers of the table it carries for a screen reader. Empty until it draws bars or
     * slices.
     */
    private static final String CHART = """
            var chart = document.querySelector('[data-slot=chart]');
            if (!chart || !chart.querySelector('[data-slot=chart-bar], [data-slot=chart-pie]')) return '';
            var texts = [...chart.querySelectorAll('svg text')].map(t => t.firstChild ? t.firstChild.textContent.trim() : '');
            var words = texts.filter(t => /\\p{L}/u.test(t));
            var table = [...chart.querySelectorAll('caption, thead th')].map(t => t.textContent.trim());
            return words.join('|') + ' / ' + table.join('|');
            """;

    /** Records the first text of the chart at every draw from now on, in {@code window.__draws}. */
    private static final String RECORD_DRAWS = """
            window.__draws = [];
            new MutationObserver((changes) => changes.forEach((change) => change.addedNodes.forEach((node) => {
              if (!node.querySelector || !node.querySelector('[data-slot=chart-bar]')) return;
              const words = [...node.querySelectorAll('text')].map((text) => text.firstChild.textContent.trim());
              window.__draws.push(words.find((word) => /\\p{L}/u.test(word)));
            }))).observe(document.querySelector('[data-slot=chart]'), { childList: true });
            """;

    private static final String TOOLTIP = """
            document.querySelector('[data-slot=chart-bar]').dispatchEvent(new PointerEvent('pointerenter'));
            return document.querySelector('[data-slot=chart-tooltip]').textContent;
            """;

    /** The first task in the bell: its title and what it is about. */
    private static final String NOTIFICATION = """
            var title = document.querySelector('[x-h-notification-title][x-text="n.title"]');
            if (!title) return '';
            return title.textContent.trim() + ' / ' + title.parentElement.querySelector('[x-text="n.description"]').textContent.trim();
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @BeforeEach
    void generateAndPublish() {
        write("app.intent", INTENT_YAML);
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
        write("i18n/bg-BG/SalesByPaid.report.json", SALES_BY_PAID_BG);
        write("i18n/bg-BG/ShareByPaid.report.json", SHARE_BY_PAID_BG);
        write("i18n/bg-BG/" + PROJECT + ".model.json", MODEL_BG);
        // The platform registers en-US only; a deployment that speaks Bulgarian registers the locale.
        write("configs/bg-BG.json",
                "{ \"id\": \"bg-BG\", \"label\": \"Български\", \"common\": \"/" + PROJECT + "/i18n/bg-BG/common.json\" }");
        write("i18n/bg-BG/common.json", "{}");
        write("extensions/bg-BG.extension",
                "{ \"extensionPoint\": \"application-locales\", \"module\": \"" + PROJECT + "/configs/bg-BG.json\" }");
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();

        ide.openHomePage();
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
        Selenide.executeJavaScript("localStorage.setItem('" + LANGUAGE_KEY + "', 'bg');");
    }

    @Test
    void a_chart_drawn_before_the_translations_is_redrawn_once_in_the_chosen_language() {
        HeldRequests.hold(LOCALES);

        browser.openPath(BAR_REPORT);
        String english = "Sum Net|Count|No|Yes / Sales By Paid|Category|Sum Net|Count";
        assertEquals(english, poll(CHART, english), "without the translations the chart reads in English");
        Selenide.executeJavaScript(RECORD_DRAWS);
        HeldRequests.release();
        String translated = "Сума нето|Брой|Не|Да / Продажби по плащане|Категория|Сума нето|Брой";
        assertEquals(translated, poll(CHART, translated), "the axis, the legend and the hidden table must follow the translations");
        assertEquals("Сума нето · Не: 750", normalized(Selenide.executeJavaScript(TOOLTIP)),
                "the tooltip must name the measure translated");
        assertEquals(List.of("Сума нето"), draws(), "the translations must redraw the chart once");

        browser.openPath(PIE_REPORT);
        english = "No - 25%|Yes - 75% / Share By Paid|Segment|Value";
        assertEquals(english, poll(CHART, english), "without the translations the slices read in English");
        HeldRequests.release();
        translated = "Не - 25%|Да - 75% / Дял по плащане|Сегмент|Стойност";
        assertEquals(translated, poll(CHART, translated), "a slice named by its share must follow the translations");
    }

    @Test
    void a_chart_whose_translations_came_first_never_reads_in_english() {
        HeldRequests.hold("/SalesByPaidController");

        browser.openPath(BAR_REPORT);
        assertEquals("ready", poll("return window.Alpine && Alpine.store('i18n') && Alpine.store('i18n').ready ? 'ready' : '';", "ready"));
        Selenide.executeJavaScript(RECORD_DRAWS);
        HeldRequests.release();
        String translated = "Сума нето|Брой|Не|Да / Продажби по плащане|Категория|Сума нето|Брой";
        assertEquals(translated, poll(CHART, translated));
        // The chart is measured again when it becomes visible, so the draws are not counted here.
        assertEquals(Set.of("Сума нето"), Set.copyOf(draws()), "with the translations there no draw may read in English");
    }

    @Test
    void a_task_notification_that_came_before_the_translations_follows_them() {
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(Map.of("Note", "first"))
                                                 .when()
                                                 .post(API + "invoice/InvoiceController")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/inbox/tasks?type=groups")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("[0].id", notNullValue()),
                90);
        HeldRequests.hold(LOCALES);

        // The Inbox resolves what the listed task is about, which the bell shows too.
        browser.openPath(APP + "/inbox");
        String english = "New task: Issue / Invoice Issue · first · (draft)";
        assertEquals(english, poll(NOTIFICATION, english), "without the translations the task reads in English");
        // The periodic reading of the inbox would name the task again and hide a text that was kept.
        Selenide.executeJavaScript("clearInterval(Alpine.store('processTasks')._poll);");
        HeldRequests.release();
        String translated = "Нова задача: Издаване / Издаване на фактура · first · (чернова)";
        assertEquals(translated, poll(NOTIFICATION, translated), "the task must follow the translations without being read again");
    }

    @Test
    void the_texts_a_page_keeps_with_its_data_follow_the_translations() {
        String today = LocalDate.now()
                                .atTime(10, 0)
                                .atZone(ZoneId.systemDefault())
                                .toInstant()
                                .toString();
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(Map.of("StartsAt", today))
                                                 .when()
                                                 .post(API + "booking/BookingController")
                                                 .then()
                                                 .statusCode(200));
        HeldRequests.hold(LOCALES);

        assertAll(() -> assertFollows("/documents",
                "var crumb = document.querySelector('[x-data=documentsPage] [x-h-breadcrumb-page]'); return crumb ? crumb.textContent.trim() : '';",
                "Home", "Начало"), () -> assertFollows("/Booking", """
                        var cell = document.querySelector('[data-slot=slot-picker-cell][data-booking]');
                        return cell ? cell.textContent.match(/\\p{L}+ #\\d+/u)[0] : '';
                        """, "Booking #1", "Резервация #1"),
                () -> assertFollows("/Contract/create",
                        "var option = document.querySelector('[role=option][data-description]'); return option ? option.getAttribute('data-description') : '';",
                        "Registration number missing", "Липсва регистрационен номер"));
    }

    private void assertFollows(String route, String script, String english, String translated) {
        browser.openPath(APP + route);
        // Only the fragment may have changed, which keeps the document and its translations.
        Selenide.refresh();
        assertEquals(english, poll(script, english), route + " without the translations");
        HeldRequests.release();
        assertEquals(translated, poll(script, translated), route + " once they are there");
    }

    /**
     * The draws recorded, after the browser has painted twice, so a redraw still queued is there too.
     */
    private static List<String> draws() {
        Selenide.executeAsyncJavaScript(
                "var done = arguments[arguments.length - 1]; requestAnimationFrame(() => requestAnimationFrame(() => done()));");
        return Selenide.executeJavaScript("return window.__draws;");
    }

    private static String normalized(String text) {
        return text.replace('\u00A0', ' ');
    }

    private static String poll(String script, String expected) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value;
        do {
            value = Selenide.executeJavaScript(script);
            if (expected.equals(value)) {
                return value;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        return value;
    }

    private void write(String file, String content) {
        String path = PROJECT_PATH + "/" + file;
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (repository.hasResource(path)) {
            repository.getResource(path)
                      .setContent(bytes);
        } else {
            repository.createResource(path, bytes);
        }
    }

    @AfterEach
    void cleanup() {
        HeldRequests.stopHolding();
        Selenide.executeJavaScript("localStorage.removeItem('" + LANGUAGE_KEY + "');");
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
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
