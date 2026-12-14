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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A series partitioned by two relations ({@code per: [CashDesk, Kind]}), and a series
 * re-partitioned while it already holds numbers (#9322) - at runtime, through the published
 * application.
 *
 * <p>
 * A cash desk keeps two legal ranges, receipt orders and payment orders, both one entity typed by a
 * relation. Published first as {@code per: CashDesk}, a desk's orders are numbered 1 (receipt), 2
 * (payment), 3 (receipt); republished as {@code per: [CashDesk, Kind]}, the next receipt is 4 and
 * the next payment 3 - each new partition continues from the highest number its own rows hold
 * instead of restarting at the series' base counter - while a create the database refuses spends no
 * number.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentNumberingRepartitionIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "cashorders";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String ORDERS = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/cashorder/CashOrderController";
    private static final int RECEIPT = 1;
    private static final int PAYMENT = 2;
    /** Past what the order's DECIMAL(5, 2) amount holds: refused by the insert, after the draw. */
    private static final String OVERFLOW = "123456";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String NUMBERS_JSON = """
            {"series": [{"name": "Cash Order", "prefix": "CO", "size": 8}]}
            """;

    private static final String INTENT_YAML = """
            name: cashorders
            description: cash orders - one range per desk, then per desk and kind

            entities:
              - name: CashDesk
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Kind
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: CashOrder
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 100, number: { series: Cash Order, per: PER, stampOn: create } }
                  - { name: ref,    type: string, length: 20, unique: true }
                  - { name: amount, type: decimal, precision: 5, scale: 2 }
                relations:
                  - { name: CashDesk, kind: manyToOne, to: CashDesk, required: true }
                  - { name: Kind,     kind: manyToOne, to: Kind, required: true }

            seeds:
              - name: desks
                entity: CashDesk
                rows:
                  - { id: 1, name: Main desk }
                  - { id: 2, name: Second desk }
              - name: kinds
                entity: Kind
                rows:
                  - { id: 1, name: Cash receipt order }
                  - { id: 2, name: Cash payment order }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_repartitioned_series_continues_from_the_next_free_number_of_each_partition() {
        deploy("CashDesk");

        // One range per desk: receipt, payment, receipt are 1, 2 and 3 of the desk.
        assertEquals(1, sequenceOf(create(1, RECEIPT, "A")));
        assertEquals(2, sequenceOf(create(1, PAYMENT, "B")));
        assertEquals(3, sequenceOf(create(1, RECEIPT, "C")));

        // Republished with a range per desk AND kind: issued orders keep their numbers and each new
        // partition continues from its own highest one - receipts 1 and 3 make 4, the one payment 2 makes
        // 3.
        deploy("[CashDesk, Kind]");
        assertEquals(4, sequenceOf(create(1, RECEIPT, "D")), "the receipts of the desk hold 1 and 3");
        assertEquals(3, sequenceOf(create(1, PAYMENT, "E")), "the payments of the desk hold 2");

        // A create the database refuses after its number was drawn spends none (#8113): a duplicate ref
        // (409) and an amount past its column (500).
        refuse("{\"Ref\":\"E\",\"CashDesk\":1,\"Kind\":" + PAYMENT + "}", 409);
        refuse("{\"Ref\":\"F\",\"Amount\":" + OVERFLOW + ",\"CashDesk\":1,\"Kind\":" + PAYMENT + "}", 500);
        assertEquals(4, sequenceOf(create(1, PAYMENT, "F")), "a refused create spent a number");

        // A desk that has issued nothing starts at 1 in both of its ranges, and the ranges run on alone.
        assertEquals(1, sequenceOf(create(2, RECEIPT, "G")));
        assertEquals(1, sequenceOf(create(2, PAYMENT, "H")));
        assertEquals(5, sequenceOf(create(1, RECEIPT, "I")));
    }

    private void deploy(String per) {
        writeProjectFile("app.intent", INTENT_YAML.replace("per: PER", "per: " + per));
        writeProjectFile(PROJECT + ".numbers", NUMBERS_JSON);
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

    /** Creates an order of the desk and kind and answers its allocated number. */
    private String create(int desk, int kind, String ref) {
        AtomicReference<String> number = new AtomicReference<>();
        restAssuredExecutor.execute(() -> number.set(given().contentType("application/json")
                                                            .body("{\"Ref\":\"" + ref + "\",\"CashDesk\":" + desk + ",\"Kind\":" + kind
                                                                    + "}")
                                                            .when()
                                                            .post(ORDERS)
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .path("Number")),
                TIMEOUT_SECONDS);
        return number.get();
    }

    /** Posts a create the database must refuse with the given status. */
    private void refuse(String body, int status) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .post(ORDERS)
                                                 .then()
                                                 .statusCode(status),
                TIMEOUT_SECONDS);
    }

    /** The sequence half of an allocated number - the two-letter prefix, then the padded counter. */
    private static int sequenceOf(String number) {
        return Integer.parseInt(number.substring(2));
    }

    private void writeProjectFile(String relativePath, String content) {
        String path = PROJECT_PATH + "/" + relativePath;
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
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
