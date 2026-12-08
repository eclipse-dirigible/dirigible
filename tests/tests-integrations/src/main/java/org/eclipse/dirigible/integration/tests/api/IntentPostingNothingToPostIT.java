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
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;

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
import org.springframework.test.annotation.DirtiesContext;

/**
 * A source that derives no posting item is not posted (dirigible #9071): a depreciation whose
 * accounting amount is used up while its tax amount runs on books nothing, so it must leave no
 * entry behind.
 *
 * <p>
 * The handler used to save the entry's header whatever the derived list held - an empty draft with
 * a number drawn from the series. The entry here is numbered, so a header saved and taken back
 * would still show as a gap between the numbers of the entries posted before and after it.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentPostingNothingToPostIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "nopost";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String DEPRECIATIONS = API + "/depreciation/DepreciationController";
    private static final String ENTRIES = API + "/entry/EntryController";
    private static final String LINES = API + "/entry/EntryLineController";
    private static final long TIMEOUT_SECONDS = 90;
    /** The posting handlers run off the source's topics, after the commit. */
    private static final long POSTING_TIMEOUT_SECONDS = 30;

    private static final String NUMBERS_JSON = "{\"series\": [{\"name\": \"Depreciation Entry\", \"prefix\": \"DE-\", \"size\": 8}]}";

    private static final String INTENT_YAML = """
            name: nopost
            description: a posting whose every item row is guarded - a source that qualifies for none is not posted

            entities:
              - name: Depreciation
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: amount,    type: decimal, precision: 18, scale: 2 }
                  - { name: taxAmount, type: decimal, precision: 18, scale: 2 }

              - name: Entry
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 100, number: { series: Depreciation Entry, stampOn: create } }
                relations:
                  - { name: Depreciation, kind: manyToOne, to: Depreciation }

              - name: EntryLine
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Entry, kind: manyToOne, to: Entry, composition: true, required: true }

            postings:
              - name: depreciationPosting
                event: { onCreate: Depreciation }
                creates: Entry
                backReference: Depreciation
                items:
                  - { debit: "Amount",  when: "Amount != 0" }
                  - { credit: "Amount", when: "Amount != 0" }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_source_that_derives_no_item_leaves_no_entry_and_draws_no_number() {
        writeProjectFile("app.intent", INTENT_YAML);
        writeProjectFile("nopost.numbers", NUMBERS_JSON);
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int first = create("{\"Amount\":100,\"TaxAmount\":100}");
        int firstEntry = onlyEntryOf(first);
        assertLines(firstEntry, List.of(100.0f), List.of(100.0f));

        // The accounting plan is used up: nothing to book, at the create and at an edit that still
        // books nothing.
        int usedUp = create("{\"Amount\":0,\"TaxAmount\":40}");
        update(usedUp, "{\"Amount\":0,\"TaxAmount\":50}");

        // One listener per topic delivers in order, so the entry of a later create means the used-up
        // one's create was handled before it.
        int second = create("{\"Amount\":70,\"TaxAmount\":70}");
        int secondEntry = onlyEntryOf(second);
        assertLines(secondEntry, List.of(70.0f), List.of(70.0f));
        assertEntriesOf(usedUp, 0);
        assertEquals(sequenceOf(firstEntry) + 1, sequenceOf(secondEntry),
                "a source that books nothing must not draw a number from the entry's series");

        // The source is corrected: nobody posted it yet, so this edit does - with the next number, the
        // edit that booked nothing having drawn none either.
        update(usedUp, "{\"Amount\":30,\"TaxAmount\":50}");
        int correctedEntry = onlyEntryOf(usedUp);
        assertLines(correctedEntry, List.of(30.0f), List.of(30.0f));
        assertEquals(sequenceOf(secondEntry) + 1, sequenceOf(correctedEntry), "the edit that booked nothing must not have drawn a number");

        // A live entry is another matter: edited down to nothing, it is rewritten to no lines rather
        // than left with the amounts of the previous edit - and it stays the source's one entry.
        update(usedUp, "{\"Amount\":0,\"TaxAmount\":50}");
        assertLines(correctedEntry, List.of(), List.of());
        update(usedUp, "{\"Amount\":45,\"TaxAmount\":50}");
        assertLines(correctedEntry, List.of(45.0f), List.of(45.0f));
        assertEntriesOf(usedUp, 1);
        assertEntriesOf(first, 1);
        assertEntriesOf(second, 1);
    }

    /** The entry's debit and credit amounts. */
    private void assertLines(int entry, List<Float> debits, List<Float> credits) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(LINES + "?Entry=" + entry)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("", hasSize(debits.size() + credits.size()))
                                                 .body("findAll { it.Debit != null }.Debit", containsInAnyOrder(debits.toArray()))
                                                 .body("findAll { it.Credit != null }.Credit", containsInAnyOrder(credits.toArray())),
                POSTING_TIMEOUT_SECONDS);
    }

    private void assertEntriesOf(int depreciation, int count) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ENTRIES)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.Depreciation == " + depreciation + " }", hasSize(count)),
                POSTING_TIMEOUT_SECONDS);
    }

    /**
     * The single entry posted for the depreciation. The back-reference is a plain association, so the
     * list endpoint ignores a {@code ?Depreciation=} filter and the rows are picked out here.
     */
    private int onlyEntryOf(int depreciation) {
        String ofSource = "findAll { it.Depreciation == " + depreciation + " }";
        AtomicInteger entry = new AtomicInteger();
        restAssuredExecutor.execute(() -> entry.set(given().when()
                                                           .get(ENTRIES)
                                                           .then()
                                                           .statusCode(200)
                                                           .body(ofSource, hasSize(1))
                                                           .extract()
                                                           .jsonPath()
                                                           .getInt(ofSource + "[0].Id")),
                POSTING_TIMEOUT_SECONDS);
        return entry.get();
    }

    /** The sequence part of the entry's number - {@code DE-00007} reads 7. */
    private int sequenceOf(int entry) {
        AtomicReference<String> number = new AtomicReference<>();
        restAssuredExecutor.execute(() -> number.set(given().when()
                                                            .get(ENTRIES + "/" + entry)
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .path("Number")),
                TIMEOUT_SECONDS);
        return Integer.parseInt(number.get()
                                      .substring("DE-".length()));
    }

    private int create(String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(DEPRECIATIONS)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void update(int depreciation, String body) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .put(DEPRECIATIONS + "/" + depreciation)
                                                 .then()
                                                 .statusCode(200));
    }

    private void generateProject() {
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
