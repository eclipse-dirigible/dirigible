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
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * On an update that leaves a following to-one out, the server keeps the stored record only while
 * its input is the stored one or the record is the user's own pick - one that differs from what the
 * stored input gives. A record that was followed follows the changed input: to its new match, to
 * its {@code otherwise:} or to none - dirigible #9634.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentRelationFollowsUpdateIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "followsupdate";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String ACCOUNTS = API + "/account/AccountController";
    private static final String RECEIPTS = API + "/receipt/ReceiptController";
    private static final String SLIPS = API + "/slip/SlipController";
    private static final String VOUCHERS = API + "/voucher/VoucherController";
    private static final long TIMEOUT_SECONDS = 90;

    private static final int NORTH = 1;
    private static final int SOUTH = 2;
    private static final int NONE = 1;
    private static final int FIRST = 2;
    private static final int SECOND = 3;

    /**
     * Declared last to first where one relation reads another, so the order is the server's to find.
     */
    private static final String INTENT_YAML = """
            name: followsupdate
            description: a followed relation follows its changed input, a picked one stays

            entities:
              - name: Team
                fields:
                  - { name: id,   type: integer, primaryKey: true }
                  - { name: name, type: string, length: 60 }
              - name: SettlementClass
                fields:
                  - { name: id,   type: integer, primaryKey: true }
                  - { name: name, type: string, length: 60 }
                relations:
                  - { name: Team, kind: manyToOne, to: Team }
              - name: Account
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20 }
                  - { name: note,   type: string, length: 60 }
                  - { name: days,   type: integer }
                relations:
                  - { name: Team, kind: manyToOne, to: Team, follows: "SettlementClass.Team" }
                  - name: SettlementClass
                    kind: manyToOne
                    to: SettlementClass
                    follows: { of: Parent.SettlementClass, otherwise: None }
                  - { name: Parent,          kind: manyToOne, to: Account, tree: true, follows: "longestPrefix(number)" }
              - name: Receipt
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: code,     type: string, length: 20 }
                  - { name: teamName, type: string, length: 60 }
                  - { name: date,     type: date }
                  - { name: due,      type: date, follows: "addDays(date, Account.days)" }
                relations:
                  - { name: Team,       kind: manyToOne, to: Team, follows: "Class.Team" }
                  - { name: Class,      kind: manyToOne, to: SettlementClass, follows: "Account.SettlementClass" }
                  - { name: Account,    kind: manyToOne, to: Account, follows: "lookup(number, code)" }
                  - { name: SecondTeam, kind: manyToOne, to: Team, follows: "lookup(name, teamName)" }
              - name: Slip
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                relations:
                  - { name: Team,    kind: manyToOne, to: Team, follows: "Class.Team" }
                  - { name: Class, kind: manyToOne, to: SettlementClass, readOnly: true, follows: "Account.SettlementClass" }
                  - { name: Account, kind: manyToOne, to: Account, follows: "lookup(number, code)" }
              - name: Voucher
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                relations:
                  - { name: Account, kind: manyToOne, to: Account, required: true, follows: "lookup(number, code)" }

            seeds:
              - name: teams
                entity: Team
                rows:
                  - { id: 1, name: North }
                  - { id: 2, name: South }
              - name: classes
                entity: SettlementClass
                rows:
                  - { id: 1, name: None, Team: 2 }
                  - { id: 2, name: First, Team: 1 }
                  - { id: 3, name: Second, Team: 2 }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @BeforeEach
    void deploy() {
        deployProject();
    }

    @Test
    void a_followed_record_follows_the_changed_number() {
        int parent = create(ACCOUNTS, "{\"Number\":\"7123\",\"SettlementClass\":" + FIRST + "}");
        int account = create(ACCOUNTS, "{\"Number\":\"71235\"}");
        assertAccount(account, parent, FIRST);
        assertEquals(NORTH, readInt(ACCOUNTS + "/" + account, "Team"));

        // What the form sends once the number matches nothing: the parent it cleared as null (#9569).
        update(ACCOUNTS, account, "\"Number\":\"7Q123\",\"Parent\":null");
        assertAccount(account, null, NONE);
        assertEquals(SOUTH, readInt(ACCOUNTS + "/" + account, "Team"), "the team of the otherwise: class");

        // Back to a match, to another match, and - the relations merely left out - to none again.
        update(ACCOUNTS, account, "\"Number\":\"71236\"");
        assertAccount(account, parent, FIRST);
        int other = create(ACCOUNTS, "{\"Number\":\"50\"}");
        update(ACCOUNTS, account, "\"Number\":\"501\"");
        assertAccount(account, other, NONE);
        update(ACCOUNTS, account, "\"Number\":\"7Q123\"");
        assertAccount(account, null, NONE);
    }

    @Test
    void the_users_own_pick_is_kept_and_a_sent_one_always_honoured() {
        int parent = create(ACCOUNTS, "{\"Number\":\"8123\",\"SettlementClass\":" + FIRST + "}");
        int picked = create(ACCOUNTS, "{\"Number\":\"40\"}");
        int account = create(ACCOUNTS, "{\"Number\":\"81235\",\"Parent\":" + picked + "}");
        assertAccount(account, picked, NONE);

        update(ACCOUNTS, account, "\"Number\":\"8Q123\"");
        assertAccount(account, picked, NONE);
        update(ACCOUNTS, account, "\"Number\":\"81236\"");
        assertAccount(account, picked, NONE);

        // Sent with the number: taken, and what reads through it follows it.
        update(ACCOUNTS, account, "\"Number\":\"8Q123\",\"Parent\":" + parent);
        assertAccount(account, parent, FIRST);
        // A class of the caller's own stays while its parent changes.
        update(ACCOUNTS, account, "\"Number\":\"8Q123\",\"Parent\":" + picked + ",\"SettlementClass\":" + FIRST);
        assertAccount(account, picked, FIRST);
        update(ACCOUNTS, account, "\"Number\":\"8Q123\",\"Parent\":" + create(ACCOUNTS, "{\"Number\":\"60\"}"));
        assertEquals(FIRST, readInt(ACCOUNTS + "/" + account, "SettlementClass"));
    }

    @Test
    void an_unchanged_input_keeps_the_stored_record_even_when_the_lookup_has_moved_on() {
        int parent = create(ACCOUNTS, "{\"Number\":\"9123\"}");
        int account = create(ACCOUNTS, "{\"Number\":\"912355\"}");
        assertAccount(account, parent, NONE);
        int closer = create(ACCOUNTS, "{\"Number\":\"91235\"}");

        update(ACCOUNTS, account, "\"Number\":\"912355\",\"Note\":\"renamed\"");
        assertAccount(account, parent, NONE);
        // The stored number gives the closer account by now, so the stored parent reads as a pick.
        update(ACCOUNTS, account, "\"Number\":\"9Q\"");
        assertAccount(account, parent, NONE);
        // A row that does stand where its number puts it follows on.
        int followed = create(ACCOUNTS, "{\"Number\":\"912356\"}");
        assertAccount(followed, closer, NONE);
        update(ACCOUNTS, followed, "\"Number\":\"91239\"");
        assertAccount(followed, parent, NONE);
    }

    @Test
    void an_input_the_update_writes_empty_gives_no_record() {
        int parent = create(ACCOUNTS, "{\"Number\":\"6123\"}");
        int account = create(ACCOUNTS, "{\"Number\":\"61235\"}");
        assertAccount(account, parent, NONE);
        // An ordinary field an update leaves out is written empty, as one the form emptied is.
        update(ACCOUNTS, account, "\"Note\":\"no number\"");
        assertNull(readString(ACCOUNTS + "/" + account, "Number"));
        assertAccount(account, null, NONE);
    }

    @Test
    void a_chain_is_followed_to_its_end_and_each_relation_by_its_own_input() {
        int a = create(ACCOUNTS, "{\"Number\":\"R10\",\"Days\":10,\"SettlementClass\":" + FIRST + "}");
        int b = create(ACCOUNTS, "{\"Number\":\"R20\",\"Days\":20,\"SettlementClass\":" + SECOND + "}");

        int receipt = create(RECEIPTS, "{\"Code\":\"R10\",\"TeamName\":\"North\",\"Date\":\"2026-03-01\"}");
        assertReceipt(receipt, a, FIRST, NORTH, NORTH);
        assertEquals("2026-03-11", readString(RECEIPTS + "/" + receipt, "Due"));

        update(RECEIPTS, receipt, "\"Code\":\"R20\",\"TeamName\":\"North\",\"Date\":\"2026-03-01\"");
        assertReceipt(receipt, b, SECOND, SOUTH, NORTH);
        assertEquals("2026-03-11", readString(RECEIPTS + "/" + receipt, "Due"), "a stored date is kept");
        update(RECEIPTS, receipt, "\"Code\":\"R20\",\"TeamName\":\"South\"");
        assertReceipt(receipt, b, SECOND, SOUTH, SOUTH);

        // A pick in the middle of the chain stays, and the end keeps reading through it.
        update(RECEIPTS, receipt, "\"Code\":\"R20\",\"TeamName\":\"South\",\"Class\":" + FIRST);
        assertReceipt(receipt, b, FIRST, NORTH, SOUTH);
        update(RECEIPTS, receipt, "\"Code\":\"99\",\"TeamName\":\"South\"");
        assertReceipt(receipt, null, FIRST, NORTH, SOUTH);
        update(RECEIPTS, receipt, "\"Code\":\"99\",\"TeamName\":\"nobody\"");
        assertReceipt(receipt, null, FIRST, NORTH, null);
    }

    @Test
    void a_relation_read_through_a_derived_one_follows_what_the_server_derives() {
        create(ACCOUNTS, "{\"Number\":\"S10\",\"SettlementClass\":" + FIRST + "}");
        create(ACCOUNTS, "{\"Number\":\"S20\",\"SettlementClass\":" + SECOND + "}");
        int slip = create(SLIPS, "{\"Code\":\"S10\"}");
        assertEquals(FIRST, readInt(SLIPS + "/" + slip, "Class"));
        assertEquals(NORTH, readInt(SLIPS + "/" + slip, "Team"));

        // The derived relation arrives with its stored value, as a form sends it back.
        update(SLIPS, slip, "\"Code\":\"S20\",\"Class\":" + FIRST);
        assertEquals(SECOND, readInt(SLIPS + "/" + slip, "Class"));
        assertEquals(SOUTH, readInt(SLIPS + "/" + slip, "Team"));
    }

    @Test
    void a_required_relation_that_would_become_empty_is_refused_and_nothing_is_stored() {
        int account = create(ACCOUNTS, "{\"Number\":\"V10\"}");
        int voucher = create(VOUCHERS, "{\"Code\":\"V10\"}");
        assertEquals(account, readInt(VOUCHERS + "/" + voucher, "Account"));

        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + voucher + ",\"Code\":\"99\"}")
                                                 .when()
                                                 .put(VOUCHERS + "/" + voucher)
                                                 .then()
                                                 .statusCode(400)
                                                 .body("field", equalTo("Account"))
                                                 .body("messageKey", endsWith(".checks.fieldRequired")),
                TIMEOUT_SECONDS);
        assertEquals("V10", readString(VOUCHERS + "/" + voucher, "Code"));
        assertEquals(account, readInt(VOUCHERS + "/" + voucher, "Account"));
    }

    private void assertAccount(int account, Integer parent, Integer settlementClass) {
        assertEquals(parent, readInt(ACCOUNTS + "/" + account, "Parent"), "Parent");
        assertEquals(settlementClass, readInt(ACCOUNTS + "/" + account, "SettlementClass"), "SettlementClass");
    }

    private void assertReceipt(int receipt, Integer account, Integer settlementClass, Integer team, Integer secondTeam) {
        assertEquals(account, readInt(RECEIPTS + "/" + receipt, "Account"), "Account");
        assertEquals(settlementClass, readInt(RECEIPTS + "/" + receipt, "Class"), "Class");
        assertEquals(team, readInt(RECEIPTS + "/" + receipt, "Team"), "Team");
        assertEquals(secondTeam, readInt(RECEIPTS + "/" + receipt, "SecondTeam"), "SecondTeam");
    }

    /** The number a record holds for a property, or {@code null} when it holds none. */
    private Integer readInt(String url, String property) {
        return read(url, property);
    }

    private String readString(String url, String property) {
        return read(url, property);
    }

    private <T> T read(String url, String property) {
        AtomicReference<T> value = new AtomicReference<>();
        restAssuredExecutor.execute(() -> value.set(given().when()
                                                           .get(url)
                                                           .then()
                                                           .statusCode(200)
                                                           .extract()
                                                           .<T>path(property)),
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

    private void update(String controller, int id, String properties) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + id + "," + properties + "}")
                                                 .when()
                                                 .put(controller + "/" + id)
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
