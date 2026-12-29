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
import static java.util.Map.entry;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.ICollection;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Every text a person reads on the platform's screens went through a catalog (#9158).
 *
 * <p>
 * The screens are opened in a pseudo-locale ({@link PseudoLocale}) whose every translation is
 * visibly not English, so a run of plain Latin letters left on them - a visible text, an accessible
 * name, a title, a placeholder, an alternative text - is English that did not go through a catalog,
 * wherever it came from: a page, a shell's script, a generated application's template, the server.
 * What legitimately stays in Latin letters is listed below, each with its reason: the data the test
 * and the instance bring, and the terms kept by decision.
 *
 * <p>
 * The regex guards ({@code HarmoniaTemplateLiteralsIT}, {@code RefusalSourcesTest},
 * {@code I18nKeyCoverageIT}) remain for what no screen here shows.
 */
@Tag("smoke")
class PseudoLocaleHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long SETTLE_TIMEOUT_MILLIS = 30_000;
    private static final long POLL_INTERVAL_MILLIS = 500;

    private static final String PROJECT = "pseudo-locale-it";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/pseudo/index.html#";
    /** An intent report is generated in a folder of its own, named after it. */
    private static final String REPORT = "/services/web/" + PROJECT + "/gen/invoicesbynumber/reports/InvoicesByNumber/index.html";
    private static final String HOME = "/services/web/home/index.html";
    private static final String NUMBER = "INV-0001";

    /** The entity-model chart report the test adds to the generated model (the intent has none). */
    private static final String CHART = "InvoiceChart";

    /**
     * One flat entity and its intent report, and a calendar whose one event - today, so the month on
     * screen shows it - has no title.
     */
    private static final String INTENT_YAML = """
            name: pseudo
            entities:
              - name: Invoice
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, required: true, unique: true, length: 20 }
                  - { name: amount, type: decimal, precision: 12, scale: 2 }
              - name: Holiday
                view: calendar
                calendar: { start: day, title: name }
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
                  - { name: day,  type: date, required: true }
            reports:
              - name: InvoicesByNumber
                source: Invoice
                dimensions: [number]
                measures: ["count(*)"]
            seeds:
              - name: invoices
                entity: Invoice
                rows:
                  - { id: 1, number: %s, amount: 10 }
              - name: holidays
                entity: Holiday
                rows:
                  - { id: 1, day: "%s" }
            """.formatted(NUMBER, LocalDate.now());

    /** A run of plain Latin letters: English, once a pseudo translation has accented every letter. */
    private static final Pattern LATIN_RUN = Pattern.compile("[A-Za-z]{2,}");

    /**
     * Values that may appear inside any text, each with its reason: the data the test and the instance
     * bring, and the terms kept by decision.
     */
    private static final Map<Pattern, String> DATA = Map.ofEntries( //
            entry(Pattern.compile("\\bdefault-tenant\\b"), "the tenant's name"), //
            entry(Pattern.compile("\\badmin\\b"), "the signed-in user's name"), //
            entry(Pattern.compile("\\b" + NUMBER + "\\b"), "the fixture's invoice number"), //
            entry(Pattern.compile("\\bPseudo\\b"), "the fixture application's name, as its intent writes it"), //
            entry(Pattern.compile("\\b(DefaultDB|SystemDB)\\b"), "the data sources' names"), //
            entry(Pattern.compile("\\b(PUBLIC|INFORMATION_SCHEMA)\\b"), "the database schemas' names"), //
            entry(Pattern.compile("\\b(Eclipse )?Dirigible\\b"), "the product's name"), //
            entry(Pattern.compile("\\b\\d+\\.\\d+\\.\\d+(-SNAPSHOT)?\\b"), "the product's version"), //
            entry(Pattern.compile("\\b(MB|ms)\\b"), "a unit's symbol"), //
            entry(Pattern.compile("Qps \\(Ploc\\)"), "the pseudo-locale's own name, which Intl does not know"));

    /**
     * Places whose whole text is data or a term kept by decision, each with its reason: the page, the
     * element and its {@code x-text} binding, as a finding names them.
     */
    private static final Map<Pattern, String> PLACES = Map.ofEntries( //
            entry(Pattern.compile("#monitoring-build>span\\{\\$store\\.version\\.summary}"), "the build the server reports"), //
            entry(Pattern.compile("database/index\\.html#/explorer\\s.*\\{schema\\.name}$"),
                    "the database's schemas, whatever the database names them (PostgreSQL: information_schema, pg_catalog, public)"), //
            entry(Pattern.compile("#/settings/tenant-configuration\\s.*input @placeholder$"),
                    "a key's platform value, or the key's name when it has none"), //
            entry(Pattern.compile("#/settings/region-language\\s.*input @placeholder$"), "a date or time format pattern"), //
            entry(Pattern.compile("monitoring/index\\.html#/system\\s.*tbody>tr>td"),
                    "the JVM's threads, memory pools and collectors - runtime data"), //
            entry(Pattern.compile("monitoring/index\\.html#/system\\s.*\\{(engine|item\\.name|group\\.title)}$"),
                    "the server's engines and metrics, English by decision (translations tracker, point 14)"), //
            entry(Pattern.compile(
                    "monitoring/index\\.html#/system\\s.*\\{((orDash\\()?version\\.|state\\.metrics\\.runtime\\.|branding\\.name)"),
                    "the build (its commit included, where the build has one) and the runtime the server reports"), //
            entry(Pattern.compile("monitoring/index\\.html#/logs\\s.*\\{(level|record\\.level|record\\.message)}$"),
                    "a log level's name and the log records - the log as written"), //
            entry(Pattern.compile(
                    "monitoring/index\\.html#/messaging\\s.*\\{((topic|queue)\\.name|state\\.summary \\? state\\.summary\\.brokerName : '')}$"),
                    "the broker's name and destinations"), //
            entry(Pattern.compile("index\\.html#/Holiday\\s+div>div>(div|h2#[\\w-]+)( @aria-label)?$"),
                    "the calendar grid's month, day names and days, which Intl writes in the page's language (Bulgarian in bg)"
                            + " and, not knowing the pseudo-locale, in English"));

    /**
     * Whether the page, and each same-origin frame shown in it, has started Alpine and loaded its
     * catalogs. A hidden frame - the Documents page's preview while no file is chosen - is not read.
     */
    private static final String SETTLED =
            """
                    function shown(el) {
                      return el.checkVisibility ? el.checkVisibility({ checkOpacity: false, checkVisibilityCSS: true }) : el.offsetParent !== null;
                    }
                    function settled(win) {
                      try {
                        if (win.document.readyState !== 'complete' || !win.Alpine) return false;
                        var i18n = win.Alpine.store('i18n');
                        if (i18n && !i18n.ready) return false;
                        var frames = win.document.querySelectorAll('iframe');
                        for (var i = 0; i < frames.length; i++) {
                          if (frames[i].contentWindow && frames[i].getAttribute('src') && shown(frames[i]) && !settled(frames[i].contentWindow)) return false;
                        }
                        return true;
                      } catch (e) { return true; }
                    }
                    return settled(window);
                    """;

    /** What keeps a page from settling: its state, Alpine's, its catalogs' and each frame's. */
    private static final String UNSETTLED = """
            function state(win) {
              try {
                var i18n = win.Alpine && win.Alpine.store('i18n');
                var frames = Array.prototype.map.call(win.document.querySelectorAll('iframe'), function (frame) {
                  return (frame.getAttribute('src') || '') + ' ' + (frame.contentWindow ? state(frame.contentWindow) : '-');
                });
                return '[' + win.location.pathname + ' ' + win.document.readyState + ' alpine=' + !!win.Alpine
                    + ' i18n=' + (i18n ? i18n.ready : 'none') + (frames.length ? ' frames=' + frames.join(', ') : '') + ']';
              } catch (e) { return '[cross-origin]'; }
            }
            return state(window);
            """;

    /**
     * The visible texts and the accessible names, titles, placeholders and alternative texts of the
     * page and its same-origin frames, one a line: where it is (the element, its two ancestors and its
     * {@code x-text} binding), a tab, the text.
     */
    private static final String TEXTS =
            """
                    var found = [];
                    function where(el) {
                      var parts = [];
                      for (var e = el; e && e.nodeType === 1 && parts.length < 3; e = e.parentElement) {
                        parts.unshift(e.tagName.toLowerCase() + (e.id ? '#' + e.id : ''));
                      }
                      var binding = el.getAttribute('x-text');
                      return parts.join('>') + (binding ? '{' + binding.replace(/\\s+/g, ' ').trim() + '}' : '');
                    }
                    function visible(el) {
                      return el.checkVisibility ? el.checkVisibility({ checkOpacity: false, checkVisibilityCSS: true }) : el.offsetParent !== null;
                    }
                    function add(el, text, attribute) {
                      text = text.replace(/\\s+/g, ' ').trim();
                      if (text) found.push(where(el) + (attribute ? ' @' + attribute : '') + '\\t' + text);
                    }
                    function scan(doc) {
                      var walker = doc.createTreeWalker(doc.body, NodeFilter.SHOW_TEXT);
                      for (var node = walker.nextNode(); node; node = walker.nextNode()) {
                        var el = node.parentElement;
                        if (!el || /^(SCRIPT|STYLE|TEMPLATE|NOSCRIPT)$/.test(el.tagName) || !visible(el)) continue;
                        add(el, node.nodeValue);
                      }
                      doc.querySelectorAll('[aria-label],[title],[placeholder],[alt]').forEach(function (el) {
                        if (!visible(el)) return;
                        ['aria-label', 'title', 'placeholder', 'alt'].forEach(function (name) {
                          var value = el.getAttribute(name);
                          if (value) add(el, value, name);
                        });
                      });
                      // A chart's data table is for screen readers only, so it is read although nobody sees it: it
                      // carries the series' names the legend and the tooltip show.
                      doc.querySelectorAll('[data-slot=chart-table] caption, [data-slot=chart-table] th').forEach(function (cell) {
                        add(cell, cell.textContent);
                      });
                      doc.querySelectorAll('iframe').forEach(function (frame) {
                        if (!visible(frame)) return;
                        try { if (frame.contentDocument && frame.contentDocument.body) scan(frame.contentDocument); } catch (e) { /* cross-origin */ }
                      });
                    }
                    scan(document);
                    // The browser tab's name; a page in a frame is named by its host's frame title.
                    if (document.title) found.push('document @title\\t' + document.title.replace(/\\s+/g, ' ').trim());
                    return found.join('\\n');
                    """;

    private static final ObjectMapper JSON = new ObjectMapper();

    /** The registry files a test planted English in, with their original content. */
    private final Map<String, byte[]> planted = new LinkedHashMap<>();

    /** The texts the last refused save added to its form. */
    private List<String> refusal = List.of();

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void no_screen_shows_english_that_did_not_go_through_a_catalog() {
        generateAndPublish();
        speakThePseudoLocale();

        Set<String> english = new LinkedHashSet<>();
        Map<String, List<String>> seen = new LinkedHashMap<>();
        for (String page : pages()) {
            List<String> texts = open(page);
            seen.put(page, texts);
            english.addAll(english(texts, page));
        }
        english.addAll(englishOfARefusedSave());
        assertEquals("", String.join("\n", english), "English left on the screens in the pseudo-locale " + PseudoLocale.CODE);
        // The texts of #9925 were on the screens, so their absence above means they were translated.
        assertShown(seen, REPORT, "document @title\t", "the report's browser tab");
        assertShown(seen, APP + "/" + CHART, "tr>th\t", "the chart's series in its data table");
        assertShown(seen, APP + "/Holiday", " #1", "the calendar's event without a title");
    }

    private static void assertShown(Map<String, List<String>> seen, String page, String fragment, String what) {
        assertTrue(seen.get(page)
                       .stream()
                       .anyMatch(line -> line.contains(fragment)),
                what + " is not on " + page + ": " + seen.get(page));
    }

    /**
     * The check catches English wherever it is planted: a shell's page, a shell's script, a generated
     * application's page template and script template, a refusal the server answers without a
     * translation.
     */
    @Test
    void english_planted_anywhere_is_caught() {
        plant(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/home/index.html", "<body", "<body><p>Planted page text</p", "the Home page");
        plant(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/application-core/shell/js/stores/locale.js", "document.addEventListener(",
                "document.addEventListener('DOMContentLoaded', () => { const planted = document.createElement('p');"
                        + " planted.textContent = 'Planted store text'; document.body.prepend(planted); });\ndocument.addEventListener(",
                "a shell store");
        plant(IRepositoryStructure.PATH_REGISTRY_PUBLIC
                + "/template-application-ui-harmonia-java/ui/perspective/manage/list-view.html.template",
                "<div class=\"hbox flex-wrap items-center gap-2\">",
                "<p>Planted template text</p><div class=\"hbox flex-wrap items-center gap-2\">", "the list template");
        plant(IRepositoryStructure.PATH_REGISTRY_PUBLIC
                + "/template-application-ui-harmonia-java/ui/perspective/manage/list-page.js.template",
                "document.addEventListener('alpine:init', () => {",
                "(function planted() { if (!document.body) { document.addEventListener('DOMContentLoaded', planted); return; }"
                        + " const text = document.createElement('p'); text.textContent = 'Planted script text'; document.body.prepend(text); })();"
                        + "\ndocument.addEventListener('alpine:init', () => {",
                "the list script template");
        generateAndPublish();
        speakThePseudoLocale();
        withoutPseudoRefusals();

        String home = String.join("\n", english(open(HOME), HOME));
        assertTrue(home.contains("Planted page text"), "a literal in a shell's page: " + home);
        assertTrue(home.contains("Planted store text"), "a literal in a shell's script: " + home);
        String list = String.join("\n", english(open(APP + "/Invoice"), APP + "/Invoice"));
        assertTrue(list.contains("Planted template text"), "a literal in a generated application's template: " + list);
        assertTrue(list.contains("Planted script text"), "a literal in a generated application's script template: " + list);
        List<String> refused = englishOfARefusedSave();
        assertFalse(refused.isEmpty(), "a refusal the server answers in English: " + refusal);
    }

    /**
     * Home, every page of every shell, and the fixture application's list, form, record, intent report,
     * chart report and calendar.
     */
    private static List<String> pages() {
        List<String> pages = new ArrayList<>();
        pages.add(HOME);
        for (String route : List.of("/", "/dashboard", "/inbox", "/issues", "/documents", "/reports", "/settings/region-language",
                "/settings/tenant-configuration", "/settings/document-numbering", "/settings/tenant-users", "/settings/print-templates",
                "/settings/tenant-export", "/settings/seed-packs")) {
            pages.add("/services/web/application/index.html#" + route);
        }
        for (String shell : List.of("admin", "partner", "personal")) {
            for (String route : List.of("/", "/inbox", "/issues", "/documents", "/settings")) {
                pages.add("/services/web/" + shell + "/index.html#" + route);
            }
        }
        pages.add("/services/web/builder/index.html");
        for (String route : List.of("/explorer", "/sql")) {
            pages.add("/services/web/database/index.html#" + route);
        }
        for (String route : List.of("/overview", "/processes", "/jobs", "/logs", "/issues", "/messaging", "/system")) {
            pages.add("/services/web/monitoring/index.html#" + route);
        }
        for (String route : List.of("/Invoice", "/Invoice/create", "/Invoice/1/preview", "/Invoice/1/edit")) {
            pages.add(APP + route);
        }
        pages.add(REPORT);
        pages.add(APP + "/" + CHART);
        pages.add(APP + "/Holiday");
        return pages;
    }

    /**
     * The instance offers the pseudo-locale and the signed-in user reads it, on the client and the
     * server.
     */
    private void speakThePseudoLocale() {
        PseudoLocale.writeCatalogs(repository);
        ide.openHomePage();
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en," + PseudoLocale.CODE);
        Selenide.executeJavaScript("localStorage.setItem('codbex.harmonia.language', '" + PseudoLocale.CODE + "');");
    }

    /**
     * A save the server refuses - the number is taken - shows its refusal: the texts it adds to the
     * form, which must be at least one, and the English among them.
     */
    private List<String> englishOfARefusedSave() {
        String page = APP + "/Invoice/create";
        Set<String> before = new LinkedHashSet<>(open(page));
        Selenide.executeJavaScript("var page = Alpine.$data(document.querySelector('[x-data$=\"FormPage\"]'));"
                + " page.form.Number = arguments[0]; page.save();", NUMBER);
        List<String> after = settledTexts();
        assertTrue(after != null, page + " did not settle after the refused save");
        List<String> added = new ArrayList<>(after);
        added.removeAll(before);
        assertFalse(added.isEmpty(), "the refused save showed nothing");
        refusal = added;
        return english(added, page + " (refused save)");
    }

    /** The page's texts once it has settled. */
    private List<String> open(String page) {
        browser.openPath(page);
        Selenide.refresh();
        List<String> texts = settledTexts();
        assertTrue(texts != null, () -> page + " did not start Alpine and load its catalogs within " + SETTLE_TIMEOUT_MILLIS + " ms: "
                + Selenide.executeJavaScript(UNSETTLED));
        return texts;
    }

    /**
     * The texts of the page once it has settled: rendered, translated and unchanged for a poll; null
     * when it never settled.
     */
    private static List<String> settledTexts() {
        long deadline = System.currentTimeMillis() + SETTLE_TIMEOUT_MILLIS;
        String previous = null;
        while (System.currentTimeMillis() < deadline) {
            Selenide.sleep(POLL_INTERVAL_MILLIS);
            if (!Boolean.TRUE.equals(Selenide.executeJavaScript(SETTLED))) {
                continue;
            }
            String current = Selenide.executeJavaScript(TEXTS);
            if (current != null && current.equals(previous)) {
                break;
            }
            previous = current;
        }
        // null when the page never settled, which would otherwise read as a page without English.
        if (previous == null) {
            return null;
        }
        return previous.isEmpty() ? List.of() : List.of(previous.split("\n"));
    }

    /** The texts holding English that no exception covers, each with the page it is on. */
    private static List<String> english(List<String> texts, String page) {
        List<String> english = new ArrayList<>();
        for (String line : texts) {
            int tab = line.indexOf('\t');
            String place = page + "  " + line.substring(0, tab);
            String text = line.substring(tab + 1);
            if (PLACES.keySet()
                      .stream()
                      .anyMatch(pattern -> pattern.matcher(place)
                                                  .find())) {
                continue;
            }
            String rest = text;
            for (Pattern value : DATA.keySet()) {
                rest = value.matcher(rest)
                            .replaceAll(" ");
            }
            if (LATIN_RUN.matcher(rest)
                         .find()) {
                english.add(place + ": " + text);
            }
        }
        return english;
    }

    /**
     * Replaces the first occurrence of a marker in a registry file, as a literal someone wrote there;
     * the file is restored after the test.
     */
    private void plant(String path, String marker, String replacement, String where) {
        IResource resource = repository.getResource(path);
        byte[] original = resource.getContent();
        String content = new String(original, StandardCharsets.UTF_8);
        assertTrue(content.contains(marker), where + " no longer has " + marker + " to plant before");
        planted.put(path, original);
        resource.setContent(content.replaceFirst(Pattern.quote(marker), Matcher.quoteReplacement(replacement))
                                   .getBytes(StandardCharsets.UTF_8));
    }

    /**
     * The refusal sentences lose their pseudo translations - the platform's ({@code refusals}), the
     * shared ones and each model's own ({@code checks}) - so a refusal reads its English text, as one
     * built without a catalog key would.
     */
    private void withoutPseudoRefusals() {
        ICollection registry = repository.getCollection(IRepositoryStructure.PATH_REGISTRY_PUBLIC);
        for (String module : registry.getCollectionsNames()) {
            ICollection pseudo = registry.getCollection(module + "/i18n/" + PseudoLocale.CODE);
            if (!pseudo.exists()) {
                continue;
            }
            for (String name : pseudo.getResourcesNames()) {
                IResource catalog = pseudo.getResource(name);
                ObjectNode content = (ObjectNode) JSON.readTree(catalog.getContent());
                content.remove("refusals");
                withoutChecks(content);
                catalog.setContent(JSON.writeValueAsBytes(content));
            }
        }
    }

    private static void withoutChecks(ObjectNode node) {
        node.remove("checks");
        node.properties()
            .forEach(property -> {
                if (property.getValue()
                            .isObject()) {
                    withoutChecks((ObjectNode) property.getValue());
                }
            });
    }

    private void write(String path, String content) {
        if (repository.hasResource(path)) {
            repository.getResource(path)
                      .setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void generateAndPublish() {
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
        addChartReport(plan.get());
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    /**
     * Adds an entity-model chart report to the generated model, drawing the invoices' amounts by
     * number, and generates the model again: an intent writes no such report (#9925).
     */
    private void addChartReport(List<Map<String, Object>> codeGenerations) {
        Map<String, Object> generation = codeGenerations.stream()
                                                        .filter(entry -> String.valueOf(entry.get("path"))
                                                                               .endsWith(".model"))
                                                        .findFirst()
                                                        .orElseThrow();
        String modelFile = String.valueOf(generation.get("path"));
        IResource resource = repository.getResource(PROJECT_PATH + "/" + modelFile);
        ObjectNode document = (ObjectNode) JSON.readTree(resource.getContent());
        ArrayNode entities = (ArrayNode) document.path("model")
                                                 .path("entities");
        ObjectNode invoice = null;
        for (JsonNode entity : entities) {
            if ("Invoice".equals(entity.path("name")
                                       .asString())) {
                invoice = (ObjectNode) entity;
            }
        }
        assertTrue(invoice != null, "the generated model has no Invoice: " + modelFile);
        // First, not last: a report listed last leaves the generated schema unparseable (#10009).
        ObjectNode chart = entities.insertObject(0);
        chart.put("name", CHART);
        chart.put("type", "REPORT");
        chart.put("layoutType", "REPORT_BAR");
        chart.put("dataName", invoice.path("dataName")
                                     .asString());
        chart.put("menuKey", CHART.toLowerCase());
        chart.put("menuLabel", "Invoice Chart");
        chart.put("entityLabel", "Invoice Chart");
        chart.put("title", "Invoice Chart");
        // A report is drawn in the Reports perspective, which the generator expects the model to name.
        chart.put("perspectiveName", "Reports");
        chart.put("navigationPath", "/" + CHART);
        ArrayNode properties = chart.putArray("properties");
        for (JsonNode property : invoice.path("properties")) {
            String name = property.path("name")
                                  .asString();
            if ("Number".equals(name) || "Amount".equals(name)) {
                ObjectNode copy = properties.addObject();
                copy.setAll((ObjectNode) property);
                copy.put("dataPrimaryKey", String.valueOf("Number".equals(name)));
            }
        }
        assertEquals(2, properties.size(), "the Invoice's Number and Amount: " + invoice);
        resource.setContent(JSON.writeValueAsBytes(document));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(Map.of("template", generation.get("templateId"), "parameters",
                                                         generation.get("parameters")))
                                                 .when()
                                                 .post("/services/ide/generate/model/" + WORKSPACE + "/" + PROJECT + "?path=" + modelFile)
                                                 .then()
                                                 .statusCode(201));
    }

    @AfterEach
    void cleanup() {
        planted.forEach((path, original) -> repository.getResource(path)
                                                      .setContent(original));
        Selenide.executeJavaScript("localStorage.removeItem('codbex.harmonia.language');");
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
