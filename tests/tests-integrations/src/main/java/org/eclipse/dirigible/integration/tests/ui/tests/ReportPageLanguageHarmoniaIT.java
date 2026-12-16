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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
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

/**
 * A report page reads its rows in the language chosen in Settings, not the browser's (issue #9357).
 * <p>
 * The page carried a fetch client of its own that sent no language, so the multilingual data
 * overlay answered the browser's {@code Accept-Language}: with Settings on Bulgarian and an English
 * browser - the test browser's - a status read "SUBMITTED" on the report page while the same report
 * read through REST in Bulgarian answered "Подаден". The page now calls through the shell's
 * {@code App.services.api}, which sends the Region & Language setting.
 */
class ReportPageLanguageHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;
    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "report-language-it";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String REPORT_PAGE = "/services/web/" + PROJECT + "/gen/receiptsbystatus/reports/ReceiptsByStatus/index.html";
    private static final String LANGUAGE_KEY = "codbex.harmonia.language";

    private static final String INTENT_YAML = """
            name: reportlanguage
            languages: [en, bg]
            entities:
              - name: ReceiptStatus
                kind: setting
                multilingual: true
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 40 }
              - name: Receipt
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 40 }
                relations:
                  - { name: status, kind: manyToOne, to: ReceiptStatus }
            reports:
              - name: ReceiptsByStatus
                source: Receipt
                dimensions: [status]
                measures: ["count(*)"]
            seeds:
              - name: receipt-statuses
                entity: ReceiptStatus
                rows:
                  - { id: 1, name: SUBMITTED }
                  - { id: 2, name: POSTED }
              - name: receipt-statuses-bg
                entity: ReceiptStatus
                language: bg
                rows:
                  - { id: 1, name: "Подаден" }
                  - { id: 2, name: "Осчетоводен" }
              - name: receipts
                entity: Receipt
                rows:
                  - { id: 1, number: R-1, status: 1 }
                  - { id: 2, number: R-2, status: 2 }
            """;

    /** The report table's cells, joined by |, or empty while it has none. */
    private static final String CELLS =
            "return Array.from(document.querySelectorAll('tbody td')).map(td => td.textContent.trim()).join('|');";

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void the_report_page_reads_its_rows_in_the_language_chosen_in_settings() {
        generateAndPublish();
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");

        ide.openHomePage();
        Selenide.executeJavaScript("localStorage.setItem('" + LANGUAGE_KEY + "', 'bg');");
        browser.openPath(REPORT_PAGE);
        String bulgarian = cellsOnceTheyShow("Подаден");
        assertTrue(bulgarian.contains("Подаден") && bulgarian.contains("Осчетоводен"),
                "with Settings on Bulgarian the report must read the statuses in Bulgarian under an English browser: " + bulgarian);
        assertFalse(bulgarian.contains("SUBMITTED"), "no English status may remain: " + bulgarian);

        Selenide.executeJavaScript("localStorage.setItem('" + LANGUAGE_KEY + "', 'en');");
        Selenide.refresh();
        String english = cellsOnceTheyShow("SUBMITTED");
        assertTrue(english.contains("SUBMITTED") && english.contains("POSTED"),
                "with Settings on English the same report must read the English statuses: " + english);
    }

    private String cellsOnceTheyShow(String expected) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value;
        do {
            value = Selenide.executeJavaScript(CELLS);
            if (value != null && value.contains(expected)) {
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
