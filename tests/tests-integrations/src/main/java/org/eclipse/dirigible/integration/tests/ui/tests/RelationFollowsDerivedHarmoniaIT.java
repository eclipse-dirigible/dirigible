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
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.hamcrest.Matcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Keys;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.Selenide;
import com.codeborne.selenide.SelenideElement;

import io.restassured.http.ContentType;

/**
 * #9475: a following to-one with a fallback, and a read-only following to-one, in the form.
 *
 * <p>
 * {@code SettlementClass: { of: Parent.SettlementClass, otherwise: None }} shows None while the
 * account has no parent and the parent's class once the number has one.
 * {@code Category: lookup(id, substring(number, 1, 1))} beside {@code readOnly: true} is a disabled
 * picker the page fills as the number is typed and empties when no category corresponds to it; a
 * save of such a number is refused by the server and marks the number. A document header does the
 * same for a read-only relation that follows the header's own code, and for one that follows it.
 *
 * <p>
 * #9569: a previewed parent is cleared when the typed number stops matching, and the class that
 * follows it falls back, so neither is saved from the previous number; a picked parent stays.
 *
 * <p>
 * #9635: a save pressed while a lookup is running waits for it and for the ones it starts.
 */
class RelationFollowsDerivedHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "followsderivedit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/followsderived/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/followsderived/api";
    private static final String ACCOUNTS = "/account/AccountController";

    private static final int NONE = 1;
    private static final int CUSTOMERS = 2;
    private static final int ASSETS = 1;
    private static final int EXPENSES = 5;

    private static final String INTENT_YAML = """
            name: followsderived
            entities:
              - name: Category
                fields:
                  - { name: id,   type: integer, primaryKey: true }
                  - { name: name, type: string, length: 60 }
              - name: SettlementClass
                fields:
                  - { name: id,   type: integer, primaryKey: true }
                  - { name: name, type: string, length: 60 }
              - name: Account
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20, required: true }
                relations:
                  - { name: Parent, kind: manyToOne, to: Account, follows: "longestPrefix(number)" }
                  - name: SettlementClass
                    kind: manyToOne
                    to: SettlementClass
                    required: true
                    follows: { of: Parent.SettlementClass, otherwise: None }
                  - name: Category
                    kind: manyToOne
                    to: Category
                    required: true
                    readOnly: true
                    follows: "lookup(id, substring(number, 1, 1))"
              - name: Receipt
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                relations:
                  - name: Account
                    kind: manyToOne
                    to: Account
                    readOnly: true
                    follows: "lookup(number, code)"
                  - name: SettlementClass
                    kind: manyToOne
                    to: SettlementClass
                    readOnly: true
                    follows: { of: Account.SettlementClass, otherwise: 1 }
              - name: ReceiptItem
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: comment, type: string, length: 20 }
                relations:
                  - { name: Receipt, kind: manyToOne, to: Receipt, composition: true, required: true }
            seeds:
              - name: categories
                entity: Category
                rows:
                  - { id: 1, name: Assets }
                  - { id: 5, name: Expenses }
              - name: classes
                entity: SettlementClass
                rows:
                  - { id: 1, name: None }
                  - { id: 2, name: Customers }
            """;

    /**
     * What the page holding the input {@code f_<anchor>} knows of the following to-one
     * {@code <property>}: whether it still follows, the key the page last computed, and the key in the
     * form.
     */
    private static final String FOLLOWED = """
            var input = document.getElementById('f_%1$s');
            if (!input || !window.Alpine) return 'not-rendered';
            var page = Alpine.$data(input);
            var follows = page.follows%2$s;
            if (!follows) return 'not-following';
            var held = page.form.%2$s;
            return (follows.on ? 'follows' : 'own') + '|' + (follows.value || '') + '|' + (held == null ? '' : held);
            """;

    /** Puts a value into the form of the input {@code f_<anchor>}, as the field's own control does. */
    private static final String SET = """
            Alpine.$data(document.getElementById('f_%s')).form.%s = %s;
            """;

    /** What the last refused save said about the number, or nothing. */
    private static final String NUMBER_ERROR = """
            var input = document.getElementById('f_Number');
            if (!input || !window.Alpine) return '';
            return Alpine.$data(input).errors.Number || '';
            """;

    /** Every read the page starts from now on answers two seconds late. */
    private static final String SLOW_LOOKUPS = """
            var send = window.fetch;
            window.fetch = async function (url, options) {
              var writes = options && ['POST', 'PUT'].includes(options.method) && !String(url).includes('/search');
              if (!writes) await new Promise(resolve => setTimeout(resolve, 2000));
              return send.apply(this, arguments);
            };
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void the_form_previews_the_fallback_and_the_read_only_relation_and_the_server_derives_them_on_save() {
        generateAndPublish();
        int five = create(ACCOUNTS, Map.of("Number", "5", "SettlementClass", CUSTOMERS));
        ide.openHomePage();
        browser.openPath(APP + "/Account/create");
        assertFollowed("Number", "SettlementClass", "follows|" + NONE + "|" + NONE, "a new account has no parent, so the fallback");
        assertFollowed("Number", "Category", "follows||", "a new account has no number, so no category");
        assertEquals(Boolean.TRUE, Selenide.executeJavaScript("return document.getElementById('f_Category').disabled;"),
                "a read-only following relation is not the user's to pick");

        set("Number", "Number", "'16'");
        assertFollowed("Number", "Category", "follows|" + ASSETS + "|" + ASSETS, "the category is the first digit");
        assertFollowed("Number", "SettlementClass", "follows|" + NONE + "|" + NONE, "no account is a prefix of 16");

        set("Number", "Number", "'52'");
        assertFollowed("Number", "Parent", "follows|" + five + "|" + five, "5 is a prefix of 52");
        assertFollowed("Number", "Category", "follows|" + EXPENSES + "|" + EXPENSES, "a new number moves the category");
        assertFollowed("Number", "SettlementClass", "follows|" + CUSTOMERS + "|" + CUSTOMERS, "the parent's class replaces the fallback");

        // No category corresponds to 9: the picker empties, and the server refuses the save.
        set("Number", "Number", "'9'");
        assertFollowed("Number", "Category", "follows||", "no category is keyed 9");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Number')).save();");
        String refusal = pollNumberError();
        assertTrue(refusal.contains("9"), "the refusal names the number that gives no category: " + refusal);

        set("Number", "Number", "'52'");
        assertFollowed("Number", "Category", "follows|" + EXPENSES + "|" + EXPENSES, "the corrected number has a category again");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Number')).save();");
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(Map.of("equals", Map.of("Number", "52")))
                                                 .when()
                                                 .post(API + ACCOUNTS + "/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("[0].Category", equalTo(EXPENSES))
                                                 .body("[0].SettlementClass", equalTo(CUSTOMERS))
                                                 .body("[0].Parent", equalTo(five)),
                POLL_TIMEOUT_MILLIS / 1000);
    }

    @Test
    void a_number_that_stops_matching_clears_the_previewed_parent_and_saves_none() {
        generateAndPublish();
        int five = create(ACCOUNTS, Map.of("Number", "5", "SettlementClass", CUSTOMERS));
        ide.openHomePage();
        browser.openPath(APP + "/Account/create");
        type("Number", "52");
        assertFollowed("Number", "Parent", "follows|" + five + "|" + five, "5 is a prefix of 52");
        assertFollowed("Number", "SettlementClass", "follows|" + CUSTOMERS + "|" + CUSTOMERS, "the parent's class");

        type("Number", "1Q");
        assertFollowed("Number", "Parent", "follows||", "no account is a prefix of 1Q, so the parent of 52 is not kept");
        assertFollowed("Number", "SettlementClass", "follows|" + NONE + "|" + NONE, "without a parent the fallback returns");
        trigger("Parent").shouldHave(Condition.text("Select Parent"));
        trigger("SettlementClass").shouldHave(Condition.exactText("None"));

        save();
        assertStored("1Q", nullValue(), NONE);
    }

    @Test
    void a_save_right_after_typing_sends_what_follows_the_typed_text() {
        generateAndPublish();
        int five = create(ACCOUNTS, Map.of("Number", "5", "SettlementClass", CUSTOMERS));
        ide.openHomePage();
        browser.openPath(APP + "/Account/create");
        assertFollowed("Number", "SettlementClass", "follows|" + NONE + "|" + NONE, "a new account has no parent, so the fallback");
        // The parent and the category take a while to be found, and the parent's class is looked up only
        // then.
        Selenide.executeJavaScript(SLOW_LOOKUPS);
        Selenide.$("#f_Number")
                .sendKeys("52", Keys.chord(Keys.CONTROL, "s"));
        assertStored("52", equalTo(five), CUSTOMERS);

        browser.openPath(APP + "/Receipt/create");
        assertFollowed("Code", "SettlementClass", "follows|" + NONE + "|" + NONE, "no account, so the fallback");
        Selenide.executeJavaScript(SLOW_LOOKUPS);
        Selenide.$("#f_Code")
                .sendKeys("5", Keys.chord(Keys.CONTROL, "s"));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/receipt/ReceiptController/1")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Account", equalTo(five))
                                                 .body("SettlementClass", equalTo(CUSTOMERS)),
                POLL_TIMEOUT_MILLIS / 1000);
    }

    @Test
    void a_picked_parent_survives_a_number_that_matches_nothing() {
        generateAndPublish();
        int five = create(ACCOUNTS, Map.of("Number", "5", "SettlementClass", CUSTOMERS));
        int other = create(ACCOUNTS, Map.of("Number", "17"));
        ide.openHomePage();
        browser.openPath(APP + "/Account/create");
        type("Number", "52");
        assertFollowed("Number", "Parent", "follows|" + five + "|" + five, "5 is a prefix of 52");

        trigger("Parent").click();
        Selenide.$$("[role='option'][data-value='" + other + "']")
                .findBy(Condition.visible)
                .click();
        assertFollowed("Number", "Parent", "own|" + five + "|" + other, "a picked parent is the user's own");
        assertFollowed("Number", "SettlementClass", "follows|" + NONE + "|" + NONE, "the class follows the picked parent");

        type("Number", "1Q");
        assertFollowed("Number", "Parent", "own||" + other, "nothing matches 1Q, and the user's parent stays");
        save();
        assertStored("1Q", equalTo(other), NONE);
    }

    @Test
    void a_stored_read_only_relation_follows_a_renumbering_in_the_edit_form() {
        generateAndPublish();
        int account = create(ACCOUNTS, Map.of("Number", "17"));
        ide.openHomePage();
        browser.openPath(APP + "/Account/" + account + "/edit");
        assertFollowed("Number", "Category", "follows|" + ASSETS + "|" + ASSETS, "the stored category is the derived one");
        assertFollowed("Number", "SettlementClass", "follows|" + NONE + "|" + NONE, "the stored fallback still follows");
        set("Number", "Number", "'57'");
        assertFollowed("Number", "Category", "follows|" + EXPENSES + "|" + EXPENSES, "a renumbering moves the category before save");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Number')).save();");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + ACCOUNTS + "/" + account)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Number", equalTo("57"))
                                                 .body("Category", equalTo(EXPENSES)),
                POLL_TIMEOUT_MILLIS / 1000);
    }

    @Test
    void a_document_header_previews_its_read_only_relations() {
        generateAndPublish();
        int five = create(ACCOUNTS, Map.of("Number", "5", "SettlementClass", CUSTOMERS));
        ide.openHomePage();
        browser.openPath(APP + "/Receipt/create");
        assertFollowed("Code", "Account", "follows||", "a new receipt has no code to look an account up by");
        assertFollowed("Code", "SettlementClass", "follows|" + NONE + "|" + NONE, "no account, so the fallback");
        assertEquals(Boolean.TRUE, Selenide.executeJavaScript("return document.getElementById('f_Account').disabled;"),
                "a read-only following relation is not the user's to pick");

        set("Code", "Code", "'5'");
        assertFollowed("Code", "Account", "follows|" + five + "|" + five, "the account is the one whose number is the code");
        assertFollowed("Code", "SettlementClass", "follows|" + CUSTOMERS + "|" + CUSTOMERS, "the class of the account just found");

        set("Code", "Code", "'6'");
        assertFollowed("Code", "Account", "follows||", "no account is numbered 6, so the picker empties");
        assertFollowed("Code", "SettlementClass", "follows|" + NONE + "|" + NONE, "without an account the fallback returns");
    }

    /** Replaces the text of the input {@code f_<property>} key by key, as a user does. */
    private static void type(String property, String text) {
        SelenideElement input = Selenide.$("#f_" + property);
        input.clear();
        input.sendKeys(text);
    }

    /** The button of the picker bound to {@code f_<property>}, which shows the selected record. */
    private static SelenideElement trigger(String property) {
        return Selenide.$("#f_" + property)
                       .closest("[x-h-select]")
                       .$("button[role='combobox']");
    }

    private static void save() {
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Number')).save();");
    }

    private void assertStored(String number, Matcher<?> parent, int settlementClass) {
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(Map.of("equals", Map.of("Number", number)))
                                                 .when()
                                                 .post(API + ACCOUNTS + "/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("size()", equalTo(1))
                                                 .body("[0].Parent", parent)
                                                 .body("[0].SettlementClass", equalTo(settlementClass)),
                POLL_TIMEOUT_MILLIS / 1000);
    }

    private String pollNumberError() {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value;
        do {
            value = Selenide.executeJavaScript(NUMBER_ERROR);
            if (value != null && !value.isEmpty()) {
                break;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        return value == null ? "" : value;
    }

    private void set(String anchor, String property, String jsValue) {
        Selenide.executeJavaScript(SET.formatted(anchor, property, jsValue));
    }

    /** Polls until the page holds {@code expected} for the property, and asserts the last reading. */
    private void assertFollowed(String anchor, String property, String expected, String message) {
        String script = FOLLOWED.formatted(anchor, property);
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value;
        do {
            value = Selenide.executeJavaScript(script);
            if (expected.equals(value)) {
                break;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        assertEquals(expected, value, message);
    }

    private int create(String controller, Map<String, Object> body) {
        AtomicReference<Integer> id = new AtomicReference<>();
        restAssuredExecutor.execute(() -> id.set(given().contentType(ContentType.JSON)
                                                        .body(body)
                                                        .when()
                                                        .post(API + controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                POLL_TIMEOUT_MILLIS / 1000);
        return id.get();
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
