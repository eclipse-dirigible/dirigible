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
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.restassured.path.json.JsonPath;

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
 * An entity's {@code createItems:} block (issue #9194), at runtime, through the published
 * application: a plain {@code POST} of a protocol naming a bill creates the header and the bill's
 * lines in one unit of work.
 *
 * <p>
 * Before it, only the {@code generates:} button on the bill copied the lines: a protocol made from
 * its own New form, or over REST, with the same bill picked got the header alone and its lines were
 * typed again. The same model declares that create-from too, so the test also holds the two paths
 * apart - a protocol the button made carries the bill's lines once, not twice.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentCreateItemsIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "createitems";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String GENERATE_RUN = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/ProtocolFromBillGenerate/run";
    private static final String PROTOCOLS = "/protocol/ProtocolController";
    private static final String PROTOCOL_ITEMS = "/protocol/ProtocolItemController";
    private static final long TIMEOUT_SECONDS = 90;

    /**
     * A bill line may leave its quantity empty and a protocol line may not: the one line a copy cannot
     * write, which is what takes the header back with it.
     */
    private static final String INTENT_YAML =
            """
                    name: createitems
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
                        duplicable: true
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

                    generates:
                      - name: protocol-from-bill
                        from: Bill
                        to: Protocol
                        forEntity: Bill
                        map:
                          number: number
                          Bill: id
                        items:
                          from: BillItem
                          to: ProtocolItem
                          map:
                            name: name
                            quantity: quantity
                            price: price
                    """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_create_naming_a_source_copies_its_lines_and_a_create_naming_none_copies_nothing() {
        generateAndPublish();
        int bill = billOfTwoLines("B-1");

        // The plain create: the header only, naming the bill. It answers the header as its unit left
        // it - the copied lines summed.
        AtomicReference<String> answered = new AtomicReference<>();
        restAssuredExecutor.execute(() -> answered.set(given().contentType("application/json")
                                                              .body("{\"Number\":\"P-1\",\"Bill\":" + bill + "}")
                                                              .when()
                                                              .post(API + PROTOCOLS)
                                                              .then()
                                                              .statusCode(200)
                                                              .extract()
                                                              .asString()),
                TIMEOUT_SECONDS);
        JsonPath protocol = JsonPath.from(answered.get());
        int id = protocol.getInt("Id");
        assertEquals(35.0f, protocol.getFloat("Net"), "the create should answer the summed Net, got: " + answered.get());
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + PROTOCOL_ITEMS + "?Protocol=" + id)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("", hasSize(2))
                                                 .body("Name", equalTo(List.of("first", "second")))
                                                 .body("Net", equalTo(List.of(20.0f, 15.0f))));

        // A create that sends its own lines: a line is not part of the header's payload, it is posted
        // to the line's own endpoint once the header exists - and it is one more line beside the
        // copied ones. Nothing is replaced, and nothing is copied a second time.
        create(PROTOCOL_ITEMS, "{\"Protocol\":" + id + ",\"Name\":\"own\",\"Quantity\":1,\"Price\":7}");
        assertLines(id, 3);
        assertHeader(PROTOCOLS + "/" + id, "Net", 42.0f);
        // The copied lines are ordinary lines: an update of the header copies nothing again.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Number\":\"P-1a\",\"Bill\":" + bill + "}")
                                                 .when()
                                                 .put(API + PROTOCOLS + "/" + id)
                                                 .then()
                                                 .statusCode(200));
        assertLines(id, 3);

        // A protocol naming no bill is created as it always was.
        int bare = create(PROTOCOLS, "{\"Number\":\"P-2\"}");
        assertLines(bare, 0);
    }

    @Test
    void a_line_the_copy_cannot_write_takes_the_header_back() {
        generateAndPublish();
        int bill = create("/bill/BillController", "{\"Number\":\"B-2\"}");
        create("/bill/BillItemController", "{\"Bill\":" + bill + ",\"Name\":\"good\",\"Quantity\":2,\"Price\":10}");
        // No quantity: a bill line may leave it empty, a protocol line may not.
        create("/bill/BillItemController", "{\"Bill\":" + bill + ",\"Name\":\"bad\",\"Price\":5}");

        AtomicReference<String> answered = new AtomicReference<>();
        restAssuredExecutor.execute(() -> answered.set(given().contentType("application/json")
                                                              .body("{\"Number\":\"P-3\",\"Bill\":" + bill + "}")
                                                              .when()
                                                              .post(API + PROTOCOLS)
                                                              .then()
                                                              .statusCode(400)
                                                              .extract()
                                                              .asString()),
                TIMEOUT_SECONDS);
        // The refusal names the bill line the refused protocol line was mapped from - by its name, not
        // its key (#9548).
        assertTrue(answered.get()
                           .contains("(from Bill Item [bad])"),
                "the refusal should name the source line by its name [bad], got: " + answered.get());
        // One unit of work: neither the header nor the line copied before the refused one is left.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + PROTOCOLS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.Number == 'P-3' }", hasSize(0)));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + PROTOCOL_ITEMS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.Name == 'good' }", hasSize(0)));
    }

    @Test
    void a_protocol_the_create_from_made_carries_the_lines_once() {
        generateAndPublish();
        int bill = billOfTwoLines("B-4");

        // The generates: run writes the header through its repository and copies the lines itself.
        AtomicInteger protocol = new AtomicInteger();
        restAssuredExecutor.execute(() -> protocol.set(JsonPath.from(given().contentType("application/json")
                                                                            .body("{\"id\":" + bill + "}")
                                                                            .when()
                                                                            .post(GENERATE_RUN)
                                                                            .then()
                                                                            .statusCode(200)
                                                                            .extract()
                                                                            .asString())
                                                               .getInt("Id")),
                TIMEOUT_SECONDS);
        assertHeader(PROTOCOLS + "/" + protocol.get(), "Bill", bill);
        assertLines(protocol.get(), 2);
        assertHeader(PROTOCOLS + "/" + protocol.get(), "Net", 35.0f);
    }

    /**
     * A Duplicate brings its own lines: the server copies the header (naming the same bill) and the
     * page then clones the lines of the protocol it copied - so the header's create copies none, or the
     * copy would carry the bill's lines and the protocol's.
     */
    @Test
    void a_duplicate_is_created_without_the_bills_lines() {
        generateAndPublish();
        int bill = billOfTwoLines("B-5");
        int protocol = create(PROTOCOLS, "{\"Number\":\"P-5\",\"Bill\":" + bill + "}");
        assertLines(protocol, 2);

        int copy = create(PROTOCOLS + "/" + protocol + "/duplicate", "{}");

        assertHeader(PROTOCOLS + "/" + copy, "Bill", bill);
        assertLines(copy, 0);
    }

    private int billOfTwoLines(String number) {
        int bill = create("/bill/BillController", "{\"Number\":\"" + number + "\"}");
        create("/bill/BillItemController", "{\"Bill\":" + bill + ",\"Name\":\"first\",\"Quantity\":2,\"Price\":10}");
        create("/bill/BillItemController", "{\"Bill\":" + bill + ",\"Name\":\"second\",\"Quantity\":3,\"Price\":5}");
        return bill;
    }

    private void assertLines(int protocol, int expected) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + PROTOCOL_ITEMS + "?Protocol=" + protocol)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("", hasSize(expected)));
    }

    private void assertHeader(String path, String property, Object expected) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + path)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(property, equalTo(expected)));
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
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void generateAndPublish() {
        String path = PROJECT_PATH + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        }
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
