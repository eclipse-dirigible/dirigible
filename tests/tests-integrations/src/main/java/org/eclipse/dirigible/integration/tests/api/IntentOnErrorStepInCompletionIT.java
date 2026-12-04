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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * A step that fails inside a task completion and routes its failure ({@code onError:}) takes back
 * only its own writes: the completion goes on, the error route writes, and the completion commits
 * (issue #8962).
 *
 * <p>
 * A task completion writes the application's records as ONE unit, so a refusal further on takes
 * back what the steps before it wrote. A step whose failure is ROUTED is not a refusal of the
 * completion: the process goes on to the error step. The failed step is the shape of
 * base-vacations' consume delegate and base-payroll's calculation, which both have an
 * {@code onError:} route. Its database error must not stay in the unit. On PostgreSQL it would
 * abort the transaction, so every later statement of the completion fails, and so does the
 * completion. On H2 the half the step wrote would be committed with the rest. Each step therefore
 * runs on a savepoint of the completion's unit.
 *
 * <p>
 * The fixture's {@code apply} step is synchronous because a {@code checks:} gate stands on the
 * status its success path writes. Its delegate first writes the record's reason, then writes a note
 * longer than the column, which the database refuses. Before it, the form's writer stores the
 * comment the reviewer typed - the completion's own write, which must survive the routed failure:
 * the database error used to leave the whole unit marked for rollback, so its commit silently took
 * the comment back too.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentOnErrorStepInCompletionIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "onerror";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String REQUESTS = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/request/RequestController";
    private static final String TASKS = "/services/inbox/tasks";
    private static final String STORED_NOTE = "kept";
    /** What the reviewer types into the form's editable comment - the completion's own write. */
    private static final String TYPED_COMMENT = "typed on the task form";
    private static final long TIMEOUT_SECONDS = 90;
    /** The task appears once the create event has started the instance. */
    private static final long PROCESS_TIMEOUT_SECONDS = 60;

    private static final String INTENT_YAML = """
            name: onerror
            description: onError fixture - a failed step inside a task completion takes back only its own writes

            entities:
              - name: RequestStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Request
                checks:
                  - { kind: requiredWhen, field: note, when: "Status == 2", status: 2, message: "An applied request needs a note" }
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: note,   type: string, length: 20 }
                  - { name: reason,  type: string, length: 200 }
                  - { name: comment, type: string, length: 200 }
                relations:
                  - { name: Status, kind: manyToOne, to: RequestStatus, function: EntityStatus, init: 1 }

            processes:
              - name: RequestApproval
                trigger: { onCreate: Request }
                steps:
                  - { name: review, kind: userTask, args: { assignee: approver, form: ReviewRequest } }
                  - name: apply
                    kind: serviceTask
                    args:
                      delegate: custom.RequestApplyDelegate
                      onError: failed
                      next: applied
                  - { name: applied, kind: serviceTask, args: { setRelationField: Status, value: 2, next: done } }
                  - { name: failed,  kind: serviceTask, args: { setRelationField: Status, value: 3, next: done } }
                  - { name: done,    kind: end }

            forms:
              - { name: ReviewRequest, forEntity: Request, fields: [note, comment], editable: [comment], actions: [apply] }

            permissions:
              - { role: Approver, description: Approver, can: [Request:read] }

            seeds:
              - name: request-statuses
                entity: RequestStatus
                rows:
                  - { id: 1, name: Draft }
                  - { id: 2, name: Applied }
                  - { id: 3, name: Failed }
            """;

    /**
     * The failing step: a partial write, then a statement the database refuses (a value longer than its
     * column). Neither the repository nor the entity checks the length of a targeted write, so the
     * refusal is the database's own.
     */
    private static final String APPLY_DELEGATE_JAVA = """
            package custom;

            import java.util.Map;

            import gen.onerror.data.request.RequestRepository;
            import org.flowable.engine.delegate.DelegateExecution;
            import org.flowable.engine.delegate.JavaDelegate;

            public class RequestApplyDelegate implements JavaDelegate {

                private final RequestRepository repository = new RequestRepository();

                @Override
                public void execute(DelegateExecution execution) {
                    Object id = ((Number) execution.getVariable("Id")).intValue();
                    repository.updateProperties(id, Map.of("Reason", "written by the step that failed"));
                    repository.updateProperties(id, Map.of("Note", "x".repeat(50)));
                }
            }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_failed_step_with_an_error_route_takes_back_only_its_own_writes() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int request = create("{\"Note\":\"" + STORED_NOTE + "\"}");
        String task = taskFor(request);

        // The failure is routed, so the completion is not refused: the task is done.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"action\":\"COMPLETE\",\"data\":{\"action\":\"apply\",\"Comment\":\""
                                                         + TYPED_COMMENT + "\"}}")
                                                 .when()
                                                 .post(TASKS + "/" + task)
                                                 .then()
                                                 .statusCode(200));

        // The error route wrote, the completion's own write is kept, and nothing the failed step wrote
        // is on the record.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(REQUESTS + "/" + request)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(3))
                                                 .body("Reason", nullValue())
                                                 .body("Note", equalTo(STORED_NOTE))
                                                 .body("Comment", equalTo(TYPED_COMMENT)),
                PROCESS_TIMEOUT_SECONDS);
    }

    /** The review task of one request's instance, found by the business key the trigger stamped. */
    private String taskFor(int request) {
        AtomicReference<String> task = new AtomicReference<>();
        restAssuredExecutor.execute(() -> task.set(given().when()
                                                          .get(TASKS + "?type=groups")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .path("find { it.processInstanceBusinessKey == '" + request + "' }.id")),
                PROCESS_TIMEOUT_SECONDS);
        return task.get();
    }

    private int create(String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(REQUESTS)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void generateProject() {
        writeProjectFile("app.intent", INTENT_YAML);
        writeProjectFile("custom/RequestApplyDelegate.java", APPLY_DELEGATE_JAVA);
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

    private void writeProjectFile(String fileName, String content) {
        String path = PROJECT_PATH + "/" + fileName;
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
