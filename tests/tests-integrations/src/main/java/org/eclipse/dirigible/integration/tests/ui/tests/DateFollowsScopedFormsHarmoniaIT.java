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
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import com.codeborne.selenide.Selenide;

import io.restassured.http.ContentType;

/**
 * #9709: the forms that do not preview a date with {@code follows: addDays(<date>, <days>)} - the
 * personal and the partner form and document, and every line dialog - leave it to the server on an
 * edit that changes one of its inputs: they send it empty unless the user set it, instead of
 * sending the stored date back as if it were the user's own.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DateFollowsScopedFormsHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "datefollowsformsit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/datefollowsforms/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/datefollowsforms/api";

    private static final String INTENT_YAML = """
            name: datefollowsforms
            entities:
              - name: Employee
                identity: email
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, length: 100, unique: true }
              - name: Customer
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: name,    type: string, length: 60 }
                  - { name: dueDays, type: integer }
              - name: Expense
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date }
                  - { name: due,  type: date, follows: "addDays(date, Customer.dueDays)" }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
                  - { name: Employee, kind: manyToOne, to: Employee, required: true, personal: true }
              - name: Permit
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: date,   type: date }
                  - { name: days,   type: integer }
                  - { name: endsOn, type: date, required: true, follows: "addDays(date, days)" }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, required: true, personal: true }
              - name: Claim
                function: Document
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date }
                  - { name: due,  type: date, follows: "addDays(date, Customer.dueDays)" }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
                  - { name: Employee, kind: manyToOne, to: Employee, required: true, personal: true }
              - name: ClaimItem
                function: DocumentItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date }
                  - { name: due,  type: date, follows: "addDays(date, Customer.dueDays)" }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
                  - { name: Claim, kind: manyToOne, to: Claim, composition: true, required: true }
              - name: Visit
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date }
                  - { name: due,  type: date, follows: "addDays(date, Customer.dueDays)" }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
                  - { name: Employee, kind: manyToOne, to: Employee, required: true, partner: true }
              - name: VisitCost
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date }
                  - { name: due,  type: date, follows: "addDays(date, Customer.dueDays)" }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
                  - { name: Visit, kind: manyToOne, to: Visit, composition: true, required: true }
              - name: Bill
                function: Document
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date }
                  - { name: due,  type: date, follows: "addDays(date, Customer.dueDays)" }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
                  - { name: Employee, kind: manyToOne, to: Employee, required: true, partner: true }
              - name: BillItem
                function: DocumentItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date }
                  - { name: due,  type: date, follows: "addDays(date, Customer.dueDays)" }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
                  - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }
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

    /** Holds the answer of the updates sent from here on back until {@code window.answerUpdate()}. */
    private static final String HELD_UPDATE = """
            var held = new Promise(resolve => { window.answerUpdate = resolve; });
            var send = App.services.api.put;
            App.services.api.put = async function () {
              var answer = await send.apply(this, arguments);
              await held;
              return answer;
            };
            """;

    private static boolean published;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    private static int admin;
    private static int ten;
    private static int thirty;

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

    /** What every such form does with a following date. */
    private void assertFollows(Form form, Map<String, Object> owner) {
        int row = edit(form, owner, null);
        set(form, "Date", "'2026-04-01'");
        save(form);
        assertStored(form, row, "2026-04-01", ten, "2026-04-11", "a followed date follows the new date");

        row = edit(form, owner, null);
        set(form, "Customer", "'" + thirty + "'");
        save(form);
        assertStored(form, row, "2026-03-01", thirty, "2026-03-31", "a followed date follows the new customer's days");

        row = edit(form, owner, null);
        set(form, "Date", "''");
        save(form);
        assertStored(form, row, null, ten, null, "nothing is computed without a date");

        row = edit(form, owner, null);
        set(form, "Due", "'2026-03-20'");
        set(form, "Date", "'2026-04-01'");
        save(form);
        assertStored(form, row, "2026-04-01", ten, "2026-03-20", "a date set in this edit is sent");

        row = edit(form, owner, null);
        set(form, "Due", "'2026-03-20'");
        set(form, "Due", "'2026-03-11'");
        set(form, "Date", "'2026-04-01'");
        save(form);
        assertStored(form, row, "2026-04-01", ten, "2026-03-11", "the stored date set again is the user's");

        row = edit(form, owner, "2026-03-20");
        set(form, "Date", "'2026-04-01'");
        save(form);
        assertStored(form, row, "2026-04-01", ten, "2026-03-20", "a date set in an earlier edit stays the user's");

        row = edit(form, owner, null);
        set(form, "Note", "'unrelated'");
        save(form);
        assertStored(form, row, "2026-03-01", ten, "2026-03-11", "nothing it follows changed");
        assertEquals("2026-03-11", Selenide.executeJavaScript("return String(window.sentUpdates.at(-1).Due).slice(0, 10);"),
                form + " sends the stored date while its inputs are unchanged");
    }

    /** The personal document stays open after a save, and shows the date the server stored. */
    @Test
    void a_form_that_stays_open_shows_the_date_the_server_stored() {
        prepare();
        edit(MY_DOCUMENT, row("Employee", admin), null);
        set(MY_DOCUMENT, "Date", "'2026-04-01'");
        save(MY_DOCUMENT);
        await("the form shows the stored date", "return String(page.form.Due);", "2026-04-11");
        await("nothing is left to save", "return String(page.saving) + '|' + String(page.isDirty());", "false|false");
        // It is the server's, so the next edit moves it again.
        set(MY_DOCUMENT, "Date", "'2026-05-01'");
        run("page.save();");
        await("the form shows the date stored next", "return String(page.form.Due);", "2026-05-11");
    }

    /** What the user enters while the save is on its way is theirs, not the answer's to replace. */
    @Test
    void a_date_entered_while_a_personal_document_is_saved_is_kept() {
        prepare();
        assertEnteredDateKept(MY_DOCUMENT);
    }

    @Test
    void a_date_entered_while_a_partner_document_is_saved_is_kept() {
        prepare();
        assertEnteredDateKept(PARTNER_DOCUMENT);
    }

    private void assertEnteredDateKept(Form form) {
        int document = edit(form, row("Employee", admin), null);
        Selenide.executeJavaScript(HELD_UPDATE);
        set(form, "Date", "'2026-04-01'");
        save(form);
        set(form, "Due", "'2026-06-01'");
        Selenide.executeJavaScript("window.answerUpdate();");
        await("the save ended", "return String(page.saving);", "false");
        await("the form keeps the date just entered", "return String(page.form.Due);", "2026-06-01");
        await("it is not saved yet", "return String(page.isDirty());", "true");
        run("page.save();");
        assertStored(form, document, "2026-04-01", ten, "2026-06-01", "the date entered during the save is sent by the next one");
    }

    @Test
    void a_refused_required_date_is_shown_as_it_was_sent_and_can_be_entered_again() {
        prepare();
        int permit = create("/permit/PermitController", Map.of("Employee", admin, "Date", "2026-03-01", "Days", 10));
        browser.openPath(APP + "/my/Permit/" + permit + "/edit");
        await("the form holds the date", "return String(page.form.EndsOn).slice(0, 10);", "2026-03-11");
        run("page.form.Days = '';");
        run("page.save();");
        await("the form shows no date", "return String(page.form.EndsOn) + '|' + page.fieldError;", "|EndsOn");

        run("page.form.EndsOn = '2026-03-11';");
        run("page.save();");
        restAssuredExecutor.execute(() -> {
            Map<String, Object> stored = given().when()
                                                .get(API + "/permit/PermitController/" + permit)
                                                .then()
                                                .statusCode(200)
                                                .extract()
                                                .jsonPath()
                                                .getMap("");
            assertEquals("null|2026-03-11", stored.get("Days") + "|" + stored.get("EndsOn"));
        }, 30);
    }

    private static Map<String, Object> row(String owner, int id) {
        return Map.of(owner, id);
    }

    /** Creates a row under the given owner and opens it in the form, ready to be edited. */
    private int edit(Form form, Map<String, Object> owner, String due) {
        Map<String, Object> body = new HashMap<>(owner);
        body.put("Date", "2026-03-01");
        body.put("Customer", ten);
        if (due != null) {
            body.put("Due", due);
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
        await(form + " holds the date", "return String(page." + form.buffer() + ".Due).slice(0, 10);", due == null ? "2026-03-11" : due);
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

    private void assertStored(Form form, int id, String date, Integer customer, String due, String message) {
        restAssuredExecutor.execute(() -> {
            Map<String, Object> stored = given().when()
                                                .get(API + form.controller() + "/" + id)
                                                .then()
                                                .statusCode(200)
                                                .extract()
                                                .jsonPath()
                                                .getMap("");
            assertEquals(date + "|" + customer + "|" + due, stored.get("Date") + "|" + stored.get("Customer") + "|" + stored.get("Due"),
                    form + ": " + message);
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

    /** Publishes the application and seeds two customers, each with its own days. */
    private void prepare() {
        if (!published) {
            generateAndPublish();
            // The browser signs in as admin: admin is the employee and the partner the records belong to.
            admin = create("/employee/EmployeeController", Map.of("Email", "admin"));
            ten = create("/customer/CustomerController", Map.of("Name", "Ten", "DueDays", 10));
            thirty = create("/customer/CustomerController", Map.of("Name", "Thirty", "DueDays", 30));
        }
        ide.openHomePage();
    }

    /**
     * Once for the class: the tests use rows of their own, and a publish takes most of a test's time.
     */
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
        published = true;
    }
}
