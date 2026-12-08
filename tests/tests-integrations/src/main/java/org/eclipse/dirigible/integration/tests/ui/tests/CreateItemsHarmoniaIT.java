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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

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
 * #9194: a document created from its own New form with a source document picked shows the source's
 * lines once it is saved.
 *
 * <p>
 * The page posts the header alone and then re-reads the document it stays on, so the lines the
 * create copied on the server ({@code createItems:}) are on the page without a reload - before, the
 * same form left an empty line table to be typed again.
 */
class CreateItemsHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String PROJECT = "createitemsui";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String APP = "/services/web/" + PROJECT + "/gen/" + PROJECT + "/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";

    private static final String INTENT_YAML =
            """
                    name: createitemsui
                    description: createItems fixture - a plain create naming a bill copies the bill's lines

                    entities:
                      - name: Bill
                        fields:
                          - { name: id,     type: integer, primaryKey: true, generated: true }
                          - { name: number, type: string, length: 100 }
                          - { name: net,    type: decimal, precision: 18, scale: 2, aggregate: true }

                      - name: BillItem
                        fields:
                          - { name: id,       type: integer, primaryKey: true, generated: true }
                          - { name: name,     type: string, length: 200 }
                          - { name: quantity, type: decimal, precision: 18, scale: 2 }
                          - { name: price,    type: decimal, precision: 18, scale: 2, required: true }
                          - { name: net,      type: decimal, precision: 18, scale: 2, calculatedOnCreate: "round(Quantity * Price, 2)", calculatedOnUpdate: "round(Quantity * Price, 2)" }
                        relations:
                          - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }

                      - name: Protocol
                        fields:
                          - { name: id,     type: integer, primaryKey: true, generated: true }
                          - { name: number, type: string, length: 100 }
                          - { name: net,    type: decimal, precision: 18, scale: 2, aggregate: true }
                        relations:
                          - { name: Bill, kind: manyToOne, to: Bill }
                        createItems:
                          via: Bill
                          from: BillItem
                          to: ProtocolItem
                          map:
                            name: name
                            quantity: quantity
                            price: price

                      - name: ProtocolItem
                        fields:
                          - { name: id,       type: integer, primaryKey: true, generated: true }
                          - { name: name,     type: string, length: 200 }
                          - { name: quantity, type: decimal, precision: 18, scale: 2, required: true }
                          - { name: price,    type: decimal, precision: 18, scale: 2, required: true }
                          - { name: net,      type: decimal, precision: 18, scale: 2, calculatedOnCreate: "round(Quantity * Price, 2)", calculatedOnUpdate: "round(Quantity * Price, 2)" }
                        relations:
                          - { name: Protocol, kind: manyToOne, to: Protocol, composition: true, required: true }
                    """;

    /** The page's mode and the number of lines it shows, as {@code <mode>|<lines>}. */
    private static final String PAGE = """
            var root = document.querySelector('[x-data="ProtocolDocumentPage"]');
            if (!root || !document.getElementById('f_Number')) return 'not-rendered';
            var page = Alpine.$data(root);
            return page.mode + '|' + (page.items || []).length;
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void the_new_form_shows_the_copied_lines_after_save() {
        generateAndPublish();
        int bill = create("/bill/BillController", "{\"Number\":\"B-1\"}");
        create("/bill/BillItemController", "{\"Bill\":" + bill + ",\"Name\":\"first\",\"Quantity\":2,\"Price\":10}");
        create("/bill/BillItemController", "{\"Bill\":" + bill + ",\"Name\":\"second\",\"Quantity\":3,\"Price\":5}");

        // Authenticate the browser session first - a bare openPath lands on the sign-in form.
        ide.openHomePage();
        browser.openPath(APP + "/Protocol/create");
        assertEquals("create|0", poll("create|0"::equals), "the New Protocol form must render, with no lines");

        // The header as a person fills it: a number, and the bill picked.
        Selenide.executeJavaScript("""
                var page = Alpine.$data(document.querySelector('[x-data="ProtocolDocumentPage"]'));
                page.form.Number = 'P-1';
                page.form.Bill = arguments[0];
                """, bill);
        browser.clickOnElementContainingText(HtmlElementType.BUTTON, "Create");

        assertEquals("edit|2", poll("edit|2"::equals), "the saved document must show the bill's two lines");
    }

    private String poll(Predicate<String> settled) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value = "";
        do {
            value = Selenide.executeJavaScript(PAGE);
            if (value != null && settled.test(value)) {
                return value;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        return value == null ? "" : value;
    }

    private int create(String controller, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(API + controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                90);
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
