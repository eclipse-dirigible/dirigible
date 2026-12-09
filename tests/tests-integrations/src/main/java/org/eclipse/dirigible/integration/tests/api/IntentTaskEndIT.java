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
import static org.hamcrest.Matchers.not;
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
 * A user task the outside world can overtake (#9247): {@code endOn:} ends the waiting task when its
 * record is transitioned or saved in a matching state, or when a related record arrives, and the
 * flow continues on the path declared for that event. Generated, published and driven over HTTP, so
 * the listener that ends the task is the generated one, on the real topics. The status is the
 * flow's own (closeRequest writes it), so a direct edit of it is refused; a request is withdrawn
 * the way the model offers - a {@code transitions:} button, which publishes {@code -transitioned},
 * the channel an {@code onTransition} entry binds.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentTaskEndIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "overtaken";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String REQUESTS = API + "/purchaserequest/PurchaseRequestController";
    private static final String NOTES = API + "/purchaserequest/RequestNoteController";
    private static final String WITHDRAW =
            "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/WithdrawPurchaseRequestTransition/run";
    private static final String TASKS = "/services/inbox/tasks";
    private static final int SUBMITTED = 1;
    private static final int WITHDRAWN = 2;
    private static final int CLOSED = 3;
    private static final long TIMEOUT_SECONDS = 90;
    private static final long PROCESS_TIMEOUT_SECONDS = 60;

    private static final String INTENT_YAML = """
            name: overtaken
            description: task-end fixture - an approval the outside world can overtake

            entities:
              - name: RequestStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: PurchaseRequest
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string, length: 100 }
                relations:
                  - { name: Status, kind: manyToOne, to: RequestStatus, function: EntityStatus, init: SUBMITTED }

              - name: RequestNote
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: text, type: string, length: 200 }
                relations:
                  - { name: request, kind: manyToOne, to: PurchaseRequest, composition: true, required: true }

            processes:
              - name: RequestApproval
                trigger: { onCreate: PurchaseRequest }
                steps:
                  - name: review
                    kind: userTask
                    args:
                      assignee: approver
                      endOn:
                        - { onTransition: PurchaseRequest, when: "Status == WITHDRAWN", next: closeRequest }
                        - { onCreate: RequestNote, via: request, next: end }
                        - { onUpdate: PurchaseRequest, when: "subject == CANCELLED", next: end }
                      next: done
                  - { name: closeRequest, kind: serviceTask, args: { setRelationField: Status, value: CLOSED, next: done } }
                  - { name: done, kind: end }

            transitions:
              - { name: WithdrawPurchaseRequest, forEntity: PurchaseRequest, from: [1], setStatus: 2, label: Withdraw }

            permissions:
              - { role: Approver, description: Approver, can: [PurchaseRequest:read] }

            seeds:
              - name: request-statuses
                entity: RequestStatus
                rows:
                  - { id: 1, name: SUBMITTED }
                  - { id: 2, name: WITHDRAWN }
                  - { id: 3, name: CLOSED }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void an_overtaken_approval_leaves_the_inbox_and_its_flow_continues_on_the_declared_path() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        // A save that does not meet the condition leaves the task waiting.
        int withdrawn = create(REQUESTS, "{\"Subject\":\"Laptops\"}");
        awaitTaskFor(withdrawn);
        update(withdrawn, "Subject", "Laptops for the new team");
        awaitTaskFor(withdrawn);
        assertStatus(withdrawn, SUBMITTED);

        // The request is withdrawn: the task leaves the Inbox, and the flow runs closeRequest.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + withdrawn + "}")
                                                 .when()
                                                 .post(WITHDRAW)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(WITHDRAWN)),
                TIMEOUT_SECONDS);
        assertStatus(withdrawn, CLOSED);
        assertNoTaskFor(withdrawn);

        // A save that meets an onUpdate entry's condition ends the task; that entry's path is `end`.
        int cancelled = create(REQUESTS, "{\"Subject\":\"Desks\"}");
        awaitTaskFor(cancelled);
        update(cancelled, "Subject", "CANCELLED");
        assertNoTaskFor(cancelled);
        assertStatus(cancelled, SUBMITTED);

        // A note on another request ends its task through the via: back-reference, and that entry's
        // path is `end` - nothing else runs, so its status stays where it was.
        int noted = create(REQUESTS, "{\"Subject\":\"Chairs\"}");
        awaitTaskFor(noted);
        create(NOTES, "{\"Request\":" + noted + ",\"Text\":\"Bought by the facilities team\"}");
        assertNoTaskFor(noted);
        assertStatus(noted, SUBMITTED);
    }

    private void update(int request, String property, Object value) {
        AtomicReference<Map<String, Object>> current = new AtomicReference<>();
        restAssuredExecutor.execute(() -> current.set(given().when()
                                                             .get(REQUESTS + "/" + request)
                                                             .then()
                                                             .statusCode(200)
                                                             .extract()
                                                             .jsonPath()
                                                             .getMap("$")));
        Map<String, Object> changed = new java.util.LinkedHashMap<>(current.get());
        changed.put(property, value);
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(changed)
                                                 .when()
                                                 .put(REQUESTS + "/" + request)
                                                 .then()
                                                 .statusCode(200));
    }

    private void assertStatus(int request, int status) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(REQUESTS + "/" + request)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(status)),
                PROCESS_TIMEOUT_SECONDS);
    }

    /**
     * Waits until the request's review task is in the Inbox, found by the business key the trigger
     * stamped.
     */
    private void awaitTaskFor(int request) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(TASKS + "?type=groups")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("processInstanceBusinessKey", hasItem(String.valueOf(request))),
                PROCESS_TIMEOUT_SECONDS);
    }

    private void assertNoTaskFor(int request) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(TASKS + "?type=groups")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("processInstanceBusinessKey", not(hasItem(String.valueOf(request)))),
                PROCESS_TIMEOUT_SECONDS);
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
