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
 * The checks of a create and of an update judge the fields a calculated ACTION derives, as the
 * write will store them (dirigible #8000).
 *
 * <p>
 * The controllers run the checks on {@code calculatedForCreate} / {@code calculatedForUpdate}, the
 * record the write would store. Those evaluated the neutral expressions only, while the
 * {@code calculatedActionOnCreate} / {@code calculatedActionOnUpdate} fields were derived later,
 * inside the repository's write. So a check over an action-derived field read the caller's value -
 * usually nothing: a supplier note whose supplier is read off its reference was never asked about a
 * duplicate supplier number, and a rule that depends on the supplier never fired, although the
 * stored row carried the supplier. A request that omits the derived field is now judged exactly as
 * one that sends it.
 *
 * <p>
 * And a value the request does send for such a field is still judged (dirigible #9079): where the
 * action derives the field whatever the caller sent, a check on it read the derived value alone, so
 * the value it exists to refuse - a customer that is not the project's, a rate out of its bounds -
 * was replaced without a word and the write answered 200.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentCalculatedActionChecksIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "calcact";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String NOTES = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/suppliernote/SupplierNoteController";
    private static final String REASON_REQUIRED = "A note from ACME must give its reason";
    private static final String DUPLICATE = "This supplier already sent a note with this number";
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/";
    private static final String CUSTOMERS = API + "customer/CustomerController";
    private static final String PROJECTS = API + "project/ProjectController";
    private static final String TIMESHEETS = API + "timesheet/TimesheetController";
    private static final String MY_TIMESHEETS = API + "timesheet/TimesheetMyController";
    private static final String PARTNER_VISITS = API + "visit/VisitPartnerController";
    private static final String CUSTOMER_OF_PROJECT = "The customer must be the customer of the project";
    private static final String RATE_BOUND = "The rate is at most 100";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: calcact
            description: a supplier note whose supplier is derived from its reference by a calculated action

            entities:
              - name: SupplierNote
                imports: |
                  import custom.NoteSupplierAction;
                checks:
                  - { kind: requiredWhen, field: reason, when: "supplier == 'ACME'", message: "%s" }
                  - { kind: duplicate, fields: [supplier, supplierNumber], message: "%s" }
                fields:
                  - { name: id,             type: integer, primaryKey: true, generated: true }
                  - { name: reference,      type: string, length: 40, required: true }
                  - { name: supplier,       type: string, length: 40,
                      calculatedActionOnCreate: NoteSupplierAction, calculatedActionOnUpdate: NoteSupplierAction }
                  - { name: supplierNumber, type: string, length: 40 }
                  - { name: reason,         type: string, length: 200 }

              - name: Employee
                identity: email
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, length: 100 }

              - name: Customer
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 40 }

              - name: Project
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 40 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }

              - name: Timesheet
                imports: |
                  import custom.TimesheetCustomerAction;
                  import custom.TimesheetRateAction;
                checks:
                  - { kind: agree, relations: [Project, Customer], onProperty: Customer, message: "%s" }
                  - { kind: compare, field: rate, op: le, value: 100, message: "%s" }
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: rate, type: decimal, precision: 18, scale: 2,
                      calculatedActionOnCreate: TimesheetRateAction, calculatedActionOnUpdate: TimesheetRateAction }
                relations:
                  - { name: Project,  kind: manyToOne, to: Project, required: true }
                  - { name: Customer, kind: manyToOne, to: Customer,
                      calculatedActionOnCreate: TimesheetCustomerAction, calculatedActionOnUpdate: TimesheetCustomerAction }
                  - { name: Employee, kind: manyToOne, to: Employee, personal: true }

              - name: Visit
                imports: |
                  import custom.VisitCustomerAction;
                checks:
                  - { kind: agree, relations: [Project, Customer], onProperty: Customer, message: "%s" }
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Project,  kind: manyToOne, to: Project, required: true }
                  - { name: Customer, kind: manyToOne, to: Customer,
                      calculatedActionOnCreate: VisitCustomerAction, calculatedActionOnUpdate: VisitCustomerAction }
                  - { name: Employee, kind: manyToOne, to: Employee, required: true, partner: true }

            seeds:
              - name: employees
                entity: Employee
                rows:
                  - { id: 1, email: admin }
            """.formatted(REASON_REQUIRED, DUPLICATE, CUSTOMER_OF_PROJECT, RATE_BOUND, CUSTOMER_OF_PROJECT);

    /** The supplier is the reference's prefix, unless the caller named one. */
    private static final String ACTION_JAVA = """
            package custom;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.db.CalculatedField;

            import gen.calcact.data.suppliernote.SupplierNoteEntity;

            @Component
            public class NoteSupplierAction implements CalculatedField<SupplierNoteEntity, String> {

                @Override
                public String calculate(SupplierNoteEntity note) {
                    if (note.Supplier != null || note.Reference == null) {
                        return note.Supplier;
                    }
                    int slash = note.Reference.indexOf('/');
                    return slash < 0 ? note.Reference : note.Reference.substring(0, slash);
                }
            }
            """;

    /** The customer is the project's, whatever the caller sent. */
    private static final String CUSTOMER_ACTION_JAVA = """
            package custom;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.db.CalculatedField;

            import gen.calcact.data.project.ProjectEntity;
            import gen.calcact.data.project.ProjectRepository;
            import gen.calcact.data.timesheet.TimesheetEntity;

            @Component
            public class TimesheetCustomerAction implements CalculatedField<TimesheetEntity, Integer> {

                @Override
                public Integer calculate(TimesheetEntity timesheet) {
                    ProjectEntity project = timesheet.Project == null ? null : new ProjectRepository().findById(timesheet.Project);
                    return project == null ? null : project.Customer;
                }
            }
            """;

    /** The same derivation, for the entity the partner surface writes. */
    private static final String VISIT_ACTION_JAVA = CUSTOMER_ACTION_JAVA.replace("Timesheet", "Visit")
                                                                        .replace("timesheet", "visit");

    /** The rate is the standard one, whatever the caller sent. */
    private static final String RATE_ACTION_JAVA = """
            package custom;

            import java.math.BigDecimal;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.db.CalculatedField;

            import gen.calcact.data.timesheet.TimesheetEntity;

            @Component
            public class TimesheetRateAction implements CalculatedField<TimesheetEntity, BigDecimal> {

                @Override
                public BigDecimal calculate(TimesheetEntity timesheet) {
                    return new BigDecimal("20.00");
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
    void checks_judge_the_fields_a_calculated_action_derives() {
        deployProject();

        // A rule over the derived supplier: a create that omits it is refused exactly as one that sends it.
        assertCreateRefused("{\"Reference\":\"ACME/1\",\"SupplierNumber\":\"A-1\"}");
        assertCreateRefused("{\"Reference\":\"ACME/1\",\"Supplier\":\"ACME\",\"SupplierNumber\":\"A-1\"}");

        // A duplicate over the derived supplier: the second note of the same supplier and number is asked
        // about, though neither request names the supplier.
        int first = create("{\"Reference\":\"BETA/1\",\"SupplierNumber\":\"B-1\"}");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(NOTES + "/" + first)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Supplier", equalTo("BETA")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Reference\":\"BETA/2\",\"SupplierNumber\":\"B-1\"}")
                                                 .when()
                                                 .post(NOTES)
                                                 .then()
                                                 .statusCode(428)
                                                 .body(containsString(DUPLICATE)),
                TIMEOUT_SECONDS);

        // The update path: the update-time action derives the supplier the rule then reads.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + first + ",\"Reference\":\"ACME/9\",\"SupplierNumber\":\"B-1\"}")
                                                 .when()
                                                 .put(NOTES + "/" + first)
                                                 .then()
                                                 .statusCode(400)
                                                 .body(containsString(REASON_REQUIRED)),
                TIMEOUT_SECONDS);

        // ...and a note that satisfies the rule is stored as before.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Reference\":\"ACME/2\",\"SupplierNumber\":\"A-2\",\"Reason\":\"returned goods\"}")
                                                 .when()
                                                 .post(NOTES)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Supplier", equalTo("ACME")),
                TIMEOUT_SECONDS);
    }

    @Test
    void a_value_sent_for_an_action_derived_field_is_still_judged() {
        deployProject();
        int customerA = create(CUSTOMERS, "{\"Name\":\"A\"}");
        int customerB = create(CUSTOMERS, "{\"Name\":\"B\"}");
        int projectA = create(PROJECTS, "{\"Name\":\"A\",\"Customer\":" + customerA + "}");
        int projectB = create(PROJECTS, "{\"Name\":\"B\",\"Customer\":" + customerB + "}");

        // The issue's case: a customer that is not the project's is refused, not replaced by the derived
        // one.
        assertRefused("POST", TIMESHEETS, "{\"Project\":" + projectA + ",\"Customer\":" + customerB + "}", CUSTOMER_OF_PROJECT);
        // A bound on a derived rate: the rate sent is out of it, the derived one is not.
        assertRefused("POST", TIMESHEETS, "{\"Project\":" + projectA + ",\"Rate\":150}", RATE_BOUND);

        // A request that leaves both to the actions, or sends what they derive, is stored as derived.
        int timesheet = create(TIMESHEETS, "{\"Project\":" + projectA + "}");
        assertStored(timesheet, projectA, customerA);
        create(TIMESHEETS, "{\"Project\":" + projectA + ",\"Customer\":" + customerA + ",\"Rate\":20}");

        // The update: a form sends the whole row back, so moving the timesheet to project B while the
        // payload still carries the stored customer and rate re-derives them, as #8000 has it...
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + timesheet + ",\"Project\":" + projectB + ",\"Customer\":" + customerA
                                                         + ",\"Rate\":20.00}")
                                                 .when()
                                                 .put(TIMESHEETS + "/" + timesheet)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
        assertStored(timesheet, projectB, customerB);
        // ...while a customer or a rate the request changed itself is judged, and the row is left as it
        // was.
        assertRefused("PUT", TIMESHEETS + "/" + timesheet,
                "{\"Id\":" + timesheet + ",\"Project\":" + projectB + ",\"Customer\":" + customerA + ",\"Rate\":20.00}",
                CUSTOMER_OF_PROJECT);
        assertRefused("PUT", TIMESHEETS + "/" + timesheet,
                "{\"Id\":" + timesheet + ",\"Project\":" + projectB + ",\"Customer\":" + customerB + ",\"Rate\":150}", RATE_BOUND);
        assertStored(timesheet, projectB, customerB);

        // The personal and the partner surface judge it the same way, on a create and on an update.
        String wrongCustomer = "{\"Project\":" + projectA + ",\"Customer\":" + customerB + "}";
        assertRefused("POST", MY_TIMESHEETS, wrongCustomer, CUSTOMER_OF_PROJECT);
        assertRefused("POST", PARTNER_VISITS, wrongCustomer, CUSTOMER_OF_PROJECT);
        int mine = create(MY_TIMESHEETS, "{\"Project\":" + projectA + "}");
        int visit = create(PARTNER_VISITS, "{\"Project\":" + projectA + "}");
        assertRefused("PUT", MY_TIMESHEETS + "/" + mine,
                "{\"Id\":" + mine + ",\"Project\":" + projectA + ",\"Customer\":" + customerB + "}", CUSTOMER_OF_PROJECT);
        assertRefused("PUT", PARTNER_VISITS + "/" + visit,
                "{\"Id\":" + visit + ",\"Project\":" + projectA + ",\"Customer\":" + customerB + "}", CUSTOMER_OF_PROJECT);
    }

    private void assertRefused(String method, String path, String body, String message) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .request(method, path)
                                                 .then()
                                                 .statusCode(400)
                                                 .body(containsString(message)),
                TIMEOUT_SECONDS);
    }

    private void assertStored(int timesheet, int project, int customer) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(TIMESHEETS + "/" + timesheet)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Project", equalTo(project))
                                                 .body("Customer", equalTo(customer))
                                                 .body("Rate", equalTo(20.0f)),
                TIMEOUT_SECONDS);
    }

    private void deployProject() {
        generateProject();
        writeProjectFile("custom/NoteSupplierAction.java", ACTION_JAVA);
        writeProjectFile("custom/TimesheetCustomerAction.java", CUSTOMER_ACTION_JAVA);
        writeProjectFile("custom/TimesheetRateAction.java", RATE_ACTION_JAVA);
        writeProjectFile("custom/VisitCustomerAction.java", VISIT_ACTION_JAVA);
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private void assertCreateRefused(String body) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .post(NOTES)
                                                 .then()
                                                 .statusCode(400)
                                                 .body(containsString(REASON_REQUIRED)),
                TIMEOUT_SECONDS);
    }

    private int create(String body) {
        return create(NOTES, body);
    }

    private int create(String path, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(path)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void generateProject() {
        writeProjectFile("app.intent", INTENT_YAML);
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
