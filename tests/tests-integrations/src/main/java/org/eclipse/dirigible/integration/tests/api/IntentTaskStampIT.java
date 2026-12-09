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
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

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
 * A user task stamps who completed it, and when, into fields of its record - issue #9248.
 *
 * <p>
 * The completer of a user task was known to the engine only, so an approval that showed "approved
 * by, approved at" needed a hand-written delegate reading a platform variable. {@code stamp: { by,
 * at }} on the user task writes both through the generated {@code complete} task listener - which
 * this test compiles and runs - into read-only fields: the completer's login into a string field on
 * one task, and the completer's identity record into a to-one relation on the next.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentTaskStampIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "stamp";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String ORDERS = API + "/salesorder/SalesOrderController";
    private static final String EMPLOYEES = API + "/employee/EmployeeController";
    private static final String TASKS = "/services/inbox/tasks";
    private static final long TIMEOUT_SECONDS = 90;
    private static final long PROCESS_TIMEOUT_SECONDS = 60;

    private static final String INTENT_YAML = """
            name: stamp
            description: task-stamp fixture - the approval's decider and moment are written on the order

            entities:
              - name: Employee
                identity: email
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, length: 200 }

              - name: SalesOrder
                fields:
                  - { name: id,          type: integer, primaryKey: true, generated: true }
                  - { name: customer,    type: string, length: 100 }
                  - { name: reviewedBy,  type: string, length: 200, readOnly: true }
                  - { name: reviewedAt,  type: timestamp, readOnly: true }
                  - { name: confirmedAt, type: timestamp, readOnly: true }
                relations:
                  - { name: ConfirmedBy, kind: manyToOne, to: Employee }

            processes:
              - name: OrderApproval
                trigger: { onCreate: SalesOrder }
                steps:
                  - { name: review, kind: userTask, args: { assignee: approver, form: ReviewOrder,
                      stamp: { by: reviewedBy, at: reviewedAt } } }
                  - { name: confirm, kind: userTask, args: { assignee: approver, form: ConfirmOrder,
                      stamp: { by: ConfirmedBy, at: confirmedAt } } }
                  - { name: done, kind: end }

            forms:
              - { name: ReviewOrder, forEntity: SalesOrder, fields: [customer], actions: [review] }
              - { name: ConfirmOrder, forEntity: SalesOrder, fields: [customer], actions: [confirm] }

            permissions:
              - { role: Approver, description: Approver, can: [SalesOrder:read] }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void each_completion_stamps_its_completer_and_its_moment_on_the_order() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int admin = create(EMPLOYEES, "{\"Email\":\"admin\"}");
        int order = create(ORDERS, "{\"Customer\":\"ACME\"}");
        assertUnstamped(order);

        // The review stamps the completer's login and the moment, inside the completion.
        complete(taskFor(order, "Review"), "review");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ORDERS + "/" + order)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("ReviewedBy", equalTo("admin"))
                                                 .body("ReviewedAt", notNullValue())
                                                 .body("ConfirmedBy", nullValue())
                                                 .body("ConfirmedAt", nullValue()));

        // The confirmation stamps the completer's Employee record, mapped through its identity.
        complete(taskFor(order, "Confirm"), "confirm");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ORDERS + "/" + order)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("ReviewedBy", equalTo("admin"))
                                                 .body("ConfirmedBy", equalTo(admin))
                                                 .body("ConfirmedAt", notNullValue()));
    }

    private void assertUnstamped(int order) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ORDERS + "/" + order)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("ReviewedBy", nullValue())
                                                 .body("ReviewedAt", nullValue()));
    }

    private void complete(String task, String action) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"action\":\"COMPLETE\",\"data\":{\"action\":\"" + action + "\"}}")
                                                 .when()
                                                 .post(TASKS + "/" + task)
                                                 .then()
                                                 .statusCode(200));
    }

    /** One order's task of the given name, found by the business key the trigger stamped. */
    private String taskFor(int order, String name) {
        AtomicReference<String> task = new AtomicReference<>();
        restAssuredExecutor.execute(() -> {
            String id = given().when()
                               .get(TASKS + "?type=groups")
                               .then()
                               .statusCode(200)
                               .extract()
                               .path("find { it.processInstanceBusinessKey == '" + order + "' && it.name == '" + name + "' }.id");
            assertNotNull(id, "no [" + name + "] task for order [" + order + "] yet");
            task.set(id);
        }, PROCESS_TIMEOUT_SECONDS);
        return task.get();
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
