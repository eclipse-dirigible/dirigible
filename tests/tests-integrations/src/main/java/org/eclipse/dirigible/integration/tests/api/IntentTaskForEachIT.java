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
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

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
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.hamcrest.Matcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * An approval by several named people with a quorum - issue #9891.
 *
 * <p>
 * A user task with {@code forEach} is asked once per row of an entity related to the record: this
 * test compiles and runs the generated delegate that reads the rows, the listener that writes each
 * answer on its row, and the one that withdraws a deleted row, and drives the approval as two
 * different people through the Inbox.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentTaskForEachIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "quorum";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String ORDERS = API + "/salesorder/SalesOrderController";
    private static final String APPROVERS = API + "/salesorder/OrderApproverController";
    private static final String EMPLOYEES = API + "/employee/EmployeeController";
    private static final String TASKS = "/services/inbox/tasks";
    private static final String ADMIN = "admin";
    private static final String SECOND = "second-approver";
    private static final String SECOND_PASSWORD = "second-approver-pass";
    private static final long TIMEOUT_SECONDS = 90;
    private static final long PROCESS_TIMEOUT_SECONDS = 60;

    private static final String INTENT_YAML = """
            name: quorum
            description: per-row task fixture - an order is approved by two of the people it names

            entities:
              - name: Employee
                identity: email
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, length: 200 }

              - name: SalesOrder
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: customer, type: string, length: 100 }
                  - { name: state,    type: string, length: 20 }

              - name: OrderApprover
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: decision,  type: string, length: 20, readOnly: true }
                  - { name: decidedAt, type: timestamp, readOnly: true }
                relations:
                  - { name: SalesOrder, kind: manyToOne, to: SalesOrder, composition: true, required: true }
                  - { name: Approver,   kind: manyToOne, to: Employee, required: true }

            processes:
              - name: OrderApproval
                trigger: { onCreate: SalesOrder }
                steps:
                  - { name: submit, kind: userTask, args: { assignee: approver, form: SubmitOrder } }
                  - name: approve
                    kind: userTask
                    args:
                      forEach: OrderApprover
                      assignee: { path: Approver, fallback: approver }
                      form: ApproveOrder
                      # The administrator both submits and approves here.
                      separateFrom: []
                      stamp: { at: decidedAt }
                      outcome: decision
                      completeWhen: { action: approve, count: 2 }
                      failWhen: { action: reject, count: 1 }
                  - { name: decide, kind: decision, args: { if: "approveResult == 'complete'", then: activate, else: checkFailed } }
                  - { name: checkFailed, kind: decision, args: { if: "approveResult == 'failed'", then: refuse, else: expired } }
                  - { name: activate, kind: serviceTask, args: { setField: state, value: approved, next: end } }
                  - { name: refuse,   kind: serviceTask, args: { setField: state, value: refused, next: end } }
                  - { name: expired,  kind: serviceTask, args: { setField: state, value: undecided, next: end } }

            forms:
              - { name: SubmitOrder, forEntity: SalesOrder, fields: [customer], actions: [submit] }
              - { name: ApproveOrder, forEntity: SalesOrder, fields: [customer], actions: [approve, reject] }

            permissions:
              - { role: Approver, description: Approver, can: [SalesOrder:read] }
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
    void the_people_an_order_names_decide_it_together() {
        securityUtil.createUserInDefaultTenant(SECOND, SECOND_PASSWORD);
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
        int admin = create(EMPLOYEES, "{\"Email\":\"" + ADMIN + "\"}");
        int second = create(EMPLOYEES, "{\"Email\":\"" + SECOND + "\"}");
        int absent = create(EMPLOYEES, "{\"Email\":\"absent\"}");

        twoApprovalsOfThreeApproveIt(admin, second, absent);
        oneRefusalRefusesIt(admin, second);
        withEveryRowDeletedItIsUndecided(admin, second);
    }

    private void twoApprovalsOfThreeApproveIt(int admin, int second, int absent) {
        int order = create(ORDERS, "{\"Customer\":\"ACME\"}");
        int first = approver(order, admin);
        int sameAgain = approver(order, admin);
        int other = approver(order, second);
        int silent = approver(order, absent);
        complete(task(order, "Submit", "groups", ADMIN), "submit", ADMIN);

        // Two rows name the administrator, who is asked once - and the answer is written on both.
        String instance = task(order, "Approve", "assignee", ADMIN, "processInstanceId");
        complete(task(order, "Approve", "assignee", ADMIN), "approve", ADMIN);
        assertDecision(first, "approve");
        assertDecision(sameAgain, "approve");
        assertUndecided(other);
        assertState(order, nullValue());
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/bpm/bpm-processes/instance/" + instance + "/active")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("approve.answered", equalTo(1))
                                                 .body("approve.asked", equalTo(3)));
        assertTheProcessRunsAsItIsWritten(instance);

        complete(task(order, "Approve", "assignee", SECOND), "approve", SECOND);
        assertDecision(other, "approve");
        assertUndecided(silent);
        assertState(order, equalTo("approved"));
    }

    /** One of the tasks has ended, which must not look like an instance left open (#9899). */
    private void assertTheProcessRunsAsItIsWritten(String instance) {
        restAssuredExecutor.execute(() -> {
            given().when()
                   .get("/services/bpm/bpm-processes/instances")
                   .then()
                   .statusCode(200)
                   .body("find { it.id == '" + instance + "' }.nothingToWaitFor", equalTo(false));
            given().when()
                   .get("/services/ide/problems")
                   .then()
                   .statusCode(200)
                   .body("findAll { it.category == 'Process' }", empty());
        });
    }

    private void oneRefusalRefusesIt(int admin, int second) {
        int order = create(ORDERS, "{\"Customer\":\"Globex\"}");
        int first = approver(order, admin);
        approver(order, second);
        complete(task(order, "Submit", "groups", ADMIN), "submit", ADMIN);

        String withdrawn = task(order, "Approve", "assignee", ADMIN);
        complete(task(order, "Approve", "assignee", SECOND), "reject", SECOND);

        assertState(order, equalTo("refused"));
        assertUndecided(first);
        restAssuredExecutor.execute(() -> assertNull(given().when()
                                                            .get(TASKS + "?type=assignee")
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .path("find { it.id == '" + withdrawn + "' }"),
                "the task nobody has to answer any more has left the Inbox"));
    }

    private void withEveryRowDeletedItIsUndecided(int admin, int second) {
        int order = create(ORDERS, "{\"Customer\":\"Initech\"}");
        int first = approver(order, admin);
        int other = approver(order, second);
        complete(task(order, "Submit", "groups", ADMIN), "submit", ADMIN);
        task(order, "Approve", "assignee", ADMIN);

        delete(first);
        delete(other);

        assertState(order, equalTo("undecided"));
    }

    private int approver(int order, int employee) {
        return create(APPROVERS, "{\"SalesOrder\":" + order + ",\"Approver\":" + employee + "}");
    }

    private void delete(int approver) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(APPROVERS + "/" + approver)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200))
                                                 .statusCode(lessThan(300)));
    }

    private void assertDecision(int approver, String decision) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(APPROVERS + "/" + approver)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Decision", equalTo(decision))
                                                 .body("DecidedAt", notNullValue()));
    }

    private void assertUndecided(int approver) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(APPROVERS + "/" + approver)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Decision", nullValue())
                                                 .body("DecidedAt", nullValue()));
    }

    private void assertState(int order, Matcher<?> state) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ORDERS + "/" + order)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("State", state),
                PROCESS_TIMEOUT_SECONDS);
    }

    private void complete(String task, String action, String user) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"action\":\"COMPLETE\",\"data\":{\"action\":\"" + action + "\"}}")
                                                 .when()
                                                 .post(TASKS + "/" + task)
                                                 .then()
                                                 .statusCode(200),
                user, passwordOf(user));
    }

    private String task(int order, String name, String type, String user) {
        return task(order, name, type, user, "id");
    }

    /**
     * One order's task of the given name in the user's Inbox, found by the business key of the trigger.
     */
    private String task(int order, String name, String type, String user, String property) {
        AtomicReference<String> task = new AtomicReference<>();
        restAssuredExecutor.execute(() -> {
            String value = given().when()
                                  .get(TASKS + "?type=" + type)
                                  .then()
                                  .statusCode(200)
                                  .extract()
                                  .path("find { it.processInstanceBusinessKey == '" + order + "' && it.name == '" + name + "' }."
                                          + property);
            assertNotNull(value, "no [" + name + "] task for order [" + order + "] in the Inbox of [" + user + "] yet");
            task.set(value);
        }, user, passwordOf(user), PROCESS_TIMEOUT_SECONDS);
        return task.get();
    }

    private static String passwordOf(String user) {
        return SECOND.equals(user) ? SECOND_PASSWORD : ADMIN;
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
