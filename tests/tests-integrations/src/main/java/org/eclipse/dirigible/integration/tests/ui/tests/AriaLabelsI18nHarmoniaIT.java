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
 *
 * <p>
 * Harmonia words some controls itself unless the page hands it the words - a number input's step
 * buttons and refusal, the pickers' refusals, navigation and time fields, a calendar's and a slot
 * picker's screen reader text, the breadcrumb and pagination landmarks, a spinner, a split panel's
 * resize handle. The words a page hands over ({@code data-*-label}, {@code data-label-*},
 * {@code data-aria-*}) are checked like an {@code aria-label}, and so are the names Harmonia gives
 * a control that carries none.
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

    /**
     * A picker on the form, so the page carries a select search; a number, a month, a week and a
     * timestamp field, whose controls Harmonia words in English unless handed the words; a calendar
     * entity and a slots entity, whose pages carry the calendar and the slot picker.
     */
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
                  - { name: id,         type: integer, primaryKey: true, generated: true }
                  - { name: name,       type: string, length: 100 }
                  - { name: population, type: integer }
                  - { name: founded,    type: month }
                  - { name: census,     type: week }
                  - { name: updatedAt,  type: timestamp }
                  - { name: since,      type: date }
                relations:
                  - { name: Currency, kind: manyToOne, to: Currency }
              - name: Holiday
                view: calendar
                calendar: { start: day, title: name }
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
                  - { name: day,  type: date, required: true }
              - name: Appointment
                view: slots
                slots: { start: startsAt, open: "09:00", close: "12:00", step: 60 }
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: startsAt, type: timestamp, required: true }
                  - { name: title,    type: string, length: 60 }
            """;

    /**
     * Every label of the page once its catalogs are loaded, or {@code pending}; joined by a character
     * no label carries. A label is an {@code aria-label} a screen reader can reach, or the words a page
     * hands a Harmonia control ({@code data-invalid-label}, {@code data-label-empty},
     * {@code data-aria-prev-month}), which Harmonia speaks or shows in their place. An
     * {@code aria-label} under {@code aria-hidden="true"} is not heard: Harmonia names every spinner
     * "Loading", also one the page hides from a screen reader.
     */
    private static final String LABELS = """
            if (!window.Alpine || !Alpine.store('i18n') || !Alpine.store('i18n').ready) return 'pending';
            var labels = [];
            document.querySelectorAll('*').forEach(function (e) {
                var heard = !e.closest('[aria-hidden="true"]');
                Array.from(e.attributes).forEach(function (a) {
                    if ((a.name === 'aria-label' && heard) || /^data-(?:.+-label|label-.+|aria-.+)$/.test(a.name)) labels.push(a.value);
                });
            });
            return labels.length ? labels.join('\\u0001') : 'pending';
            """;

    /**
     * The English names Harmonia gives a control that carries none and that no catalog holds as
     * written: the breadcrumb and pagination landmarks, a date dialog's navigation, a time picker's
     * day-period list, the slot picker, a chart.
     */
    private static final Set<String> HARMONIA_DEFAULTS = Set.of("breadcrumb", "pagination", "previous year", "previous month", "next month",
            "next year", "choose month", "choose year", "Select meridiem", "Time slot picker", "Line chart", "Bar chart");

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
        english.addAll(HARMONIA_DEFAULTS);
        List<String> problems = new ArrayList<>();
        for (String page : List.of(APP + "/Country", APP + "/Country/create", APP + "/Holiday", APP + "/Appointment", APP + "/inbox",
                APPLICATION_SHELL + "/inbox")) {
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

    /** The page's labels, polled until its catalogs are loaded and Alpine has re-rendered. */
    private static List<String> labels() {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value;
        do {
            value = Selenide.executeJavaScript(LABELS);
            if (value != null && !"pending".equals(value)) {
                // one more beat for the bindings the catalogs' arrival re-evaluates
                Selenide.sleep(POLL_INTERVAL_MILLIS * 4);
                value = Selenide.executeJavaScript(LABELS);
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
