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

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Keys;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;

import io.restassured.http.ContentType;

/**
 * #9326: a to-one follows a lookup in the form, until the user picks one.
 *
 * <p>
 * {@code Parent: longestPrefix(number)}, {@code Category: lookup(id, substring(number, 1, 1))} and
 * {@code SettlementClass: Parent.SettlementClass} on an account (the entity form), and
 * {@code Account: lookup(number, code)} on a receipt (the document header). Typing the number
 * selects the records before any save; a record the user picks stays; opening a stored record tells
 * the two apart by the value it holds.
 */
class RelationFollowsHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "relationfollowsit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/relationfollows/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/relationfollows/api";

    private static final String INTENT_YAML = """
            name: relationfollows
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
                  - { name: Parent,          kind: manyToOne, to: Account, follows: "longestPrefix(number)" }
                  - { name: SettlementClass, kind: manyToOne, to: SettlementClass, follows: "Parent.SettlementClass" }
                  - { name: Category,        kind: manyToOne, to: Category, follows: "lookup(id, substring(number, 1, 1))" }
              - name: Receipt
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                relations:
                  - { name: Account, kind: manyToOne, to: Account, follows: "lookup(number, code)" }
              - name: ReceiptItem
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: comment, type: string, length: 20 }
                relations:
                  - { name: Receipt, kind: manyToOne, to: Receipt, composition: true, required: true }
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

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void typing_a_number_selects_the_parent_category_and_class_before_save() {
        generateAndPublish();
        int category = create("/category/CategoryController", Map.of("Id", 5, "Name", "Expenses"));
        int standard = create("/settlementclass/SettlementClassController", Map.of("Name", "Standard"));
        int fifty = create("/account/AccountController", Map.of("Number", "50", "SettlementClass", standard));
        int fiveOhEight = create("/account/AccountController", Map.of("Number", "508"));
        ide.openHomePage();
        browser.openPath(APP + "/Account/create");
        assertFollowed("Number", "Parent", "follows||", "a new account has no number, so nothing to look up");

        set("Number", "Number", "'5081'");
        assertFollowed("Number", "Parent", "follows|" + fiveOhEight + "|" + fiveOhEight, "the longest existing prefix of 5081 is 508");
        assertFollowed("Number", "Category", "follows|" + category + "|" + category, "the category is the first digit");
        assertFollowed("Number", "SettlementClass", "follows|" + standard + "|" + standard,
                "the class follows the parent the lookup has just selected");

        set("Number", "Number", "'509'");
        assertFollowed("Number", "Parent", "follows|" + fifty + "|" + fifty, "without 509 the longest prefix is 50");

        // The user's own pick, put into the form as the field's own control does.
        set("Number", "Parent", "'" + fiveOhEight + "'");
        assertFollowed("Number", "Parent", "own|" + fifty + "|" + fiveOhEight, "a picked parent is the user's own");
        set("Number", "Number", "'5091'");
        assertFollowed("Number", "Parent", "own|" + fifty + "|" + fiveOhEight, "the user's parent stays when the number changes");
    }

    @Test
    void a_stored_relation_follows_only_while_it_is_the_computed_one() {
        generateAndPublish();
        int fifty = create("/account/AccountController", Map.of("Number", "50"));
        int fiveOhEight = create("/account/AccountController", Map.of("Number", "508"));
        int followed = create("/account/AccountController", Map.of("Number", "5081"));
        int own = create("/account/AccountController", Map.of("Number", "5082", "Parent", fifty));
        ide.openHomePage();

        browser.openPath(APP + "/Account/" + followed + "/edit");
        assertFollowed("Number", "Parent", "follows|" + fiveOhEight + "|" + fiveOhEight,
                "the stored parent is the computed one, so it still follows");
        // The edit below is left unsaved on purpose: mark the page pristine so leaving it is not guarded.
        set("Number", "Number", "'5099'");
        assertFollowed("Number", "Parent", "follows|" + fifty + "|" + fifty, "a new number moves the followed parent before save");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Number')).markPristine();");

        browser.openPath(APP + "/Account/" + own + "/edit");
        assertFollowed("Number", "Parent", "own|" + fiveOhEight + "|" + fifty, "a stored parent other than the computed one is the user's");
        set("Number", "Number", "'5083'");
        assertFollowed("Number", "Parent", "own|" + fiveOhEight + "|" + fifty, "the user's stored parent stays when the number changes");
    }

    @Test
    void a_document_header_follows_a_lookup_by_a_field_that_is_not_the_key() {
        generateAndPublish();
        int account = create("/account/AccountController", Map.of("Number", "1200"));
        ide.openHomePage();
        browser.openPath(APP + "/Receipt/create");
        assertFollowed("Code", "Account", "follows||", "a new receipt has no code to look an account up by");
        set("Code", "Code", "'1200'");
        assertFollowed("Code", "Account", "follows|" + account + "|" + account, "the account is the one whose number is the code");
        set("Code", "Code", "'1201'");
        assertFollowed("Code", "Account", "follows|" + account + "|" + account, "no account matches 1201, which leaves the field as it is");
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
                                                        .path("Id")));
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
