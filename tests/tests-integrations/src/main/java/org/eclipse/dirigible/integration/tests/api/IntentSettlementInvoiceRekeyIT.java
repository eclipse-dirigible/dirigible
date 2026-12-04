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
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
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
 * An invoice re-filed under another customer gives back the first customer's money and is settled
 * from the new customer's (#8964), through the published application.
 *
 * <p>
 * A settlement's {@code match:} columns are grouping keys on BOTH sides. The payment side has
 * re-targeted its allocation on a moved match column since #6864, but the invoice side had no such
 * listener: an invoice moved from one customer to another stayed paid by the first customer's
 * payment, whose money stayed spent on a document that customer no longer owes. The fixture is the
 * {@code IntentSettlementAllocationDeleteIT} one with a second match column, so a move of either
 * column is shown to release: the customer moves first (the issue's requests), then the company.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentSettlementInvoiceRekeyIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "settlerekey";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String CUSTOMERS = API + "/customer/CustomerController";
    private static final String COMPANIES = API + "/company/CompanyController";
    private static final String INVOICES = API + "/invoice/InvoiceController";
    private static final String ALLOCATIONS = API + "/invoice/InvoicePaymentController";
    private static final String PAYMENTS = API + "/payment/PaymentController";
    private static final long TIMEOUT_SECONDS = 90;
    /** Settlement and roll-ups run off events dispatched after the commit. */
    private static final long EVENT_TIMEOUT_SECONDS = 30;

    private static final String INTENT_YAML = """
            name: settlerekey
            description: settlement fixture - an invoice re-filed under another customer is re-settled

            entities:
              - name: Customer
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Company
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Invoice
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: date,  type: date }
                  - { name: total, type: decimal, precision: 18, scale: 2 }
                  - { name: paid,  type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
                  - { name: Company,  kind: manyToOne, to: Company }

              - name: Payment
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: date,      type: date }
                  - { name: amount,    type: decimal, precision: 18, scale: 2, required: true }
                  - { name: allocated, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
                  - { name: Company,  kind: manyToOne, to: Company }

              - name: InvoicePayment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                  - { name: Payment, kind: manyToOne, to: Payment, required: true }

            rollups:
              - { name: invoicePaid,      entity: InvoicePayment, via: Invoice, field: paid,      op: sum, of: amount }
              - { name: paymentAllocated, entity: InvoicePayment, via: Payment, field: allocated, op: sum, of: amount }

            settlements:
              - { name: autoSettle, junction: InvoicePayment, invoice: Invoice, payment: Payment,
                  amount: amount, total: total, paid: paid, pot: amount, order: date,
                  match: [Customer, Company] }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void an_invoice_whose_match_column_moves_releases_the_old_payers_money_and_settles_from_the_new_ones() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int from = create(CUSTOMERS, "{\"Name\":\"inv-from\"}");
        int to = create(CUSTOMERS, "{\"Name\":\"inv-to\"}");
        int invoice = create(INVOICES, "{\"Date\":\"2026-01-10\",\"Total\":100,\"Customer\":" + from + "}");
        int fromPayment = create(PAYMENTS, "{\"Date\":\"2026-01-20\",\"Amount\":100,\"Customer\":" + from + "}");
        awaitSingleAllocation(invoice, fromPayment, "100");
        awaitDecimal(INVOICES + "/" + invoice, "Paid", "100");
        awaitDecimal(PAYMENTS + "/" + fromPayment, "Allocated", "100");

        // The new customer has money on account and no open invoice to spend it on.
        int toPayment = create(PAYMENTS, "{\"Date\":\"2026-01-25\",\"Amount\":70,\"Customer\":" + to + "}");
        awaitDecimal(PAYMENTS + "/" + toPayment, "Allocated", "0");

        // The invoice is re-filed under the new customer (the issue's request).
        put(INVOICES + "/" + invoice,
                "{\"Id\":" + invoice + ",\"Date\":\"2026-01-10\",\"Total\":100,\"Customer\":" + to + ",\"Paid\":100}");

        // The first customer's money comes back, and the new customer's money on account settles it.
        awaitSingleAllocation(invoice, toPayment, "70");
        awaitDecimal(PAYMENTS + "/" + fromPayment, "Allocated", "0");
        awaitDecimal(PAYMENTS + "/" + toPayment, "Allocated", "70");
        awaitDecimal(INVOICES + "/" + invoice, "Paid", "70");

        // The second match column is a grouping key too: moving the invoice to a company the payment is
        // not booked under releases it, and no payment of that customer and company is on account.
        int company = create(COMPANIES, "{\"Name\":\"other-books\"}");
        put(INVOICES + "/" + invoice, "{\"Id\":" + invoice + ",\"Date\":\"2026-01-10\",\"Total\":100,\"Customer\":" + to + ",\"Company\":"
                + company + ",\"Paid\":70}");
        awaitAllocationsOfInvoice(invoice, 0);
        awaitDecimal(PAYMENTS + "/" + toPayment, "Allocated", "0");
        awaitDecimal(INVOICES + "/" + invoice, "Paid", "0");
    }

    private void put(String path, String body) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .put(path)
                                                 .then()
                                                 .statusCode(200));
    }

    private int awaitSingleAllocation(int invoice, int payment, String amount) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> {
            List<Map<String, Object>> rows = given().when()
                                                    .get(ALLOCATIONS + "?Invoice=" + invoice)
                                                    .then()
                                                    .statusCode(200)
                                                    .body("", hasSize(1))
                                                    .extract()
                                                    .jsonPath()
                                                    .getList("");
            Map<String, Object> row = rows.get(0);
            assertEquals(payment, ((Number) row.get("Payment")).intValue(), "the allocation should come from the payment: " + row);
            assertEquals(0, new BigDecimal(String.valueOf(row.get("Amount"))).compareTo(new BigDecimal(amount)),
                    "the allocation should be " + amount + ": " + row);
            id.set(((Number) row.get("Id")).intValue());
        }, EVENT_TIMEOUT_SECONDS);
        return id.get();
    }

    private void awaitAllocationsOfInvoice(int invoice, int expected) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ALLOCATIONS + "?Invoice=" + invoice)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("", hasSize(expected)),
                EVENT_TIMEOUT_SECONDS);
    }

    private void awaitDecimal(String path, String field, String expected) {
        restAssuredExecutor.execute(() -> {
            Object value = given().when()
                                  .get(path)
                                  .then()
                                  .statusCode(200)
                                  .extract()
                                  .path(field);
            BigDecimal actual = value == null ? BigDecimal.ZERO : new BigDecimal(value.toString());
            assertEquals(0, actual.compareTo(new BigDecimal(expected)),
                    path + " " + field + " should be " + expected + " but was " + value);
        }, EVENT_TIMEOUT_SECONDS);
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
