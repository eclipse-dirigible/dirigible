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
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * A text a posting writes into a record is a catalog message, written in the application's language
 * (#9697). The application's default language is bg and its bg catalog translates the invoice
 * posting's note: the entry an en user's invoice books carries the bg note with the number filled.
 * The payment posting's note has no bg translation, so its entry carries the authored text.
 */
class IntentWrittenTextLanguageIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "writtentexts";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String INVOICES = API + "/invoice/InvoiceController";
    private static final String PAYMENTS = API + "/payment/PaymentController";
    private static final String ENTRIES = API + "/journalentry/JournalEntryController";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: writtentexts
            description: a text a posting writes is written in the application's language
            languages: [en, bg]

            entities:
              - name: Invoice
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20 }
              - name: Payment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20 }
              - name: JournalEntry
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 200 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice }
                  - { name: Payment, kind: manyToOne, to: Payment }
              - name: JournalLine
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: JournalEntry, kind: manyToOne, to: JournalEntry, composition: true, required: true }

            postings:
              - name: invoicePosting
                event: { onCreate: Invoice }
                creates: JournalEntry
                backReference: Invoice
                map: { note: "Sales invoice {number}" }
                items:
                  - { amount: "1" }
              - name: paymentPosting
                event: { onCreate: Payment }
                creates: JournalEntry
                backReference: Payment
                map: { note: "Customer payment {number}" }
                items:
                  - { amount: "1" }
            """;

    /** A translator's bg catalog: the invoice posting's note is translated, the payment's is not. */
    private static final String BG_CATALOG = """
            {
              "writtentexts-model": {
                "postings": {
                  "invoicePosting": {
                    "note": "Фактура за продажба {number}"
                  }
                }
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
    void a_posting_writes_its_text_in_the_applications_language() {
        generateProject();
        writeProjectFile("i18n/bg-BG/writtentexts.model.json", BG_CATALOG);
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
        // The application's language is bg; IntegrationTest restores the offered languages afterwards.
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "bg,en");

        // Raised by a user working in en: the record's text is the application's, not the writer's.
        int invoice = create(INVOICES, "{\"Number\":\"INV-7\"}");
        assertEntryNote("Invoice == " + invoice, "Фактура за продажба INV-7");

        int payment = create(PAYMENTS, "{\"Number\":\"PAY-3\"}");
        assertEntryNote("Payment == " + payment, "Customer payment PAY-3");
    }

    private void assertEntryNote(String condition, String note) {
        String ofSource = "findAll { it." + condition + " }";
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "en")
                                                 .when()
                                                 .get(ENTRIES)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(ofSource, hasSize(1))
                                                 .body(ofSource + "[0].Note", equalTo(note)),
                TIMEOUT_SECONDS);
    }

    private int create(String controller, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .header("Accept-Language", "en")
                                                        .body(body)
                                                        .when()
                                                        .post(controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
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

    private void publishProject() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private void writeProjectFile(String fileName, String content) {
        String path = PROJECT_PATH + "/" + fileName;
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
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
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
