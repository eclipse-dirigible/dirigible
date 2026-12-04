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
import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import io.restassured.response.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * An aggregate guard and an enforced capacity roll-up hold when a row LEAVES the group they guard
 * (dirigible #8965) - by its delete, by a cascade from a record that owns it, or by an update that
 * moves it to another key or parent - not only when a row is written into one.
 *
 * <p>
 * Stock must never go negative (a receipt positive, an issue negative, summed per item), a cash
 * desk must never pay out more than it opened with (a receipt a negative outflow, a payment a
 * positive one), and a session must not be booked past its seats (a release a negative booking).
 * Taking a receipt or a release out after it was spent breaks each of them, and was answered 200.
 * Deleting the record a whole group belongs to (the desk with the orders it owns, the session its
 * bookings cascade from) still goes through.
 */
class IntentGuardOnRemovalIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "guardremoval";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String ITEMS = API + "/stockitem/StockItemController";
    private static final String DOCUMENTS = API + "/stockdocument/StockDocumentController";
    private static final String MOVES = API + "/stockdocument/StockMoveController";
    private static final String DESKS = API + "/cashdesk/CashDeskController";
    private static final String ORDERS = API + "/cashdesk/CashOrderController";
    private static final String SESSIONS = API + "/session/SessionController";
    private static final String BOOKINGS = API + "/booking/BookingController";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: guardremoval
            description: guards re-checked when a row leaves the group they hold

            entities:
              - name: StockItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 40 }

              - name: StockDocument
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 40 }

              - name: StockMove
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: quantity, type: decimal, precision: 18, scale: 2 }
                  # 1 = receipt, 2 = issue
                  - { name: kind,     type: integer }
                  - { name: signed,   type: decimal, precision: 18, scale: 2,
                      calculatedOnCreate: "Quantity * (3 - 2 * Kind)", calculatedOnUpdate: "Quantity * (3 - 2 * Kind)" }
                relations:
                  - { name: StockItem,     kind: manyToOne, to: StockItem, required: true }
                  - { name: StockDocument, kind: manyToOne, to: StockDocument, composition: true, required: true }
                checks:
                  - kind: guard
                    aggregate: onHand
                    minimum: 0
                    message: Not enough stock

              - name: StockLevel
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: quantity, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: StockItem, kind: manyToOne, to: StockItem, required: true }

              - name: CashDesk
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: name,    type: string, length: 40 }
                  - { name: opening, type: decimal, precision: 18, scale: 2 }
                  - { name: paidOut, type: decimal, precision: 18, scale: 2 }

              - name: CashOrder
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: amount,  type: decimal, precision: 18, scale: 2 }
                  # 1 = receipt, 2 = payment
                  - { name: kind,    type: integer }
                  - { name: outflow, type: decimal, precision: 18, scale: 2,
                      calculatedOnCreate: "Amount * (2 * Kind - 3)", calculatedOnUpdate: "Amount * (2 * Kind - 3)" }
                relations:
                  - { name: CashDesk, kind: manyToOne, to: CashDesk, composition: true, required: true }

              - name: Session
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: name,   type: string, length: 40 }
                  - { name: seats,  type: integer }
                  - { name: booked, type: integer }

              - name: Booking
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: places, type: integer }
                relations:
                  - { name: Session, kind: manyToOne, to: Session, required: true, whenTargetDeleted: cascade }

            aggregates:
              - { name: onHand, of: StockMove, op: sum, sum: signed, by: [StockItem], into: StockLevel, field: quantity }

            rollups:
              - { name: deskPaidOut, entity: CashOrder, via: CashDesk, field: paidOut, op: sum, of: outflow,
                  capacity: opening }
              - { name: sessionBooked, entity: Booking, via: Session, field: booked, op: sum, of: places,
                  capacity: seats, message: "Only {remaining} seats left" }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_row_leaving_a_guarded_group_is_held_to_the_guard() {
        writeIntent();
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        anAggregateMinimumHoldsOnDeleteCascadeAndMove();
        aCapacityHoldsOnDeleteButNotWhenTheParentOwningItsRowsGoes();
        anIntegralCapacityHoldsOnDeleteAndMoveButNotWhenItsParentGoes();
    }

    private void anAggregateMinimumHoldsOnDeleteCascadeAndMove() {
        int bolt = create(ITEMS, "{\"Name\":\"Bolt\"}");
        int nut = createOnce(ITEMS, "{\"Name\":\"Nut\"}");
        int receiving = createOnce(DOCUMENTS, "{\"Name\":\"Receiving\"}");
        int issuing = createOnce(DOCUMENTS, "{\"Name\":\"Issuing\"}");
        // 10 received, 10 issued: nothing on hand.
        int receipt = createOnce(MOVES, "{\"Quantity\":10,\"Kind\":1,\"StockItem\":" + bolt + ",\"StockDocument\":" + receiving + "}");
        int issue = createOnce(MOVES, "{\"Quantity\":10,\"Kind\":2,\"StockItem\":" + bolt + ",\"StockDocument\":" + issuing + "}");

        // Deleting the receipt would leave -10 on hand.
        refused(() -> given().when()
                             .delete(MOVES + "/" + receipt),
                "Not enough stock");
        // So would deleting the document that owns it - the cascade deletes the receipt the same way.
        refused(() -> given().when()
                             .delete(DOCUMENTS + "/" + receiving),
                "Not enough stock");
        // And so would moving it to another item: the bolt is what it leaves.
        refused(() -> given().contentType("application/json")
                             .body("{\"Id\":" + receipt + ",\"Quantity\":10,\"Kind\":1,\"StockItem\":" + nut + ",\"StockDocument\":"
                                     + receiving + "}")
                             .when()
                             .put(MOVES + "/" + receipt),
                "Not enough stock");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(MOVES + "/" + receipt)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("StockItem", equalTo(bolt)));

        // Taking the issue out raises the stock - never refused; then the receipt has nothing to cover.
        deleted(MOVES + "/" + issue);
        deleted(DOCUMENTS + "/" + receiving);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(MOVES + "/" + receipt)
                                                 .then()
                                                 .statusCode(404));
    }

    private void aCapacityHoldsOnDeleteButNotWhenTheParentOwningItsRowsGoes() {
        int main = create(DESKS, "{\"Name\":\"Main\",\"Opening\":100}");
        // A receipt of 50 funds a payment of 140: 90 of 100 paid out.
        int receipt = createOnce(ORDERS, "{\"Amount\":50,\"Kind\":1,\"CashDesk\":" + main + "}");
        int payment = createOnce(ORDERS, "{\"Amount\":140,\"Kind\":2,\"CashDesk\":" + main + "}");

        // Deleting the receipt would pay out 140 of 100 - the same refusal its lowering to 0 gets.
        refused(() -> given().when()
                             .delete(ORDERS + "/" + receipt),
                "The Cash Desk capacity is exceeded");
        // (A cash order belongs to its desk - it is moved by deleting it, which is the case above.)

        // The desk itself may go, with all the orders it owns - the receipt first - since nothing is left
        // to pay out against.
        deleted(DESKS + "/" + main);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ORDERS + "/" + payment)
                                                 .then()
                                                 .statusCode(404));
    }

    private void anIntegralCapacityHoldsOnDeleteAndMoveButNotWhenItsParentGoes() {
        int morning = create(SESSIONS, "{\"Name\":\"Morning\",\"Seats\":10}");
        int evening = createOnce(SESSIONS, "{\"Name\":\"Evening\",\"Seats\":10}");
        // A release of 5 places lets 15 be booked into 10 seats.
        int release = createOnce(BOOKINGS, "{\"Places\":-5,\"Session\":" + morning + "}");
        int booking = createOnce(BOOKINGS, "{\"Places\":15,\"Session\":" + morning + "}");

        refused(() -> given().when()
                             .delete(BOOKINGS + "/" + release),
                "seats left");
        // Moving the release to the evening would leave the morning holding 15 in 10 seats.
        refused(() -> given().contentType("application/json")
                             .body("{\"Id\":" + release + ",\"Places\":-5,\"Session\":" + evening + "}")
                             .when()
                             .put(BOOKINGS + "/" + release),
                "seats left");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(BOOKINGS + "/" + release)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Session", equalTo(morning)));

        // The session itself may go, its bookings cascading with it - the release first.
        deleted(SESSIONS + "/" + morning);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(BOOKINGS + "/" + booking)
                                                 .then()
                                                 .statusCode(404));
    }

    /**
     * Sent once: retried, a write accepted by mistake would be refused on its second attempt and pass.
     */
    private void refused(Supplier<Response> send, String message) {
        restAssuredExecutor.execute(() -> send.get()
                                              .then()
                                              .statusCode(400)
                                              .body(containsString(message)));
    }

    private void deleted(String path) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(path)
                                                 .then()
                                                 .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))));
    }

    private int create(String controller, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private int createOnce(String controller, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")));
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
