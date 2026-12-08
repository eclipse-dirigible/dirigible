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
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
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
 * #9196: a task form offers an action by a field of its record, under its own caption and with a
 * line explaining it. The Send step of an invoice has two completing actions and an editable sent
 * method: while the method is E-mail the form shows a primary "Send by e-mail" and an outlined
 * "Mark as sent" with its hint; once the clerk switches the method to Delivery - on the open form -
 * only "Mark as sent" is left. The captions and the hint come from the form's catalog, so a
 * Bulgarian catalog of the module renders them in Bulgarian.
 *
 * <p>
 * The condition is what the form shows, not what the task takes: a completion posted directly with
 * the action the form hides is still one of the form's actions and is completed, the process
 * deciding what it does - while an action the form does not declare at all is refused, as before.
 *
 * <p>
 * This needs a real browser: the condition is evaluated by the generated form against its live
 * model.
 */
class TaskFormActionConditionHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;
    private static final long POLL_INTERVAL_MILLIS = 250;
    private static final long PROCESS_TIMEOUT_SECONDS = 60;

    private static final String PROJECT = "taskformactionit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String INVOICES = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/invoice/InvoiceController";
    private static final String TASKS = "/services/inbox/tasks";
    private static final String FORM = "/services/web/" + PROJECT + "/gen/SendInvoice/forms/SendInvoice/index.html";
    private static final String LANGUAGE_KEY = "codbex.harmonia.language";

    private static final String HINT = "The invoice was handed over another way; no e-mail goes out.";
    private static final String HINT_BG = "Фактурата е предадена по друг начин; не се изпраща имейл.";

    private static final String INTENT_YAML = """
            name: taskformactionit
            entities:
              - name: SentMethod
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 40 }
              - name: Invoice
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 40 }
                  - { name: state,  type: string, length: 20 }
                relations:
                  - { name: sentMethod, kind: manyToOne, to: SentMethod }
            processes:
              - name: InvoiceSending
                trigger: { onCreate: Invoice }
                steps:
                  - { name: send,   kind: userTask, args: { assignee: clerk, form: SendInvoice } }
                  - { name: mailed, kind: decision, args: { if: "action == 'send'", then: mail, else: record } }
                  - { name: mail,   kind: serviceTask, args: { setField: state, value: MAILED, next: end } }
                  - { name: record, kind: serviceTask, args: { setField: state, value: SENT, next: end } }
                  - { name: end,    kind: end }
            forms:
              - name: SendInvoice
                forEntity: Invoice
                fields: [number, sentMethod]
                editable: [sentMethod]
                actions:
                  - { name: send, label: Send by e-mail, when: "sentMethod == EMAIL", primary: true }
                  - { name: markAsSent, label: Mark as sent, help: "%s" }
            seeds:
              - name: sent-methods
                entity: SentMethod
                rows:
                  - { id: 1, name: EMAIL }
                  - { id: 2, name: DELIVERY }
            """.formatted(HINT);

    /**
     * The form's buttons that show, as {@code caption:variant} joined by |, then the hints that show
     * (caption / explanation) - or what the form is still loading. The captions are polled for, since a
     * catalog arrives after the page.
     */
    private static final String ACTIONS =
            """
                    if (!window.Alpine) return 'loading the page';
                    var data = Alpine.$data(document.body);
                    if (!data || !data.model || data.model.Number === undefined) return 'loading the record: ' + Object.keys((data && data.model) || {});
                    if (!(data.relationOptions.SentMethod || []).length) return 'loading the methods: ' + Object.keys(data.relationOptions);
                    var shown = function (e) { return e.offsetParent !== null; };
                    var buttons = Array.from(document.querySelectorAll('form button[x-h-button]')).filter(shown)
                        .map(function (b) { return b.innerText.trim() + ':' + (b.getAttribute('data-variant') || ''); });
                    var hints = Array.from(document.querySelectorAll('[id$="-help"]')).filter(shown)
                        .map(function (h) { return Array.from(h.children).map(function (c) { return c.innerText.trim(); }).join(' / '); });
                    return buttons.join('|') + ';' + hints.join('|');
                    """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void a_task_form_offers_its_actions_by_the_method_the_clerk_picks() {
        generate();
        String catalog = new String(repository.getResource(PROJECT_PATH + "/i18n/en-US/SendInvoice.form.json")
                                              .getContent(),
                StandardCharsets.UTF_8);
        assertEquals(true,
                catalog.contains("\"Sendbye-mail\": \"Send by e-mail\"") && catalog.contains("\"Markassent\": \"Mark as sent\"")
                        && catalog.contains("\"Markassent_help\": \"" + HINT + "\""),
                "the en-US catalog must seed the captions and the hint: " + catalog);
        // The module's Bulgarian catalog of the form, authored in i18n/ like every other form text.
        write(PROJECT_PATH + "/configs/bg-BG.json",
                "{ \"id\": \"bg-BG\", \"label\": \"Български\", \"common\": \"/" + PROJECT + "/i18n/bg-BG/common.json\" }");
        write(PROJECT_PATH + "/i18n/bg-BG/common.json", "{}");
        write(PROJECT_PATH + "/extensions/bg-BG.extension",
                "{ \"extensionPoint\": \"application-locales\", \"module\": \"" + PROJECT + "/configs/bg-BG.json\" }");
        write(PROJECT_PATH + "/i18n/bg-BG/SendInvoice.form.json",
                "{ \"SendInvoice-form\": { \"t\": { \"Sendbye-mail\": \"Изпрати по имейл\", \"Markassent\": \"Отбележи като изпратена\", \"Markassent_help\": \""
                        + HINT_BG + "\", \"Close\": \"Затвори\" } } }");
        publish();
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");

        int byMail = createInvoice("INV-1", 1);
        String task = taskFor(byMail);
        ide.openHomePage();
        Selenide.executeJavaScript("localStorage.setItem('" + LANGUAGE_KEY + "', 'en');");
        browser.openPath(FORM + "?taskId=" + task);

        // E-mail: the primary Send by e-mail, and Mark as sent stepped back, with its hint.
        String email = "Send by e-mail:primary|Mark as sent:outline|Close:outline;Mark as sent / " + HINT;
        assertEquals(email, poll(email), "with the method E-mail the form must offer both actions");

        // The clerk switches the method on the open form (the write the picker's x-model makes).
        Selenide.executeJavaScript("Alpine.$data(document.body).model.SentMethod = '2';");
        String delivery = "Mark as sent:outline|Close:outline;Mark as sent / " + HINT;
        assertEquals(delivery, poll(delivery), "with the method Delivery only Mark as sent is left, without reopening the form");

        Selenide.executeJavaScript("Alpine.$data(document.body).model.SentMethod = '1';");
        assertEquals(email, poll(email), "switching back to E-mail must offer Send by e-mail again");

        // The same form in Bulgarian, from the module's own catalog.
        Selenide.executeJavaScript("localStorage.setItem('" + LANGUAGE_KEY + "', 'bg');");
        Selenide.refresh();
        String bulgarian = "Изпрати по имейл:primary|Отбележи като изпратена:outline|Затвори:outline;Отбележи като изпратена / " + HINT_BG;
        assertEquals(bulgarian, poll(bulgarian), "the captions and the hint must come from the form's Bulgarian catalog");

        // The button the form shows completes the task with its action: Delivery, marked as sent.
        Selenide.executeJavaScript("Alpine.$data(document.body).model.SentMethod = '2';");
        Selenide.executeJavaScript("Array.from(document.querySelectorAll('form button[x-h-button]'))"
                + ".find(function (b) { return b.innerText.trim() === 'Отбележи като изпратена'; }).click();");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(INVOICES + "/" + byMail)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("State", equalTo("SENT"))
                                                 .body("SentMethod", equalTo(2)),
                PROCESS_TIMEOUT_SECONDS);

        // What the server holds a completion to is the form's declared actions, not the condition: an
        // undeclared action is refused, the action the form hides for Delivery is taken and routed.
        int delivered = createInvoice("INV-2", 2);
        String direct = taskFor(delivered);
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(Map.of("action", "COMPLETE", "data", Map.of("action", "archive")))
                                                 .when()
                                                 .post(TASKS + "/" + direct)
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", containsString("markAsSent")));
        restAssuredExecutor.execute(() -> given().contentType(ContentType.JSON)
                                                 .body(Map.of("action", "COMPLETE", "data", Map.of("action", "send")))
                                                 .when()
                                                 .post(TASKS + "/" + direct)
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(INVOICES + "/" + delivered)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("State", equalTo("MAILED")),
                PROCESS_TIMEOUT_SECONDS);
    }

    private String poll(String expected) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value;
        do {
            value = Selenide.executeJavaScript(ACTIONS);
            if (expected.equals(value)) {
                return value;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        return value;
    }

    private int createInvoice(String number, int sentMethod) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType(ContentType.JSON)
                                                        .body(Map.of("Number", number, "SentMethod", sentMethod))
                                                        .when()
                                                        .post(INVOICES)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")));
        return id.get();
    }

    /** The send task of this invoice's instance, found by the business key the trigger stamped. */
    private String taskFor(int invoice) {
        String match = "find { it.processInstanceBusinessKey == '" + invoice + "' }.id";
        AtomicReference<String> task = new AtomicReference<>();
        restAssuredExecutor.execute(() -> task.set(given().when()
                                                          .get(TASKS + "?type=groups")
                                                          .then()
                                                          .statusCode(200)
                                                          .body(match, notNullValue())
                                                          .extract()
                                                          .path(match)),
                PROCESS_TIMEOUT_SECONDS);
        return task.get();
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
        Selenide.executeJavaScript("localStorage.removeItem('" + LANGUAGE_KEY + "');");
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
