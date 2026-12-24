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
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import org.eclipse.dirigible.tests.framework.logging.LogsAsserter;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import ch.qos.logback.classic.Level;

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
    private static final String SHIFTS = API + "/shift/ShiftController";
    private static final String PASSES = API + "/pass/PassController";
    private static final String SITES = API + "/site/SiteController";
    private static final String TAGS = API + "/tag/TagController";
    private static final String BADGES = API + "/badge/BadgeController";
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
            languages: [en, bg]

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
              - name: WorkOrder
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 20 }
                relations:
                  - { name: Team, kind: manyToOne, to: Team }
              - name: Shift
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 20 }
                relations:
                  - { name: WorkOrder, kind: manyToOne, to: WorkOrder, readOnly: true }
                  - { name: Team,      kind: manyToOne, to: Team, required: true, follows: "WorkOrder.Team" }
                  - { name: Lead,      kind: manyToOne, to: Team, readOnly: true, follows: "WorkOrder.Team" }
              - name: Pass
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20, normalize: upper }
                relations:
                  - { name: Account, kind: manyToOne, to: Account, required: true, follows: "lookup(number, code)" }
              - name: Site
                multilingual: true
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 60 }
                relations:
                  - { name: Team, kind: manyToOne, to: Team, required: true, follows: "lookup(name, name)" }
              - name: Badge
                imports: |
                  import custom.BadgeCodeAction;
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 20 }
                  - { name: code, type: string, length: 20, calculatedActionOnUpdate: BadgeCodeAction }
                relations:
                  - { name: Account, kind: manyToOne, to: Account, required: true, follows: "lookup(number, code)" }
              - name: Tag
                imports: |
                  import custom.TagCodeAction;
                  import custom.TagSourceAction;
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 20 }
                  - { name: code, type: string, length: 20, calculatedActionOnUpdate: TagCodeAction }
                relations:
                  - { name: Source, kind: manyToOne, to: SettlementClass, calculatedActionOnUpdate: TagSourceAction }
                  - { name: Team,   kind: manyToOne, to: Team, follows: "lookup(name, code)" }
                  - { name: Backup, kind: manyToOne, to: Team, follows: { of: "lookup(name, code)", otherwise: South } }
                  - { name: Lead,   kind: manyToOne, to: Team, follows: "Source.Team" }

            tools:
              - name: change_account
                description: Changes the number of an account.
                update: Account
                fields: [number]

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
              - name: tags
                entity: Tag
                rows:
                  - { id: 1, note: empty,  code: North, Source: 2 }
                  - { id: 2, note: filled, code: North, Source: 2, Team: 1, Backup: 1, Lead: 1 }
              - name: workorders
                entity: WorkOrder
                rows:
                  - { id: 1, note: north, Team: 1 }
                  - { id: 2, note: south, Team: 2 }
              - name: shifts
                entity: Shift
                rows:
                  - { id: 1, note: first,  WorkOrder: 1, Team: 1, Lead: 1 }
                  - { id: 2, note: second, WorkOrder: 1, Team: 1, Lead: 1 }
              - name: sites
                entity: Site
                rows:
                  - { id: 1, name: North, Team: 1 }
              - name: sites-bg
                entity: Site
                language: bg
                rows:
                  - { id: 1, name: "Север" }
            """;

    /** Computes the code an update stores, after the relation that follows it. */
    private static final String BADGE_CODE_ACTION = """
            package custom;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.db.CalculatedField;

            import gen.followsupdate.data.badge.BadgeEntity;

            @Component
            public class BadgeCodeAction implements CalculatedField<BadgeEntity, String> {

                @Override
                public String calculate(BadgeEntity badge) {
                    return badge.Code == null ? "B10" : badge.Code;
                }
            }
            """;

    /** Computes another code than the stored one. */
    private static final String TAG_CODE_ACTION = """
            package custom;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.db.CalculatedField;

            import gen.followsupdate.data.tag.TagEntity;

            @Component
            public class TagCodeAction implements CalculatedField<TagEntity, String> {

                @Override
                public String calculate(TagEntity tag) {
                    return "computed";
                }
            }
            """;

    /** Computes another record than the stored one. */
    private static final String TAG_SOURCE_ACTION = """
            package custom;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.db.CalculatedField;

            import gen.followsupdate.data.tag.TagEntity;

            @Component
            public class TagSourceAction implements CalculatedField<TagEntity, Integer> {

                @Override
                public Integer calculate(TagEntity tag) {
                    return 3;
                }
            }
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

    /**
     * An input the platform writes itself is judged as the row keeps it, not as the payload carries it:
     * left out, it has not changed.
     */
    @Test
    void an_input_the_platform_owns_and_left_out_is_not_a_change() {
        LogsAsserter shiftLogs = new LogsAsserter("app.gen.followsupdate.data.shift.ShiftRepository", Level.WARN);
        assertShift(1, "first");
        update(SHIFTS, 1, "\"Note\":\"left out\"");
        assertShift(1, "left out");
        assertFalse(shiftLogs.containsMessage("carried system-owned", Level.WARN), "nothing was discarded");
    }

    @Test
    void a_value_the_write_discards_moves_nothing_and_is_still_reported() {
        LogsAsserter shiftLogs = new LogsAsserter("app.gen.followsupdate.data.shift.ShiftRepository", Level.WARN);
        assertShift(2, "second");
        update(SHIFTS, 2, "\"Note\":\"discarded\",\"WorkOrder\":2");
        assertShift(2, "discarded");
        shiftLogs.assertLoggedMessage("carried system-owned", Level.WARN);
    }

    /** What a proposal of an update tool writes: a relation it does not name was sent by nobody. */
    @Test
    void an_update_tool_leaves_a_relation_it_does_not_name_to_the_write() {
        int parent = create(ACCOUNTS, "{\"Number\":\"81\"}");
        int other = create(ACCOUNTS, "{\"Number\":\"82\"}");
        int followed = create(ACCOUNTS, "{\"Number\":\"811\"}");
        int picked = create(ACCOUNTS, "{\"Number\":\"812\",\"Parent\":" + other + "}");
        assertEquals(parent, readInt(ACCOUNTS + "/" + followed, "Parent"));

        for (int account : List.of(followed, picked)) {
            restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                     .body("{\"Number\":\"82" + account + "\"}")
                                                     .when()
                                                     .put(ACCOUNTS + "/tools/change_account/" + account)
                                                     .then()
                                                     .statusCode(200),
                    TIMEOUT_SECONDS);
        }
        assertEquals(other, readInt(ACCOUNTS + "/" + followed, "Parent"), "followed the number the tool changed");
        assertEquals(other, readInt(ACCOUNTS + "/" + picked, "Parent"), "the pick stays");
    }

    /** The checks before the write follow the same input the write stores: its normalized text. */
    @Test
    void the_checks_follow_the_normalized_text() {
        int account = create(ACCOUNTS, "{\"Number\":\"N10\"}");
        int pass = create(PASSES, "{\"Code\":\"n10\"}");
        assertEquals("N10", readString(PASSES + "/" + pass, "Code"));
        assertEquals(account, readInt(PASSES + "/" + pass, "Account"));

        // A required relation: checked against the text as typed, it would be missing.
        update(PASSES, pass, "\"Code\":\"n10\"");
        assertEquals("N10", readString(PASSES + "/" + pass, "Code"));
        assertEquals(account, readInt(PASSES + "/" + pass, "Account"));
    }

    /** A translated text sent back as it was read is not a changed input. */
    @Test
    void a_translated_input_sent_back_is_not_a_change() {
        assertEquals(NORTH, readInt(SITES + "/1", "Team"));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .header("Accept-Language", "bg")
                                                 .body("{\"Id\":1,\"Name\":\"Север\"}")
                                                 .when()
                                                 .put(SITES + "/1")
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
        assertEquals(NORTH, readInt(SITES + "/1", "Team"));
        assertEquals("North", readString(SITES + "/1", "Name"));
    }

    /** An input the update computes after the relation: left out, it counts as unchanged. */
    @Test
    void an_input_calculated_on_update_and_left_out_is_not_a_change() {
        int account = create(ACCOUNTS, "{\"Number\":\"B10\"}");
        int badge = create(BADGES, "{\"Code\":\"B10\"}");
        assertEquals(account, readInt(BADGES + "/" + badge, "Account"));
        update(BADGES, badge, "\"Note\":\"only the note\"");
        assertEquals(account, readInt(BADGES + "/" + badge, "Account"));
        assertEquals("B10", readString(BADGES + "/" + badge, "Code"));
    }

    /**
     * The value such an input gets is not known when the relation is looked up, and the stored one is
     * about to be replaced: an empty relation is not filled from it, a stored one stays.
     */
    @Test
    void an_empty_relation_is_not_filled_from_the_value_a_calculation_replaces() {
        String empty = TAGS + "/1";
        update(TAGS, 1, "\"Note\":\"changed\"");
        assertEquals("computed", readString(empty, "Code"));
        assertEquals(3, readInt(empty, "Source"));
        assertNull(readInt(empty, "Team"), "the team of the replaced code");
        assertEquals(SOUTH, readInt(empty, "Backup"), "nothing to follow gives the otherwise: record");
        assertNull(readInt(empty, "Lead"), "the team of the replaced source");

        String filled = TAGS + "/2";
        update(TAGS, 2, "\"Note\":\"changed\"");
        assertEquals("computed", readString(filled, "Code"));
        assertEquals(NORTH, readInt(filled, "Team"));
        assertEquals(NORTH, readInt(filled, "Backup"));
        assertEquals(NORTH, readInt(filled, "Lead"));
    }

    private void assertShift(int shift, String note) {
        String url = SHIFTS + "/" + shift;
        assertEquals(note, readString(url, "Note"));
        assertEquals(1, readInt(url, "WorkOrder"), "WorkOrder");
        assertEquals(NORTH, readInt(url, "Team"), "Team");
        assertEquals(NORTH, readInt(url, "Lead"), "Lead");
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
        writeFile("app.intent", INTENT_YAML);
        writeFile("custom/BadgeCodeAction.java", BADGE_CODE_ACTION);
        writeFile("custom/TagCodeAction.java", TAG_CODE_ACTION);
        writeFile("custom/TagSourceAction.java", TAG_SOURCE_ACTION);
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

    private void writeFile(String name, String content) {
        String path = PROJECT_PATH + "/" + name;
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
