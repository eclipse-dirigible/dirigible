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
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openqa.selenium.By;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.Selenide;
import com.codeborne.selenide.SelenideElement;

import io.restassured.http.ContentType;

/**
 * #8789: the "Incomplete translations" part of Settings reports what an application's language
 * tables hold, not the languages it declares. The application below declares {@code bg}; its
 * countries are seeded with a Bulgarian row each and its units with none. Settings names the units
 * (declaring {@code bg} no longer hides an empty language table) and not the countries - until a
 * country is added without a Bulgarian row, which it then counts.
 *
 * <p>
 * This needs a real browser: the warning is composed by the shell from the coverage each entity's
 * controller answers, in the language the user picked.
 *
 * <p>
 * #10032: the counting is Region and Language's alone. Another setting asks no application for its
 * config and no entity for its coverage, in any of the four shells.
 */
class LanguageDataCoverageHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "lingocovit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String SETTINGS = "/services/web/application/index.html#/settings";

    /** The list icons of two built-in settings. */
    private static final String REGION_AND_LANGUAGE = "globe";
    private static final String TENANT_CONFIGURATION = "sliders-horizontal";

    private static final String UNITS_WITHOUT_BULGARIAN = "Мерни единици: 2 от 2 записа нямат превод на български.";

    /** How long a setting that must ask for nothing is watched. */
    private static final Duration QUIET = Duration.ofSeconds(3);

    private static final String INTENT_YAML = """
            name: lingocov
            languages: [en, bg]
            entities:
              - name: Country
                multilingual: true
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Unit
                multilingual: true
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
            # Ids above the identity's start: the test adds a country, whose id the database draws.
            seeds:
              - name: countries
                entity: Country
                rows:
                  - { id: 101, name: Bulgaria }
                  - { id: 102, name: Greece }
                  - { id: 103, name: Romania }
              - name: countries-bg
                entity: Country
                language: bg
                rows:
                  - { id: 101, name: "България" }
                  - { id: 102, name: "Гърция" }
                  - { id: 103, name: "Румъния" }
              - name: units
                entity: Unit
                rows:
                  - { id: 101, name: Piece }
                  - { id: 102, name: Kilogram }
            """;

    private static final String BG_OVERLAY = """
            {
              "lingocov-model": {
                "t": {
                  "LINGOCOV_COUNTRY_plural": "Държави",
                  "LINGOCOV_UNIT_plural": "Мерни единици"
                }
              }
            }
            """;

    /**
     * The application's warning in the Region and Language section, line by line, or {@code pending}.
     */
    private static final String WARNING = """
            var alert = Array.from(document.querySelectorAll('#app [x-h-alert][data-variant="warning"]'))
                             .find(a => a.innerText.indexOf(arguments[0]) >= 0);
            return alert ? Array.from(alert.querySelectorAll('[x-h-alert-description] p')).map(p => p.innerText.trim()).join('\\n')
                         : 'pending';
            """;

    /**
     * How far the shell's scan is: the store keeps the perspectives it was handed until it scans, and
     * notes that Region and Language asked for it.
     */
    private static final String SCAN = """
            var store = window.Alpine && Alpine.store('languageCoverage');
            return !store ? 'loading' : store.pending ? 'waiting' : store.asked ? 'started' : 'booting';
            """;

    /**
     * What this document asked the scan's sources: the config of the application named by the first
     * argument, and any entity's coverage. The browser lists a document's first 250 requests, so a full
     * list is said and never read as "nothing asked".
     */
    private static final String SCAN_REQUESTS = """
            var app = '/services/web/' + arguments[0] + '/';
            var entries = performance.getEntriesByType('resource');
            if (entries.length >= 250) return 'the list of requests is full';
            return entries.map(entry => entry.name.split('?')[0])
                              .filter(url => url.endsWith('/translations') || (url.indexOf(app) >= 0 && url.endsWith('/js/config.js')))
                              .join('\\n');
            """;

    /** One multilingual entity of the generated config: its coverage URL. */
    private static final Pattern COVERAGE_URL = Pattern.compile("\"url\":\"([^\"]+/%sController/translations)\"");

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void settings_counts_the_records_without_a_translation_whatever_the_app_declares() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
        String config = deploy();
        String countries = coverageUrl(config, "Country");
        String units = coverageUrl(config, "Unit");
        assertCoverage(countries, 3, 0);
        assertCoverage(units, 2, 2);

        ide.openHomePage();
        Selenide.executeJavaScript("localStorage.setItem('codbex.harmonia.language', 'bg');");
        assertEquals("Мерни единици: 2 от 2 записа нямат превод на български.", settingsWarning(),
                "the units declare bg and hold no Bulgarian row; every country has one");

        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(Map.of("Name", "Serbia"))
                                                 .when()
                                                 .post(countries.substring(0, countries.lastIndexOf('/')))
                                                 .then()
                                                 .statusCode(200));
        assertCoverage(countries, 4, 1);
        assertEquals("Държави: 1 от 4 записа няма превод на български.\nМерни единици: 2 от 2 записа нямат превод на български.",
                settingsWarning(), "a country added without a Bulgarian row is counted");
    }

    /**
     * #9599: an entity's base language is its module's - the first of its {@code languages: [en, bg]} -
     * whatever the platform's configuration puts first, so a Bulgarian-first deployment reports the
     * missing Bulgarian units and no missing English; and a language configured with a region is the
     * language the server counts by its primary subtag.
     */
    @Test
    void settings_judges_an_entity_by_its_modules_base_language_whatever_the_configuration() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "bg,en");
        String config = deploy();
        String units = coverageUrl(config, "Unit");
        assertCoverage(units, 2, 2);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(units)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("untranslated.en", nullValue()));

        ide.openHomePage();
        Selenide.executeJavaScript("localStorage.setItem('codbex.harmonia.language', 'bg');");
        assertEquals("Мерни единици: 2 от 2 записа нямат превод на български.", settingsWarning(),
                "the module's records are English: only the missing Bulgarian is reported");

        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en-US,bg-BG");
        // the language is named as configured, with its region
        assertEquals("Мерни единици: 2 от 2 записа нямат превод на български (България).", settingsWarning(),
                "bg-BG is the bg the server counts");
    }

    /**
     * #10032: a setting other than Region and Language, opened by its address, asks the application for
     * nothing of the scan; Region and Language then counts, once, by a click and by its address.
     */
    @Test
    void only_region_and_language_counts() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
        String units = coverageUrl(deploy(), "Unit");

        ide.openHomePage();
        Selenide.executeJavaScript("localStorage.setItem('codbex.harmonia.language', 'bg');");
        ide.openPath(SETTINGS);
        Selenide.refresh();
        awaitJs("waiting"::equals, SCAN, "the shell must have its perspectives, and the list of settings must not start the scan");
        assertQuiet("the list of settings");

        openSetting("application", "tenant-configuration", TENANT_CONFIGURATION);
        assertQuiet("Tenant Configuration");
        assertEquals("waiting", Selenide.executeJavaScript(SCAN), "Tenant Configuration must not start the scan");

        pick(REGION_AND_LANGUAGE);
        awaitJs(UNITS_WITHOUT_BULGARIAN::equals, WARNING, "picking Region and Language counts", PROJECT);
        pick(TENANT_CONFIGURATION);
        selected(TENANT_CONFIGURATION);
        pick(REGION_AND_LANGUAGE);
        selected(REGION_AND_LANGUAGE);
        holds(() -> scanRequests().lines()
                                  .filter(url -> url.endsWith(units))
                                  .count() == 1,
                "the units are counted once in a document");

        openSetting("application", "region-language", REGION_AND_LANGUAGE);
        awaitJs(UNITS_WITHOUT_BULGARIAN::equals, WARNING, "Region and Language opened by its address counts", PROJECT);
    }

    /**
     * #10032: the four shells start the scan the same way - not for another setting, and for this one.
     */
    @ParameterizedTest
    @ValueSource(strings = {"application", "admin", "partner", "personal"})
    void every_shell_starts_the_scan_at_region_and_language(String shell) {
        ide.openHomePage();
        openSetting(shell, "tenant-configuration", TENANT_CONFIGURATION);
        assertEquals("waiting", Selenide.executeJavaScript(SCAN),
                "Tenant Configuration of the " + shell + " shell must not start the scan");

        pick(REGION_AND_LANGUAGE);
        awaitJs("started"::equals, SCAN, "Region and Language of the " + shell + " shell must start the scan");

        openSetting(shell, "region-language", REGION_AND_LANGUAGE);
        awaitJs("started"::equals, SCAN, "Region and Language of the " + shell + " shell, opened by its address, must start the scan");
    }

    /** Generates and publishes the application with its Bulgarian labels; answers its config.js. */
    private String deploy() {
        generate();
        write(PROJECT_PATH + "/i18n/bg-BG/lingocov.model.json", BG_OVERLAY);
        // The platform registers en-US only; a deployment that speaks Bulgarian registers the locale.
        write(PROJECT_PATH + "/configs/bg-BG.json",
                "{ \"id\": \"bg-BG\", \"label\": \"Български\", \"common\": \"/" + PROJECT + "/i18n/bg-BG/common.json\" }");
        write(PROJECT_PATH + "/i18n/bg-BG/common.json", "{}");
        write(PROJECT_PATH + "/extensions/bg-BG.extension",
                "{ \"extensionPoint\": \"application-locales\", \"module\": \"" + PROJECT + "/configs/bg-BG.json\" }");
        publish();
        return new String(repository.getResource(PROJECT_PATH + "/gen/lingocov/js/config.js")
                                    .getContent(),
                StandardCharsets.UTF_8);
    }

    private static String coverageUrl(String config, String entity) {
        Matcher matcher = Pattern.compile(COVERAGE_URL.pattern()
                                                      .formatted(entity))
                                 .matcher(config);
        assertTrue(matcher.find(), "the config must list " + entity + " as translatable: " + config);
        return matcher.group(1);
    }

    private void assertCoverage(String url, int total, int untranslated) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(url)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("total", equalTo(total))
                                                 .body("untranslated.bg", equalTo(untranslated)));
    }

    /** Opens Settings afresh (the scan runs once per page) and reads the application's warning. */
    private String settingsWarning() {
        ide.openPath(SETTINGS);
        Selenide.refresh();
        pick(REGION_AND_LANGUAGE);
        return warning();
    }

    /**
     * Opens a shell at one setting, as a new document, and waits until that setting is the selected
     * one.
     */
    private void openSetting(String shell, String id, String icon) {
        ide.openPath("/services/web/" + shell + "/index.html#/settings/" + id);
        Selenide.refresh();
        selected(icon);
    }

    /** Waits until the shell has made that built-in setting the selected one. */
    private static void selected(String icon) {
        setting(icon).shouldHave(Condition.attribute("aria-current", "true"), Duration.ofMillis(POLL_TIMEOUT_MILLIS));
    }

    /** Picks a built-in setting in the list, by its icon. */
    private void pick(String icon) {
        setting(icon).click();
    }

    private static SelenideElement setting(String icon) {
        return Selenide.$(By.xpath("//div[@id='app']//button[.//*[@data-lucide='" + icon + "']]"));
    }

    /** What this document asked the scan's sources, one address a line. */
    private static String scanRequests() {
        return Selenide.executeJavaScript(SCAN_REQUESTS, PROJECT);
    }

    /** Fails when the document asks a source of the scan while it is watched. */
    private static void assertQuiet(String shown) {
        holds(() -> scanRequests().isEmpty(), shown + " must ask no application for its config and no entity for its coverage");
    }

    /** Fails unless the condition holds, and goes on holding, while the document is watched. */
    private static void holds(BooleanSupplier condition, String message) {
        try {
            Awaitility.await()
                      .pollInSameThread() // Selenide binds the WebDriver to the test thread
                      .pollInterval(Duration.ofMillis(POLL_INTERVAL_MILLIS))
                      .during(QUIET)
                      .atMost(QUIET.multipliedBy(3))
                      .until(condition::getAsBoolean);
        } catch (ConditionTimeoutException e) {
            fail(message + " (asked: " + scanRequests() + ")", e);
        }
    }

    private static void awaitJs(Predicate<String> expected, String script, String message, Object... args) {
        AtomicReference<String> last = new AtomicReference<>();
        try {
            Awaitility.await()
                      .pollInSameThread() // Selenide binds the WebDriver to the test thread
                      .pollInterval(Duration.ofMillis(POLL_INTERVAL_MILLIS))
                      .atMost(Duration.ofMillis(POLL_TIMEOUT_MILLIS))
                      .until(() -> {
                          last.set(String.valueOf((Object) Selenide.executeJavaScript(script, args)));
                          return expected.test(last.get());
                      });
        } catch (ConditionTimeoutException e) {
            fail(message + " (last seen: " + last.get() + ")", e);
        }
    }

    /** The application's warning in the Region and Language section, once it is there. */
    private String warning() {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value;
        do {
            value = Selenide.executeJavaScript(WARNING, PROJECT);
            if (value != null && !"pending".equals(value)) {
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
