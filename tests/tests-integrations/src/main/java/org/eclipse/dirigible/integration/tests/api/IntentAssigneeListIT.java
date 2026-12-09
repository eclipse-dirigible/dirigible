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
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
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
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.response.Response;

/**
 * A user task's {@code assignee} - and a walk's {@code fallback} - may name several roles, each a
 * candidate group of the task (dirigible #9250): a person holding either role finds the task in
 * their Inbox and decides it, and a person holding neither does not see it.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentAssigneeListIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "reviewlist";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String EMPLOYEES = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/employee/EmployeeController";
    private static final String EXPENSES = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/expense/ExpenseController";
    private static final String TASKS = "/services/inbox/tasks";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String PASSWORD = "assignee-list-it-password";
    /** Holds the narrow role only. */
    private static final String APPROVER = "list-approver";
    /** Holds the module's administrator role only. */
    private static final String MODULE_ADMIN = "list-module-admin";
    /** Files the requests, decides none. */
    private static final String CLERK = "list-clerk";

    private static final String INTENT_YAML = """
            name: reviewlist
            description: a request an approver or an administrator of the module decides

            entities:
              - name: Employee
                identity: email
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, required: true, unique: true, length: 100 }
                relations:
                  - { name: manager, kind: manyToOne, to: Employee }
              - name: Expense
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: days, type: integer }
                relations:
                  - { name: employee, kind: manyToOne, to: Employee, required: true }

            processes:
              - name: RequestReview
                trigger: { onCreate: Expense }
                steps:
                  - { name: review, kind: userTask, args: { assignee: [approver, moduleAdmin] } }
                  - name: confirm
                    kind: userTask
                    args:
                      assignee: { path: employee.manager, fallback: [approver, moduleAdmin] }
                      next: done
                  - { name: done, kind: end }

            permissions:
              - { role: Clerk,       can: [Employee:write, Expense:write] }
              - { role: Approver,    can: [Expense:read] }
              - { role: ModuleAdmin, can: [Expense:write] }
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
    void either_role_of_the_list_decides_the_task_and_neither_role_does_not_see_it() {
        generateAndPublish();
        securityUtil.createUserInDefaultTenant(APPROVER, PASSWORD, "Approver");
        securityUtil.createUserInDefaultTenant(MODULE_ADMIN, PASSWORD, "ModuleAdmin");
        securityUtil.createUserInDefaultTenant(CLERK, PASSWORD, "Clerk");

        // An employee with no manager: the confirm task's walk resolves to nobody.
        int employee = create(EMPLOYEES, "{\"Email\":\"list-employee@example.com\"}");
        int request = create(EXPENSES, "{\"Days\":3,\"Employee\":" + employee + "}");

        // The role-list task reaches both roles' Inboxes and not the clerk's.
        String review = groupTask(APPROVER, request, "Review");
        assertEquals(review, groupTask(MODULE_ADMIN, request, "Review"));
        assertNotListed(CLERK, request, "Review");
        complete(review, MODULE_ADMIN);

        // The walk found no manager, so every group of the fallback list may take the task.
        String confirm = groupTask(MODULE_ADMIN, request, "Confirm");
        assertEquals(confirm, groupTask(APPROVER, request, "Confirm"));
        assertNotListed(CLERK, request, "Confirm");
        complete(confirm, APPROVER);
    }

    /** The open task of this request's instance, as the user's group Inbox lists it. */
    private String groupTask(String user, int request, String name) {
        String match = match(request, name);
        AtomicReference<String> task = new AtomicReference<>();
        restAssuredExecutor.execute(() -> task.set(given().when()
                                                          .get(TASKS + "?type=groups")
                                                          .then()
                                                          .statusCode(200)
                                                          .body(match, notNullValue())
                                                          .extract()
                                                          .path(match + ".id")),
                user, PASSWORD, TIMEOUT_SECONDS);
        return task.get();
    }

    private void assertNotListed(String user, int request, String name) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(TASKS + "?type=groups")
                                                 .then()
                                                 .statusCode(200)
                                                 .body(match(request, name), nullValue()),
                "localhost", user, PASSWORD);
    }

    private static String match(int request, String name) {
        return "find { it.processInstanceBusinessKey == '" + request + "' && it.name == '" + name + "' }";
    }

    private void complete(String task, String user) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"action\":\"COMPLETE\"}")
                                                 .post(TASKS + "/" + task)
                                                 .then()
                                                 .statusCode(200),
                "localhost", user, PASSWORD);
    }

    private int create(String url, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> {
            Response created = given().contentType("application/json")
                                      .body(body)
                                      .when()
                                      .post(url);
            created.then()
                   .statusCode(200);
            id.set(created.path("Id"));
        }, CLERK, PASSWORD, TIMEOUT_SECONDS);
        return id.get();
    }

    private void generateAndPublish() {
        write(PROJECT_PATH + "/app.intent", INTENT_YAML);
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

    private void write(String path, String content) {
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
