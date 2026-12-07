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
import static org.hamcrest.Matchers.containsString;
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

/**
 * A duplicate check that leaves a shared placeholder out - dirigible #9195.
 *
 * <p>
 * A VAT number is free text, and the customers who have none all carry the same stand-in. A
 * {@code duplicate} check on the number with {@code except: ['<placeholder>']} must never ask about
 * the placeholder and still ask about every other number. This generates, publishes and calls the
 * application: two customers with the placeholder (in any spelling the comparison folds) are saved
 * without a question and both pass the gated twin, two with a real number answer 428 on the second
 * and 400 at the gate.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentDuplicateExceptIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "dupexcept";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String CUSTOMERS = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/customer/CustomerController";
    private static final String ACTIVATE = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/ActivateCustomerTransition/run";
    private static final String CONFIRM = "X-Confirm-Warnings";
    private static final String SOFT_DUPLICATE = "Customer.duplicate.0";
    private static final String PLACEHOLDER = "999999999999999";
    private static final String NO_NUMBER = "n/a";
    private static final String VAT_NUMBER = "BG123456789";
    private static final int ACTIVE = 2;
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: dupexcept
            description: duplicate except fixture - a VAT number repeats, its placeholder does not

            entities:
              - name: CustomerStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Customer
                checks:
                  - { kind: duplicate, fields: [vatNumber], except: ['999999999999999', 'N/A'],
                      message: "A customer with this VAT number already exists: {match}" }
                  - { kind: duplicate, fields: [vatNumber], except: ['999999999999999', 'N/A'], status: ACTIVE, among: [ACTIVE],
                      message: "An active customer already has this VAT number: {match}" }
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: name,      type: string, length: 100 }
                  - { name: vatNumber, type: string, length: 30 }
                relations:
                  - { name: Status, kind: manyToOne, to: CustomerStatus, function: EntityStatus, init: 1 }

            transitions:
              - { name: ActivateCustomer, forEntity: Customer, from: [DRAFT], setStatus: ACTIVE }

            seeds:
              - name: customer-statuses
                entity: CustomerStatus
                rows:
                  - { id: 1, name: DRAFT }
                  - { id: 2, name: ACTIVE }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void the_placeholder_repeats_nothing_and_a_real_number_still_does() {
        writeIntent();
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        // The placeholder is shared: no question on the second, nor on another spelling of it, nor
        // on the second excepted value.
        int first = create(customer("first", PLACEHOLDER), null);
        int second = create(customer("second", PLACEHOLDER), null);
        create(customer("padded", " " + PLACEHOLDER + " "), null);
        create(customer("none", NO_NUMBER), null);
        create(customer("none again", NO_NUMBER.toUpperCase()), null);

        // A real number is asked about on the second record carrying it, naming the first.
        int registered = create(customer("registered", VAT_NUMBER), null);
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(customer("twin", VAT_NUMBER.toLowerCase()))
                                                 .when()
                                                 .post(CUSTOMERS)
                                                 .then()
                                                 .statusCode(428)
                                                 .body("warnings[0].code", equalTo(SOFT_DUPLICATE))
                                                 .body("warnings[0].message", containsString("registered")),
                TIMEOUT_SECONDS);
        int twin = create(customer("twin", VAT_NUMBER.toLowerCase()), SOFT_DUPLICATE);

        // The gated twin leaves the same values out: both placeholder customers become active...
        assertEquals(200, postOnce(first));
        assertEquals(200, postOnce(second));
        assertStatus(second, ACTIVE);
        // ...and the second real number is refused there.
        assertEquals(200, postOnce(registered));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + twin + "}")
                                                 .when()
                                                 .post(ACTIVATE)
                                                 .then()
                                                 .statusCode(400)
                                                 .body(containsString("An active customer already has this VAT number: registered")),
                TIMEOUT_SECONDS);
    }

    private static String customer(String name, String vatNumber) {
        return "{\"Name\":\"" + name + "\",\"VatNumber\":\"" + vatNumber + "\"}";
    }

    /** One transition, sent once: a retry would turn a refusal into a pass. */
    private int postOnce(int customer) {
        return restAssuredExecutor.executeWithResult(() -> given().contentType("application/json")
                                                                  .body("{\"id\":" + customer + "}")
                                                                  .when()
                                                                  .post(ACTIVATE)
                                                                  .statusCode());
    }

    private void assertStatus(int customer, int status) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(CUSTOMERS + "/" + customer)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(status)),
                TIMEOUT_SECONDS);
    }

    private int create(String body, String confirm) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> {
            io.restassured.specification.RequestSpecification request = given().contentType("application/json");
            if (confirm != null) {
                request = request.header(CONFIRM, confirm);
            }
            id.set(request.body(body)
                          .when()
                          .post(CUSTOMERS)
                          .then()
                          .statusCode(200)
                          .extract()
                          .path("Id"));
        }, TIMEOUT_SECONDS);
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
