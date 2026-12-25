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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.path.json.JsonPath;

/**
 * A printout over records of another model shows its caller what that model's own controllers
 * would: nothing its owner withholds from them, however far from the document the record is, and no
 * label taken from a field the owner restricts.
 *
 * <p>
 * The document's own model restricts nothing, and neither does the record it relates to: the
 * restricted field is on a record the OWNER's entity references, which the feeder reaches at
 * runtime, one hop past the relation it names. The second relation's target has a restricted field
 * as its first text, which is therefore not what the printout labels it by.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentPrintCrossModelRestrictedIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String OWNER = "printgate-owner";
    private static final String CONSUMER = "printgate-consumer";
    private static final String OWNER_API = "/services/java/" + OWNER + "/gen/parties/api";
    private static final String CONSUMER_API = "/services/java/" + CONSUMER + "/gen/billing/api";
    private static final String PRINT = "/services/java/" + CONSUMER + "/gen/events/billing/BillPrintFeeder/";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String PASSWORD = "print-gate-it-password";
    /** Writes bills, without the role the bank's SWIFT code is visible to. */
    private static final String CLERK = "print-gate-it-clerk";
    /** Writes the other model's records and sees every value of them; reads bills too. */
    private static final String FINANCE = "print-gate-it-finance";

    private static final String OWNER_INTENT = """
            name: parties
            description: the owner of the records a document of another model prints

            entities:
              - name: Bank
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: name,  type: string, length: 100 }
                  - { name: swift, type: string, length: 20, visibleTo: [PrintGateFinance] }
              - name: Customer
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
                relations:
                  - { name: Bank, kind: manyToOne, to: Bank }
              - name: Contact
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: phone, type: string, length: 40, sensitive: true }
                  - { name: city,  type: string, length: 100 }

            permissions:
              - { role: PrintGateFinance, can: [Bank:write, Customer:write, Contact:write] }
            """;

    private static final String CONSUMER_INTENT = """
            name: billing
            description: a document whose printout reads the records of another model

            uses:
              - { model: parties, project: printgate-owner }

            entities:
              - name: Bill
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string,  required: true, length: 100 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer, model: parties }
                  - { name: Contact,  kind: manyToOne, to: Contact,  model: parties }
              - name: BillItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }

            permissions:
              - { role: PrintGateClerk, can: [Bill:write] }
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
    void a_printout_withholds_what_another_models_records_withhold_from_the_caller() {
        writeIntent(OWNER, OWNER_INTENT);
        generateProject(OWNER);
        writeIntent(CONSUMER, CONSUMER_INTENT);
        generateProject(CONSUMER);
        publishProject(OWNER);
        publishProject(CONSUMER);
        synchronizationProcessor.forceProcessSynchronizers();
        // the authored roles exist once the published .roles are synchronized
        securityUtil.ensureUserInDefaultTenant(CLERK, PASSWORD, "PrintGateClerk");
        securityUtil.ensureUserInDefaultTenant(FINANCE, PASSWORD, "PrintGateFinance");
        // the holder of the bank's role also reads bills, so the same printout can be asked for by both
        securityUtil.assignRoleToUser(FINANCE, DirigibleTestTenant.createDefaultTenant()
                                                                  .getId(),
                "PrintGateClerk");

        int bank =
                send(FINANCE, "POST", OWNER_API + "/bank/BankController", "{\"Name\":\"First Bank\",\"Swift\":\"FBNKBGSF\"}").getInt("Id");
        int customer =
                send(FINANCE, "POST", OWNER_API + "/customer/CustomerController", "{\"Name\":\"Acme\",\"Bank\":" + bank + "}").getInt("Id");
        int contact = send(FINANCE, "POST", OWNER_API + "/contact/ContactController",
                "{\"Phone\":\"+359 2 555 0101\",\"City\":\"Varna\"}").getInt("Id");
        int bill = send(CLERK, "POST", CONSUMER_API + "/bill/BillController",
                "{\"Number\":\"B-1\",\"Customer\":" + customer + ",\"Contact\":" + contact + "}").getInt("Id");

        // The holder of the role is printed the whole record the customer's reference leads to.
        JsonPath whole = send(FINANCE, "GET", PRINT + bill, null);
        assertEquals("FBNKBGSF", whole.getString("document.Customer.Bank.Swift"), "payload: " + whole.prettify());
        assertEquals("Varna", whole.getString("document.Contact.__label"), "payload: " + whole.prettify());

        // The clerk reads the bill, so the printout is theirs to ask for - without the SWIFT code, which
        // the bank's own controller would not answer them either. The bill's model names the customer
        // only: the bank is reached at runtime, through the reference the customer's entity declares.
        JsonPath print = send(CLERK, "GET", PRINT + bill, null);
        assertEquals("B-1", print.getString("document.Number"));
        assertEquals("Acme", print.getString("document.Customer.Name"));
        assertEquals("First Bank", print.getString("document.Customer.Bank.Name"));
        assertNull(print.get("document.Customer.Bank.Swift"), "payload: " + print.prettify());

        // A contact has no name: it is labelled by its first text the owner does not restrict.
        assertEquals("Varna", print.getString("document.Contact.__label"), "payload: " + print.prettify());
    }

    private JsonPath send(String user, String method, String path, String body) {
        AtomicReference<String> answer = new AtomicReference<>();
        restAssuredExecutor.execute(() -> {
            var request = given().contentType("application/json");
            if (body != null) {
                request = request.body(body);
            }
            answer.set(request.when()
                              .request(method, path)
                              .then()
                              .statusCode(200)
                              .extract()
                              .asString());
        }, user, PASSWORD, TIMEOUT_SECONDS);
        return JsonPath.from(answer.get());
    }

    private void generateProject(String project) {
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + project + "&path=app.intent")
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

    private void publishProject(String project) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + project + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private void writeIntent(String project, String yaml) {
        String path = projectPath(project) + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(yaml.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, yaml.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String projectPath(String project) {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + project;
    }

    @AfterEach
    void cleanup() {
        for (String project : List.of(CONSUMER, OWNER)) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .delete("/services/ide/publisher/" + WORKSPACE + "/" + project)
                                                     .then()
                                                     .statusCode(greaterThanOrEqualTo(200)));
            if (repository.hasCollection(projectPath(project))) {
                repository.removeCollection(projectPath(project));
            }
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
