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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.restassured.path.json.JsonPath;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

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
 * A relation is printed by the text the generated views show it by (dirigible #9427).
 *
 * <p>
 * The views label a to-one relation's target by a {@code label:} expression, a {@code name} field,
 * the {@code DocumentTitle} field or the first string field; the print scaffold and the feeder knew
 * only the first three, so a document line pointing at a {@code Book} that has nothing but a
 * {@code title} printed without its lines. Each model is generated and published, a loan with two
 * lines is created, the loan is fed by its generated feeder - the call the Print action makes - and
 * printed through the seeded template; both titles are read back from the PDF.
 */
class IntentPrintRelationLabelIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "print-relation-label";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/library/api";
    private static final String FEEDER = "/services/java/" + PROJECT + "/gen/events/library/LoanPrintFeeder/";
    private static final String PRINT = "/services/print/Loan?lang=en";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: library
            entities:
              - name: Member
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
              - name: Book
            %s
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 100 }
              - name: Loan
                function: Document
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20, function: DocumentTitle }
                relations:
                  - { name: Member, kind: manyToOne, to: Member, required: true }
              - name: LoanItem
                function: DocumentItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Loan, kind: manyToOne, to: Loan, composition: true, required: true }
                  - { name: Book, kind: manyToOne, to: Book, required: true }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_book_labelled_by_its_first_string_field_prints_by_that_title() throws IOException {
        generateAndPublish("");

        assertBothTitlesPrint();
    }

    @Test
    void a_book_labelled_by_an_expression_prints_by_that_label() throws IOException {
        generateAndPublish("    label: \"{title}\"");

        assertBothTitlesPrint();
    }

    private void assertBothTitlesPrint() throws IOException {
        int member = create("/member/MemberController", "{\"Name\":\"Ann\"}");
        int dune = create("/book/BookController", "{\"Title\":\"Dune\"}");
        int ulysses = create("/book/BookController", "{\"Title\":\"Ulysses\"}");
        int loan = create("/loan/LoanController", "{\"Number\":\"L-1\",\"Member\":" + member + "}");
        create("/loan/LoanItemController", "{\"Loan\":" + loan + ",\"Book\":" + dune + "}");
        create("/loan/LoanItemController", "{\"Loan\":" + loan + ",\"Book\":" + ulysses + "}");

        AtomicReference<String> payload = new AtomicReference<>();
        restAssuredExecutor.execute(() -> payload.set(given().when()
                                                             .get(FEEDER + loan)
                                                             .then()
                                                             .statusCode(200)
                                                             .extract()
                                                             .asString()),
                TIMEOUT_SECONDS);
        List<String> labels = JsonPath.from(payload.get())
                                      .getList("items.Book.__label");
        assertTrue(labels.containsAll(List.of("Dune", "Ulysses")), "the lines' Books are fed by their label; payload: " + payload.get());

        AtomicReference<byte[]> pdf = new AtomicReference<>();
        restAssuredExecutor.execute(() -> pdf.set(given().contentType("application/json")
                                                         .body(payload.get())
                                                         .when()
                                                         .post(PRINT)
                                                         .then()
                                                         .statusCode(200)
                                                         .contentType("application/pdf")
                                                         .extract()
                                                         .asByteArray()),
                TIMEOUT_SECONDS);
        try (PDDocument document = Loader.loadPDF(pdf.get())) {
            String text = new PDFTextStripper().getText(document);
            assertTrue(text.contains("Dune") && text.contains("Ulysses"), "the printed loan carries both lines: " + text);
        }
    }

    private int create(String controller, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(API + controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void generateAndPublish(String bookLabel) {
        String intent = String.format(INTENT_YAML, bookLabel);
        String path = PROJECT_PATH + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(intent.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, intent.getBytes(StandardCharsets.UTF_8));
        }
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
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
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
