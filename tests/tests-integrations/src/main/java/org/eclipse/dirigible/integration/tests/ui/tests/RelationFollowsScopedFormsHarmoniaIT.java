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
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.Selenide;

import io.restassured.http.ContentType;

/**
 * #9708: the forms that do not preview a to-one with {@code follows:} - the personal and the
 * partner form and document, and every line dialog - leave it to the server on an edit that changes
 * its input: they send it empty unless the user picked it, instead of sending the stored record
 * back as if it were the user's pick.
 */
class RelationFollowsScopedFormsHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "followsformsit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/followsforms/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/followsforms/api";

    private static final String INTENT_YAML = """
            name: followsforms
            entities:
              - name: Employee
                identity: email
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, length: 100, unique: true }
              - name: SettlementClass
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 60 }
              - name: Account
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: name,   type: string, length: 60 }
                  - { name: number, type: string, length: 20 }
                relations:
                  - { name: SettlementClass, kind: manyToOne, to: SettlementClass }
              - name: Expense
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Category, kind: manyToOne, to: SettlementClass }
                  - { name: Settlement,  kind: manyToOne, to: SettlementClass, follows: "Account.SettlementClass" }
                  - { name: Account,  kind: manyToOne, to: Account, follows: "lookup(number, code)" }
                  - { name: Employee, kind: manyToOne, to: Employee, required: true, personal: true }
              - name: Trip
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                relations:
                  - { name: Account,  kind: manyToOne, to: Account, required: true, follows: "lookup(number, code)" }
                  - { name: Employee, kind: manyToOne, to: Employee, required: true, personal: true }
              - name: Claim
                function: Document
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Category, kind: manyToOne, to: SettlementClass }
                  - { name: Settlement,  kind: manyToOne, to: SettlementClass, follows: "Account.SettlementClass" }
                  - { name: Account,  kind: manyToOne, to: Account, follows: "lookup(number, code)" }
                  - { name: Employee, kind: manyToOne, to: Employee, required: true, personal: true }
              - name: ClaimItem
                function: DocumentItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Claim,   kind: manyToOne, to: Claim, composition: true, required: true }
                  - { name: Settlement, kind: manyToOne, to: SettlementClass, follows: "Account.SettlementClass" }
                  - { name: Account, kind: manyToOne, to: Account, follows: "lookup(number, code)" }
              - name: Visit
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Category, kind: manyToOne, to: SettlementClass }
                  - { name: Settlement,  kind: manyToOne, to: SettlementClass, follows: "Account.SettlementClass" }
                  - { name: Account,  kind: manyToOne, to: Account, follows: "lookup(number, code)" }
                  - { name: Employee, kind: manyToOne, to: Employee, required: true, partner: true }
              - name: VisitCost
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Visit,   kind: manyToOne, to: Visit, composition: true, required: true }
                  - { name: Settlement, kind: manyToOne, to: SettlementClass, follows: "Account.SettlementClass" }
                  - { name: Account, kind: manyToOne, to: Account, follows: "lookup(number, code)" }
              - name: Bill
                function: Document
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Category, kind: manyToOne, to: SettlementClass }
                  - { name: Settlement,  kind: manyToOne, to: SettlementClass, follows: "Account.SettlementClass" }
                  - { name: Account,  kind: manyToOne, to: Account, follows: "lookup(number, code)" }
                  - { name: Employee, kind: manyToOne, to: Employee, required: true, partner: true }
              - name: BillItem
                function: DocumentItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Bill,    kind: manyToOne, to: Bill, composition: true, required: true }
                  - { name: Settlement, kind: manyToOne, to: SettlementClass, follows: "Account.SettlementClass" }
                  - { name: Account, kind: manyToOne, to: Account, follows: "lookup(number, code)" }
            """;

    /**
     * One form that edits a row: the route of its page, the controller its rows are created and read
     * through, the buffer its inputs are bound to and how it saves them - and, for a dialog, the rows
     * its page lists and how it opens the first of them.
     */
    private record Form(String route, String controller, String buffer, String save, String rows, String open) {

        private static Form page(String route, String controller) {
            return new Form(route, controller, "form", "save()", null, null);
        }

        private boolean isDialog() {
            return rows != null;
        }
    }

    private static final Form MY_FORM = Form.page("my/Expense/%d/edit", "/expense/ExpenseController");
    private static final Form MY_DOCUMENT = Form.page("my/Claim/%d/edit", "/claim/ClaimController");
    private static final Form MY_LINE =
            new Form("my/Claim/%d/edit", "/claim/ClaimItemController", "draft", "saveItem()", "items", "openItem(page.items[0])");
    private static final Form PARTNER_FORM = Form.page("partner/Visit/%d/edit", "/visit/VisitController");
    private static final Form PARTNER_CHILD = new Form("partner/Visit/%d/preview", "/visit/VisitCostController", "childDraft",
            "saveChildRow()", "children[0].rows", "openChildDialog(page.children[0], page.children[0].rows[0])");
    private static final Form PARTNER_DOCUMENT = Form.page("partner/Bill/%d/edit", "/bill/BillController");
    private static final Form PARTNER_LINE =
            new Form("partner/Bill/%d/preview", "/bill/BillItemController", "draft", "saveItem()", "items", "openItem(page.items[0])");
    private static final Form POWER_LINE =
            new Form("Claim/%d/edit", "/claim/ClaimItemController", "draft", "saveDraft()", "items", "openRowDialog(page.items[0])");

    /** The generated forms that show a relation the role may not list as text, with a note under it. */
    private static final List<String> NOTED_VIEWS = List.of("Expense/Expense-form.html", "Claim/Claim-document.html",
            "my/Expense-form.html", "my/Claim-document.html", "partner/Visit-form.html", "partner/Bill-document.html");

    private static final Pattern UNREADABLE_NOTE = Pattern.compile("x-text=\"T\\('application-core:shell\\.related\\.(unreadable\\w*)'");

    /** The page on screen, or an answer of {@code pending} until it is rendered. */
    private static final String PAGE = """
            var root = document.querySelector('[x-data*="FormPage"], [x-data*="DocumentPage"]');
            if (!root || !window.Alpine) return 'pending';
            var page = Alpine.$data(root);
            """;

    /** Remembers the body of every update the page sends from here on. */
    private static final String RECORD_UPDATES = """
            window.sentUpdates = [];
            var put = App.services.api.put;
            App.services.api.put = function (url, body) {
              window.sentUpdates.push(JSON.parse(JSON.stringify(body)));
              return put.apply(this, arguments);
            };
            """;

    /** Holds the next update back until {@code window.answerUpdate()}. */
    private static final String HOLD_UPDATE = """
            window.answerUpdate = null;
            var put = App.services.api.put;
            App.services.api.put = function () {
              var self = this, sent = arguments;
              App.services.api.put = put;
              return new Promise(function (resolve, reject) {
                window.answerUpdate = function () { put.apply(self, sent).then(resolve, reject); };
              });
            };
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    private int admin;
    private int customers;
    private int suppliers;
    private int ten;
    private int twenty;

    @Test
    void the_personal_form_and_document_follow_a_changed_input() {
        prepare();
        assertAll(() -> assertFollows(MY_FORM, row("Employee", admin)), //
                () -> assertFollows(MY_DOCUMENT, row("Employee", admin)), //
                () -> assertFollows(MY_LINE, row("Claim", create("/claim/ClaimController", Map.of("Employee", admin)))));
    }

    @Test
    void the_partner_form_and_document_follow_a_changed_input() {
        prepare();
        assertAll(() -> assertFollows(PARTNER_FORM, row("Employee", admin)), //
                () -> assertFollows(PARTNER_CHILD, row("Visit", create("/visit/VisitController", Map.of("Employee", admin)))), //
                () -> assertFollows(PARTNER_DOCUMENT, row("Employee", admin)), //
                () -> assertFollows(PARTNER_LINE, row("Bill", create("/bill/BillController", Map.of("Employee", admin)))));
    }

    @Test
    void the_line_dialog_of_a_document_follows_a_changed_input() {
        prepare();
        assertFollows(POWER_LINE, row("Claim", create("/claim/ClaimController", Map.of("Employee", admin))));
    }

    /**
     * Typed and picked with the controls of the page. A required relation nothing matches is refused by
     * the server, and the form then shows it empty, so that picking the record it had is a pick.
     */
    @Test
    void a_required_relation_nothing_matches_is_refused_and_can_be_picked_again() {
        prepare();
        int trip = create("/trip/TripController", Map.of("Employee", admin, "Code", "10"));
        browser.openPath(APP + "/my/Trip/" + trip + "/edit");
        await("the trip is loaded", "return page.state === 'default' ? String(page.form.Account) : 'pending';", String.valueOf(ten));

        Selenide.$("input[x-model='form.Code']")
                .setValue("99");
        run("page.save();");
        await("the refusal names the relation", "return String(page.fieldError);", "Account");
        await("the refusal is a sentence", "return page.error;", "The 'Account' property is required");
        await("the relation is shown as it was sent", "return page.form.Account === '' ? 'empty' : String(page.form.Account);", "empty");

        Selenide.$("[x-model='form.Account']")
                .parent()
                .click();
        Selenide.$$("[x-h-select-option]")
                .filter(Condition.visible)
                .findBy(Condition.text("Ten"))
                .click();
        await("the record is picked again", "return String(page.form.Account);", String.valueOf(ten));
        run("page.save();");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/trip/TripController/" + trip)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Code", equalTo("99"))
                                                 .body("Account", equalTo(ten)),
                POLL_TIMEOUT_MILLIS / 1000);
    }

    /** A document stays open after a save, so the user may pick a record while the save is running. */
    @Test
    void a_record_picked_while_the_document_is_saved_stays_and_is_saved_next() {
        prepare();
        int thirty = create("/account/AccountController", Map.of("Name", "Thirty", "Number", "30", "SettlementClass", customers));
        assertAll(() -> assertPickDuringSave(MY_DOCUMENT, thirty), () -> assertPickDuringSave(PARTNER_DOCUMENT, thirty));
    }

    private void assertPickDuringSave(Form form, int picked) {
        int row = edit(form, row("Employee", admin), "10", null);
        Selenide.executeJavaScript(HOLD_UPDATE);
        set(form, "Code", "'20'");
        run("page.save();");
        await(form + " is being saved", "return window.answerUpdate ? 'held' : 'pending';", "held");
        set(form, "Account", "'" + picked + "'");
        Selenide.executeJavaScript("window.answerUpdate();");
        await(form + " is saved", "return page.saving ? 'saving' : 'saved';", "saved");
        assertStored(form, row, "20", twenty, suppliers, "the save followed the new code");
        await(form + " keeps the pick, the class is the saved one", "return page.form.Account + '|' + page.form.Settlement;",
                picked + "|" + suppliers);
        await(form + " has an unsaved change", "return String(page.isDirty());", "true");

        run("page.save();");
        assertStored(form, row, "20", picked, customers, "the pick is saved, and the class follows it");
        await(form + " has nothing left to save", "return String(page.isDirty());", "false");
    }

    /**
     * The note under a relation whose records the role may not list: a following one is updated by the
     * save, any other one is kept.
     */
    @Test
    void an_unreadable_relation_says_what_a_save_does_with_it() {
        generateAndPublish();
        assertAll(NOTED_VIEWS.stream()
                             .map(view -> (Executable) () -> {
                                 String html = new String(repository.getResource(PROJECT_PATH + "/gen/followsforms/views/" + view)
                                                                    .getContent(),
                                         StandardCharsets.UTF_8);
                                 assertEquals("unreadable", unreadableNote(html, "Category"), view);
                                 assertEquals("unreadableFollowed", unreadableNote(html, "Account"), view);
                             }));
    }

    /** The catalog key of the first such note after the field of the given relation. */
    private static String unreadableNote(String html, String relation) {
        Matcher note = UNREADABLE_NOTE.matcher(html);
        return note.find(html.indexOf("form." + relation)) ? note.group(1) : "none";
    }

    /** What every such form does with a following to-one and with the one that is read through it. */
    private void assertFollows(Form form, Map<String, Object> owner) {
        int row = edit(form, owner, "10", null);
        set(form, "Code", "'20'");
        save(form);
        assertStored(form, row, "20", twenty, suppliers, "a followed account follows the new code, and the class the new account");

        row = edit(form, owner, "10", null);
        set(form, "Code", "'99'");
        save(form);
        assertStored(form, row, "99", null, null, "no account has the code 99, so the one of 10 is not kept");

        row = edit(form, owner, "10", null);
        set(form, "Account", "'" + twenty + "'");
        set(form, "Code", "'99'");
        save(form);
        assertStored(form, row, "99", twenty, suppliers, "a picked account is sent, and the class follows it");

        row = edit(form, owner, "10", null);
        set(form, "Account", "'" + twenty + "'");
        set(form, "Account", "'" + ten + "'");
        set(form, "Code", "'20'");
        save(form);
        assertStored(form, row, "20", ten, customers, "the stored account picked again is a pick");

        row = edit(form, owner, "10", twenty);
        set(form, "Code", "'99'");
        save(form);
        assertStored(form, row, "99", twenty, suppliers, "an account picked in an earlier edit stays the user's");

        row = edit(form, owner, "10", null);
        set(form, "Note", "'unrelated'");
        save(form);
        assertStored(form, row, "10", ten, customers, "nothing it follows changed");
        assertEquals(ten + "|" + customers,
                Selenide.executeJavaScript("var sent = window.sentUpdates.at(-1); return sent.Account + '|' + sent.Settlement;"),
                form + " sends the stored records while their input is unchanged");
    }

    private static Map<String, Object> row(String owner, int id) {
        return Map.of(owner, id);
    }

    /** Creates a row under the given owner and opens it in the form, ready to be edited. */
    private int edit(Form form, Map<String, Object> owner, String code, Integer account) {
        Map<String, Object> body = new HashMap<>(owner);
        body.put("Code", code);
        if (account != null) {
            body.put("Account", account);
        }
        if (form.isDialog()) {
            deleteRows(form);
        }
        int id = create(form.controller(), body);
        int page = form.isDialog() ? (int) owner.values()
                                                .iterator()
                                                .next()
                : id;
        // through a blank document, so that the page is loaded anew and not only its hash changed
        Selenide.open("about:blank");
        browser.openPath(APP + "/" + form.route()
                                         .formatted(page));
        await(form + " is loaded", "return ['default', 'ready'].includes(page.state) ? String(page.id) : 'pending';", String.valueOf(page));
        if (form.isDialog()) {
            await(form + " lists the row", "var rows = page." + form.rows() + " || []; return rows.length ? String(rows[0].Id) : 'none';",
                    String.valueOf(id));
            run("page." + form.open() + ";");
            await(form + " holds the row", "return String(page." + form.buffer() + ".Id);", String.valueOf(id));
        }
        await(form + " holds the followed account", "return String(page." + form.buffer() + ".Account);",
                String.valueOf(account == null ? ten : account));
        Selenide.executeJavaScript(RECORD_UPDATES);
        return id;
    }

    private void set(Form form, String property, String jsValue) {
        run("page." + form.buffer() + "." + property + " = " + jsValue + ";");
    }

    private void save(Form form) {
        run("page." + form.save() + ";");
        await(form + " sends the update", "return String(window.sentUpdates.length);", "1");
    }

    private static void run(String script) {
        Selenide.executeJavaScript(PAGE + script);
    }

    /**
     * Polls until the script, given the page, answers {@code expected}, and asserts the last answer.
     */
    private static void await(String message, String script, String expected) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value;
        do {
            value = Selenide.executeJavaScript(PAGE + script);
            if (expected.equals(value)) {
                break;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        assertEquals(expected, value, message);
    }

    private void assertStored(Form form, int id, String code, Integer account, Integer settlementClass, String message) {
        restAssuredExecutor.execute(() -> {
            Map<String, Object> stored = given().when()
                                                .get(API + form.controller() + "/" + id)
                                                .then()
                                                .statusCode(200)
                                                .extract()
                                                .jsonPath()
                                                .getMap("");
            assertEquals(code + "|" + account + "|" + settlementClass,
                    stored.get("Code") + "|" + stored.get("Account") + "|" + stored.get("Settlement"), form + ": " + message);
        }, 30);
    }

    private void deleteRows(Form form) {
        AtomicReference<List<Integer>> ids = new AtomicReference<>();
        restAssuredExecutor.execute(() -> ids.set(given().when()
                                                         .get(API + form.controller())
                                                         .then()
                                                         .statusCode(200)
                                                         .extract()
                                                         .jsonPath()
                                                         .getList("Id")));
        for (Integer id : ids.get()) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .delete(API + form.controller() + "/" + id)
                                                     .then()
                                                     .statusCode(greaterThanOrEqualTo(200)));
        }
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

    /** Publishes the application and seeds two accounts, each with its own settlement class. */
    private void prepare() {
        generateAndPublish();
        // The browser signs in as admin: admin is the employee and the partner the records belong to.
        admin = create("/employee/EmployeeController", Map.of("Email", "admin"));
        customers = create("/settlementclass/SettlementClassController", Map.of("Name", "Customers"));
        suppliers = create("/settlementclass/SettlementClassController", Map.of("Name", "Suppliers"));
        ten = create("/account/AccountController", Map.of("Name", "Ten", "Number", "10", "SettlementClass", customers));
        twenty = create("/account/AccountController", Map.of("Name", "Twenty", "Number", "20", "SettlementClass", suppliers));
        ide.openHomePage();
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
