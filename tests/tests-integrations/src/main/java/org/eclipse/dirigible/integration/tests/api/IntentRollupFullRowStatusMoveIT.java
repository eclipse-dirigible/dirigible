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
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A parent moved out of a status its roll-up was kept from by a FULL-ROW write takes the roll-up's
 * status at once (dirigible #9977), as one moved by a targeted write does since #9896: hand-written
 * code calling the repository's {@code update()} or {@code updateWithoutEvent()}, and a controller
 * PUT of a roll-up status that is not the entity's {@code function: EntityStatus} relation, which
 * the PUT may write.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentRollupFullRowStatusMoveIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "rollupfullrowmove";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String FULL_ROW_WRITES = "/services/java/" + PROJECT + "/custom/api/FullRowWrites";
    private static final long TIMEOUT_SECONDS = 90;
    /** The roll-up runs off the topics, after the commit. */
    private static final long ROLLUP_TIMEOUT_SECONDS = 30;
    private static final int PARTIALLY_PAID = 1;
    private static final int PAID = 2;
    private static final int DRAFT = 3;
    private static final int VOIDED = 5;

    private static final String INTENT_YAML = """
            name: rollupfullrowmove
            description: a full-row move out of a kept status takes the roll-up's status
            entities:
              - name: Order_Status
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              # The status is the entity's EntityStatus: only hand-written code moves it with a full row.
              - name: Order
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal, precision: 18, scale: 2 }
                  - { name: paid,  type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: Order_Status, function: EntityStatus, init: 3 }
              - name: Order_Payment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Order, kind: manyToOne, to: Order, required: true }

              # The roll-up's status is an ordinary to-one, which the controller's PUT writes. The change
              # history renders the history branch of the full-row write the notice rides.
              - name: Contract
                history: true
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal, precision: 18, scale: 2 }
                  - { name: paid,  type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Stage, kind: manyToOne, to: Order_Status }
              - name: Contract_Payment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Contract, kind: manyToOne, to: Contract, required: true }

            rollups:
              - { name: orderPaid, entity: Order_Payment, via: Order, field: paid, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 1, statusKeeps: [5] }
              - { name: contractPaid, entity: Contract_Payment, via: Contract, field: paid, op: sum, of: amount,
                  capacity: total, status: Stage, statusWhenFull: 2, statusWhenPartial: 1, statusKeeps: [5] }

            seeds:
              - name: order-statuses
                entity: Order_Status
                rows:
                  - { id: 1, name: "Partially paid, not yet settled" }
                  - { id: 2, name: Paid }
                  - { id: 3, name: Draft }
                  - { id: 5, name: "Voided, on the customer's word" }
            """;

    /** Moves an order's status with a full-row write, the user's or the system's. */
    private static final String FULL_ROW_WRITES_JAVA = """
            package custom.api;

            import java.util.Map;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.http.Body;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.PathParam;
            import org.eclipse.dirigible.sdk.http.Post;

            import gen.rollupfullrowmove.data.order.OrderEntity;
            import gen.rollupfullrowmove.data.order.OrderRepository;

            @Controller
            @Component
            public class FullRowWrites {

                private final OrderRepository orders;

                public FullRowWrites(OrderRepository orders) {
                    this.orders = orders;
                }

                @Post("/orders/{id}/status")
                public Map<String, Object> move(@PathParam("id") Integer id, @Body Map<String, Object> body) {
                    OrderEntity order = orders.findById(id);
                    order.Status = ((Number) body.get("Status")).intValue();
                    OrderEntity written = Boolean.TRUE.equals(body.get("System")) ? orders.updateWithoutEvent(order) : orders.update(order);
                    return Map.of("Id", written.Id);
                }
            }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_full_row_move_out_of_a_kept_status_takes_the_roll_up_status_at_once() {
        write("/app.intent", INTENT_YAML);
        write("/custom/api/FullRowWrites.java", FULL_ROW_WRITES_JAVA);
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        // update(): a voided order keeps its status while it is paid, and takes the roll-up's when a
        // hand-written write reopens it.
        String orders = "order/OrderController";
        String orderPayments = "order_payment/Order_PaymentController";
        int order = create(orders, "{\"Total\":100}");
        create(orderPayments, "{\"Amount\":30,\"Order\":" + order + "}");
        awaitParent(orders, order, "Status", 30.0f, PARTIALLY_PAID, DRAFT);
        moveOrder(order, VOIDED, false);
        awaitParent(orders, order, "Status", 30.0f, VOIDED, DRAFT);
        create(orderPayments, "{\"Amount\":70,\"Order\":" + order + "}");
        awaitParent(orders, order, "Status", 100.0f, VOIDED, DRAFT);
        moveOrder(order, DRAFT, false);
        awaitParent(orders, order, "Status", 100.0f, PAID, DRAFT);

        // A full-row move out of the roll-up's own status is the author's, as a targeted one is.
        moveOrder(order, DRAFT, false);
        awaitParent(orders, order, "Status", 100.0f, DRAFT, DRAFT);
        assertStays(orders, order, "Status", DRAFT);

        // updateWithoutEvent(): the system's full-row write is a move too.
        int systemOrder = create(orders, "{\"Total\":100}");
        create(orderPayments, "{\"Amount\":40,\"Order\":" + systemOrder + "}");
        moveOrder(systemOrder, VOIDED, true);
        awaitParent(orders, systemOrder, "Status", 40.0f, VOIDED, DRAFT);
        moveOrder(systemOrder, DRAFT, true);
        awaitParent(orders, systemOrder, "Status", 40.0f, PARTIALLY_PAID, DRAFT);

        // A PUT writes a roll-up status that is not the EntityStatus relation, and so moves it.
        String contracts = "contract/ContractController";
        int contract = create(contracts, "{\"Total\":100,\"Stage\":" + VOIDED + "}");
        create("contract_payment/Contract_PaymentController", "{\"Amount\":100,\"Contract\":" + contract + "}");
        awaitParent(contracts, contract, "Stage", 100.0f, VOIDED, null);
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + contract + ",\"Total\":100,\"Stage\":" + DRAFT + "}")
                                                 .when()
                                                 .put(API + "/" + contracts + "/" + contract)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
        awaitParent(contracts, contract, "Stage", 100.0f, PAID, DRAFT);
    }

    private void moveOrder(int order, int status, boolean system) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Status\":" + status + ",\"System\":" + system + "}")
                                                 .when()
                                                 .post(FULL_ROW_WRITES + "/orders/" + order + "/status")
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    /** Long enough for a take-over the move should not have caused to land, polled until then. */
    private void assertStays(String parents, int parent, String statusProperty, int status) {
        long until = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(5);
        while (System.currentTimeMillis() < until) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .get(API + "/" + parents + "/" + parent)
                                                     .then()
                                                     .statusCode(200)
                                                     .body(statusProperty, equalTo(status)));
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(250));
        }
    }

    private void awaitParent(String parents, int parent, String statusProperty, Float paid, int status, Integer displaced) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/" + parents + "/" + parent)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Paid", equalTo(paid))
                                                 .body(statusProperty, equalTo(status))
                                                 .body("Displaced" + statusProperty, displaced == null ? nullValue() : equalTo(displaced)),
                ROLLUP_TIMEOUT_SECONDS);
    }

    private int create(String controller, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(API + "/" + controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void generateProject() {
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

    private void write(String file, String text) {
        byte[] content = text.getBytes(StandardCharsets.UTF_8);
        IResource existing = repository.getResource(PROJECT_PATH + file);
        if (existing.exists()) {
            existing.setContent(content);
        } else {
            repository.createResource(PROJECT_PATH + file, content);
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
