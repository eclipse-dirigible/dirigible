/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.path.json.JsonPath;

/**
 * A field withheld from the caller by {@code visibleTo:} is withheld from every answer a generated
 * application gives them - not only from its reads.
 *
 * <p>
 * The create and the update of the generated controller, a transition, a create-from and the print
 * feeder each answer the record they wrote or read, and each answers it as a GET would: without the
 * values the caller may not read, whether the caller sent them, the record stored them or a
 * calculation produced them. The caller who holds the role gets every value from the same paths,
 * and a caller's write never empties a value it was not shown.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentWriteResponseReadGateIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "writegate";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String QUOTES = API + "/quote/QuoteController";
    private static final String QUOTE_ITEMS = API + "/quote/QuoteItemController";
    private static final String EVENTS = "/services/java/" + PROJECT + "/gen/events/" + PROJECT;
    private static final String GENERATE = EVENTS + "/OrderFromQuoteGenerate/run";
    private static final String TRANSITION = EVENTS + "/AcceptQuoteTransition/run";
    private static final String PRINT = EVENTS + "/QuotePrintFeeder/";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String PASSWORD = "write-gate-it-password";
    /** Writes quotes and orders, without seeing their margin, markup or cost. */
    private static final String CLERK = "write-gate-it-clerk";
    /** Writes quotes and orders, and sees every value. */
    private static final String FINANCE = "write-gate-it-finance";

    private static final String INTENT_YAML = """
            name: writegate
            description: every answer of a generated application withholds what the caller may not read

            entities:
              - name: QuoteStatus
                function: Setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }

              - name: Quote
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: name,   type: string, length: 40 }
                  - { name: base,   type: decimal, precision: 18, scale: 2 }
                  - { name: margin, type: decimal, precision: 18, scale: 2, visibleTo: [WriteGateFinance] }
                  - { name: markup, type: decimal, precision: 18, scale: 2, visibleTo: [WriteGateFinance],
                      calculatedOnCreate: "Base * 0.1", calculatedOnUpdate: "Base * 0.1" }
                relations:
                  - { name: Status, kind: manyToOne, to: QuoteStatus, function: EntityStatus, init: 1 }

              - name: QuoteItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 40 }
                  - { name: cost, type: decimal, precision: 18, scale: 2, visibleTo: [WriteGateFinance] }
                relations:
                  - { name: Quote, kind: manyToOne, to: Quote, composition: true, required: true }

              - name: SalesOrder
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: name,   type: string, length: 40 }
                  - { name: margin, type: decimal, precision: 18, scale: 2, visibleTo: [WriteGateFinance] }

            generates:
              - name: order-from-quote
                from: Quote
                to: SalesOrder
                label: Order
                map: { name: name, margin: margin }
                fromStatus: [1]
                sourceStatus: 2

            transitions:
              - { name: AcceptQuote, forEntity: Quote, from: [1], setStatus: 3, label: Accept }

            permissions:
              - { role: WriteGateClerk, can: [Quote:write, SalesOrder:write] }
              - { role: WriteGateFinance, can: [Quote:write, SalesOrder:write] }

            seeds:
              - name: quote-statuses
                entity: QuoteStatus
                rows:
                  - { id: 1, name: OPEN }
                  - { id: 2, name: ORDERED }
                  - { id: 3, name: ACCEPTED }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private SecurityUtil securityUtil;

    @Test
    void every_answer_withholds_what_the_caller_may_not_read() {
        deploy();
        securityUtil.ensureUserInDefaultTenant(CLERK, PASSWORD, "WriteGateClerk");
        securityUtil.ensureUserInDefaultTenant(FINANCE, PASSWORD, "WriteGateFinance");

        // The create: the margin the clerk sent is not taken, and the markup the create computed is not
        // answered to them; the finance user gets both.
        JsonPath clerkCreated = send(CLERK, "POST", QUOTES, "{\"Name\":\"q-clerk\",\"Base\":100,\"Margin\":5}");
        assertNull(clerkCreated.get("Margin"));
        assertNull(clerkCreated.get("Markup"));
        assertEquals("q-clerk", clerkCreated.getString("Name"));
        JsonPath financeCreated = send(FINANCE, "POST", QUOTES, "{\"Name\":\"q-finance\",\"Base\":100,\"Margin\":5}");
        assertEquals(5.0, financeCreated.getDouble("Margin"), 0.001);
        assertEquals(10.0, financeCreated.getDouble("Markup"), 0.001);
        int quote = financeCreated.getInt("Id");

        // The update: the stored margin and the recomputed markup are not read back from the clerk's write,
        // and the clerk's write - which carries neither - keeps the stored margin.
        JsonPath clerkUpdated = send(CLERK, "PUT", QUOTES + "/" + quote, "{\"Id\":" + quote + ",\"Name\":\"q-renamed\",\"Base\":200}");
        assertEquals("q-renamed", clerkUpdated.getString("Name"));
        assertNull(clerkUpdated.get("Margin"));
        assertNull(clerkUpdated.get("Markup"));
        JsonPath stored = send(FINANCE, "GET", QUOTES + "/" + quote, null);
        assertEquals(5.0, stored.getDouble("Margin"), 0.001);
        assertEquals(20.0, stored.getDouble("Markup"), 0.001);
        JsonPath financeUpdated =
                send(FINANCE, "PUT", QUOTES + "/" + quote, "{\"Id\":" + quote + ",\"Name\":\"q-renamed\",\"Base\":200,\"Margin\":6}");
        assertEquals(6.0, financeUpdated.getDouble("Margin"), 0.001);
        assertEquals(20.0, financeUpdated.getDouble("Markup"), 0.001);

        // The print: the document's and its lines' withheld fields are left out for the clerk.
        send(FINANCE, "POST", QUOTE_ITEMS, "{\"Name\":\"line-1\",\"Cost\":77.25,\"Quote\":" + quote + "}");
        JsonPath clerkPrint = send(CLERK, "GET", PRINT + quote, null);
        assertEquals("q-renamed", clerkPrint.getString("document.Name"));
        assertNull(clerkPrint.get("document.Margin"));
        assertNull(clerkPrint.get("document.Markup"));
        assertEquals("line-1", clerkPrint.getString("items[0].Name"));
        assertNull(clerkPrint.get("items[0].Cost"));
        JsonPath financePrint = send(FINANCE, "GET", PRINT + quote, null);
        assertEquals(6.0, financePrint.getDouble("document.Margin"), 0.001);
        assertEquals(20.0, financePrint.getDouble("document.Markup"), 0.001);
        assertEquals(77.25, financePrint.getDouble("items[0].Cost"), 0.001);

        // A transition answers the record it moved as its controller would.
        JsonPath clerkAccepted = send(CLERK, "POST", TRANSITION, "{\"id\":" + quote + "}");
        assertEquals(3, clerkAccepted.getInt("Status"));
        assertNull(clerkAccepted.get("Margin"));
        assertNull(clerkAccepted.get("Markup"));
        int other = send(FINANCE, "POST", QUOTES, "{\"Name\":\"q-other\",\"Base\":50,\"Margin\":4}").getInt("Id");
        JsonPath financeAccepted = send(FINANCE, "POST", TRANSITION, "{\"id\":" + other + "}");
        assertEquals(4.0, financeAccepted.getDouble("Margin"), 0.001);

        // A create-from answers the record it created as that record's controller would - the margin it
        // copied from the quote included.
        int forClerk = send(FINANCE, "POST", QUOTES, "{\"Name\":\"q-order-1\",\"Margin\":7}").getInt("Id");
        JsonPath clerkOrder = send(CLERK, "POST", GENERATE, "{\"id\":" + forClerk + "}");
        assertEquals("q-order-1", clerkOrder.getString("Name"));
        assertNull(clerkOrder.get("Margin"));
        int forFinance = send(FINANCE, "POST", QUOTES, "{\"Name\":\"q-order-2\",\"Margin\":8}").getInt("Id");
        JsonPath financeOrder = send(FINANCE, "POST", GENERATE, "{\"id\":" + forFinance + "}");
        assertEquals(8.0, financeOrder.getDouble("Margin"), 0.001);
    }

    private JsonPath send(String user, String method, String path, String body) {
        AtomicReference<String> answer = new AtomicReference<>();
        restAssuredExecutor.execute(() -> {
            var request = given().contentType("application/json");
            if (body != null) {
                request = request.body(body);
            }
            answer.set(request.when()
                              .request(method, path)
                              .then()
                              .statusCode(200)
                              .extract()
                              .asString());
        }, user, PASSWORD, TIMEOUT_SECONDS);
        return JsonPath.from(answer.get());
    }

    /**
     * Generate and publish the intent. The authored roles exist once the published {@code .roles} is
     * synchronized, so the test creates its users after this.
     */
    private void deploy() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void generateProject() {
        writeIntent();
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + PROJECT + "&path=app.intent")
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

    private void publishProject() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private void writeIntent() {
        String path = PROJECT_PATH + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        }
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
