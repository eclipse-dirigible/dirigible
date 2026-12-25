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
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.base.http.roles.Roles;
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

import io.restassured.specification.RequestSpecification;

/**
 * A process resumed by a message remembers who resumed it, so its later steps act for that user, in
 * their language (#9695). An order's flow is approved by an en user and then waits for a payment; a
 * bg user records the payment, and the asynchronous step after the wait writes the order. It used
 * to act for the approver - the latest user who completed a task - in en. The same for a task
 * another bg user's write ends through {@code endOn:}.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentMessageResumeActorIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "resumeactor";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String ORDERS = API + "/order/OrderController";
    private static final String PAYMENTS = API + "/order/PaymentController";
    private static final String CANCELLATIONS = API + "/order/CancellationController";
    private static final String TASKS = "/services/inbox/tasks";
    private static final String PAYER = "resume-payer";
    private static final String CANCELLER = "resume-canceller";
    private static final String PASSWORD = "resume-password";
    private static final long TIMEOUT_SECONDS = 90;
    private static final long PROCESS_TIMEOUT_SECONDS = 60;

    private static final String INTENT_YAML = """
            name: resumeactor
            description: a process resumed by a message acts for the user whose write resumed it

            entities:
              - name: Order
                audit: true
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20 }
                  - { name: state,  type: string, length: 20 }

              - name: Payment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Order, kind: manyToOne, to: Order, composition: true, required: true }

              - name: Cancellation
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: reason, type: string, length: 100 }
                relations:
                  - { name: Order, kind: manyToOne, to: Order, composition: true, required: true }

            processes:
              - name: OrderFlow
                trigger: { onCreate: Order }
                steps:
                  - { name: approve,       kind: userTask,    args: { assignee: approver, next: awaitPayment } }
                  - { name: awaitPayment,  kind: wait,        args: { onCreate: Payment, via: Order, next: markPaid } }
                  - { name: markPaid,      kind: serviceTask, args: { setField: state, value: PAID, next: deliver } }
                  - name: deliver
                    kind: userTask
                    args:
                      assignee: approver
                      endOn:
                        - { onCreate: Cancellation, via: Order, next: markCancelled }
                      next: end
                  - { name: markCancelled, kind: serviceTask, args: { setField: state, value: CANCELLED, next: end } }
                  - { name: end, kind: end }

            permissions:
              - { role: Approver, description: Approver, can: [Order:read] }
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
    void the_steps_after_a_message_act_for_the_user_whose_write_resumed_the_process() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
        securityUtil.createUserInDefaultTenant(PAYER, PASSWORD, Roles.RoleNames.ADMINISTRATOR);
        securityUtil.createUserInDefaultTenant(CANCELLER, PASSWORD, Roles.RoleNames.ADMINISTRATOR);

        int order = create(ORDERS, "{\"Number\":\"O-1\"}", null, "en");
        completeTaskOf(order);

        // A wait resumed by a bg user's payment: the asynchronous step after it acts for the payer.
        create(PAYMENTS, "{\"Order\":" + order + ",\"Amount\":10}", PAYER, "bg");
        assertOrder(order, "PAID", PAYER);
        assertMovedBy(order, PAYER, "bg");

        // A task another bg user's write ends: the step on that path acts for that user.
        awaitTaskFor(order);
        create(CANCELLATIONS, "{\"Order\":" + order + ",\"Reason\":\"Changed my mind\"}", CANCELLER, "bg");
        assertOrder(order, "CANCELLED", CANCELLER);
        assertMovedBy(order, CANCELLER, "bg");
    }

    private void completeTaskOf(int order) {
        String task = awaitTaskFor(order);
        restAssuredExecutor.execute(() -> request("en").body(Map.of("action", "COMPLETE", "data", Map.of()))
                                                       .when()
                                                       .post(TASKS + "/" + task)
                                                       .then()
                                                       .statusCode(200),
                TIMEOUT_SECONDS);
    }

    /** The order's task in the Inbox, found by the business key the trigger stamped. */
    private String awaitTaskFor(int order) {
        AtomicReference<String> task = new AtomicReference<>();
        restAssuredExecutor.execute(() -> task.set(given().when()
                                                          .get(TASKS + "?type=groups")
                                                          .then()
                                                          .statusCode(200)
                                                          .body("processInstanceBusinessKey", hasItem(String.valueOf(order)))
                                                          .extract()
                                                          .jsonPath()
                                                          .getString("find { it.processInstanceBusinessKey == '" + order + "' }.id")),
                PROCESS_TIMEOUT_SECONDS);
        return task.get();
    }

    private void assertOrder(int order, String state, String updatedBy) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ORDERS + "/" + order)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("State", equalTo(state))
                                                 .body("UpdatedBy", equalTo(updatedBy)),
                PROCESS_TIMEOUT_SECONDS);
    }

    private void assertMovedBy(int order, String user, String language) {
        String processId = restAssuredExecutor.executeWithResult(() -> given().when()
                                                                              .get(ORDERS + "/" + order)
                                                                              .then()
                                                                              .statusCode(200)
                                                                              .extract()
                                                                              .path("ProcessId"));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/bpm/bpm-processes/historic-instances/" + processId + "/variables")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("find { it.variableName == '__lastCompletedBy' }.value", equalTo(user))
                                                 .body("find { it.variableName == '__lastCompletedLanguage' }.value", equalTo(language)),
                PROCESS_TIMEOUT_SECONDS);
    }

    private int create(String controller, String body, String user, String language) {
        AtomicInteger id = new AtomicInteger();
        if (user == null) {
            restAssuredExecutor.execute(() -> id.set(post(controller, body, language)), TIMEOUT_SECONDS);
        } else {
            restAssuredExecutor.execute(() -> id.set(post(controller, body, language)), user, PASSWORD);
        }
        return id.get();
    }

    private static int post(String controller, String body, String language) {
        return request(language).body(body)
                                .when()
                                .post(controller)
                                .then()
                                .statusCode(200)
                                .extract()
                                .path("Id");
    }

    private static RequestSpecification request(String language) {
        return given().contentType("application/json")
                      .header("Accept-Language", language);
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
