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
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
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

import io.restassured.response.Response;

/**
 * An export's file does not depend on who runs it (#9159): without {@code languages:} it holds the
 * base values of a multilingual source - read directly or through a relation - whatever the
 * caller's {@code Accept-Language}, and from code too; with {@code languages:} a run picks one of
 * them, the first by default, its file holds that language's values, its ledger row and file name
 * record it, and a language outside them is refused before anything runs.
 */
class IntentExportLanguageIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "exportlanguage";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String EXPORTS = "/services/java/" + PROJECT + "/gen/events/" + PROJECT;
    private static final String LEDGER = API + "/exportrun/ExportRunController";

    private static final String BASE = "BG;Bulgaria\nDE;Germany\n";
    private static final String BULGARIAN = "BG;България\nDE;Германия\n";

    private static final String INTENT_YAML = """
            name: exportlanguage
            languages: [en, bg]
            entities:
              - name: Country
                multilingual: true
                fields:
                  - { name: id,   type: integer, primaryKey: true }
                  - { name: code, type: string, length: 2, translatable: false }
                  - { name: name, type: string, length: 100 }
              - name: Shipment
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: reference, type: string, length: 20 }
                relations:
                  - { name: country, kind: manyToOne, to: Country }
              - name: ExportRun
            exports:
              - name: CountryList
                source: Country
                format: delimited
                delimiter: ';'
                lineEnding: lf
                ledger: ExportRun
                records:
                  - type: line
                    fields: [{ from: code }, { from: name }]
              - name: CountryFeed
                source: Country
                format: delimited
                delimiter: ';'
                lineEnding: lf
                ledger: ExportRun
                languages: [bg, en]
                fileName: "countries-{language}.csv"
                records:
                  - type: line
                    fields: [{ from: code }, { from: name }]
              - name: ShipmentList
                source: Shipment
                format: delimited
                delimiter: ';'
                lineEnding: lf
                ledger: ExportRun
                records:
                  - type: line
                    fields: [{ from: reference }, { from: country.name }]
            seeds:
              - name: countries
                entity: Country
                rows:
                  - { id: 1, code: BG, name: Bulgaria }
                  - { id: 2, code: DE, name: Germany }
              - name: countries-bg
                entity: Country
                language: bg
                rows:
                  - { id: 1, name: "България" }
                  - { id: 2, name: "Германия" }
            """;

    /** Hand-written code calling an export bean, under a Bulgarian request of its own. */
    private static final String EXPORT_RUNNER = """
            package custom;

            import java.util.Map;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.Get;

            import gen.events.exportlanguage.CountryListExport;

            @Controller
            @Component
            public class CountryListRunner {

                private final CountryListExport export;

                public CountryListRunner(CountryListExport export) {
                    this.export = export;
                }

                @Get("/countries")
                public String countries() {
                    return String.valueOf(export.run(Map.of()).Id);
                }
            }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void an_export_holds_the_values_of_its_runs_language_never_the_callers() {
        generateProject();
        writeProjectFile("custom/CountryListRunner.java", EXPORT_RUNNER);
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        // The overlay is live: the entity's own controller answers a Bulgarian caller in Bulgarian.
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "bg-BG")
                                                 .when()
                                                 .get(API + "/country/CountryController/1")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Name", equalTo("България")),
                90);

        // No languages declared: the base values, whoever downloads it, and from code too.
        assertEquals(BASE, text(download(EXPORTS + "/CountryListExport/download", "bg-BG", 200)));
        assertEquals(BASE, text(download(EXPORTS + "/CountryListExport/download", "en", 200)));
        String runId = text(download("/services/java/" + PROJECT + "/custom/CountryListRunner/countries", "bg-BG", 200));
        assertEquals(BASE, text(download(LEDGER + "/" + runId + "/download", null, 200)));
        // ... and a relation's translated value too, read through the export's own hop.
        create(API + "/shipment/ShipmentController", "{\"Reference\":\"S-1\",\"Country\":1}");
        assertEquals("S-1;Bulgaria\n", text(download(EXPORTS + "/ShipmentListExport/download", "bg-BG", 200)));

        // Languages declared: the run's language, whatever the caller's - the first when it names none.
        Response bulgarian = download(EXPORTS + "/CountryFeedExport/download?language=bg", "en", 200);
        assertEquals(BULGARIAN, text(bulgarian));
        assertTrue(bulgarian.getHeader("Content-Disposition")
                            .contains("countries-bg.csv"),
                bulgarian.getHeader("Content-Disposition"));
        assertEquals("bg", ledgerRun(bulgarian).get("Language"));
        Response english = download(EXPORTS + "/CountryFeedExport/download?language=en", "bg-BG", 200);
        assertEquals(BASE, text(english));
        assertEquals("en", ledgerRun(english).get("Language"));
        assertEquals(BULGARIAN, text(download(EXPORTS + "/CountryFeedExport/download", "en", 200)));

        // A language the file is not written in is refused before anything runs, in the caller's language.
        int recorded = ledgerRuns().size();
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "bg-BG")
                                                 .when()
                                                 .get(EXPORTS + "/CountryFeedExport/download?language=de")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("messageKey", equalTo("application-core:generated.checks.exportLanguageNotOffered"))
                                                 .body("message", equalTo("Файлът не се записва на [de] - изберете един от bg, en.")),
                90);
        assertEquals(recorded, ledgerRuns().size(), "a refused language must not record a run");
        assertNull(ledgerRuns().stream()
                               .filter(run -> "CountryList".equals(run.get("Export")))
                               .findFirst()
                               .orElseThrow()
                               .get("Language"),
                "an export written in no chosen language records none");
    }

    private static String text(Response response) {
        return new String(response.asByteArray(), StandardCharsets.UTF_8);
    }

    private Map<String, Object> ledgerRun(Response download) {
        AtomicReference<Map<String, Object>> run = new AtomicReference<>();
        restAssuredExecutor.execute(() -> run.set(given().when()
                                                         .get(LEDGER + "/" + download.getHeader("X-Export-Run"))
                                                         .then()
                                                         .statusCode(200)
                                                         .extract()
                                                         .jsonPath()
                                                         .getMap("$")),
                90);
        return run.get();
    }

    private List<Map<String, Object>> ledgerRuns() {
        AtomicReference<List<Map<String, Object>>> runs = new AtomicReference<>();
        restAssuredExecutor.execute(() -> runs.set(given().when()
                                                          .get(LEDGER)
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("$")),
                90);
        return runs.get();
    }

    private Response download(String url, String language, int status) {
        AtomicReference<Response> response = new AtomicReference<>();
        restAssuredExecutor.execute(() -> response.set((language == null ? given() : given().header("Accept-Language", language)).when()
                                                                                                                                 .get(url)
                                                                                                                                 .then()
                                                                                                                                 .statusCode(
                                                                                                                                         status)
                                                                                                                                 .extract()
                                                                                                                                 .response()),
                90);
        return response.get();
    }

    private void create(String url, String body) {
        restAssuredExecutor.execute(() -> given().contentType("application/json; charset=UTF-8")
                                                 .body(body.getBytes(StandardCharsets.UTF_8))
                                                 .when()
                                                 .post(url)
                                                 .then()
                                                 .statusCode(200),
                90);
    }

    private void generateProject() {
        writeProjectFile("app.intent", INTENT_YAML);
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

    private void writeProjectFile(String relativePath, String content) {
        String path = PROJECT_PATH + "/" + relativePath;
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void publishProject() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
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
    }
}
