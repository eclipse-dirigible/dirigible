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
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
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
 * {@code separateFrom: personal} keeps a record's owner off its own approval when the process has
 * no submit task - the record is submitted by being created - and the approval reaches the owner
 * through a group they belong to (dirigible #8560). The owner is who the record is FOR: a request a
 * clerk files on the employee's behalf keeps that employee off as well.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentSeparateFromPersonalIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "leaveowner";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String EMPLOYEES = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/employee/EmployeeController";
    private static final String LEAVES = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/leaverequest/LeaveRequestController";
    private static final String MY_LEAVES = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/leaverequest/LeaveRequestMyController";
    private static final String TASKS = "/services/inbox/tasks";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String PASSWORD = "separate-from-personal-it-password";
    /** A manager filing their own leave: in the approving group, and the record's owner. */
    private static final String OWNER = "leave-owner";
    /** Another member of the approving group. */
    private static final String APPROVER = "leave-approver";
    /**
     * A manager whose address the clerk types in capitals: the identity is stored lower-cased, so it is
     * the same person as the login, and the separation and the personal assignment apply to them.
     */
    private static final String CASED_OWNER = "leave-cased-owner";
    /** Files requests on the employees' behalf, approves none. */
    private static final String CLERK = "leave-clerk";
    /**
     * A manager working in Bulgarian, filing their own leave - a user of their own, as the users of the
     * other test stay in the tenant.
     */
    private static final String BG_OWNER = "leave-bg-owner";
    /** The clerk who registers that manager as an employee. */
    private static final String BG_CLERK = "leave-bg-clerk";

    private static final String INTENT_YAML = """
            name: leaveowner
            description: a leave request is submitted by being created and approved by a manager who is not its owner

            entities:
              - name: Employee
                identity: email
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, required: true, unique: true, length: 100 }
              - name: LeaveRequest
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: days, type: integer }
                relations:
                  - { name: Employee, kind: manyToOne, to: Employee, required: true, personal: true }

            processes:
              - name: LeaveApproval
                trigger: { onCreate: LeaveRequest }
                steps:
                  - { name: approve, kind: userTask, args: { assignee: manager, form: ApproveLeave, separateFrom: personal } }
                  - { name: decide, kind: decision, args: { if: "action == 'approve'", then: acknowledge, else: done } }
                  - { name: acknowledge, kind: userTask, args: { assignee: personal, next: done } }
                  - { name: done, kind: end }

            forms:
              - { name: ApproveLeave, forEntity: LeaveRequest, fields: [days], actions: [approve, reject] }

            permissions:
              - { role: Clerk,    can: [Employee:write, LeaveRequest:write] }
              - { role: Manager,  can: [LeaveRequest:write] }
            """;

    /**
     * What a developer adds to translate the module into Bulgarian: the request's label in the model's
     * catalog and the approval form's button captions in the form's - the keys the generated en-US
     * catalogs carry, which the separation refusal names (dirigible #8734).
     */
    private static final String BG_CATALOG = """
            {
              "leaveowner-model": { "t": { "LEAVEOWNER_LEAVE_REQUEST": "Заявление за отпуск" } },
              "ApproveLeave-form": { "t": { "Approve": "Одобри", "Reject": "Откажи" } }
            }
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
    void the_records_owner_may_neither_claim_nor_complete_its_approval_whoever_filed_it_in_whatever_letter_case() {
        generateAndPublish();
        securityUtil.createUserInDefaultTenant(OWNER, PASSWORD, "Manager");
        securityUtil.createUserInDefaultTenant(APPROVER, PASSWORD, "Manager");
        securityUtil.createUserInDefaultTenant(CLERK, PASSWORD, "Clerk");

        int employee = createEmployee(OWNER);

        // Filed by the owner: no submit task records them, the owner relation does.
        int own = createLeave(OWNER, employee);
        assertOwnerKeptOffAndAnotherManagerApproves(taskFor(own));

        // Filed by a clerk on the owner's behalf: still the owner's request.
        int onBehalf = createLeave(CLERK, employee);
        assertOwnerKeptOffAndAnotherManagerApproves(taskFor(onBehalf));

        // The clerk types the owner's address in capitals: the identity is stored trimmed and
        // lower-cased, the form the login is compared in.
        securityUtil.createUserInDefaultTenant(CASED_OWNER, PASSWORD, "Manager");
        AtomicReference<String> stored = new AtomicReference<>();
        int casedEmployee = create(CLERK, EMPLOYEES, "{\"Email\":\" " + CASED_OWNER.toUpperCase(Locale.ROOT) + " \"}", stored);
        assertEquals(CASED_OWNER, stored.get());

        // So the same address typed in another case is the same key and is refused: the login cannot
        // end up mapped to two employees.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Email\":\"" + CASED_OWNER + "\"}")
                                                 .when()
                                                 .post(EMPLOYEES)
                                                 .then()
                                                 .statusCode(409),
                "localhost", CLERK, PASSWORD);

        int casedRequest = createLeave(CLERK, casedEmployee);

        // The login maps to its records: the owner's personal list shows the request...
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(MY_LEAVES)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Id", hasItem(casedRequest)),
                "localhost", CASED_OWNER, PASSWORD);

        // ...the owner is kept off its approval...
        assertOwnerKeptOffAndAnotherManagerApproves(taskFor(casedRequest), CASED_OWNER);

        // ...and the task assigned to the owner personally reaches their Inbox and is theirs to complete.
        String acknowledge = acknowledgeFor(casedRequest);
        restAssuredExecutor.execute(() -> act(acknowledge, "{\"action\":\"COMPLETE\"}").then()
                                                                                       .statusCode(200),
                "localhost", CASED_OWNER, PASSWORD);
    }

    /**
     * A refusal names what the owner tried and the document, in the owner's language, as a 409 every
     * client quotes (dirigible #8734): the user has the role, the rule keeps them off this record.
     */
    @Test
    void the_refusal_names_what_the_owner_tried_and_the_document_in_the_owners_language() {
        generate();
        // The keys the task names are the ones the generated en-US catalogs carry.
        assertTrue(catalog("en-US/leaveowner.model.json").contains("\"LEAVEOWNER_LEAVE_REQUEST\": \"Leave Request\""),
                catalog("en-US/leaveowner.model.json"));
        assertTrue(catalog("en-US/ApproveLeave.form.json").contains("\"Reject\": \"Reject\""), catalog("en-US/ApproveLeave.form.json"));
        write(PROJECT_PATH + "/i18n/bg-BG/leaveowner-bg.json", BG_CATALOG);
        publish();
        securityUtil.createUserInDefaultTenant(BG_OWNER, PASSWORD, "Manager");
        securityUtil.createUserInDefaultTenant(BG_CLERK, PASSWORD, "Clerk");
        String approve = taskFor(createLeave(BG_OWNER, create(BG_CLERK, EMPLOYEES, "{\"Email\":\"" + BG_OWNER + "\"}")));

        assertRefusedInBulgarian(approve, "{\"action\":\"CLAIM\"}", "application-core:refusals.bpm.separation.claim",
                "Не можете да поемете тази задача: записът „Заявление за отпуск“, за който се отнася, е ваш.");
        assertRefusedInBulgarian(approve, completion(), "application-core:refusals.bpm.separation.action",
                "Не можете да изберете „Одобри“ за ваш собствен запис „Заявление за отпуск“.");
        assertRefusedInBulgarian(approve, "{\"action\":\"COMPLETE\",\"data\":{\"action\":\"reject\"}}",
                "application-core:refusals.bpm.separation.action",
                "Не можете да изберете „Откажи“ за ваш собствен запис „Заявление за отпуск“.");
    }

    private void assertRefusedInBulgarian(String task, String body, String key, String message) {
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "bg-BG")
                                                 .contentType("application/json")
                                                 .body(body)
                                                 .post(TASKS + "/" + task)
                                                 .then()
                                                 .statusCode(409)
                                                 .body("messageKey", equalTo(key))
                                                 .body("message", equalTo(message)),
                "localhost", BG_OWNER, PASSWORD);
    }

    private String catalog(String path) {
        return new String(repository.getResource(PROJECT_PATH + "/i18n/" + path)
                                    .getContent(),
                StandardCharsets.UTF_8);
    }

    /** The owner's open Acknowledge task of this request's instance, as their own Inbox lists it. */
    private String acknowledgeFor(int leave) {
        String match = "find { it.processInstanceBusinessKey == '" + leave + "' && it.name == 'Acknowledge' }";
        AtomicReference<String> task = new AtomicReference<>();
        restAssuredExecutor.execute(() -> task.set(given().when()
                                                          .get(TASKS + "?type=assignee")
                                                          .then()
                                                          .statusCode(200)
                                                          .body(match, notNullValue())
                                                          .extract()
                                                          .path(match + ".id")),
                CASED_OWNER, PASSWORD, TIMEOUT_SECONDS);
        return task.get();
    }

    private void assertOwnerKeptOffAndAnotherManagerApproves(String approve) {
        assertOwnerKeptOffAndAnotherManagerApproves(approve, OWNER);
    }

    private void assertOwnerKeptOffAndAnotherManagerApproves(String approve, String owner) {
        // Each refusal is attempted ONCE: a retried 200 would have claimed or completed the task.
        restAssuredExecutor.execute(() -> act(approve, "{\"action\":\"CLAIM\"}").then()
                                                                                .statusCode(409)
                                                                                .body("message", equalTo(
                                                                                        "You cannot take this task: it is about your own leave request.")),
                "localhost", owner, PASSWORD);
        restAssuredExecutor.execute(() -> act(approve, completion()).then()
                                                                    .statusCode(409)
                                                                    .body("message", equalTo("You cannot approve your own leave request.")),
                "localhost", owner, PASSWORD);
        restAssuredExecutor.execute(() -> act(approve, completion()).then()
                                                                    .statusCode(200),
                "localhost", APPROVER, PASSWORD);
    }

    private int createEmployee(String email) {
        return create(CLERK, EMPLOYEES, "{\"Email\":\"" + email + "\"}");
    }

    private int createLeave(String user, int employee) {
        return create(user, LEAVES, "{\"Days\":3,\"Employee\":" + employee + "}");
    }

    private int create(String user, String url, String body) {
        return create(user, url, body, new AtomicReference<>());
    }

    private int create(String user, String url, String body, AtomicReference<String> storedEmail) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> {
            Response created = given().contentType("application/json")
                                      .body(body)
                                      .when()
                                      .post(url);
            created.then()
                   .statusCode(200);
            id.set(created.path("Id"));
            storedEmail.set(created.path("Email"));
        }, user, PASSWORD, TIMEOUT_SECONDS);
        return id.get();
    }

    /** The open approval of this request's instance, as the administrator's Inbox lists it. */
    private String taskFor(int leave) {
        String match = "find { it.processInstanceBusinessKey == '" + leave + "' && it.name == 'Approve' }";
        AtomicReference<String> task = new AtomicReference<>();
        restAssuredExecutor.execute(() -> task.set(given().when()
                                                          .get(TASKS + "?type=groups")
                                                          .then()
                                                          .statusCode(200)
                                                          .body(match, notNullValue())
                                                          .extract()
                                                          .path(match + ".id")),
                TIMEOUT_SECONDS);
        return task.get();
    }

    private static String completion() {
        return "{\"action\":\"COMPLETE\",\"data\":{\"action\":\"approve\"}}";
    }

    private static Response act(String task, String body) {
        return given().contentType("application/json")
                      .body(body)
                      .post(TASKS + "/" + task);
    }

    private void generateAndPublish() {
        generate();
        publish();
    }

    private void generate() {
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
    }

    private void publish() {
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
