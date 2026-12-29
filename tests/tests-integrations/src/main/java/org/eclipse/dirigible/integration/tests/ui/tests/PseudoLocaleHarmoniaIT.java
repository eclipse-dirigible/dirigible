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
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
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

import io.restassured.http.ContentType;

import tools.jackson.databind.ObjectMapper;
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
    private static final String REPORT = "/services/web/" + PROJECT + "/gen/invoicesbynumber/reports/InvoicesByNumber/index.html";
    private static final String HOME = "/services/web/home/index.html";
    private static final String INVOICES = "/services/java/" + PROJECT + "/gen/pseudo/api/invoice/InvoiceController";
    private static final String TASKS = "/services/inbox/tasks";
    private static final String TASK_FORM = "/services/web/" + PROJECT + "/gen/ApproveInvoice/forms/ApproveInvoice/index.html?taskId=";
    private static final String NUMBER = "INV-0001";
    private static final String APPROVED_NUMBER = "INV-0002";
    private static final Duration TASK_TIMEOUT = Duration.ofSeconds(60);

    /**
     * One flat entity and a report, and every other kind of generated page (#10001): a to-one relation
     * (a picker on the form, the related label in the list), a composition detail on its master's page,
     * a multilingual entity, a hierarchy, a dashboard tile, a slot page and a process whose user task a
     * record starts.
     */
    private static final String INTENT_YAML = """
            name: pseudo
            languages: [en, bg]
            entities:
              - name: Customer
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 40 }
              - name: Invoice
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, required: true, unique: true, length: 20 }
                  - { name: amount, type: decimal, precision: 12, scale: 2 }
                relations:
                  - { name: customer, kind: manyToOne, to: Customer }
              - name: InvoiceLine
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: quantity, type: integer }
                relations:
                  - { name: invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
              - name: Unit
                multilingual: true
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 40 }
              - name: Category
                hierarchy: parent
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 40 }
                relations:
                  - { name: parent, kind: manyToOne, to: Category }
              - name: Visit
                view: slots
                slots: { start: startsAt, open: "09:00", close: "12:00", step: 60, title: customer }
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: startsAt, type: timestamp, required: true }
                relations:
                  - { name: customer, kind: manyToOne, to: Customer }
            processes:
              - name: InvoiceApproval
                trigger: { onCreate: Invoice }
                steps:
                  - { name: approve, kind: userTask, args: { assignee: manager, form: ApproveInvoice } }
                  - { name: end,     kind: end }
            forms:
              - { name: ApproveInvoice, forEntity: Invoice, fields: [number, amount, customer], actions: [confirm] }
            reports:
              - name: InvoicesByNumber
                source: Invoice
                dimensions: [number]
                measures: ["count(*)"]
                widget: { kind: count, section: Sales }
            seeds:
              - name: customers
                entity: Customer
                rows:
                  - { id: 1, name: Acme }
              - name: invoices
                entity: Invoice
                rows:
                  - { id: 1, number: %s, amount: 10, customer: 1 }
              - name: invoice-lines
                entity: InvoiceLine
                rows:
                  - { id: 1, quantity: 3, invoice: 1 }
              - name: units
                entity: Unit
                rows:
                  - { id: 1, name: Kilogram }
              - name: units-bg
                entity: Unit
                language: bg
                rows:
                  - { id: 1, name: "Килограм" }
              - name: categories
                entity: Category
                rows:
                  - { id: 1, name: Root }
                  - { id: 2, name: Branch, parent: 1 }
            """.formatted(NUMBER);

    /** A run of plain Latin letters: English, once a pseudo translation has accented every letter. */
    private static final Pattern LATIN_RUN = Pattern.compile("[A-Za-z]{2,}");

    /**
     * Values that may appear inside any text, each with its reason: the data the test and the instance
     * bring, and the terms kept by decision.
     */
    private static final Map<Pattern, String> DATA = Map.ofEntries( //
            entry(Pattern.compile("\\bdefault-tenant\\b"), "the tenant's name"), //
            entry(Pattern.compile("\\badmin\\b"), "the signed-in user's name"), //
            entry(Pattern.compile("\\bINV-\\d{4}\\b"), "the fixture's invoice numbers"), //
            entry(Pattern.compile("\\b(Acme|Kilogram|Root|Branch)\\b"),
                    "the fixture's records - a multilingual one reads its base value, since the pseudo-locale is no data language"), //
            entry(Pattern.compile("\\bPseudo\\b"), "the fixture application's name, as its intent writes it"), //
            entry(Pattern.compile("\\b(DefaultDB|SystemDB)\\b"), "the data sources' names"), //
            entry(Pattern.compile("\\b(PUBLIC|INFORMATION_SCHEMA)\\b"), "the database schemas' names"), //
            entry(Pattern.compile("\\b(Eclipse )?Dirigible\\b"), "the product's name"), //
            entry(Pattern.compile("\\b\\d+\\.\\d+\\.\\d+(-SNAPSHOT)?\\b"), "the product's version"), //
            entry(Pattern.compile("\\b(MB|ms)\\b"), "a unit's symbol"), //
            entry(Pattern.compile("(?i)qps \\(Ploc\\)"),
                    "the pseudo-locale's own name, which Intl does not know - lower-cased mid-sentence by the translation coverage"), //
            entry(Pattern.compile("\\b" + PROJECT + "\\b"), "the fixture project's name, as the translation coverage names the module"), //
            entry(Pattern.compile("\\b(Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday|Mon|Tue|Wed|Thu|Fri|Sat|Sun"
                    + "|January|February|March|April|May|June|July|August|September|October|November|December"
                    + "|Jan|Feb|Mar|Apr|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\\b"),
                    "a weekday's or a month's name written by Intl, as the slots page's calendar has it: Harmonia formats in the"
                            + " page's language only when Intl knows it, which it does for every shipped language and not for the"
                            + " pseudo-locale, so here the browser's English stands in"));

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
                    "the broker's name and destinations"));

    /**
     * Whether the page, and each same-origin frame in it, has started Alpine and loaded its catalogs. A
     * frame that holds no page yet ({@code about:blank}, as the Documents preview waits) never starts
     * Alpine, so it is not waited for: it kept every Documents page from settling (#10001).
     */
    private static final String SETTLED = """
            function settled(win) {
              try {
                if (win.document.readyState !== 'complete' || !win.Alpine) return false;
                var i18n = win.Alpine.store('i18n');
                if (i18n && !i18n.ready) return false;
                var frames = win.document.querySelectorAll('iframe');
                for (var i = 0; i < frames.length; i++) {
                  var src = frames[i].getAttribute('src');
                  if (frames[i].contentWindow && src && src !== 'about:blank' && !settled(frames[i].contentWindow)) return false;
                }
                return true;
              } catch (e) { return true; }
            }
            return settled(window);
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
                      doc.querySelectorAll('iframe').forEach(function (frame) {
                        try { if (frame.contentDocument && frame.contentDocument.body) scan(frame.contentDocument); } catch (e) { /* cross-origin */ }
                      });
                    }
                    scan(document);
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

        int invoice = createInvoice();
        Set<String> english = new LinkedHashSet<>();
        for (String page : pages(invoice, taskFor(invoice))) {
            List<String> texts = open(page);
            // A page that shows nothing has no English either: a wrong path passed this way (#10001).
            assertFalse(texts.isEmpty(), page + " shows no text - a wrong path, or a page that did not render");
            english.addAll(english(texts, page));
        }
        english.addAll(englishOfARefusedSave());
        assertEquals("", String.join("\n", english), "English left on the screens in the pseudo-locale " + PseudoLocale.CODE);
    }

    /**
     * The check catches English wherever it is planted: a shell's page, a shell's script, a generated
     * application's template, a refusal the server answers without a translation.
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
        plant(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/template-form-builder-harmonia/ui/index.html.template",
                "<body class=\"p-4\" x-data=\"harmoniaForm\" x-cloak>",
                "<body class=\"p-4\" x-data=\"harmoniaForm\" x-cloak><p>Planted task form text</p>", "the task form template");
        generateAndPublish();
        String taskForm = TASK_FORM + taskFor(createInvoice());
        speakThePseudoLocale();
        withoutPseudoRefusals();

        String home = String.join("\n", english(open(HOME), HOME));
        assertTrue(home.contains("Planted page text"), "a literal in a shell's page: " + home);
        assertTrue(home.contains("Planted store text"), "a literal in a shell's script: " + home);
        String list = String.join("\n", english(open(APP + "/Invoice"), APP + "/Invoice"));
        assertTrue(list.contains("Planted template text"), "a literal in a generated application's template: " + list);
        String form = String.join("\n", english(open(taskForm), taskForm));
        assertTrue(form.contains("Planted task form text"), "a literal in a task form's template: " + form);
        List<String> refused = englishOfARefusedSave();
        assertFalse(refused.isEmpty(), "a refusal the server answers in English: " + refusal);
    }

    /**
     * Home, every page of every shell, and every kind of page of the fixture application: the lists,
     * forms and records, the tree, the slots, the dashboard, the report, and the task form of the given
     * invoice's process, with its record.
     */
    private static List<String> pages(int invoice, String task) {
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
        for (String route : List.of("/", "/Invoice", "/Invoice/create", "/Invoice/1/preview", "/Invoice/1/edit",
                "/Invoice/" + invoice + "/preview", "/Unit", "/Unit/1/edit", "/Category", "/Visit")) {
            pages.add(APP + route);
        }
        pages.add(REPORT);
        pages.add(TASK_FORM + task);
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
        List<String> added = new ArrayList<>(settledTexts());
        added.removeAll(before);
        assertFalse(added.isEmpty(), "the refused save showed nothing");
        refusal = added;
        return english(added, page + " (refused save)");
    }

    /** A second invoice, created as a person does: its approval process starts. */
    private int createInvoice() {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType(ContentType.JSON)
                                                        .body(Map.of("Number", APPROVED_NUMBER, "Amount", 20, "Customer", 1))
                                                        .when()
                                                        .post(INVOICES)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")));
        return id.get();
    }

    /** The approval task of this invoice's process, found by the business key the trigger stamped. */
    private String taskFor(int invoice) {
        String match = "find { it.processInstanceBusinessKey == '" + invoice + "' }.id";
        AtomicReference<String> task = new AtomicReference<>();
        restAssuredExecutor.execute(() -> task.set(given().when()
                                                          .get(TASKS + "?type=groups")
                                                          .then()
                                                          .statusCode(200)
                                                          .body(match, notNullValue())
                                                          .extract()
                                                          .path(match)),
                TASK_TIMEOUT.toSeconds());
        return task.get();
    }

    /** The page's texts once it has settled. */
    private List<String> open(String page) {
        browser.openPath(page);
        Selenide.refresh();
        return settledTexts();
    }

    /** The texts of the page once it has settled: rendered, translated and unchanged for a poll. */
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
        return previous == null || previous.isEmpty() ? List.of() : List.of(previous.split("\n"));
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
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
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
