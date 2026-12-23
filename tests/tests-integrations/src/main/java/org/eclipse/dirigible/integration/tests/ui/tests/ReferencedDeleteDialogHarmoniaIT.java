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

import static com.codeborne.selenide.Condition.exactText;
import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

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
 * #9318: a removal the server refuses because other records reference the record keeps its dialog
 * open with the reason - the references one per line and the next step - and the confirming button
 * stays disabled, on the list and on the record's own page. Both are client-side state, so this
 * needs a real browser. #9546: a refusal longer than 300 characters is shown whole too.
 */
class ReferencedDeleteDialogHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "refdeleteit";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/refdelete/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/refdelete/api/";

    /**
     * The kinds of records, beside the invoice, that reference a customer - long names, so a refusal
     * listing them is long.
     */
    private static final List<String> REFERENCING = List.of("SalesOrderConfirmation", "CustomerDeliveryAddress",
            "PurchaseContractAmendment", "OutgoingPaymentInstruction", "ServiceLevelAgreementReview");

    private static final String INTENT_YAML = """
            name: refdelete
            entities:
              - name: Customer
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Invoice
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                relations:
                  - { name: customer, kind: manyToOne, to: Customer }
            """ + REFERENCING.stream()
                             .map(ReferencedDeleteDialogHarmoniaIT::referencing)
                             .collect(Collectors.joining());

    private static final String REFUSAL = "This Customer is referenced by these records and cannot be deleted:\n1 Invoice record\n"
            + "Remove or change the links in these records, then try deleting again.";

    private static final String LIST = "Alpine.$data(document.querySelector('[x-data=\"CustomerManageListPage\"]'))";

    private static final String FORM = "Alpine.$data(document.querySelector('[x-data=\"CustomerFormPage\"]'))";

    private static final String LIST_READY = """
            var root = document.querySelector('[x-data="CustomerManageListPage"]');
            return root && window.Alpine && Alpine.$data(root).items.length ? 'ready' : 'wait';
            """;

    private static final String FORM_READY = """
            var root = document.querySelector('[x-data="CustomerFormPage"]');
            return root && window.Alpine && Alpine.$data(root).form.Name ? 'ready' : 'wait';
            """;

    /** The open dialog's refusal, or {@code no-refusal}. */
    private static final String DIALOG_REFUSAL = """
            var dialog = document.querySelector('[x-h-dialog-overlay][data-open]');
            var alert = dialog && dialog.querySelector('[x-h-alert-description]');
            return alert && alert.textContent.trim() ? alert.textContent.trim() : 'no-refusal';
            """;

    /** The open dialog as {@code <refusal text>|button=<disabled|enabled>}, or {@code no-refusal}. */
    private static final String DIALOG_STATE = """
            var dialog = document.querySelector('[x-h-dialog-overlay][data-open]');
            var alert = dialog && dialog.querySelector('[x-h-alert-description]');
            if (!alert || !alert.textContent.trim()) return 'no-refusal';
            var confirm = Array.from(dialog.querySelectorAll('button')).find(b => b.textContent.trim() === 'Delete');
            return alert.textContent.trim() + '|button=' + (confirm && confirm.disabled ? 'disabled' : 'enabled');
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void a_refused_removal_lists_the_references_and_disables_the_button() {
        generateAndPublish();
        int customer = create("customer/CustomerController", Map.of("Name", "ACME"));
        create("invoice/InvoiceController", Map.of("Name", "INV-1", "Customer", customer));
        String expected = REFUSAL + "|button=disabled";

        ide.openHomePage();
        browser.openPath(APP + "/Customer");
        assertEquals("ready", poll(LIST_READY, "ready"), "the list must load the customer");
        Selenide.executeJavaScript(LIST + ".askDelete(" + LIST + ".items[0]);");
        confirm();
        assertEquals(expected, poll(DIALOG_STATE, expected), "the list's dialog must give the reason and the next step");

        browser.openPath(APP + "/Customer/" + customer + "/edit");
        assertEquals("ready", poll(FORM_READY, "ready"), "the record page must load the customer");
        Selenide.executeJavaScript(FORM + ".askDelete();");
        confirm();
        assertEquals(expected, poll(DIALOG_STATE, expected), "the record page's dialog must give the same reason and next step");
    }

    /**
     * #9546: a refusal over 300 characters - a record referenced by six kinds of records, read in
     * Bulgarian - is shown whole, with its list, rather than the generic "Could not delete the record."
     */
    @Test
    void a_long_refusal_in_bulgarian_is_shown_whole() {
        generateAndPublish();
        int customer = create("customer/CustomerController", Map.of("Name", "ACME"));
        create("invoice/InvoiceController", Map.of("Name", "INV-1", "Customer", customer));
        for (String entity : REFERENCING) {
            create(entity.toLowerCase(Locale.ROOT) + "/" + entity + "Controller", Map.of("Name", entity, "Customer", customer));
        }
        AtomicReference<String> refusal = new AtomicReference<>();
        restAssuredExecutor.execute(() -> refusal.set(given().header("Accept-Language", "bg")
                                                             .when()
                                                             .delete(API + "customer/CustomerController/" + customer)
                                                             .then()
                                                             .statusCode(409)
                                                             .body("messageKey", endsWith(".checks.deleteReferenced"))
                                                             .extract()
                                                             .path("message")),
                60);
        String expected = refusal.get()
                                 .trim();
        assertTrue(expected.startsWith("Записът „Customer“ се използва от следните записи"), expected);
        assertEquals(REFERENCING.size() + 1, expected.split("\n").length - 2, "one line per kind of record: " + expected);
        assertTrue(expected.length() > 300, "the refusal must be longer than a keyless body may be: " + expected.length());

        ide.openHomePage();
        Selenide.executeJavaScript("localStorage.setItem('codbex.harmonia.language', 'bg');");
        try {
            browser.openPath(APP + "/Customer");
            assertEquals("ready", poll(LIST_READY, "ready"), "the list must load the customer");
            Selenide.executeJavaScript(LIST + ".askDelete(" + LIST + ".items[0]);");
            Selenide.$("[x-h-dialog-overlay][data-open] [x-h-dialog-footer] button[data-variant=\"negative\"]")
                    .click();
            assertEquals(expected, poll(DIALOG_REFUSAL, expected), "the dialog must show the whole refusal, not the generic line");
        } finally {
            Selenide.executeJavaScript("localStorage.removeItem('codbex.harmonia.language');");
        }
    }

    private static String referencing(String entity) {
        return """
                  - name: %s
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                    relations:
                      - { name: customer, kind: manyToOne, to: Customer }
                """.formatted(entity);
    }

    private static void confirm() {
        Selenide.$$("[x-h-dialog-overlay][data-open] button")
                .findBy(exactText("Delete"))
                .click();
    }

    private int create(String controller, Map<String, Object> body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType(ContentType.JSON)
                                                        .body(body)
                                                        .when()
                                                        .post(API + controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                60);
        return id.get();
    }

    private String poll(String script, String expected) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value = "";
        do {
            value = Selenide.executeJavaScript(script);
            if (expected.equals(value)) {
                return value;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        return value;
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
