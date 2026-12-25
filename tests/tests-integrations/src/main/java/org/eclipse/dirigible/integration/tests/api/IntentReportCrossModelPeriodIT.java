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
import static org.hamcrest.Matchers.both;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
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
 * A report whose {@code period:} windows on a date of ANOTHER model (dirigible #9076): the
 * allocations of a payment are read for the period the payment was dated in, and the payment is
 * owned by the model the allocation's model {@code uses:}.
 *
 * <p>
 * The window's two parameters used to be typed as text, because the type of a field reached through
 * a cross-model relation defaulted to text: the date column was compared with a text value, the
 * default preset's relative moment was never resolved, and every read of the report answered 500.
 * Here the report is generated against the owner's {@code .model}, published, and READ - with its
 * default window, with an explicit one, counted and searched - on the database the suite runs on. A
 * period over a column that is no date, and one over a property the owner does not declare, are
 * refused at generation by name.
 *
 * <p>
 * The same report with a forward default (dirigible #9479) - {@code next30Days} - reads the
 * payments dated ahead of today, and only the ones inside the window: what a dashboard tile over
 * booked leave or planned deliveries reads without a parameter.
 */
// One Dirigible boot for the whole class: each method cleans up after itself.
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentReportCrossModelPeriodIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String OWNER = "xrppayments";
    private static final String CONSUMER = "xrpsales";
    private static final String PAYMENTS = api(OWNER) + "/customerpayment/CustomerPaymentController";
    private static final String ALLOCATIONS = api(CONSUMER) + "/allocation/AllocationController";
    private static final String REPORT = "/services/java/" + CONSUMER + "/gen/paymentallocations/api/reports/PaymentAllocationsController";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String OWNER_INTENT = """
            name: xrppayments
            description: cross-model report period fixture - owns the payment and its date

            entities:
              - name: CustomerPayment
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: reference, type: string, required: true, length: 40 }
                  - { name: date,      type: date }
                  - { name: amount,    type: decimal, precision: 18, scale: 2 }
            """;

    private static String consumerIntent(String periodTarget) {
        return consumerIntent(periodTarget, "last30Days");
    }

    private static String consumerIntent(String periodTarget, String defaultPreset) {
        return """
                name: xrpsales
                description: cross-model report period fixture - allocations read for the payment's period

                uses:
                  - { model: xrppayments }

                entities:
                  - name: Allocation
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: CustomerPayment, kind: manyToOne, to: CustomerPayment, model: xrppayments, required: true }

                reports:
                  - name: PaymentAllocations
                    source: Allocation
                    dimensions: [CustomerPayment.reference]
                    measures: ["sum(amount)"]
                    period:
                      target: %s
                      default: %s
                      presets: [last30Days, next30Days, currentMonth, previousMonth, lastQuarter, yearToDate]
                """.formatted(periodTarget, defaultPreset);
    }

    @Autowired
    private IRepository repository;
    @Autowired
    private RestAssuredExecutor restAssuredExecutor;
    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void the_report_reads_for_the_period_of_another_models_date() {
        generateProject(OWNER, OWNER_INTENT);
        generateProject(CONSUMER, consumerIntent("CustomerPayment.date"));

        String report = contentOf(CONSUMER, "PaymentAllocations.report");
        assertFalse(report.contains("CHARACTER VARYING\", \"initial\"") || report.contains("\"CUSTOMER_PAYMENT_DATE\\\", '')"),
                "the window must not compare the payment's date as text: " + report);
        assertTrue(report.contains("\"name\": \"fromDate\"") && report.contains("\"type\": \"DATE\""),
                "the window's parameters are dates: " + report);

        publishProject(OWNER);
        publishProject(CONSUMER);
        synchronizationProcessor.forceProcessSynchronizers();

        int recent = createRecord(PAYMENTS, "{\"Reference\":\"RECENT-9076\",\"Date\":\"" + LocalDate.now()
                                                                                                    .minusDays(3)
                + "\",\"Amount\":100}");
        int old = createRecord(PAYMENTS, "{\"Reference\":\"OLD-9076\",\"Date\":\"2020-06-15\",\"Amount\":50}");
        createRecord(ALLOCATIONS, "{\"CustomerPayment\":" + recent + ",\"Amount\":60}");
        createRecord(ALLOCATIONS, "{\"CustomerPayment\":" + recent + ",\"Amount\":40}");
        createRecord(ALLOCATIONS, "{\"CustomerPayment\":" + old + ",\"Amount\":50}");

        // Without a period in the request: the default preset, the last thirty days.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(REPORT)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(1))
                                                 .body("toString()",
                                                         both(containsString("RECENT-9076")).and(not(containsString("OLD-9076")))),
                TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(REPORT + "/count")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("count", equalTo(1)));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{}")
                                                 .when()
                                                 .post(REPORT + "/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(1)));

        // With one: the window the caller names.
        restAssuredExecutor.execute(() -> given().queryParam("fromDate", "2020-01-01")
                                                 .queryParam("toDate", "2020-12-31")
                                                 .when()
                                                 .get(REPORT)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(1))
                                                 .body("toString()",
                                                         both(containsString("OLD-9076")).and(not(containsString("RECENT-9076")))));
        restAssuredExecutor.execute(() -> given().queryParam("fromDate", "2020-01-01")
                                                 .when()
                                                 .get(REPORT)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(2)));
    }

    @Test
    void a_forward_default_window_reads_the_rows_dated_ahead_and_no_further() {
        generateProject(OWNER, OWNER_INTENT);
        generateProject(CONSUMER, consumerIntent("CustomerPayment.date", "next30Days"));
        publishProject(OWNER);
        publishProject(CONSUMER);
        synchronizationProcessor.forceProcessSynchronizers();

        LocalDate today = LocalDate.now();
        int ahead = createRecord(PAYMENTS, "{\"Reference\":\"AHEAD-9479\",\"Date\":\"" + today.plusDays(5) + "\",\"Amount\":70}");
        int later = createRecord(PAYMENTS, "{\"Reference\":\"LATER-9479\",\"Date\":\"" + today.plusDays(45) + "\",\"Amount\":80}");
        int past = createRecord(PAYMENTS, "{\"Reference\":\"PAST-9479\",\"Date\":\"" + today.minusDays(3) + "\",\"Amount\":90}");
        createRecord(ALLOCATIONS, "{\"CustomerPayment\":" + ahead + ",\"Amount\":70}");
        createRecord(ALLOCATIONS, "{\"CustomerPayment\":" + later + ",\"Amount\":80}");
        createRecord(ALLOCATIONS, "{\"CustomerPayment\":" + past + ",\"Amount\":90}");

        // The tile's reads, without a parameter: today .. today+29 - the booked-ahead row, not the one
        // after the window, not the past one.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(REPORT)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(1))
                                                 .body("toString()",
                                                         both(containsString("AHEAD-9479")).and(not(containsString("LATER-9479")))
                                                                                           .and(not(containsString("PAST-9479")))),
                TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(REPORT + "/count")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("count", equalTo(1)));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{}")
                                                 .when()
                                                 .post(REPORT + "/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(1)));
    }

    @Test
    void a_period_the_owner_model_cannot_type_as_a_date_is_refused_by_name() {
        generateProject(OWNER, OWNER_INTENT);
        refused("CustomerPayment.reference", "report [PaymentAllocations] period target [CustomerPayment.reference]");
        refused("CustomerPayment.paidOn", "[CustomerPayment.paidOn]");
    }

    private void refused(String periodTarget, String named) {
        writeIntent(CONSUMER, consumerIntent(periodTarget));
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + CONSUMER
                                                         + "&path=app.intent")
                                                 .then()
                                                 .statusCode(422)
                                                 .body("issues.toString()", containsString(named)));
    }

    private int createRecord(String controller, String body) {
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

    /** Write the intent and drive model-to-code, asserting each recipe of the one generate call. */
    private void generateProject(String project, String yaml) {
        writeIntent(project, yaml);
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

    private String contentOf(String project, String fileName) {
        return new String(repository.getResource(projectPath(project) + "/" + fileName)
                                    .getContent(),
                StandardCharsets.UTF_8);
    }

    private static String api(String project) {
        return "/services/java/" + project + "/gen/" + project + "/api";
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
                                                     .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))));
            if (repository.hasCollection(projectPath(project))) {
                repository.removeCollection(projectPath(project));
            }
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
