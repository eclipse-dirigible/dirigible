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
 * the two apart by the value it holds. A number that matches nothing clears a followed record
 * (#9569), a lookup that failed or answered late does not.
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
              - name: Voucher
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                relations:
                  - { name: Account, kind: manyToOne, to: Account, required: true, follows: "lookup(number, code)" }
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

    /**
     * Holds back every later lookup of a parent (a search of accounts by several prefixes), for the
     * test to answer or fail in the order it wants.
     */
    private static final String HOLD_LOOKUPS =
            """
                    window.heldLookups = [];
                    var post = App.services.api.post;
                    App.services.api.post = function (url, body) {
                      if (!url.endsWith('/AccountController/search') || !(body.conditions || []).some(function (c) { return c.propertyName === 'Number'; })) {
                        return post.apply(this, arguments);
                      }
                      return new Promise(function (resolve, reject) { window.heldLookups.push({ resolve: resolve, reject: reject }); });
                    };
                    """;

    /** Every read the page starts from now on answers two seconds late. */
    private static final String SLOW_READS = """
            var send = window.fetch;
            window.fetch = async function (url, options) {
              var writes = options && ['POST', 'PUT'].includes(options.method) && !String(url).includes('/search');
              if (!writes) await new Promise(resolve => setTimeout(resolve, 2000));
              return send.apply(this, arguments);
            };
            """;

    /** Fails every later lookup of an account by its number. */
    private static final String FAIL_LOOKUPS =
            """
                    var post = App.services.api.post;
                    App.services.api.post = function (url, body) {
                      if (!url.endsWith('/AccountController/search') || !body.equals || body.equals.Number == null) return post.apply(this, arguments);
                      return Promise.reject(new Error('the server is not reachable'));
                    };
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
    void opening_a_stored_record_keeps_a_relation_its_number_does_not_give() {
        generateAndPublish();
        int fifty = create("/account/AccountController", Map.of("Number", "50"));
        int followed = create("/account/AccountController", Map.of("Number", "501"));
        int own = create("/account/AccountController", Map.of("Number", "9000", "Parent", fifty));
        ide.openHomePage();

        browser.openPath(APP + "/Account/" + own + "/edit");
        assertFollowed("Number", "Parent", "follows||" + fifty, "nothing matches 9000, and the stored parent stays");
        set("Number", "Number", "'9001'");
        awaitLookups();
        assertFollowed("Number", "Parent", "follows||" + fifty, "and it stays when the new number matches nothing either");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Number')).save();");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/account/AccountController/" + own)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Number", equalTo("9001"))
                                                 .body("Parent", equalTo(fifty)),
                POLL_TIMEOUT_MILLIS / 1000);
        poll("return String(!document.getElementById('f_Number'));", "true", "the saved form is left");

        browser.openPath(APP + "/Account/" + followed + "/edit");
        assertFollowed("Number", "Parent", "follows|" + fifty + "|" + fifty, "the stored parent is the computed one");
        set("Number", "Number", "'9002'");
        assertFollowed("Number", "Parent", "follows||", "a followed parent is cleared when the new number matches nothing");
        // Saved, the row holds what the form showed (#9634): the server does not keep the parent of 501.
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Number')).save();");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/account/AccountController/" + followed)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Number", equalTo("9002"))
                                                 .body("Parent", nullValue()),
                POLL_TIMEOUT_MILLIS / 1000);
    }

    @Test
    void a_failed_or_late_lookup_does_not_clear_the_followed_record() {
        generateAndPublish();
        int fifty = create("/account/AccountController", Map.of("Number", "50"));
        ide.openHomePage();
        browser.openPath(APP + "/Account/create");
        assertFollowed("Number", "Parent", "follows||", "a new account has no number, so nothing to look up");
        set("Number", "Number", "'501'");
        assertFollowed("Number", "Parent", "follows|" + fifty + "|" + fifty, "50 is a prefix of 501");

        Selenide.executeJavaScript(HOLD_LOOKUPS);
        set("Number", "Number", "'9001'");
        assertHeldLookups(1);
        Selenide.executeJavaScript("window.heldLookups[0].reject(new Error('the server is not reachable'));");
        awaitLookups();
        assertFollowed("Number", "Parent", "follows|" + fifty + "|" + fifty, "a failed lookup is not a lookup without a match");

        // 9002 matches nothing and 502 matches 50; the answers arrive in the opposite order.
        set("Number", "Number", "'9002'");
        assertHeldLookups(2);
        set("Number", "Number", "'502'");
        assertHeldLookups(3);
        Selenide.executeJavaScript("window.heldLookups[2].resolve([{ Id: " + fifty + ", Number: '50' }]);");
        awaitLookups();
        Selenide.executeJavaScript("window.heldLookups[1].resolve([]);");
        awaitLookups();
        assertFollowed("Number", "Parent", "follows|" + fifty + "|" + fifty, "the late answer for 9002 does not clear the parent of 502");

        set("Number", "Number", "'9003'");
        assertHeldLookups(4);
        Selenide.executeJavaScript("window.heldLookups[3].resolve([]);");
        assertFollowed("Number", "Parent", "follows||", "an answer without a match clears it");
    }

    @Test
    void a_save_after_a_failed_lookup_leaves_the_relation_to_the_server() {
        generateAndPublish();
        int standard = create("/settlementclass/SettlementClassController", Map.of("Name", "Standard"));
        int special = create("/settlementclass/SettlementClassController", Map.of("Name", "Special"));
        int fifty = create("/account/AccountController", Map.of("Number", "50", "SettlementClass", standard));
        int sixty = create("/account/AccountController", Map.of("Number", "60", "SettlementClass", special));
        int account = create("/account/AccountController", Map.of("Number", "501"));
        ide.openHomePage();
        browser.openPath(APP + "/Account/" + account + "/edit");
        assertFollowed("Number", "Parent", "follows|" + fifty + "|" + fifty, "50 is a prefix of 501");
        assertFollowed("Number", "SettlementClass", "follows|" + standard + "|" + standard, "the class of its parent");

        Selenide.executeJavaScript(HOLD_LOOKUPS);
        set("Number", "Number", "'601'");
        assertHeldLookups(1);
        Selenide.executeJavaScript("window.heldLookups[0].reject(new Error('the server is not reachable'));");
        awaitLookups();
        assertFollowed("Number", "Parent", "follows|" + fifty + "|" + fifty, "the form could not find the parent of 601");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Number')).save();");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/account/AccountController/" + account)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Number", equalTo("601"))
                                                 .body("Parent", equalTo(sixty))
                                                 .body("SettlementClass", equalTo(special)),
                POLL_TIMEOUT_MILLIS / 1000);
    }

    /** The first answer the page gets is for a number the record was not stored with. */
    @Test
    void a_failed_first_lookup_does_not_make_the_stored_record_the_users_pick() {
        generateAndPublish();
        int standard = create("/settlementclass/SettlementClassController", Map.of("Name", "Standard"));
        int special = create("/settlementclass/SettlementClassController", Map.of("Name", "Special"));
        int fifty = create("/account/AccountController", Map.of("Number", "50", "SettlementClass", standard));
        int sixty = create("/account/AccountController", Map.of("Number", "60", "SettlementClass", special));
        int account = create("/account/AccountController", Map.of("Number", "501"));
        ide.openHomePage();
        browser.openPath(APP + "/Account/create");
        assertFollowed("Number", "Parent", "follows||", "the application is loaded");
        Selenide.executeJavaScript(HOLD_LOOKUPS);
        Selenide.executeJavaScript("window.location.hash = '#/Account/" + account + "/edit';");
        assertHeldLookups(1);
        Selenide.executeJavaScript("window.heldLookups[0].reject(new Error('the server is not reachable'));");
        assertFollowed("Number", "SettlementClass", "follows|" + standard + "|" + standard, "the record is loaded, its class followed");
        assertFollowed("Number", "Parent", "follows||" + fifty, "whose the stored parent is could not be found out");

        set("Number", "Number", "'601'");
        assertHeldLookups(2);
        Selenide.executeJavaScript("window.heldLookups[1].resolve([{ Id: " + sixty + ", Number: '60' }]);");
        awaitLookups();
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Number')).save();");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/account/AccountController/" + account)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Number", equalTo("601"))
                                                 .body("Parent", equalTo(sixty))
                                                 .body("SettlementClass", equalTo(special)),
                POLL_TIMEOUT_MILLIS / 1000);
    }

    @Test
    void a_refused_required_relation_is_shown_as_it_was_sent_and_can_be_picked_again() {
        generateAndPublish();
        int account = create("/account/AccountController", Map.of("Number", "1200"));
        int voucher = create("/voucher/VoucherController", Map.of("Code", "1200"));
        ide.openHomePage();
        browser.openPath(APP + "/Voucher/" + voucher + "/edit");
        assertFollowed("Code", "Account", "follows|" + account + "|" + account, "the account of 1200");

        Selenide.executeJavaScript(FAIL_LOOKUPS);
        set("Code", "Code", "'99'");
        awaitLookups();
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Code')).save();");
        assertFollowed("Code", "Account", "follows||", "the server found no account for 99, and the form shows none");
        assertEquals("The 'Account' property is required",
                Selenide.executeJavaScript("return Alpine.$data(document.getElementById('f_Code')).errors.Account;"));

        set("Code", "Account", "'" + account + "'");
        assertFollowed("Code", "Account", "own||" + account, "the account picked again is a pick");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Code')).save();");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/voucher/VoucherController/" + voucher)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Code", equalTo("99"))
                                                 .body("Account", equalTo(account)),
                POLL_TIMEOUT_MILLIS / 1000);
    }

    /** Whoever may not read the target cannot pick a record, so the form must not ask for one. */
    @Test
    void a_required_relation_the_form_cannot_look_up_does_not_keep_a_corrected_save_back() {
        generateAndPublish();
        int first = create("/account/AccountController", Map.of("Number", "1200"));
        int second = create("/account/AccountController", Map.of("Number", "1300"));
        int voucher = create("/voucher/VoucherController", Map.of("Code", "1200"));
        ide.openHomePage();
        browser.openPath(APP + "/Voucher/" + voucher + "/edit");
        assertFollowed("Code", "Account", "follows|" + first + "|" + first, "the account of 1200");

        Selenide.executeJavaScript(FAIL_LOOKUPS);
        set("Code", "Code", "'99'");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Code')).save();");
        assertFollowed("Code", "Account", "follows||", "the server found no account for 99, and the form shows none");
        set("Code", "Code", "'1300'");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Code')).save();");
        assertStoredAccount("/voucher/VoucherController/" + voucher, "1300", second);
    }

    /** A document stays open after a save: what the server stored is not a pick of the user's. */
    @Test
    void a_document_header_saved_twice_follows_twice_without_a_lookup() {
        generateAndPublish();
        create("/account/AccountController", Map.of("Number", "10"));
        int twenty = create("/account/AccountController", Map.of("Number", "20"));
        int thirty = create("/account/AccountController", Map.of("Number", "30"));
        int receipt = create("/receipt/ReceiptController", Map.of("Code", "10"));
        ide.openHomePage();
        browser.openPath(APP + "/Receipt/" + receipt + "/edit");
        assertFollowedReceipt(receipt, twenty, thirty);
    }

    /**
     * The header is on screen while its lines still load, so its input may change before the first
     * lookup.
     */
    @Test
    void a_header_edited_while_its_lines_load_still_follows() {
        generateAndPublish();
        create("/account/AccountController", Map.of("Number", "10"));
        int twenty = create("/account/AccountController", Map.of("Number", "20"));
        int receipt = create("/receipt/ReceiptController", Map.of("Code", "10"));
        ide.openHomePage();
        browser.openPath(APP + "/Receipt/create");
        assertFollowed("Code", "Account", "follows||", "the application is loaded");
        Selenide.executeJavaScript(SLOW_READS + "window.location.hash = '#/Receipt/" + receipt + "/edit';");
        poll("""
                var input = document.getElementById('f_Code');
                var page = input && Alpine.$data(input);
                if (!page || String(page.id) !== '%d' || page.state !== 'ready') return 'loading';
                if (page.itemsState !== 'loading') return 'too late';
                page.form.Code = '20';
                return 'changed';
                """.formatted(receipt), "changed", "the header is loaded, its lines are not");
        poll("var page = Alpine.$data(document.getElementById('f_Code')); return String(!!page.followsAccount && page.followsAccount.failed);",
                "true", "whose the stored account is could not be found out");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Code')).save();");
        assertStoredAccount("/receipt/ReceiptController/" + receipt, "20", twenty);
    }

    /**
     * The page looks the account up only once the lines have arrived, and a save does not wait for
     * them.
     */
    @Test
    void a_save_before_the_lines_arrive_leaves_the_relation_to_the_server() {
        generateAndPublish();
        int ten = create("/account/AccountController", Map.of("Number", "10"));
        int twenty = create("/account/AccountController", Map.of("Number", "20"));
        int receipt = create("/receipt/ReceiptController", Map.of("Code", "10"));
        int own = create("/receipt/ReceiptController", Map.of("Code", "11", "Account", ten));
        ide.openHomePage();
        for (int stored : List.of(receipt, own)) {
            // From another page, so that the receipt's own knows nothing of its account yet.
            browser.openPath(APP + "/Account/create");
            assertFollowed("Number", "Parent", "follows||", "the application is loaded");
            Selenide.executeJavaScript(SLOW_READS + "window.location.hash = '#/Receipt/" + stored + "/edit';");
            poll("""
                    var input = document.getElementById('f_Code');
                    var page = input && Alpine.$data(input);
                    if (!page || String(page.id) !== '%d' || page.state !== 'ready') return 'loading';
                    if (page.itemsState !== 'loading' || page.followsAccount) return 'too late';
                    page.form.Code = '20';
                    page.save();
                    return 'saved';
                    """.formatted(stored), "saved", "the header is loaded, its lines are not");
            assertStoredAccount("/receipt/ReceiptController/" + stored, "20", stored == own ? ten : twenty);
            awaitSaved();
        }
    }

    @Test
    void a_create_page_sends_the_relation_it_was_opened_with_and_leaves_a_computed_one_to_the_server() {
        generateAndPublish();
        int ten = create("/account/AccountController", Map.of("Number", "10"));
        int twenty = create("/account/AccountController", Map.of("Number", "20"));
        int receipt = create("/receipt/ReceiptController", Map.of("Code", "10"));
        ide.openHomePage();
        browser.openPath(APP + "/Account/create");
        assertFollowed("Number", "Parent", "follows||", "the application is loaded");
        Selenide.executeJavaScript(FAIL_LOOKUPS + "window.location.hash = '#/Receipt/create?Code=10&Account=" + twenty + "';");
        assertLookupFailed();
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Code')).save();");
        assertStoredAccount("/receipt/ReceiptController/" + (receipt + 1), "10", twenty);
        awaitSaved();

        // through a blank document, so that the lookups answer again
        Selenide.open("about:blank");
        browser.openPath(APP + "/Receipt/create");
        assertFollowed("Code", "Account", "follows||", "a new receipt has no code yet");
        set("Code", "Code", "'10'");
        assertFollowed("Code", "Account", "follows|" + ten + "|" + ten, "the account the page looked up");
        Selenide.executeJavaScript(FAIL_LOOKUPS);
        set("Code", "Code", "'20'");
        assertLookupFailed();
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Code')).save();");
        assertStoredAccount("/receipt/ReceiptController/" + (receipt + 2), "20", twenty);
    }

    /**
     * A row is stored before its document has read it again, and until then the page holds unsaved
     * changes: leaving it would stop at the unsaved-changes guard.
     */
    private static void awaitSaved() {
        poll("""
                var input = document.getElementById('f_Code');
                var page = input && Alpine.$data(input);
                return String(!!page && page.state === 'ready' && !page.isDirty());
                """, "true", "the document is read again after the save");
    }

    private static void assertLookupFailed() {
        poll("var input = document.getElementById('f_Code'); var follows = input && Alpine.$data(input).followsAccount; return String(!!follows && follows.failed);",
                "true", "the account could not be looked up");
    }

    /**
     * A caller the parent's class is withheld from reads none, which is not the same as there being
     * none.
     */
    @Test
    void a_stored_relation_whose_source_the_page_cannot_see_is_left_to_the_server() {
        generateAndPublish();
        int standard = create("/settlementclass/SettlementClassController", Map.of("Name", "Standard"));
        int special = create("/settlementclass/SettlementClassController", Map.of("Name", "Special"));
        int fifty = create("/account/AccountController", Map.of("Number", "50", "SettlementClass", standard));
        int sixty = create("/account/AccountController", Map.of("Number", "60", "SettlementClass", special));
        int account = create("/account/AccountController", Map.of("Number", "501"));
        ide.openHomePage();
        browser.openPath(APP + "/Receipt/create");
        assertFollowed("Code", "Account", "follows||", "the application is loaded");
        Selenide.executeJavaScript("""
                var send = window.fetch;
                window.fetch = async function (url) {
                  var response = await send.apply(this, arguments);
                  if (!/\\/AccountController\\/(%d|%d)$/.test(String(url))) return response;
                  var parent = await response.json();
                  parent.SettlementClass = null;
                  return new Response(JSON.stringify(parent), { status: 200, headers: { 'Content-Type': 'application/json' } });
                };
                window.location.hash = '#/Account/%d/edit';
                """.formatted(fifty, sixty, account));
        assertFollowed("Number", "SettlementClass", "follows||" + standard, "the page sees no class, and keeps the stored one on screen");
        awaitLookups();
        set("Number", "Number", "'601'");
        assertFollowed("Number", "Parent", "follows|" + sixty + "|" + sixty, "the parent of 601");
        awaitLookups();
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Number')).save();");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/account/AccountController/" + account)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Number", equalTo("601"))
                                                 .body("Parent", equalTo(sixty))
                                                 .body("SettlementClass", equalTo(special)),
                POLL_TIMEOUT_MILLIS / 1000);
    }

    /**
     * Every line action re-reads the header: a record that has turned up since is not filled in by
     * that.
     */
    @Test
    void a_document_header_read_again_is_left_as_it_is_stored() {
        generateAndPublish();
        int receipt = create("/receipt/ReceiptController", Map.of("Code", "40"));
        int forty = create("/account/AccountController", Map.of("Number", "40"));
        ide.openHomePage();
        browser.openPath(APP + "/Receipt/" + receipt + "/edit");
        assertFollowed("Code", "Account", "follows|" + forty + "|" + forty, "the account created since the receipt was saved");

        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Code')).loadHeader();");
        awaitLookups();
        assertFollowed("Code", "Account", "follows||", "the header as it is stored");
        poll("return String(Alpine.$data(document.getElementById('f_Code')).isDirty());", "false", "nothing to save");

        int fortyOne = create("/account/AccountController", Map.of("Number", "41"));
        set("Code", "Code", "'41'");
        assertFollowed("Code", "Account", "follows|" + fortyOne + "|" + fortyOne, "it follows the next change");
    }

    private void assertFollowedReceipt(int receipt, int twenty, int thirty) {
        String path = "/receipt/ReceiptController/" + receipt;
        assertRendered("Code");
        awaitLookups();
        Selenide.executeJavaScript(FAIL_LOOKUPS);
        set("Code", "Code", "'20'");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Code')).save();");
        assertStoredAccount(path, "20", twenty);
        assertHeld("Code", "Account", twenty);
        awaitLookups();

        set("Code", "Code", "'30'");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Code')).save();");
        assertStoredAccount(path, "30", thirty);
        assertHeld("Code", "Account", thirty);
        awaitLookups();

        // A pick on the same page is still a pick.
        set("Code", "Account", "'" + twenty + "'");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Code')).save();");
        assertStoredAccount(path, "30", twenty);
        awaitLookups();
        set("Code", "Code", "'10'");
        Selenide.executeJavaScript("Alpine.$data(document.getElementById('f_Code')).save();");
        assertStoredAccount(path, "10", twenty);
    }

    private void assertStoredAccount(String path, String code, int account) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + path)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Code", equalTo(code))
                                                 .body("Account", equalTo(account)),
                POLL_TIMEOUT_MILLIS / 1000);
    }

    /** Polls until the page has a form for the property. */
    private static void assertRendered(String anchor) {
        poll("return String(!!document.getElementById('f_" + anchor + "'));", "true", "the form is shown");
    }

    /** Polls until the form holds the key for the property. */
    private static void assertHeld(String anchor, String property, int expected) {
        poll("return String(Alpine.$data(document.getElementById('f_" + anchor + "')).form." + property + ");", String.valueOf(expected),
                property);
    }

    private static void poll(String script, String expected, String message) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value = Selenide.executeJavaScript(script);
        while (!expected.equals(value) && System.currentTimeMillis() < deadline) {
            Selenide.sleep(POLL_INTERVAL_MILLIS);
            value = Selenide.executeJavaScript(script);
        }
        assertEquals(expected, value, message);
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
        assertFollowed("Code", "Account", "follows||", "no account matches 1201, so the account of 1200 is not kept");

        // The user's own pick stays when the code matches nothing.
        set("Code", "Account", "'" + account + "'");
        assertFollowed("Code", "Account", "own||" + account, "a picked account is the user's own");
        set("Code", "Code", "'1202'");
        awaitLookups();
        assertFollowed("Code", "Account", "own||" + account, "the user's account stays when nothing matches");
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

    private void assertHeldLookups(int expected) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        Long held;
        do {
            held = Selenide.executeJavaScript("return window.heldLookups.length;");
            if (held == expected) {
                break;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        assertEquals(expected, held, "lookups asked so far");
    }

    /**
     * Leaves the page time to act on an answer that must change nothing, which no poll can wait for.
     */
    private static void awaitLookups() {
        Selenide.sleep(2_000);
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
