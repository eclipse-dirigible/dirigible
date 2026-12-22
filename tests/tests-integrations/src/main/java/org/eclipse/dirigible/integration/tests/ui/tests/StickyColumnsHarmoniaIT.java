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
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Dimension;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WrapsDriver;
import org.openqa.selenium.chromium.HasCdp;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;
import com.codeborne.selenide.WebDriverRunner;

/**
 * A generated table keeps its row's identity and its row's actions on screen when its columns
 * scroll sideways.
 *
 * <p>
 * #8372: the row-actions column is pinned with Harmonia's {@code data-sticky="end"}. On a 1280 px
 * window a list of eight long text columns, a composition panel and a {@code related:} register of
 * 500 character values all scroll sideways; at either end of that scroll the row's actions button
 * lies inside the table container's visible rect and is the element on top at its centre (not a
 * scrolled cell), and a real click on the list's and the panel's "..." opens that row's menu.
 *
 * <p>
 * #8660: the first column - the record's number or name - is pinned with
 * {@code data-sticky="start"} on the same tables and on the report table. Scrolled to the end, its
 * header and its cell sit at the container's start edge and are the elements on top across their
 * whole width (no scrolled cell and no column's resize grip over them), with an opaque background
 * in the light and the dark theme.
 *
 * <p>
 * #8676: on a phone (390 px) the first column is not pinned, since pinned at its own width it took
 * most of a list and the whole of a panel, register or report table; the cells left pinned leave at
 * least half of each table to the scrolling columns, and every one of those can be scrolled into
 * view. The pinned cells say so themselves with Harmonia's {@code data-sticky-from}, which unpins
 * them while their table's container is narrower than the size it names.
 */
class StickyColumnsHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "stickyactionsit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/freight/index.html#";
    private static final String REPORT_PAGE = "/services/web/" + PROJECT + "/gen/shipmentsbyroute/reports/ShipmentsByRoute/index.html";
    private static final String CUSTOMER_REPORT_PAGE =
            "/services/web/" + PROJECT + "/gen/shipmentsbycustomer/reports/ShipmentsByCustomer/index.html";
    private static final String API = "/services/java/" + PROJECT + "/gen/freight/api";

    private static final String LIST_MENU = "[x-data=\"ShipmentManageListPage\"] td[data-row-actions] button[aria-label=\"Row actions\"]";
    private static final String PANEL_MENU = "[x-data^=\"detailPanel\"] td[data-row-actions] button[aria-label=\"Row actions\"]";
    private static final String REGISTER_OPEN = "[x-data^=\"relatedPanel\"] td[data-row-actions] button[aria-label=\"Open\"]";

    private static final String AT_START = "inside=true;onTop=true;scrolled=false";
    private static final String AT_END = "inside=true;onTop=true;scrolled=true";

    private static final String LIST = "[x-data=\"ShipmentManageListPage\"]";
    private static final String PANEL = "[x-data^=\"detailPanel\"]";
    private static final String REGISTER = "[x-data^=\"relatedPanel\"]";
    private static final String REPORT = "body";

    private static final String FIRST_COLUMN_PINNED = "scrolled=true;head=pinned;cell=pinned";

    /** A phone's viewport, in CSS px. */
    private static final int PHONE_WIDTH = 390;

    private static final int PHONE_HEIGHT = 844;

    private static final String INTENT_YAML = """
            name: freight
            entities:
              - name: Shipment
                list: [number, customer, carrier, origin, destination, route, reference, notes]
                fields:
                  - { name: id,          type: integer, primaryKey: true, generated: true }
                  - { name: number,      type: string }
                  - { name: customer,    type: string }
                  - { name: carrier,     type: string }
                  - { name: origin,      type: string }
                  - { name: destination, type: string }
                  - { name: route,       type: string }
                  - { name: reference,   type: string }
                  - { name: notes,       type: string }
                relations:
                  - { name: parcels, kind: oneToMany, to: Parcel }
                related:
                  - entity: Ticket
              - name: Parcel
                list: [description, handling, remarks]
                fields:
                  - { name: id,          type: integer, primaryKey: true, generated: true }
                  - { name: description, type: string, length: 1000 }
                  - { name: handling,    type: string, length: 1000 }
                  - { name: remarks,     type: string, length: 1000 }
                relations:
                  - { name: Shipment, kind: manyToOne, to: Shipment, composition: true }
              - name: Ticket
                list: [subject, details, resolution]
                fields:
                  - { name: id,         type: integer, primaryKey: true, generated: true }
                  - { name: subject,    type: string, length: 1000 }
                  - { name: details,    type: string, length: 1000 }
                  - { name: resolution, type: string, length: 1000 }
                relations:
                  - { name: shipment, kind: manyToOne, to: Shipment }
            reports:
              - name: ShipmentsByRoute
                source: Shipment
                dimensions: [number, customer, carrier, origin, destination, route, reference, notes]
                measures: ["count(*)"]
              - name: ShipmentsByCustomer
                source: Shipment
                dimensions: [customer, carrier, origin, destination]
                measures: ["count(*)"]
            """;

    /**
     * The first visible button matching {@code arguments[0]}, its table container scrolled to
     * {@code arguments[1]} ({@code start} or {@code end}):
     * {@code inside=<within the container's visible rect>;onTop=<the element at its centre is the
     * button>;scrolled=<scrollLeft > 0>}.
     */
    private static final String ACTIONS_AT =
            """
                    var button = Array.from(document.querySelectorAll(arguments[0])).find(b => b.checkVisibility());
                    if (!button) return 'no-button:' + document.querySelectorAll(arguments[0]).length + ' found;' + document.querySelectorAll('td[data-row-actions]').length + ' cells;' + location.hash + ';' + Array.from(document.querySelectorAll('td[data-row-actions]')).map(td => (td.closest('[x-data]').getAttribute('x-data') || '').slice(0, 20) + '=' + td.innerHTML.replace(/\\s+/g, ' ').slice(0, 300)).join(' | ');
                    var container = button.closest('[data-slot="table-container"]');
                    if (!container) return 'no-container';
                    if (container.scrollWidth <= container.clientWidth + 1) return 'no-overflow:' + container.scrollWidth + '/' + container.clientWidth;
                    button.scrollIntoView({ block: 'center', inline: 'nearest' });
                    container.scrollLeft = arguments[1] === 'end' ? container.scrollWidth : 0;
                    var c = container.getBoundingClientRect();
                    var b = button.getBoundingClientRect();
                    var inside = b.width > 0 && b.left >= Math.max(c.left, 0) - 0.5 && b.right <= Math.min(c.right, window.innerWidth) + 0.5;
                    var hit = document.elementFromPoint(b.left + b.width / 2, b.top + b.height / 2);
                    var onTop = !!hit && (hit === button || button.contains(hit));
                    return 'inside=' + inside + ';onTop=' + onTop + ';scrolled=' + (container.scrollLeft > 0);
                    """;

    /**
     * For the open row menu under {@code arguments[0]}: how many of its items are the element hit 5 px
     * from their end, out of how many - {@code <on top>/<items>}. The menu's end lies over the pinned
     * column of the rows below, whose cells must not cover it.
     */
    private static final String MENU_ITEMS_ON_TOP =
            """
                    var menu = Array.from(document.querySelectorAll(arguments[0] + ' td[data-row-actions] [x-h-menu]')).find(m => m.checkVisibility());
                    if (!menu) return 'no-menu';
                    var items = Array.from(menu.querySelectorAll('[data-slot="menu-item"]')).filter(i => i.checkVisibility());
                    var onTop = items.filter(i => {
                        var b = i.getBoundingClientRect();
                        var hit = document.elementFromPoint(b.right - 5, b.top + b.height / 2);
                        return !!hit && (hit === i || i.contains(hit));
                    });
                    return onTop.length + '/' + items.length;
                    """;

    /**
     * The first table under {@code arguments[0]} that shows a {@code data-sticky="start"} cell, its
     * container scrolled to the end: {@code scrolled=<scrollLeft > 0>;head=<state>;cell=<state>}, a
     * state being {@code pinned} when the first column's header / first cell starts at the container's
     * start edge and is the element hit across its whole width (bar its own resize grip at the end), or
     * what is wrong with it. A background that is not opaque would let the scrolled values show
     * through, so it is reported too.
     */
    private static final String FIRST_COLUMN_AT_END =
            """
                    var cell = Array.from(document.querySelectorAll(arguments[0] + ' td[data-sticky="start"]')).find(c => c.checkVisibility());
                    if (!cell) return 'no-pinned-cell:' + document.querySelectorAll(arguments[0] + ' td[data-sticky]').length + ' sticky cells';
                    var head = cell.closest('table').querySelector('thead th[data-sticky="start"]');
                    if (!head) return 'no-pinned-head';
                    var container = cell.closest('[data-slot="table-container"]');
                    if (!container) return 'no-container';
                    if (container.scrollWidth <= container.clientWidth + 1) return 'no-overflow:' + container.scrollWidth + '/' + container.clientWidth;
                    function state(el) {
                      el.scrollIntoView({ block: 'center', inline: 'nearest' });
                      container.scrollLeft = container.scrollWidth;
                      var c = container.getBoundingClientRect();
                      var r = el.getBoundingClientRect();
                      if (Math.abs(r.left - (c.left + container.clientLeft)) > 1) return 'left=' + Math.round(r.left - c.left);
                      var bg = getComputedStyle(el).backgroundColor;
                      var probe = document.createElement('canvas').getContext('2d');
                      probe.fillStyle = bg;
                      probe.fillRect(0, 0, 1, 1);
                      if (probe.getImageData(0, 0, 1, 1).data[3] !== 255) return 'background=' + bg;
                      var y = r.top + r.height / 2;
                      for (var x = r.left + 1; x < r.right - 8; x += 2) {
                        var hit = document.elementFromPoint(x, y);
                        if (!hit || !(hit === el || el.contains(hit))) return 'covered@' + Math.round(x - r.left) + ':' + (hit ? hit.tagName + '.' + (hit.getAttribute('data-col-grip') !== null ? 'grip' : hit.className) : 'null');
                      }
                      return 'pinned';
                    }
                    var h = state(head);
                    var d = state(cell);
                    return 'scrolled=' + (container.scrollLeft > 0) + ';head=' + h + ';cell=' + d;
                    """;

    /**
     * The first table under {@code arguments[0]} that has a {@code data-sticky="start"} cell, on a
     * phone: {@code ok} when the cells pinned in its first body row leave at least half of the
     * container to the scrolling columns and every other cell of that row is the element hit at its
     * centre at some scroll position; otherwise what is wrong.
     */
    private static final String ROOM_TO_SCROLL =
            """
                    var first = Array.from(document.querySelectorAll(arguments[0] + ' td[data-sticky="start"]')).find(c => c.checkVisibility());
                    if (!first) return 'no-first-cell:' + window.innerWidth + 'px';
                    var container = first.closest('[data-slot="table-container"]');
                    if (!container) return 'no-container';
                    if (container.scrollWidth <= container.clientWidth + 1) return 'no-overflow:' + container.scrollWidth + '/' + container.clientWidth;
                    first.scrollIntoView({ block: 'center', inline: 'nearest' });
                    var cells = Array.from(first.closest('tr').cells).filter(c => c.checkVisibility());
                    var pinned = cells.filter(c => getComputedStyle(c).position === 'sticky');
                    var scrolling = cells.filter(c => pinned.indexOf(c) < 0);
                    var free = container.clientWidth - pinned.reduce((sum, c) => sum + c.getBoundingClientRect().width, 0);
                    var reached = new Set();
                    for (var s = 0; s <= container.scrollWidth; s += 8) {
                      container.scrollLeft = s;
                      scrolling.forEach(c => {
                        var r = c.getBoundingClientRect();
                        var hit = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2);
                        if (hit && (hit === c || c.contains(hit))) reached.add(c);
                      });
                    }
                    container.scrollLeft = 0;
                    if (reached.size === scrolling.length && free * 2 >= container.clientWidth) return 'ok';
                    return 'window=' + window.innerWidth + ';container=' + container.clientWidth + ';pinned=' + pinned.length
                        + ';first=' + Math.round(first.getBoundingClientRect().width) + ';free=' + Math.round(free)
                        + ';reached=' + reached.size + '/' + scrolling.length;
                    """;

    /** The number of open row menus under {@code arguments[0]}. */
    private static final String OPEN_MENUS = """
            return String(Array.from(document.querySelectorAll(arguments[0] + ' td[data-row-actions] [x-h-menu]'))
                               .filter(m => m.checkVisibility()).length);
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void a_list_row_menu_is_on_screen_at_either_scroll_end() {
        generateAndPublish();
        create("/shipment/ShipmentController", shipment("SH-1"));
        create("/shipment/ShipmentController", shipment("SH-2"));
        create("/shipment/ShipmentController", shipment("SH-3"));
        openNarrow(APP + "/Shipment");

        assertEquals(AT_START, actionsAt(LIST_MENU, "start"), "at the start of the scroll the list row's \"...\" must be on screen");
        assertEquals(AT_END, actionsAt(LIST_MENU, "end"), "at the end of the scroll the list row's \"...\" must be on screen");
        Selenide.executeJavaScript("Harmonia.setColorScheme('light')");
        assertEquals(FIRST_COLUMN_PINNED, firstColumnAtEnd(LIST), "scrolled to the end, the list's first column must stay in view");
        Selenide.executeJavaScript("Harmonia.setColorScheme('dark')");
        assertEquals(FIRST_COLUMN_PINNED, firstColumnAtEnd(LIST), "in the dark theme the list's first column must stay in view too");
        Selenide.executeJavaScript("Harmonia.setColorScheme('auto')");
        firstVisible(LIST_MENU).click();
        assertEquals("1", poll(OPEN_MENUS, "1", "[x-data=\"ShipmentManageListPage\"]"),
                "a click on the pinned \"...\" must open the row's menu");
        String onTop = Selenide.executeJavaScript(MENU_ITEMS_ON_TOP, "[x-data=\"ShipmentManageListPage\"]");
        String[] counts = onTop.split("/");
        assertTrue(counts.length == 2 && counts[0].equals(counts[1]) && !"0".equals(counts[1]),
                "every item of the open row menu must be on top of the pinned cells below it - " + onTop);
    }

    @Test
    void a_panel_rows_actions_are_on_screen() {
        generateAndPublish();
        int shipment = create("/shipment/ShipmentController", shipment("SH-3"));
        create("/shipment/ParcelController", "{\"Shipment\":" + shipment + ",\"Description\":\"" + text("Pallet", 500)
                + "\",\"Handling\":\"" + text("Keep dry", 500) + "\",\"Remarks\":\"" + text("Fragile", 500) + "\"}");
        create("/ticket/TicketController", "{\"Shipment\":" + shipment + ",\"Subject\":\"" + text("Late pickup", 500) + "\",\"Details\":\""
                + text("Driver delayed", 500) + "\",\"Resolution\":\"" + text("Rebooked", 500) + "\"}");
        openNarrow(APP + "/Shipment/" + shipment + "/edit");

        assertEquals(AT_START, actionsAt(PANEL_MENU, "start"),
                "at the start of the scroll the composition row's \"...\" must be on screen");
        assertEquals(AT_END, actionsAt(PANEL_MENU, "end"), "at the end of the scroll the composition row's \"...\" must be on screen");
        assertEquals(FIRST_COLUMN_PINNED, firstColumnAtEnd(PANEL),
                "scrolled to the end, the composition panel's first column must stay in view");
        firstVisible(PANEL_MENU).click();
        assertEquals("1", poll(OPEN_MENUS, "1", "[x-data^=\"detailPanel\"]"),
                "a click on the pinned \"...\" must open the panel row's menu");
        Selenide.executeJavaScript("document.body.click();");

        assertEquals(AT_START, actionsAt(REGISTER_OPEN, "start"), "at the start of the scroll the register row's Open must be on screen");
        assertEquals(AT_END, actionsAt(REGISTER_OPEN, "end"), "at the end of the scroll the register row's Open must be on screen");
        assertEquals(FIRST_COLUMN_PINNED, firstColumnAtEnd(REGISTER), "scrolled to the end, the register's first column must stay in view");
    }

    @Test
    void a_report_tables_first_column_stays_in_view() {
        generateAndPublish();
        create("/shipment/ShipmentController", shipment("SH-1"));
        create("/shipment/ShipmentController", shipment("SH-2"));
        openNarrow(REPORT_PAGE);

        assertEquals(FIRST_COLUMN_PINNED, firstColumnAtEnd(REPORT), "scrolled to the end, the report's first column must stay in view");
    }

    @Test
    void on_a_phone_the_first_column_leaves_room_to_scroll() {
        generateAndPublish();
        create("/shipment/ShipmentController", shipment("SH-1"));
        int shipment = create("/shipment/ShipmentController", shipment("SH-2"));
        create("/shipment/ParcelController", "{\"Shipment\":" + shipment + ",\"Description\":\"" + text("Pallet", 500)
                + "\",\"Handling\":\"" + text("Keep dry", 500) + "\",\"Remarks\":\"" + text("Fragile", 500) + "\"}");
        create("/ticket/TicketController", "{\"Shipment\":" + shipment + ",\"Subject\":\"" + text("Late pickup", 500) + "\",\"Details\":\""
                + text("Driver delayed", 500) + "\",\"Resolution\":\"" + text("Rebooked", 500) + "\"}");

        ide.openHomePage();
        emulateViewport(PHONE_WIDTH, PHONE_HEIGHT);
        browser.openPath(APP + "/Shipment");
        String list = roomToScroll(LIST);
        browser.openPath(APP + "/Shipment/" + shipment + "/edit");
        String panel = roomToScroll(PANEL);
        String register = roomToScroll(REGISTER);
        browser.openPath(CUSTOMER_REPORT_PAGE);
        String report = roomToScroll(REPORT);

        assertAll(() -> assertEquals("ok", list, "on a phone the list's first column must leave room to scroll the others"),
                () -> assertEquals("ok", panel, "on a phone the composition panel's first column must leave room to scroll the others"),
                () -> assertEquals("ok", register, "on a phone the register's first column must leave room to scroll the others"),
                () -> assertEquals("ok", report, "on a phone the report's first column must leave room to scroll the others"));
    }

    /** Signs in, narrows the window to 1280 px and opens the page. */
    private void openNarrow(String path) {
        ide.openHomePage();
        WebDriverRunner.getWebDriver()
                       .manage()
                       .window()
                       .setSize(new Dimension(1280, 900));
        browser.openPath(path);
    }

    /**
     * CDP's viewport override for the browser's tab - a desktop Chrome window does not narrow below 500
     * px; {@code 0 x 0} restores the window's own.
     */
    private static void emulateViewport(int width, int height) {
        WebDriver driver = WebDriverRunner.getWebDriver();
        while (driver instanceof WrapsDriver wrapper) {
            driver = wrapper.getWrappedDriver();
        }
        if (width == 0) {
            ((HasCdp) driver).executeCdpCommand("Emulation.clearDeviceMetricsOverride", Map.of());
        } else {
            ((HasCdp) driver).executeCdpCommand("Emulation.setDeviceMetricsOverride",
                    Map.of("width", width, "height", height, "deviceScaleFactor", 1, "mobile", false));
        }
    }

    private static String roomToScroll(String root) {
        return poll(ROOM_TO_SCROLL, "ok", root);
    }

    private static String firstColumnAtEnd(String root) {
        return poll(FIRST_COLUMN_AT_END, FIRST_COLUMN_PINNED, root);
    }

    private String actionsAt(String selector, String end) {
        return poll(ACTIONS_AT, end.equals("end") ? AT_END : AT_START, selector, end);
    }

    private static com.codeborne.selenide.SelenideElement firstVisible(String selector) {
        return Selenide.$$(selector)
                       .filter(com.codeborne.selenide.Condition.visible)
                       .first();
    }

    private static String shipment(String number) {
        return "{\"Number\":\"" + number + "\",\"Customer\":\"" + text("Northwind Traders", 60) + "\",\"Carrier\":\""
                + text("Contoso Freight", 60) + "\",\"Origin\":\"" + text("Rotterdam", 60) + "\",\"Destination\":\"" + text("Hamburg", 60)
                + "\",\"Route\":\"" + text("North Sea", 60) + "\",\"Reference\":\"" + text("PO", 60) + "\",\"Notes\":\""
                + text("Deliver to the side entrance", 60) + "\"}";
    }

    /**
     * A value of exactly {@code length} characters that starts with {@code prefix}, its tail one
     * unbreakable word: a panel's text cell wraps up to {@code max-width: 28rem}, so a value made of
     * short words would only wrap, and the panel would not scroll at all.
     */
    private static String text(String prefix, int length) {
        StringBuilder value = new StringBuilder(prefix);
        while (value.length() < length) {
            value.append("_lorem");
        }
        return value.substring(0, length);
    }

    /** POSTs a record to a generated controller - retried until the published controller answers. */
    private int create(String controller, String body) {
        AtomicReference<Integer> id = new AtomicReference<>();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(API + controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                30);
        return id.get();
    }

    private static String poll(String script, String expected, Object... args) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value = "";
        do {
            value = Selenide.executeJavaScript(script, args);
            if (expected.equals(value)) {
                return value;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        return value;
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
        emulateViewport(0, 0);
        WebDriverRunner.getWebDriver()
                       .manage()
                       .window()
                       .setSize(new Dimension(1920, 1080));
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
