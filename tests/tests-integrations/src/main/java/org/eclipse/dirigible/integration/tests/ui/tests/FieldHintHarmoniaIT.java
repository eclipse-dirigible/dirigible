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

import com.codeborne.selenide.Selenide;

import io.restassured.http.ContentType;

/**
 * #9627: a field's {@code description:} shows as a hint under its input on a document header, in
 * the line dialog and on the personal and partner pages, as it does on the entity form, in the
 * user's language.
 */
class FieldHintHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "fieldhintsit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/fieldhints/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/fieldhints/api";

    private static final String INTENT_YAML = """
            name: fieldhints
            languages: [en, bg]
            entities:
              - name: Employee
                identity: email
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, length: 100, unique: true }
              - name: Receipt
                function: Document
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 100, description: "The buyer's own words" }
              - name: ReceiptItem
                function: DocumentItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 100, description: "The buyer's own words" }
                relations:
                  - { name: Receipt, kind: manyToOne, to: Receipt, composition: true, required: true }
              - name: Timesheet
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 100, description: "The buyer's own words" }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, personal: true }
              - name: Claim
                function: Document
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 100, description: "The buyer's own words" }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, personal: true }
              - name: ClaimItem
                function: DocumentItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 100, description: "The buyer's own words" }
                relations:
                  - { name: Claim, kind: manyToOne, to: Claim, composition: true, required: true }
              - name: Expense
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 100, description: "The buyer's own words" }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, partner: true }
              - name: ExpenseNote
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 100, description: "The buyer's own words" }
                relations:
                  - { name: Expense, kind: manyToOne, to: Expense, composition: true, required: true }
              - name: Bill
                function: Document
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 100, description: "The buyer's own words" }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, partner: true }
              - name: BillItem
                function: DocumentItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 100, description: "The buyer's own words" }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }
            """;

    private static final String BG_OVERLAY = """
            {
              "fieldhints-model": {
                "t": {
                  "RECEIPT_NOTE_description": "Думите на купувача",
                  "RECEIPT_ITEM_NOTE_description": "Думите на купувача",
                  "TIMESHEET_NOTE_description": "Думите на купувача",
                  "CLAIM_NOTE_description": "Думите на купувача",
                  "CLAIM_ITEM_NOTE_description": "Думите на купувача",
                  "EXPENSE_NOTE_description": "Думите на купувача",
                  "EXPENSE_NOTE_NOTE_description": "Думите на купувача",
                  "BILL_NOTE_description": "Думите на купувача",
                  "BILL_ITEM_NOTE_description": "Думите на купувача"
                }
              }
            }
            """;

    /** The hints on screen under the inputs of the Note fields: the header's, then the dialog's. */
    private static final String HINTS = """
            var root = document.querySelector('[x-data$="FormPage"], [x-data$="DocumentPage"]');
            if (!root || !window.Alpine || Alpine.$data(root).state === 'loading') return 'pending';
            window.page = Alpine.$data(root);
            return [...root.querySelectorAll('[x-h-field-description]')].filter(p => p.checkVisibility())
              .map(p => p.textContent.trim()).join('|');
            """;

    private int receipt;
    private int claim;
    private int bill;
    private int expense;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void a_description_is_a_hint_on_the_document_the_line_dialog_and_the_scoped_pages() {
        generate();
        // The platform registers en-US only; a deployment that speaks Bulgarian registers the locale.
        write(PROJECT_PATH + "/i18n/bg-BG/fieldhints.model.json", BG_OVERLAY);
        write(PROJECT_PATH + "/configs/bg-BG.json",
                "{ \"id\": \"bg-BG\", \"label\": \"Български\", \"common\": \"/" + PROJECT + "/i18n/bg-BG/common.json\" }");
        write(PROJECT_PATH + "/i18n/bg-BG/common.json", "{}");
        write(PROJECT_PATH + "/extensions/bg-BG.extension",
                "{ \"extensionPoint\": \"application-locales\", \"module\": \"" + PROJECT + "/configs/bg-BG.json\" }");
        publish();
        // The browser signs in as admin: admin is the employee and the partner the scoped pages belong to.
        int admin = create("/employee/EmployeeController", Map.of("Email", "admin"));
        receipt = create("/receipt/ReceiptController", Map.of("Note", "one"));
        claim = create("/claim/ClaimController", Map.of("Note", "one", "Employee", admin));
        bill = create("/bill/BillController", Map.of("Note", "one", "Employee", admin));
        expense = create("/expense/ExpenseController", Map.of("Note", "one", "Employee", admin));

        ide.openHomePage();
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
        everyPageShowsTheHint("en", "The buyer's own words");
        everyPageShowsTheHint("bg", "Думите на купувача");
    }

    private void everyPageShowsTheHint(String language, String hint) {
        Selenide.executeJavaScript("localStorage.setItem('codbex.harmonia.language', '" + language + "');");
        assertHints("/Receipt/" + receipt + "/edit", "page.openRowDialog(null)", hint, hint + "|" + hint);
        assertHints("/my/Timesheet/create", null, hint, null);
        assertHints("/my/Claim/" + claim + "/edit", "page.openItem(null)", hint, hint + "|" + hint);
        assertHints("/partner/Bill/create", null, hint, null);
        assertHints("/partner/Expense/create", null, hint, null);
        // A partner record's rows are added on its preview, which shows values and no hints.
        assertHints("/partner/Bill/" + bill + "/preview", "page.openItem(null)", "", hint);
        assertHints("/partner/Expense/" + expense + "/preview", "page.addChild(page.children[0])", "", hint);
    }

    private void assertHints(String route, String openDialog, String onThePage, String withTheDialog) {
        browser.openPath(APP + route);
        Selenide.refresh();
        assertEquals(onThePage, poll(HINTS, onThePage), route);
        if (openDialog != null) {
            Selenide.executeJavaScript(openDialog + ";");
            assertEquals(withTheDialog, poll(HINTS, withTheDialog), route + " with its dialog open");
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
