/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

/**
 * A Generate brings a model's catalog in another language to the check messages the model now
 * writes in plural forms (#9358).
 *
 * <p>
 * A project translated before #8777 kept a plain {@code deleteReference} reading "{count}
 * запис(а)", and the runtime reads a catalog's plain key before the platform's translation, so the
 * refusal of a referenced record read "3 запис(а)" in Bulgarian although the platform and the
 * generator had "3 записа" long since. The Generate now replaces such a key - when it is the
 * platform's old text - by the platform's plural forms in that language, keeps a text the project
 * wrote itself and reports it in the Problems view, and changes nothing the second time. A catalog
 * it cannot read is left alone and reported, and the Generate carries on (#9498).
 */
class ModelCatalogPluralMigrationIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "plural-catalog-it";
    private static final String MODEL = "rates";
    private static final String BULGARIAN = "i18n/bg-BG/" + MODEL + ".model.json";
    private static final String ENGLISH = "i18n/en-US/" + MODEL + ".model.json";
    private static final String PROBLEMS = "/services/ide/problems";

    private static final String INTENT = """
            name: rates
            languages: [en, bg]
            entities:
              - name: Currency
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string,  required: true, length: 3 }
              - name: Rate
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: value, type: decimal }
                relations:
                  - { name: Currency, kind: manyToOne, to: Currency, required: true }
            """;

    /** A Bulgarian catalog as a project translated it before #8777, with the platform's old text. */
    private static final String BULGARIAN_BEFORE_PLURALS = """
            {
              "rates-model": {
                "t": { "RATES_CURRENCY": "Валута", "RATES_RATE": "Курс" },
                "checks": { "deleteReference": "%s" }
              }
            }
            """;

    private static final String PLATFORM_OLD_TEXT = "{label}: {count} запис(а)";

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_catalog_translated_before_the_plural_forms_reads_them_after_a_generate() {
        write("app.intent", INTENT);
        generate();
        write(BULGARIAN, BULGARIAN_BEFORE_PLURALS.formatted(PLATFORM_OLD_TEXT));

        generate();

        Map<String, Object> checks = checks();
        assertFalse(checks.containsKey("deleteReference"), "the plain key goes: " + checks);
        assertEquals("{label}: {count} запис", checks.get("deleteReference_one"), checks.toString());
        assertEquals("{label}: {count} записа", checks.get("deleteReference_other"), checks.toString());
        String migrated = content(BULGARIAN);

        generate();

        assertEquals(migrated, content(BULGARIAN), "a second Generate changes nothing");

        publish();
        String api = "/services/java/" + PROJECT + "/gen/" + MODEL + "/api";
        String currencies = api + "/settings/CurrencyController";
        String rates = api + "/rate/RateController";
        int euro = create(currencies, "{\"Code\":\"EUR\"}");
        for (int index = 0; index < 3; index++) {
            create(rates, "{\"Currency\":" + euro + ",\"Value\":1.95}");
        }
        int dollar = create(currencies, "{\"Code\":\"USD\"}");
        create(rates, "{\"Currency\":" + dollar + ",\"Value\":1.7}");

        String many = refusalOf(currencies + "/" + euro);
        assertTrue(many.contains("Курс: 3 записа") && !many.contains("запис(а)"), "three references read in their plural form: " + many);
        String one = refusalOf(currencies + "/" + dollar);
        assertTrue(one.contains("Курс: 1 запис") && !one.contains("запис(а)"), "one reference reads in its singular form: " + one);
    }

    @Test
    void a_text_the_project_wrote_itself_is_kept_and_reported() {
        write("app.intent", INTENT);
        generate();
        String own = "{count} бр. {label}";
        write(BULGARIAN, BULGARIAN_BEFORE_PLURALS.formatted(own));

        generate();

        assertEquals(own, checks().get("deleteReference"), "the project's own translation is never overwritten");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PROBLEMS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.category == 'Model translations' && it.location.startsWith('/"
                                                         + PROJECT + "/') }.cause", hasItem(containsString("[checks.deleteReference]"))));
    }

    /**
     * A translator's trailing comma in the Bulgarian catalog (#9498): the Generate still writes the
     * English output, leaves the Bulgarian file as it is, and names it in the Problems view.
     */
    @Test
    void an_unreadable_catalog_in_another_language_does_not_stop_the_generate() {
        write("app.intent", INTENT);
        generate();
        String malformed = "{ \"rates-model\": { \"t\": { \"RATES_RATE\": \"Курс\", } } }";
        write(BULGARIAN, malformed);
        repository.removeResource(projectPath() + "/" + ENGLISH);

        generate();

        assertTrue(repository.getResource(projectPath() + "/" + ENGLISH)
                             .exists(),
                "the English catalog is written again");
        assertEquals(malformed, content(BULGARIAN), "the unreadable catalog is left as the translator wrote it");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PROBLEMS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.category == 'Model translations' && it.cause.startsWith('" + BULGARIAN
                                                         + " cannot be read (') }.size()", equalTo(1)));
    }

    private Map<String, Object> checks() {
        Map<String, Map<String, Map<String, Object>>> root =
                new Gson().fromJson(content(BULGARIAN), new TypeToken<Map<String, Map<String, Map<String, Object>>>>() {}.getType());
        return root.get(MODEL + "-model")
                   .get("checks");
    }

    private String refusalOf(String record) {
        AtomicReference<String> message = new AtomicReference<>();
        restAssuredExecutor.execute(() -> message.set(given().header("Accept-Language", "bg-BG")
                                                             .when()
                                                             .delete(record)
                                                             .then()
                                                             .statusCode(409)
                                                             .extract()
                                                             .path("message")));
        return message.get();
    }

    private int create(String controller, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                60);
        return id.get();
    }

    private void generate() {
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + PROJECT + "&path=app.intent")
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

    private void write(String fileName, String content) {
        String path = projectPath() + "/" + fileName;
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private String content(String fileName) {
        return new String(repository.getResource(projectPath() + "/" + fileName)
                                    .getContent(),
                StandardCharsets.UTF_8);
    }

    private static String projectPath() {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    }

    @AfterEach
    void cleanup() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))));
        if (repository.hasCollection(projectPath())) {
            repository.removeCollection(projectPath());
        }
    }
}
