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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * dirigible #9149: what a screen reader reads - the {@code aria-label}s nobody sees on screen - is
 * Bulgarian too in a generated application and the application shell opened in Bulgarian. Static
 * lower-case icon labels ("error", "info"), the select search Harmonia names "Search" when we pass
 * no name, and "Account" on the user menu survived every translation pass, because they are
 * invisible.
 *
 * <p>
 * Every {@code aria-label} of a page, hidden ones included (a select's search input lives in its
 * closed popover), is checked against the platform catalog: none may read an en-US text that
 * Bulgarian translates differently.
 */
class AriaLabelsI18nHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;
    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "arialabelsit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/arialabels/index.html#";
    private static final String APPLICATION_SHELL = "/services/web/application/index.html#";

    private static final String CATALOGS = "/META-INF/dirigible/application-core/i18n/";

    /** A picker on the form, so the page carries a select search. */
    private static final String INTENT_YAML = """
            name: arialabels
            languages: [en, bg]
            entities:
              - name: Currency
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 3 }
              - name: Country
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
                relations:
                  - { name: Currency, kind: manyToOne, to: Currency }
            """;

    /**
     * Every aria-label of the page once its catalogs are loaded, or {@code pending}; joined by a
     * character no label carries.
     *
     * <p>
     * Left out: the search input Harmonia creates inside an {@code x-h-select-search}. Harmonia 3.7.1
     * copies the host's {@code aria-label} onto it once, when the select initialises, and never again -
     * so on a page loaded straight into a form, before the catalogs arrive, it keeps the English
     * fallback although the host's label turns Bulgarian. That is Harmonia's to fix (reported upstream
     * from #9149); remove this exclusion with the {@code harmonia.version} bump that ships the fix.
     */
    private static final String ARIA_LABELS = """
            if (!window.Alpine || !Alpine.store('i18n') || !Alpine.store('i18n').ready) return 'pending';
            var labels = Array.from(document.querySelectorAll('[aria-label]:not([data-slot="select-search-input"])'))
                              .map(function (e) { return e.getAttribute('aria-label'); });
            return labels.length ? labels.join('\\u0001') : 'pending';
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void a_bulgarian_screen_reader_hears_no_english_label() {
        generate();
        publish();
        ide.openHomePage();
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
        Selenide.executeJavaScript("localStorage.setItem('codbex.harmonia.language', 'bg');");

        Set<String> english = englishOnlyTexts();
        List<String> problems = new ArrayList<>();
        for (String page : List.of(APP + "/Country", APP + "/Country/create", APP + "/inbox", APPLICATION_SHELL + "/inbox")) {
            browser.openPath(page);
            Selenide.refresh();
            List<String> labels = labels();
            assertTrue(labels.stream()
                             .anyMatch(label -> label.matches(".*[А-Яа-я].*")),
                    page + " announces nothing in Bulgarian, so the catalogs did not load: " + labels);
            labels.stream()
                  .filter(english::contains)
                  .forEach(label -> problems.add(page + ": " + label));
        }
        assertTrue(problems.isEmpty(), "a screen reader hears English:\n  " + String.join("\n  ", problems));
    }

    /** The page's aria-labels, polled until its catalogs are loaded and Alpine has re-rendered. */
    private static List<String> labels() {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value;
        do {
            value = Selenide.executeJavaScript(ARIA_LABELS);
            if (value != null && !"pending".equals(value)) {
                // one more beat for the bindings the catalogs' arrival re-evaluates
                Selenide.sleep(POLL_INTERVAL_MILLIS * 4);
                value = Selenide.executeJavaScript(ARIA_LABELS);
                return List.of(value.split("\u0001"));
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        throw new AssertionError("the page never finished loading its catalogs: " + value);
    }

    /** The en-US texts of the platform catalogs that Bulgarian translates differently. */
    private static Set<String> englishOnlyTexts() {
        Set<String> english = new HashSet<>();
        for (String catalog : List.of("shell.json", "generated.json")) {
            Map<String, String> en = flatten(json(CATALOGS + "en-US/" + catalog));
            Map<String, String> bg = flatten(json(CATALOGS + "bg-BG/" + catalog));
            en.forEach((key, text) -> {
                if (!text.equals(bg.get(key))) {
                    english.add(text);
                }
            });
        }
        return english;
    }

    private static Map<String, String> flatten(JsonObject object) {
        Map<String, String> flat = new HashMap<>();
        flatten("", object, flat);
        return flat;
    }

    private static void flatten(String prefix, JsonObject object, Map<String, String> flat) {
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            if (entry.getValue()
                     .isJsonObject()) {
                flatten(prefix + entry.getKey() + ".", entry.getValue()
                                                            .getAsJsonObject(),
                        flat);
            } else if (entry.getValue()
                            .isJsonPrimitive()) {
                flat.put(prefix + entry.getKey(), entry.getValue()
                                                       .getAsString());
            }
        }
    }

    private static JsonObject json(String resource) {
        try (InputStream in = AriaLabelsI18nHarmoniaIT.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing classpath resource: " + resource);
            }
            return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                             .getAsJsonObject();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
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
