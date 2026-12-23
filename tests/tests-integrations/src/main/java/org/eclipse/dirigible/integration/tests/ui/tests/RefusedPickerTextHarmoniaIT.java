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
import static org.hamcrest.Matchers.notNullValue;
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
 * #9645: a date, month or week text its picker refused stops whatever would send the value the
 * field held before it.
 *
 * <p>
 * A picker that refuses a text leaves it on screen and its model on the previous value, so each
 * page types a day, types a text that is none over it and presses its button: nothing may be sent,
 * the field is named with the picker's own hint, and the corrected day goes through. The entity
 * form, the document header, the line dialog, their personal and partner twins, the task form, the
 * prompt of an action, the list's filter and the report's parameters each send from code of their
 * own.
 */
class RefusedPickerTextHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "refusedpickerit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String GEN = "/services/web/" + PROJECT + "/gen";
    private static final String APP = GEN + "/refusedpicker/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/refusedpicker/api";
    private static final String TASK_FORM = GEN + "/ReviewAudit/forms/ReviewAudit/index.html";
    private static final String REPORT = GEN + "/visitsbyperiod/reports/VisitsByPeriod/index.html";
    private static final String TASKS = "/services/inbox/tasks";

    private static final String INTENT_YAML = """
            name: refusedpicker
            entities:
              - name: Employee
                identity: email
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, length: 100, unique: true }
              - name: AuditStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 40 }
              - name: Visit
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: heldOn, type: date }
                  - { name: period, type: month }
                  - { name: sprint, type: week }
              - name: Audit
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: heldOn, type: date }
                  - { name: note,   type: string, length: 40 }
                  - { name: closedOn, type: date, readOnly: true }
                relations:
                  - { name: Status, kind: manyToOne, to: AuditStatus, function: EntityStatus, init: 1 }
              - name: Receipt
                function: Document
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: heldOn, type: date }
              - name: ReceiptItem
                function: DocumentItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: heldOn, type: date }
                relations:
                  - { name: Receipt, kind: manyToOne, to: Receipt, composition: true, required: true }
              - name: Timesheet
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: heldOn, type: date }
                  - { name: period, type: month }
                  - { name: sprint, type: week }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, personal: true }
              - name: Claim
                function: Document
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: heldOn, type: date }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, personal: true }
              - name: ClaimItem
                function: DocumentItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: heldOn, type: date }
                relations:
                  - { name: Claim, kind: manyToOne, to: Claim, composition: true, required: true }
              - name: Expense
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: heldOn, type: date }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, partner: true }
              - name: ExpenseNote
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: heldOn, type: date }
                relations:
                  - { name: Expense, kind: manyToOne, to: Expense, composition: true, required: true }
              - name: Bill
                function: Document
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: heldOn, type: date }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, partner: true }
              - name: BillItem
                function: DocumentItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: heldOn, type: date }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }
            transitions:
              - name: CloseAudit
                forEntity: Audit
                from: [1]
                setStatus: 2
                label: Close
                prompt:
                  - { field: closedOn, required: true }
            processes:
              - name: AuditReview
                trigger: { onCreate: Audit }
                steps:
                  - { name: review, kind: userTask, args: { assignee: approver, form: ReviewAudit } }
                  - { name: done,   kind: end }
            forms:
              - { name: ReviewAudit, forEntity: Audit, fields: [note, heldOn], editable: [heldOn], actions: [approve] }
            permissions:
              - { role: Approver, description: Approver, can: [Audit:read] }
            reports:
              - name: VisitsByPeriod
                source: Visit
                dimensions: [period]
                measures: ["count(*)"]
                parameters:
                  - { name: fromDate, target: heldOn, op: ge, initial: "2026-01-01" }
            seeds:
              - name: audit-statuses
                entity: AuditStatus
                rows:
                  - { id: 1, name: Open }
                  - { id: 2, name: Closed }
            """;

    private static final String DATE_HINT = "Enter the date as yyyy-mm-dd.";

    /** The refusal as a page says it away from the field. */
    private static final String HELD_ON = "Held On: " + DATE_HINT;

    /** A day that does not exist, in a form no Date pattern makes one of. */
    private static final String NO_DAY = "31.02.2026";

    /** Defines {@code page()}, the generated page's data, and counts the writes the page sends. */
    private static final String PREPARE = """
            window.page = () => Alpine.$data(document.querySelector('[x-data$="FormPage"], [x-data$="DocumentPage"]'));
            window.__writes = 0;
            var send = window.fetch;
            window.fetch = function (url, options) {
              if (options && ['POST', 'PUT'].includes(options.method) && /Controller|tasks/.test(String(url))) window.__writes++;
              return send.apply(this, arguments);
            };
            """;

    /** The texts of the visible alerts and field errors. */
    private static final String SHOWN_ERRORS = """
            return [...new Set([...document.querySelectorAll('[x-h-alert-description], [data-filter-pick-error], [x-h-field-error]')]
              .filter(e => e.checkVisibility() && e.innerText.trim()).map(e => e.innerText.trim()))].join('|');
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void a_save_stops_at_the_refused_text_on_every_page_kind() {
        generate();
        publish();
        // The browser signs in as admin: admin is the employee and the partner the scoped pages belong to.
        create("/employee/EmployeeController", Map.of("Email", "admin"));
        ide.openHomePage();

        theEntityForm();
        theEntityFormInEditMode();

        String summary = "Fields that need attention: Held On";
        header("/Receipt/create", summary + "|" + DATE_HINT);
        openPage("/Receipt/1/edit");
        lines("page().openRowDialog(null)", "draft");
        header("/my/Timesheet/create", HELD_ON);
        refusedOnPersonalForm();
        header("/my/Claim/create", HELD_ON);
        openPage("/my/Claim/1/edit");
        lines("page().openItem(null)", "draft");
        aLineOpenedAgainShowsItsOwnDay();
        // The rows of a partner record are added on its preview.
        header("/partner/Bill/create", HELD_ON);
        openPage("/partner/Bill/1/preview");
        lines("page().openItem(null)", "draft");
        header("/partner/Expense/create", HELD_ON);
        openPage("/partner/Expense/1/preview");
        lines("page().addChild(page().children[0])", "childDraft");
    }

    @Test
    void a_task_an_action_a_filter_and_a_report_stop_at_the_refused_text() {
        generate();
        publish();
        int audit = create("/audit/AuditController", Map.of("Note", "one", "HeldOn", "2026-09-06"));
        create("/visit/VisitController", Map.of("HeldOn", "2026-09-06", "Period", "2026-09"));
        ide.openHomePage();

        theTaskForm(audit);
        theActionPrompt(audit);
        theListFilter();
        theReport();
    }

    /** Date, month and week on one new record: each refused text is named, and none is saved. */
    private void theEntityForm() {
        openPage("/Visit/create");
        type(input("form.HeldOn"), "2026-09-06");
        type(input("form.Period"), "2026-09");
        type(input("form.Sprint"), "2026-W36");
        assertHeld("page().form", "2026-09-06|2026-09|2026-W36");
        type(input("form.HeldOn"), NO_DAY);
        type(input("form.Period"), "soon");
        type(input("form.Sprint"), "later");
        assertHeld("page().form", "2026-09-06|2026-09|2026-W36");
        click("[x-data=VisitFormPage]");
        assertEquals("Fields that need attention: Held On, Period, Sprint",
                poll("return page().errors.__summary || ''", "Fields that need attention: Held On, Period, Sprint"));
        assertEquals(DATE_HINT, Selenide.executeJavaScript("return page().errors.HeldOn"));
        assertEquals("0", writes(), "nothing may be saved while a picker shows a text it refused");

        // An emptied field is a value like any other; a corrected one takes its error along.
        type(input("form.Period"), Keys.DELETE.toString());
        type(input("form.Sprint"), "2026-W37");
        assertEquals("Fields that need attention: Held On, Period, Sprint|" + DATE_HINT,
                poll(SHOWN_ERRORS, "Fields that need attention: Held On, Period, Sprint|" + DATE_HINT));
        type(input("form.HeldOn"), "2026-09-07");
        assertEquals("", poll(SHOWN_ERRORS, ""), "a corrected text takes its error along");
        click("[x-data=VisitFormPage]");
        assertEquals("1", poll("return String(window.__writes)", "1"));
        assertStored("/visit/VisitController/1", "HeldOn", equalTo("2026-09-07"));
        assertStored("/visit/VisitController/1", "Period", equalTo(null));
        assertStored("/visit/VisitController/1", "Sprint", equalTo("2026-W37"));
    }

    /**
     * On a stored record a refused text is the only change there is: Save stays pressable to say so,
     * and Ctrl+S takes the text being typed as leaving the field would.
     */
    private void theEntityFormInEditMode() {
        openPage("/Visit/1/edit");
        assertEquals("false", poll("return String(page().isDirty())", "false"));
        type(input("form.HeldOn"), NO_DAY);
        click("[x-data=VisitFormPage]");
        assertEquals(DATE_HINT, poll("return page().errors.HeldOn || ''", DATE_HINT));
        assertEquals("0", writes());

        // Discarding while staying on the page shows the stored day again.
        Selenide.executeJavaScript("page().confirmLeave(null, 'continue'); page().leaveDiscard();");
        assertEquals("2026-09-07|false",
                poll("return document.getElementById('f_HeldOn').value + '|' + page().isDirty()", "2026-09-07|false"));

        input("form.HeldOn").sendKeys(Keys.END);
        input("form.HeldOn").sendKeys(Keys.chord(Keys.SHIFT, Keys.HOME), NO_DAY, Keys.chord(Keys.CONTROL, "s"));
        assertEquals(DATE_HINT, poll("return page().errors.HeldOn || ''", DATE_HINT), "Ctrl+S reads what is being typed");
        assertEquals("0", writes());
        input("form.HeldOn").sendKeys(Keys.END);
        input("form.HeldOn").sendKeys(Keys.chord(Keys.SHIFT, Keys.HOME), "2026-09-08", Keys.chord(Keys.CONTROL, "s"));
        assertStored("/visit/VisitController/1", "HeldOn", equalTo("2026-09-08"));
    }

    private void refusedOnPersonalForm() {
        openPage("/my/Timesheet/create");
        type(input("form.Period"), "soon");
        click("[x-data$=FormPage]");
        assertEquals("Period: Enter a valid month.", poll("return String(page().error)", "Period: Enter the month as yyyy-mm."));
        type(input("form.Period"), "2026-09");
        type(input("form.Sprint"), "later");
        click("[x-data$=FormPage]");
        poll("return String((page().error || '').startsWith('Sprint: '))", "true");
        assertEquals("Sprint", Selenide.executeJavaScript("return page().fieldError"));
        assertEquals("0", writes());
        Selenide.executeJavaScript("page().clearPristine();");
    }

    private void header(String route, String expected) {
        openPage(route);
        type(input("form.HeldOn"), "2026-09-06");
        type(input("form.HeldOn"), NO_DAY);
        click("[x-data$=FormPage], [x-data$=DocumentPage]");
        assertEquals(expected, poll(SHOWN_ERRORS, expected), route + " must name the refused field");
        assertEquals("0", writes(), route + " must stop the save itself");
        type(input("form.HeldOn"), "2026-09-07");
        click("[x-data$=FormPage], [x-data$=DocumentPage]");
        assertEquals("1", poll("return String(window.__writes)", "1"), route + " must send the corrected day");
        assertEquals("true", poll("return String(!location.hash.includes('/create'))", "true"), route + " must create the record");
        String entity = route.split("/")[route.split("/").length - 2];
        assertStored("/" + entity.toLowerCase() + "/" + entity + "Controller/1", "HeldOn", equalTo("2026-09-07"));
    }

    /** The dialog a line is written in, opened on the record that is on screen. */
    private void lines(String open, String buffer) {
        assertEquals("true", poll("return String(!page().isDirty() && page().state !== 'loading' && page().id != null)", "true"));
        Selenide.executeJavaScript("window.__writes = 0; " + open + ";");
        type(input(buffer + ".HeldOn"), "2026-09-06");
        type(input(buffer + ".HeldOn"), NO_DAY);
        clickInDialog();
        assertEquals(HELD_ON, poll(SHOWN_ERRORS, HELD_ON), open + " must name the refused field");
        assertEquals("0", writes(), open + " must stop the save itself");
        type(input(buffer + ".HeldOn"), "2026-09-07");
        clickInDialog();
        assertEquals("1", poll("return String(window.__writes)", "1"), open + " must send the corrected day");
    }

    /** A refused text is dropped with the dialog: the line opened again shows the day it holds. */
    private void aLineOpenedAgainShowsItsOwnDay() {
        assertEquals("1", poll("return String(!page().itemDialog && page().items.length)", "1"));
        String open = "page().openItem(page().items[0]);";
        Selenide.executeJavaScript(open);
        type(input("draft.HeldOn"), NO_DAY);
        String shown = "return document.querySelector('[data-picker=\"draft.HeldOn\"] input').value";
        assertEquals(NO_DAY, poll(shown, NO_DAY));
        Selenide.executeJavaScript("page().itemDialog = false;");
        Selenide.executeJavaScript(open);
        assertEquals("2026-09-07", poll(shown, "2026-09-07"));
        Selenide.executeJavaScript("page().itemDialog = false;");
    }

    private void theTaskForm(int audit) {
        String match = "find { it.processInstanceBusinessKey == '" + audit + "' }.id";
        AtomicReference<String> task = new AtomicReference<>();
        restAssuredExecutor.execute(() -> task.set(given().when()
                                                          .get(TASKS + "?type=groups")
                                                          .then()
                                                          .statusCode(200)
                                                          .body(match, notNullValue())
                                                          .extract()
                                                          .path(match)),
                POLL_TIMEOUT_MILLIS / 1000);
        browser.openPath(TASK_FORM + "?taskId=" + task.get());
        assertEquals("true",
                poll("return String(!!window.Alpine && !!document.querySelector('[data-picker] input')"
                        + " && document.querySelector('[data-picker] input').value === '2026-09-06')", "true"),
                "the task form must render");
        Selenide.executeJavaScript(PREPARE);
        SelenideElement heldOn = Selenide.$("[data-picker] input");
        type(heldOn, NO_DAY);
        clickButton("Approve");
        String refusal = "Submit failed: " + HELD_ON;
        assertEquals(refusal, poll("return Alpine.$data(document.body).message || ''", refusal));
        assertEquals("0", writes(), "the task must not be completed with the day from before the refused text");
        type(heldOn, "2026-09-07");
        clickButton("Approve");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(TASKS + "?type=groups")
                                                 .then()
                                                 .statusCode(200)
                                                 .body(match, equalTo(null)),
                POLL_TIMEOUT_MILLIS / 1000);
    }

    private void theActionPrompt(int audit) {
        browser.openPath(APP + "/Audit");
        Selenide.refresh();
        Selenide.$$("td")
                .findBy(Condition.exactText("one"))
                .shouldBe(Condition.visible)
                .click();
        Selenide.$("[x-h-sheet] button[aria-label='More actions']")
                .shouldBe(Condition.visible)
                .click();
        Selenide.$$("li")
                .filterBy(Condition.visible)
                .findBy(Condition.text("Close"))
                .click();
        SelenideElement closedOn = input("prompt.ClosedOn");
        type(closedOn, "2026-10-01");
        type(closedOn, NO_DAY);
        String run = "Alpine.store('customActions').promptRun();";
        Selenide.executeJavaScript(run);
        String refusal = "Closed On: " + DATE_HINT;
        assertEquals(refusal, poll("return Alpine.store('customActions').promptRefusal", refusal));
        assertStored("/audit/AuditController/" + audit, "Status", equalTo(1));
        type(closedOn, "2026-10-02");
        Selenide.executeJavaScript(run);
        assertStored("/audit/AuditController/" + audit, "ClosedOn", equalTo("2026-10-02"));
    }

    private void theListFilter() {
        String list = "Alpine.$data(document.querySelector('[x-data=VisitManageListPage]'))";
        browser.openPath(APP + "/Visit");
        Selenide.refresh();
        assertEquals("1", poll("var p = document.querySelector('[x-data=VisitManageListPage]');"
                + " return p && window.Alpine ? String((Alpine.$data(p).items || []).length) : ''", "1"));
        Selenide.executeJavaScript(list + ".filterOpen = true;");
        Selenide.sleep(POLL_INTERVAL_MILLIS);
        Selenide.executeJavaScript(list + ".openFilterEditor('HeldOn');");
        type(input("filter.from"), "2026-09-01");
        type(input("filter.from"), NO_DAY);
        clickButton("Apply");
        String refusal = "From: " + DATE_HINT;
        assertEquals(refusal, poll(SHOWN_ERRORS, refusal));
        assertEquals("0", Selenide.executeJavaScript("return String(" + list + ".activeFilterChips.length)"), "no filter is applied");
        type(input("filter.from"), "2026-09-07");
        clickButton("Apply");
        assertEquals("0", poll("return String(" + list + ".items.length)", "0"), "the corrected day filters");
    }

    private void theReport() {
        browser.openPath(REPORT);
        assertEquals("true", poll("return String(!!window.Alpine && !!document.querySelector('[data-picker] input'))", "true"));
        SelenideElement from = input("params.fromDate");
        type(from, "2026-09-01");
        type(from, NO_DAY);
        clickButton("Apply");
        String error = "var e = document.querySelector('[data-param-error]'); return e.checkVisibility() ? e.innerText.trim() : ''";
        String refusal = "From Date: " + DATE_HINT;
        assertEquals(refusal, poll(error, refusal), "the report must name the refused parameter");
        type(from, "2026-09-07");
        assertEquals("", poll(error, ""), "the corrected text takes the error along");
        clickButton("Apply");
        assertEquals("2026-09-07",
                Selenide.executeJavaScript("return Alpine.$data(document.querySelector('[data-picker]')).params.fromDate"));
    }

    private void assertHeld(String form, String expected) {
        assertEquals(expected, poll("var f = " + form + "; return [f.HeldOn, f.Period, f.Sprint].join('|')", expected));
    }

    private static SelenideElement input(String picker) {
        return Selenide.$("[data-picker='" + picker + "'] input");
    }

    /** Types the text over what the picker's input shows, and leaves the field. */
    private static void type(SelenideElement input, String text) {
        input.shouldBe(Condition.visible)
             .sendKeys(Keys.END);
        input.sendKeys(Keys.chord(Keys.SHIFT, Keys.HOME), text, Keys.TAB);
    }

    /** Presses the page's own Save. */
    private static void click(String page) {
        Selenide.$$(page.replace(",", " button[data-variant=primary],") + " button[data-variant=primary]")
                .findBy(Condition.visible)
                .shouldBe(Condition.enabled)
                .click();
    }

    private static void clickInDialog() {
        Selenide.$$("[x-h-dialog-overlay][data-open=true] button[data-variant=primary]")
                .findBy(Condition.visible)
                .click();
    }

    private static void clickButton(String text) {
        Selenide.$$("button")
                .filterBy(Condition.visible)
                .findBy(Condition.exactText(text))
                .click();
    }

    /** Opens a page of the application afresh and waits for its form to settle. */
    private void openPage(String route) {
        browser.openPath(APP + route);
        Selenide.refresh();
        assertEquals("true", poll("""
                var root = document.querySelector('[x-data$="FormPage"], [x-data$="DocumentPage"]');
                return String(!!root && !!window.Alpine && Alpine.$data(root).state !== 'loading' && Alpine.$data(root).pristine !== null);
                """, "true"), route + " must render");
        Selenide.executeJavaScript(PREPARE);
    }

    private static String writes() {
        return Selenide.executeJavaScript("return String(window.__writes)");
    }

    private void assertStored(String record, String property, Matcher<?> expected) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + record)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(property, expected),
                POLL_TIMEOUT_MILLIS / 1000);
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

    private static String poll(String script, String expected) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value;
        do {
            value = Selenide.executeJavaScript(script);
            if (expected.equals(value)) {
                return value;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        return value;
    }

    private void write(String path, String content) {
        if (repository.hasResource(path)) {
            repository.getResource(path)
                      .setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void generate() {
        write(PROJECT_PATH + "/app.intent", INTENT_YAML);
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
    }

    private void publish() {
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
