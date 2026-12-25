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
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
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

import io.restassured.response.ValidatableResponse;

/**
 * A warning is confirmed by its check's {@code id:} - dirigible #9126 - or, without one, by what
 * the check is about - dirigible #9492.
 *
 * <p>
 * A warning's code was the check's position in its entity's {@code checks:} list, so a check added,
 * removed or moved changed the code of every warning after it and a client confirming a known
 * warning stopped confirming. This generates, compiles and runs one model twice - the second time
 * with a check inserted before the others and the rest reordered: the warning of a check with an
 * {@code id:} is answered as {@code <Entity>_<id>} both times and confirmed by it, a positional
 * code confirms nothing, and the check without an id answers {@code <Entity>_compare_<field>_<op>}
 * both times too.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentWarningCodeIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "warncode";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String CUSTOMERS = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/customer/CustomerController";
    private static final String CONFIRM = "X-Confirm-Warnings";
    private static final String HIGH_DISCOUNT = "Customer_highDiscount";
    private static final String SAME_NAME = "Customer_sameName";
    private static final String NEGATIVE_DISCOUNT = "Customer_compare_discount_ge";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String DUPLICATE = """
                  - { id: sameName, kind: duplicate, fields: [name], message: "A customer with this name already exists: {match}" }
            """;
    private static final String DISCOUNT = """
                  - { id: highDiscount, kind: compare, field: discount, op: le, value: 50, severity: warn, message: "A discount above 50%" }
            """;
    private static final String NEGATIVE = """
                  - { kind: compare, field: discount, op: ge, value: 0, severity: warn, message: "A negative discount" }
            """;
    private static final String LIMIT = """
                  - { kind: compare, field: discount, op: le, value: 100, message: "A discount above 100%" }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_warning_keeps_the_code_of_its_id_when_the_checks_are_reordered() {
        deploy(DUPLICATE + DISCOUNT + NEGATIVE);

        // The check with an id is asked under it...
        warned("{\"Name\":\"Acme\",\"Discount\":80}", null, HIGH_DISCOUNT).body("warnings[0].message", equalTo("A discount above 50%"));
        // ...its position confirms nothing - a check with an id has one code...
        warned("{\"Name\":\"Acme\",\"Discount\":80}", "Customer.compare.1", HIGH_DISCOUNT);
        assertCount(0);
        // ...and the id does.
        create("{\"Name\":\"Acme\",\"Discount\":80}", HIGH_DISCOUNT);
        // So it is for a warning-only kind, and the check without an id is asked by what it is about.
        warned("{\"Name\":\"Acme\",\"Discount\":-1}", null, SAME_NAME, NEGATIVE_DISCOUNT);
        create("{\"Name\":\"Acme\",\"Discount\":-1}", SAME_NAME + "," + NEGATIVE_DISCOUNT);
        assertCount(2);

        // The same model with a check added in front and the rest reordered, generated and published again.
        deploy(LIMIT + NEGATIVE + DISCOUNT + DUPLICATE);

        // The checks with an id answer, in their new order - which tells the new generation is live -
        // the codes they had...
        warned("{\"Name\":\"Acme\",\"Discount\":80}", null, HIGH_DISCOUNT, SAME_NAME);
        // ...and so does the check without an id, its subject unchanged by the reorder.
        warned("{\"Name\":\"Borealis\",\"Discount\":-1}", null, NEGATIVE_DISCOUNT);
        create("{\"Name\":\"Acme\",\"Discount\":80}", HIGH_DISCOUNT + "," + SAME_NAME);
        assertCount(3);
    }

    private void deploy(String checks) {
        generateProject("""
                name: warncode
                description: warning-code fixture - a warning is confirmed by its check's id

                entities:
                  - name: Customer
                    checks:
                """ + checks + """
                    fields:
                      - { name: id,       type: integer, primaryKey: true, generated: true }
                      - { name: name,     type: string, length: 100 }
                      - { name: discount, type: decimal, precision: 18, scale: 2 }
                """);
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private int create(String body, String confirm) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(request(confirm).body(body)
                                                                 .when()
                                                                 .post(CUSTOMERS)
                                                                 .then()
                                                                 .statusCode(200)
                                                                 .extract()
                                                                 .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    /** A write answered 428 listing exactly these warning codes, in the order of their checks. */
    private ValidatableResponse warned(String body, String confirm, String... codes) {
        AtomicReference<ValidatableResponse> response = new AtomicReference<>();
        restAssuredExecutor.execute(() -> response.set(request(confirm).body(body)
                                                                       .when()
                                                                       .post(CUSTOMERS)
                                                                       .then()
                                                                       .statusCode(428)
                                                                       .body("errorType", equalTo("ConfirmationRequired"))
                                                                       .body("warnings.code", equalTo(List.of(codes)))),
                TIMEOUT_SECONDS);
        return response.get();
    }

    private static io.restassured.specification.RequestSpecification request(String confirm) {
        io.restassured.specification.RequestSpecification request = given().contentType("application/json");
        return confirm == null ? request : request.header(CONFIRM, confirm);
    }

    private void assertCount(int expected) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(CUSTOMERS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("size()", equalTo(expected)),
                TIMEOUT_SECONDS);
    }

    private void generateProject(String intent) {
        writeIntent(intent);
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

    private void writeIntent(String intent) {
        String path = PROJECT_PATH + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(intent.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, intent.getBytes(StandardCharsets.UTF_8));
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
