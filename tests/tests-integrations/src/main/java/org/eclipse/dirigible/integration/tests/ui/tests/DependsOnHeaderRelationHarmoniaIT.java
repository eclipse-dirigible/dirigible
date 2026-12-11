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
import org.eclipse.dirigible.tests.framework.browser.HtmlElementType;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;

/**
 * A document line's field whose {@code dependsOn} reads a relation of the MASTER ({@code dependsOn:
 * { relation: Invoice.Customer, valueFrom: discount }}) is prefilled when the line dialog opens on
 * a new line (issue #9077): the customer's default discount is what the user sees, not an empty
 * field the server fills only on save.
 *
 * <p>
 * This needs a real browser: the copy is made by the generated document page at run time, and the
 * regression was a JavaScript error raised only when that code ran - the generated source parses
 * and reads correctly either way.
 */
class DependsOnHeaderRelationHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final String PROJECT = "depends-on-header-it";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/headerdefaults/index.html#";

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    /**
     * Invoice is a document (it owns an {@code *Item} child). The line's discount percent is its only
     * number input, and it defaults from the customer the header points at; invoice 1 is for the
     * customer with a discount, invoice 2 for the one without.
     */
    private static final String INTENT_YAML =
            """
                    name: headerdefaults
                    entities:
                      - name: Customer
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: name, type: string, required: true, length: 60 }
                          - { name: discount, type: decimal, precision: 9, scale: 2 }
                      - name: Invoice
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: title, type: string, length: 60 }
                        relations:
                          - { name: Customer, kind: manyToOne, to: Customer }
                      - name: InvoiceItem
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: note, type: string, length: 60 }
                          - { name: discountPercent, type: decimal, precision: 9, scale: 2, dependsOn: { relation: Invoice.Customer, valueFrom: discount } }
                        relations:
                          - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                    seeds:
                      - name: customers
                        entity: Customer
                        rows:
                          - { id: 1, name: Discounted Ltd, discount: 7 }
                          - { id: 2, name: Plain Ltd }
                      - name: invoices
                        entity: Invoice
                        rows:
                          - { id: 1, title: INV-1, Customer: 1 }
                          - { id: 2, title: INV-2, Customer: 2 }
                    """;

    /**
     * The value of the open line dialog's number input, or {@code no-dialog} while there is none.
     */
    private static final String LINE_DISCOUNT = """
            var input = document.querySelector('[x-h-dialog-overlay][data-open="true"] input[type=number]');
            return input ? 'value:' + input.value : 'no-dialog';
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void a_new_line_is_prefilled_from_the_record_the_header_points_at() {
        generateAndPublish();

        // Authenticate the browser session first - a bare openPath lands on the sign-in form.
        ide.openHomePage();

        browser.openPath(APP + "/Invoice/1/edit");
        browser.clickOnElementContainingText(HtmlElementType.BUTTON, "Add");
        assertEquals("value:7", lineDiscount("value:7"), "a new line must open on the discount of the customer the invoice is for");

        // A customer without a discount leaves the field as it opened: empty, and not an error.
        browser.openPath(APP + "/Invoice/2/edit");
        browser.clickOnElementContainingText(HtmlElementType.BUTTON, "Add");
        assertEquals("value:", lineDiscount("value:"), "no discount on the customer must leave the field empty");
    }

    private String lineDiscount(String expected) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value = "";
        do {
            value = Selenide.executeJavaScript(LINE_DISCOUNT);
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
