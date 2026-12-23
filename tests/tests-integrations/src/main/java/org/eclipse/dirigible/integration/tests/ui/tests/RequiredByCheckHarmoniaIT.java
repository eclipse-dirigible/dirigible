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

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.Selenide;

import io.restassured.http.ContentType;

/**
 * #9626: a field a check requires is marked {@code *} before the save, not after the refusal.
 *
 * <p>
 * An ungated {@code requiredWhen} marks its field while the condition holds on the form, following
 * the form live, and a {@code forbidWhen} over {@code <field> == null} marks it always. A save that
 * leaves such a field empty is stopped on the page with the check's own message, in the user's
 * language, and one the check allows goes through. The entity form, the document header, the line
 * dialog and their personal and partner twins each render the marker in a template of their own.
 */
class RequiredByCheckHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "checkmarksit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/checkmarks/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/checkmarks/api";

    private static final String INTENT_YAML = """
            name: checkmarks
            languages: [en, bg]
            entities:
              - name: Employee
                identity: email
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, length: 100, unique: true }
              - name: Product
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: kind,   type: integer, defaultValue: 1 }
                  - { name: unit,   type: string, length: 20 }
                  - { name: reason, type: string, length: 100 }
                checks:
                  - { kind: requiredWhen, field: unit, when: "kind == 1", message: Goods need a unit }
                  - { kind: forbidWhen, when: "reason == null", message: Give a reason }
              - name: Receipt
                function: Document
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: kind,   type: integer, defaultValue: 1 }
                  - { name: unit,   type: string, length: 20 }
                  - { name: reason, type: string, length: 100 }
                checks:
                  - { kind: requiredWhen, field: unit, when: "kind == 1", message: Goods need a unit }
                  - { kind: forbidWhen, when: "reason == null", message: Give a reason }
              - name: ReceiptItem
                function: DocumentItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: kind,   type: integer, defaultValue: 1 }
                  - { name: unit,   type: string, length: 20 }
                  - { name: reason, type: string, length: 100 }
                relations:
                  - { name: Receipt, kind: manyToOne, to: Receipt, composition: true, required: true }
                checks:
                  - { kind: requiredWhen, field: unit, when: "kind == 1", message: Goods need a unit }
                  - { kind: forbidWhen, when: "reason == null", message: Give a reason }
              - name: Timesheet
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: kind,   type: integer, defaultValue: 1 }
                  - { name: unit,   type: string, length: 20 }
                  - { name: reason, type: string, length: 100 }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, personal: true }
                checks:
                  - { kind: requiredWhen, field: unit, when: "kind == 1", message: Goods need a unit }
                  - { kind: forbidWhen, when: "reason == null", message: Give a reason }
              - name: Claim
                function: Document
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: kind,   type: integer, defaultValue: 1 }
                  - { name: unit,   type: string, length: 20 }
                  - { name: reason, type: string, length: 100 }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, personal: true }
                checks:
                  - { kind: requiredWhen, field: unit, when: "kind == 1", message: Goods need a unit }
                  - { kind: forbidWhen, when: "reason == null", message: Give a reason }
              - name: ClaimItem
                function: DocumentItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: kind,   type: integer, defaultValue: 1 }
                  - { name: unit,   type: string, length: 20 }
                  - { name: reason, type: string, length: 100 }
                relations:
                  - { name: Claim, kind: manyToOne, to: Claim, composition: true, required: true }
                checks:
                  - { kind: requiredWhen, field: unit, when: "kind == 1", message: Goods need a unit }
                  - { kind: forbidWhen, when: "reason == null", message: Give a reason }
              - name: Expense
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: kind,   type: integer, defaultValue: 1 }
                  - { name: unit,   type: string, length: 20 }
                  - { name: reason, type: string, length: 100 }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, partner: true }
                checks:
                  - { kind: requiredWhen, field: unit, when: "kind == 1", message: Goods need a unit }
                  - { kind: forbidWhen, when: "reason == null", message: Give a reason }
              - name: ExpenseNote
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: kind,   type: integer, defaultValue: 1 }
                  - { name: unit,   type: string, length: 20 }
                  - { name: reason, type: string, length: 100 }
                relations:
                  - { name: Expense, kind: manyToOne, to: Expense, composition: true, required: true }
                checks:
                  - { kind: requiredWhen, field: unit, when: "kind == 1", message: Goods need a unit }
                  - { kind: forbidWhen, when: "reason == null", message: Give a reason }
              - name: Bill
                function: Document
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: kind,   type: integer, defaultValue: 1 }
                  - { name: unit,   type: string, length: 20 }
                  - { name: reason, type: string, length: 100 }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, partner: true }
                checks:
                  - { kind: requiredWhen, field: unit, when: "kind == 1", message: Goods need a unit }
                  - { kind: forbidWhen, when: "reason == null", message: Give a reason }
              - name: BillItem
                function: DocumentItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: kind,   type: integer, defaultValue: 1 }
                  - { name: unit,   type: string, length: 20 }
                  - { name: reason, type: string, length: 100 }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }
                checks:
                  - { kind: requiredWhen, field: unit, when: "kind == 1", message: Goods need a unit }
                  - { kind: forbidWhen, when: "reason == null", message: Give a reason }
            """;

    private static final String BG_OVERLAY = """
            {
              "checkmarks-model": {
                "checks": {
                  "Product_requiredWhen_unit": "Стоките имат мярка",
                  "Product_forbidWhen_1": "Посочете причина",
                  "Receipt_requiredWhen_unit": "Стоките имат мярка",
                  "Receipt_forbidWhen_1": "Посочете причина",
                  "ReceiptItem_requiredWhen_unit": "Стоките имат мярка",
                  "ReceiptItem_forbidWhen_1": "Посочете причина",
                  "Timesheet_requiredWhen_unit": "Стоките имат мярка",
                  "Timesheet_forbidWhen_1": "Посочете причина",
                  "Claim_requiredWhen_unit": "Стоките имат мярка",
                  "Claim_forbidWhen_1": "Посочете причина",
                  "ClaimItem_requiredWhen_unit": "Стоките имат мярка",
                  "ClaimItem_forbidWhen_1": "Посочете причина",
                  "Expense_requiredWhen_unit": "Стоките имат мярка",
                  "Expense_forbidWhen_1": "Посочете причина",
                  "ExpenseNote_requiredWhen_unit": "Стоките имат мярка",
                  "ExpenseNote_forbidWhen_1": "Посочете причина",
                  "Bill_requiredWhen_unit": "Стоките имат мярка",
                  "Bill_forbidWhen_1": "Посочете причина",
                  "BillItem_requiredWhen_unit": "Стоките имат мярка",
                  "BillItem_forbidWhen_1": "Посочете причина"
                }
              }
            }
            """;

    private static final String UNIT_MISSING = "Стоките имат мярка";

    private static final String REASON_MISSING = "Посочете причина";

    /**
     * Defines {@code page()}, the generated page's data, and counts the writes the page sends. A POST
     * to a controller's {@code /search} or {@code /count} is a read: the list a saved form returns to
     * sends one of each.
     */
    private static final String PREPARE = """
            window.page = () => Alpine.$data(document.querySelector('[x-data$="FormPage"], [x-data$="DocumentPage"]'));
            window.__writes = 0;
            var send = window.fetch;
            window.fetch = function (url, options) {
              var path = String(url).split('?')[0];
              if (options && ['POST', 'PUT'].includes(options.method) && path.includes('Controller')
                  && !/\\/(search|count)$/.test(path)) window.__writes++;
              return send.apply(this, arguments);
            };
            """;

    /** The labels of the visible Unit and Reason inputs, each with its marker when one shows. */
    private static final String MARKERS = """
            return ['Unit', 'Reason'].map(name => {
              var label = [...document.querySelectorAll('label')].filter(l => l.checkVisibility())
                .filter(l => l.querySelector('span') && l.querySelector('span').textContent.trim() === name).pop();
              if (!label) return 'none';
              var marked = [...label.querySelectorAll('span')].some(s => s.textContent.trim() === '*' && s.checkVisibility());
              return name + (marked ? '*' : '');
            }).join('|');
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void a_field_a_check_requires_is_marked_and_asked_for_on_the_page() {
        generate();
        // The platform registers en-US only; a deployment that speaks Bulgarian registers the locale.
        write(PROJECT_PATH + "/i18n/bg-BG/checkmarks.model.json", BG_OVERLAY);
        write(PROJECT_PATH + "/configs/bg-BG.json",
                "{ \"id\": \"bg-BG\", \"label\": \"Български\", \"common\": \"/" + PROJECT + "/i18n/bg-BG/common.json\" }");
        write(PROJECT_PATH + "/i18n/bg-BG/common.json", "{}");
        write(PROJECT_PATH + "/extensions/bg-BG.extension",
                "{ \"extensionPoint\": \"application-locales\", \"module\": \"" + PROJECT + "/configs/bg-BG.json\" }");
        publish();
        // The browser signs in as admin: admin is the employee and the partner the scoped pages belong to.
        create("/employee/EmployeeController", Map.of("Email", "admin"));

        ide.openHomePage();
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
        Selenide.executeJavaScript("localStorage.setItem('codbex.harmonia.language', 'bg');");

        theEntityFormFollowsTheTypedValue();
        header("/Receipt/create", "page().errors.Unit", "page().errors.Reason");
        lines("page().openRowDialog(null)", "page().draft", "page().saveDraft()", "page().draftError");
        header("/my/Timesheet/create", "page().error", "page().error");
        header("/my/Claim/create", "page().error", "page().error");
        lines("page().openItem(null)", "page().draft", "page().saveItem()", "page().itemError");
        // The rows of a partner record are added on its preview.
        header("/partner/Bill/create", "page().error", "page().error");
        openPage("/partner/Bill/1/preview");
        lines("page().openItem(null)", "page().draft", "page().saveItem()", "page().itemError");
        header("/partner/Expense/create", "page().error", "page().error");
        openPage("/partner/Expense/1/preview");
        lines("page().addChild(page().children[0])", "page().childDraft", "page().saveChildRow()", "page().childError");
    }

    /** The plain form as a person uses it: the default kind marks the unit, another kind unmarks it. */
    private void theEntityFormFollowsTheTypedValue() {
        openPage("/Product/create");
        assertEquals("Unit*|Reason*", poll(MARKERS, "Unit*|Reason*"), "the default kind makes the unit required");
        clickCreate();
        assertEquals(UNIT_MISSING, poll(shownError("Unit"), UNIT_MISSING));
        assertEquals(REASON_MISSING, poll(shownError("Reason"), REASON_MISSING));
        assertEquals("0", writes(), "the page must stop the save itself");

        Selenide.$("#f_Kind")
                .setValue("2");
        assertEquals("Unit|Reason*", poll(MARKERS, "Unit|Reason*"), "another kind must unmark the unit");
        assertEquals("", poll(shownError("Unit"), ""), "the unit's error must go with its marker");
        Selenide.$("#f_Kind")
                .setValue("1");
        assertEquals("Unit*|Reason*", poll(MARKERS, "Unit*|Reason*"), "the marker must follow the form back");

        Selenide.$("#f_Kind")
                .setValue("2");
        Selenide.$("#f_Reason")
                .setValue("one");
        clickCreate();
        assertEquals("1", poll("return String(window.__writes)", "1"), "a save the checks allow must be sent");
        awaitCreated("/Product/create");
    }

    /** A created record's page has another address: the next page is opened once it has moved there. */
    private static void awaitCreated(String route) {
        assertEquals("true", poll("return String(!location.hash.includes('/create'))", "true"), route + " must create the record");
        assertEquals("1", writes(), route + " must send the record once");
    }

    private static void clickCreate() {
        Selenide.$$("[x-data=ProductFormPage] button[data-variant=primary]")
                .findBy(Condition.visible)
                .click();
    }

    private void header(String route, String unitError, String reasonError) {
        openPage(route);
        form(route, "page().form", "page().save()", unitError, reasonError);
        awaitCreated(route);
    }

    /** The dialog a line is written in, opened on the record that is on screen. */
    private void lines(String open, String draft, String save, String error) {
        assertEquals("true", poll("return String(!page().isDirty() && page().state !== 'loading' && page().id != null)", "true"));
        Selenide.executeJavaScript("window.__writes = 0; " + open + ";");
        form(open, draft, save, error, error);
    }

    private void form(String where, String record, String save, String unitError, String reasonError) {
        assertEquals("Unit*|Reason*", poll(MARKERS, "Unit*|Reason*"), where + " must mark the fields its checks require");
        Selenide.executeJavaScript(save + ";");
        assertEquals(UNIT_MISSING, poll("return String(" + unitError + ")", UNIT_MISSING), where);
        assertEquals("0", writes(), where + " must stop the save itself");

        Selenide.executeJavaScript(record + ".Kind = 2;");
        assertEquals("Unit|Reason*", poll(MARKERS, "Unit|Reason*"), where + " must unmark the unit with its condition");
        Selenide.executeJavaScript(save + ";");
        assertEquals(REASON_MISSING, poll("return String(" + reasonError + ")", REASON_MISSING), where);
        assertEquals("0", writes(), where + " must stop the save itself");

        Selenide.executeJavaScript(record + ".Reason = 'one'; " + save + ";");
        assertEquals("1", poll("return String(window.__writes)", "1"), where + " must send a save the checks allow");
    }

    /**
     * Opens a page of the application afresh and waits for its form and its translations: a refused
     * save keeps the message it resolved, so one refused before the catalogs are there stays English.
     */
    private void openPage(String route) {
        browser.openPath(APP + route);
        Selenide.refresh();
        assertEquals("true", poll("""
                var root = document.querySelector('[x-data$="FormPage"], [x-data$="DocumentPage"]');
                return String(!!root && !!window.Alpine && Alpine.store('i18n').ready && Alpine.$data(root).state !== 'loading');
                """, "true"), route + " must render");
        Selenide.executeJavaScript(PREPARE);
    }

    private static String shownError(String field) {
        return """
                var error = document.getElementById('f_%s').closest('[x-h-field]').querySelector('[x-h-field-error]');
                return error.checkVisibility() ? error.textContent.trim() : '';
                """.formatted(field);
    }

    private static String writes() {
        return Selenide.executeJavaScript("return String(window.__writes)");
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
        Selenide.executeJavaScript("localStorage.removeItem('codbex.harmonia.language');");
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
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
