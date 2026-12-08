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
import java.util.function.Predicate;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;

/**
 * A create form whose fields follow a picked source document (issue #9229): a note is raised
 * against an invoice, and its customer, company, currency and amount each declare {@code dependsOn:
 * { relation: Invoice, valueFrom: ... }}. Picking the invoice must fill all of them, and the form
 * must then save.
 *
 * <p>
 * This needs a real browser: every dependent registers its own watcher on the one trigger, each
 * fetches the picked invoice and narrows its own picker, and what the user sees is the label the
 * Harmonia select resolves from the options and the value that arrive together. The generated
 * source reads the same whether or not all of them land. Both surfaces that build the cascade are
 * visited: the manage form (a plain entity) and the document header (a {@code function: Document}
 * entity). The dependents come in every shape: a plain value, a to-one of the same model, and two
 * to-ones of another model reached through {@code uses:}.
 */
class DependsOnPickedDocumentHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String OWNER = "dopdparties";
    private static final String CONSUMER = "dopdnotes";
    private static final String APP = "/services/web/" + CONSUMER + "/gen/" + CONSUMER + "/index.html#";

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    /** The owner module: the company and the currency the consumer's documents reference. */
    private static final String OWNER_INTENT = """
            name: dopdparties
            entities:
              - name: Company
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 60 }
              - name: Currency
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 60 }
            seeds:
              - name: companies
                entity: Company
                rows:
                  - { id: 1, name: First Company }
                  - { id: 2, name: Second Company }
              - name: currencies
                entity: Currency
                rows:
                  - { id: 1, name: First Currency }
                  - { id: 2, name: Second Currency }
            """;

    /**
     * Two invoices that differ in every followed value, so a field that reads right can only have it
     * from the pick. CreditNote is a plain entity, rendered by the manage form; DebitNote is a
     * document, rendered by the document page.
     */
    private static final String CONSUMER_INTENT =
            """
                    name: dopdnotes
                    uses:
                      - { model: dopdparties }
                    entities:
                      - name: Customer
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: name, type: string, required: true, length: 60 }
                      - name: Invoice
                        function: Document
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: number, type: string, length: 20, function: DocumentTitle }
                          - { name: total, type: decimal }
                        relations:
                          - { name: Customer, kind: manyToOne, to: Customer, required: true }
                          - { name: Company, kind: manyToOne, to: Company, model: dopdparties, required: true }
                          - { name: Currency, kind: manyToOne, to: Currency, model: dopdparties, required: true }
                      - name: InvoiceItem
                        function: DocumentItem
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: quantity, type: integer }
                        relations:
                          - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                      - name: CreditNote
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: amount, type: decimal, required: true, dependsOn: { relation: Invoice, valueFrom: total } }
                        relations:
                          - { name: Invoice, kind: manyToOne, to: Invoice, required: true }
                          - { name: Customer, kind: manyToOne, to: Customer, required: true, dependsOn: { relation: Invoice, valueFrom: Customer } }
                          - { name: Company, kind: manyToOne, to: Company, model: dopdparties, required: true, dependsOn: { relation: Invoice, valueFrom: Company } }
                          - { name: Currency, kind: manyToOne, to: Currency, model: dopdparties, required: true, dependsOn: { relation: Invoice, valueFrom: Currency } }
                      - name: DebitNote
                        function: Document
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: amount, type: decimal, required: true, dependsOn: { relation: Invoice, valueFrom: total } }
                        relations:
                          - { name: Invoice, kind: manyToOne, to: Invoice, required: true }
                          - { name: Customer, kind: manyToOne, to: Customer, required: true, dependsOn: { relation: Invoice, valueFrom: Customer } }
                          - { name: Company, kind: manyToOne, to: Company, model: dopdparties, required: true, dependsOn: { relation: Invoice, valueFrom: Company } }
                          - { name: Currency, kind: manyToOne, to: Currency, model: dopdparties, required: true, dependsOn: { relation: Invoice, valueFrom: Currency } }
                      - name: DebitNoteItem
                        function: DocumentItem
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: quantity, type: integer }
                        relations:
                          - { name: DebitNote, kind: manyToOne, to: DebitNote, composition: true, required: true }
                    seeds:
                      - name: customers
                        entity: Customer
                        rows:
                          - { id: 1, name: First Customer }
                          - { id: 2, name: Second Customer }
                      - name: invoices
                        entity: Invoice
                        rows:
                          - { id: 1, number: INV-1, total: 10, Customer: 1, Company: 1, Currency: 1 }
                          - { id: 2, number: INV-2, total: 25, Customer: 2, Company: 2, Currency: 2 }
                    """;

    /**
     * Whether the page whose Alpine component is {@code arguments[0]} is the one on screen. The two
     * surfaces give their inputs the same ids, and a route change swaps the view asynchronously - so
     * without this the second surface's assertions can pass against the first one's form.
     */
    private static final String PAGE_ON_SCREEN = """
            var root = document.querySelector('[x-data="' + arguments[0] + '"]');
            return root && root.offsetParent !== null ? 'shown' : 'pending';
            """;

    /** Opens the picker bound to input {@code arguments[0]}; answers whether it was there to open. */
    private static final String OPEN_PICKER = """
            var input = document.getElementById(arguments[0]);
            var trigger = input ? input.parentElement.querySelector('button[role=combobox]') : null;
            if (!trigger) return 'no-picker';
            trigger.click();
            return 'opened';
            """;

    /**
     * Clicks the option labelled {@code arguments[1]} of the picker bound to input
     * {@code arguments[0]}. Harmonia gives an option its label through {@code aria-labelledby}.
     */
    private static final String PICK_OPTION = """
            var input = document.getElementById(arguments[0]), wanted = arguments[1];
            if (!input) return 'no-picker';
            var option = Array.from(input.parentElement.querySelectorAll('[role=option]')).find(function (o) {
              var label = document.getElementById(o.getAttribute('aria-labelledby') || '');
              return label && label.textContent.trim() === wanted;
            });
            if (!option) return 'absent';
            option.click();
            return 'picked';
            """;

    /** The label the trigger of the picker bound to input {@code arguments[0]} shows. */
    private static final String TRIGGER_LABEL = """
            var input = document.getElementById(arguments[0]);
            var trigger = input ? input.parentElement.querySelector('button[role=combobox]') : null;
            return trigger ? trigger.textContent.trim() : '';
            """;

    /** The value of the input {@code arguments[0]}. */
    private static final String INPUT_VALUE = """
            var input = document.getElementById(arguments[0]);
            return input ? String(input.value) : 'no-input';
            """;

    /** Presses the visible button reading {@code arguments[0]}, unless it is absent or disabled. */
    private static final String PRESS_BUTTON = """
            var wanted = arguments[0];
            var button = Array.from(document.querySelectorAll('button')).find(function (b) {
              return b.offsetParent !== null && b.textContent.trim() === wanted;
            });
            if (!button) return 'absent';
            if (button.disabled) return 'disabled';
            button.click();
            return 'pressed';
            """;

    /**
     * Where the route stands: {@code create} while the create form is on screen, {@code left} after.
     */
    private static final String ROUTE = """
            return /\\/create$/.test(window.location.hash) ? 'create' : 'left';
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void every_field_depending_on_the_picked_document_follows_it() {
        generateAndPublish();

        // Authenticate the browser session first - a bare openPath lands on the sign-in form.
        ide.openHomePage();

        // MANAGE form.
        browser.openPath(APP + "/CreditNote/create");
        assertFollowsThePickedInvoice("manage form", "CreditNoteFormPage");

        // DOCUMENT header.
        browser.openPath(APP + "/DebitNote/create");
        assertFollowsThePickedInvoice("document header", "DebitNoteDocumentPage");
    }

    private void assertFollowsThePickedInvoice(String surface, String page) {
        assertEquals("shown", poll(PAGE_ON_SCREEN, "shown"::equals, page), surface + ": " + page + " must be the page on screen");
        pick("f_Invoice", "INV-2");
        assertFollowed(surface, "Second");
        assertEquals("25", poll(INPUT_VALUE, "25"::equals, "f_Amount"), surface + ": the amount must be the picked invoice's total");

        // A second pick replaces what the first one filled.
        pick("f_Invoice", "INV-1");
        assertFollowed(surface, "First");
        assertEquals("10", poll(INPUT_VALUE, "10"::equals, "f_Amount"), surface + ": the amount must follow the second pick");

        // Every required field is filled by the pick alone, so the record saves: a refused save stays
        // on the create route. Saving also leaves the form clean, so the next route change is not
        // held back by the unsaved-changes guard.
        assertEquals("pressed", poll(PRESS_BUTTON, "pressed"::equals, "Create"), surface + ": Create must be offered and enabled");
        assertEquals("left", poll(ROUTE, "left"::equals), surface + ": the record filled by the pick must save");
    }

    private void assertFollowed(String surface, String ordinal) {
        for (String relation : List.of("Customer", "Company", "Currency")) {
            String expected = ordinal + " " + relation;
            assertEquals(expected, poll(TRIGGER_LABEL, expected::equals, "f_" + relation),
                    surface + ": " + relation + " must follow the picked invoice");
        }
    }

    private void pick(String inputId, String label) {
        assertEquals("opened", poll(OPEN_PICKER, "opened"::equals, inputId), "the picker of " + inputId + " must render");
        assertEquals("picked", poll(PICK_OPTION, "picked"::equals, inputId, label), label + " must be offered by " + inputId);
        assertEquals(label, poll(TRIGGER_LABEL, label::equals, inputId), inputId + " must show the pick");
    }

    private String poll(String script, Predicate<String> settled, Object... arguments) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value = "";
        do {
            value = Selenide.executeJavaScript(script, arguments);
            if (value != null && settled.test(value)) {
                return value;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        return value;
    }

    private void generateAndPublish() {
        // The owner first: the consumer's generation resolves its cross-model targets from it.
        generate(OWNER, OWNER_INTENT);
        generate(CONSUMER, CONSUMER_INTENT);
        publish(OWNER);
        publish(CONSUMER);
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void generate(String project, String yaml) {
        String path = projectPath(project) + "/app.intent";
        if (repository.hasResource(path)) {
            repository.getResource(path)
                      .setContent(yaml.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, yaml.getBytes(StandardCharsets.UTF_8));
        }
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + project + "&path=app.intent")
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

    private void publish(String project) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + project + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private static String projectPath(String project) {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + project;
    }

    @AfterEach
    void cleanup() {
        for (String project : List.of(CONSUMER, OWNER)) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .delete("/services/ide/publisher/" + WORKSPACE + "/" + project)
                                                     .then()
                                                     .statusCode(greaterThanOrEqualTo(200)));
            if (repository.hasCollection(projectPath(project))) {
                repository.removeCollection(projectPath(project));
            }
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
