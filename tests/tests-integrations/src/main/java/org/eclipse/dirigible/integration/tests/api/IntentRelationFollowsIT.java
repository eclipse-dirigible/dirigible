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
import static org.junit.jupiter.api.Assertions.assertNull;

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
 * A to-one that follows a lookup is filled by the server only where it arrives empty - dirigible
 * #9326.
 *
 * <p>
 * {@code Parent: longestPrefix(number)} on an account takes the account whose number is the longest
 * proper prefix of the typed one, {@code Category: lookup(id, substring(number, 1, 1))} the
 * category whose key is the first digit, and {@code SettlementClass: Parent.SettlementClass} the
 * class of the parent that was just found. A create that sends a value keeps it, no match leaves
 * the field empty, and an update that leaves a value out keeps the stored one.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentRelationFollowsIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "relationfollows";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String ACCOUNTS = API + "/account/AccountController";
    private static final String CATEGORIES = API + "/category/CategoryController";
    private static final String CLASSES = API + "/settlementclass/SettlementClassController";
    private static final String RECEIPTS = API + "/receipt/ReceiptController";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: relationfollows
            description: an account follows its parent, category and settlement class until someone picks them

            entities:
              - name: Category
                fields:
                  - { name: id,   type: integer, primaryKey: true }
                  - { name: name, type: string, length: 60 }
              - name: SettlementClass
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 60 }
              - name: Account
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20 }
                relations:
                  - { name: Parent,          kind: manyToOne, to: Account, tree: true, follows: "longestPrefix(number)" }
                  - { name: SettlementClass, kind: manyToOne, to: SettlementClass, follows: "Parent.SettlementClass" }
                  - { name: Category,        kind: manyToOne, to: Category, follows: "lookup(id, substring(number, 1, 1))" }
              - name: Receipt
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                relations:
                  - { name: Account, kind: manyToOne, to: Account, follows: "lookup(number, code)" }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_create_without_the_relations_gets_the_followed_records_and_a_sent_one_is_kept() {
        deployProject();
        int five = create(CATEGORIES, "{\"Id\":5,\"Name\":\"Expenses\"}");
        int standard = create(CLASSES, "{\"Name\":\"Standard\"}");
        int other = create(CLASSES, "{\"Name\":\"Other\"}");
        int fifty = create(ACCOUNTS, "{\"Number\":\"50\",\"SettlementClass\":" + standard + "}");
        assertEquals(five, readInt(ACCOUNTS + "/" + fifty, "Category"));
        assertNull(readInt(ACCOUNTS + "/" + fifty, "Parent"), "no account is a prefix of 50");

        // The longest existing prefix, not the shortest, and the class of the parent found.
        int fiveOhEight = create(ACCOUNTS, "{\"Number\":\"508\"}");
        assertEquals(fifty, readInt(ACCOUNTS + "/" + fiveOhEight, "Parent"));
        assertEquals(standard, readInt(ACCOUNTS + "/" + fiveOhEight, "SettlementClass"));
        int fiveOhEightyOne = create(ACCOUNTS, "{\"Number\":\"5081\"}");
        assertEquals(fiveOhEight, readInt(ACCOUNTS + "/" + fiveOhEightyOne, "Parent"));
        assertEquals(standard, readInt(ACCOUNTS + "/" + fiveOhEightyOne, "SettlementClass"),
                "the class follows the parent the lookup has just found");
        assertEquals(five, readInt(ACCOUNTS + "/" + fiveOhEightyOne, "Category"));

        // Sent: kept, whatever the lookup says.
        int own = create(ACCOUNTS, "{\"Number\":\"5082\",\"Parent\":" + fifty + ",\"SettlementClass\":" + other + "}");
        assertEquals(fifty, readInt(ACCOUNTS + "/" + own, "Parent"));
        assertEquals(other, readInt(ACCOUNTS + "/" + own, "SettlementClass"));

        // No match leaves it empty.
        int unmatched = create(ACCOUNTS, "{\"Number\":\"7000\"}");
        assertNull(readInt(ACCOUNTS + "/" + unmatched, "Parent"));
        assertNull(readInt(ACCOUNTS + "/" + unmatched, "Category"), "there is no category 7");
        assertNull(readInt(ACCOUNTS + "/" + unmatched, "SettlementClass"));

        // An update that leaves a relation out keeps the one the row holds.
        update(ACCOUNTS + "/" + fiveOhEightyOne, "{\"Id\":" + fiveOhEightyOne + ",\"Number\":\"5081\"}");
        assertEquals(fiveOhEight, readInt(ACCOUNTS + "/" + fiveOhEightyOne, "Parent"));
        assertEquals(five, readInt(ACCOUNTS + "/" + fiveOhEightyOne, "Category"));
    }

    @Test
    void renumbering_a_row_to_an_extension_of_its_own_number_does_not_make_it_its_own_parent() {
        deployProject();
        int account = create(ACCOUNTS, "{\"Number\":\"7692399\"}");
        assertNull(readInt(ACCOUNTS + "/" + account, "Parent"));

        // The stored number 7692399 is a proper prefix of the new one: the row must not find itself.
        update(ACCOUNTS + "/" + account, "{\"Id\":" + account + ",\"Number\":\"76923998\"}");
        assertNull(readInt(ACCOUNTS + "/" + account, "Parent"), "a row never follows itself");

        // Another row that is a prefix is still followed on update.
        int prefix = create(ACCOUNTS, "{\"Number\":\"769\"}");
        update(ACCOUNTS + "/" + account, "{\"Id\":" + account + ",\"Number\":\"769239988\"}");
        assertEquals(prefix, readInt(ACCOUNTS + "/" + account, "Parent"));
    }

    @Test
    void a_relation_may_follow_a_lookup_by_a_field_that_is_not_the_key() {
        deployProject();
        int account = create(ACCOUNTS, "{\"Number\":\"1200\"}");
        int receipt = create(RECEIPTS, "{\"Code\":\"1200\"}");
        assertEquals(account, readInt(RECEIPTS + "/" + receipt, "Account"));
        assertNull(readInt(RECEIPTS + "/" + create(RECEIPTS, "{\"Code\":\"1201\"}"), "Account"));
        // Two accounts sharing the typed number are no match: the server does not pick one.
        create(ACCOUNTS, "{\"Number\":\"1200\"}");
        assertNull(readInt(RECEIPTS + "/" + create(RECEIPTS, "{\"Code\":\"1200\"}"), "Account"));
    }

    /** The number a record holds for a property, or {@code null} when it holds none. */
    private Integer readInt(String url, String property) {
        AtomicReference<Integer> value = new AtomicReference<>();
        restAssuredExecutor.execute(() -> value.set(given().when()
                                                           .get(url)
                                                           .then()
                                                           .statusCode(200)
                                                           .extract()
                                                           .path(property)),
                TIMEOUT_SECONDS);
        return value.get();
    }

    private int create(String url, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(url)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void update(String url, String body) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .put(url)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    private void deployProject() {
        writeIntent();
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

    private void writeIntent() {
        String path = PROJECT_PATH + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, INTENT_YAML.getBytes(StandardCharsets.UTF_8));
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
