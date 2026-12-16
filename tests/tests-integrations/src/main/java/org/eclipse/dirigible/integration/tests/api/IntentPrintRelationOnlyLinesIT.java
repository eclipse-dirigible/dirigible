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

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.restassured.path.json.JsonPath;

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
 * A document whose line entity is nothing but its relations prints its lines (dirigible #9409).
 *
 * <p>
 * The generated standard print template gave the items table one column per plain field of the
 * line, so a line made of its composition back-reference and a to-one relation got a table without
 * columns, and FOP refused the first row without cells ({@code "fo:table-row" is missing child
 * elements}). The model is generated and published, a loan with one line is created, and the loan
 * is printed from what its generated feeder serves - the two calls the Print action makes - through
 * the template the generation seeded.
 */
class IntentPrintRelationOnlyLinesIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "print-relation-lines";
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
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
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
    void a_loan_whose_lines_are_only_relations_prints_with_its_lines() {
        generateAndPublish();

        int member = create("/member/MemberController", "{\"Name\":\"Ann\"}");
        int book = create("/book/BookController", "{\"Name\":\"Dune\"}");
        int loan = create("/loan/LoanController", "{\"Number\":\"L-1\",\"Member\":" + member + "}");
        create("/loan/LoanItemController", "{\"Loan\":" + loan + ",\"Book\":" + book + "}");

        AtomicReference<String> payload = new AtomicReference<>();
        restAssuredExecutor.execute(() -> payload.set(given().when()
                                                             .get(FEEDER + loan)
                                                             .then()
                                                             .statusCode(200)
                                                             .extract()
                                                             .asString()),
                TIMEOUT_SECONDS);
        assertEquals("Dune", JsonPath.from(payload.get())
                                     .getString("items[0].Book.__label"),
                "the line's Book is fed by its label; payload: " + payload.get());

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
        assertEquals("%PDF", new String(pdf.get(), 0, 4, StandardCharsets.ISO_8859_1), "the loan prints with its line");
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

    private void generateAndPublish() {
        String path = PROJECT_PATH + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, INTENT_YAML.getBytes(StandardCharsets.UTF_8));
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
