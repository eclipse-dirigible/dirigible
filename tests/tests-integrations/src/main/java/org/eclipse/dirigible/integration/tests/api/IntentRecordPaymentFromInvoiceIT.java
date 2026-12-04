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
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.ICollection;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import io.restassured.path.json.JsonPath;
import io.restassured.specification.RequestSpecification;

/**
 * Record a payment FROM the invoice it pays (#7748), through the published application.
 *
 * <p>
 * With an auto-settlement in place, a payment created on its own is spread over the customer's open
 * invoices oldest first - so a clerk who created one from the allocation row of the SECOND invoice
 * (the picker's inline "New") saw it land on the first, and the allocation they were entering was
 * then refused. The create-from's {@code link:} writes the allocation in the same unit of work as
 * the payment, so by the time the settlement listener sees the payment's create event the payment
 * is already fully allocated, and it touches nothing. The prompt's amount defaults to the invoice's
 * balance; a link row the invoice's capacity guard refuses takes the payment back with it; and the
 * allocation's payment picker offers no inline create ({@code inlineCreate: false}). The allocation
 * is {@code systemWritten: true} (#8503): only the create-from and the settlement write it, and its
 * controller refuses every REST write.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentRecordPaymentFromInvoiceIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "recordpay";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String CUSTOMERS = API + "/customer/CustomerController";
    private static final String INVOICES = API + "/invoice/InvoiceController";
    private static final String ALLOCATIONS = API + "/invoice/InvoicePaymentController";
    private static final String PAYMENTS = API + "/payment/PaymentController";
    private static final String RECORD_PAYMENT = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/RecordPaymentGenerate/run";
    private static final long TIMEOUT_SECONDS = 90;
    /** Settlement runs off the payment's create event, dispatched after the commit. */
    private static final long EVENT_TIMEOUT_SECONDS = 30;
    private static final int ITERATIONS = 5;

    private static final String INTENT_YAML = """
            name: recordpay
            description: record a payment from the invoice it pays - the allocation rides the payment's unit of work

            entities:
              - name: Customer
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Invoice
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: date,    type: date }
                  - { name: number,  type: string, length: 20 }
                  - { name: total,   type: decimal, precision: 18, scale: 2 }
                  - { name: paid,    type: decimal, precision: 18, scale: 2 }
                  - { name: balance, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }

              - name: Payment
                # Ungated row checks, emitted into the controllers only (#7819). The payment refuses 0 but
                # not a negative amount, so a negative one reaches the allocation and proves ITS check too.
                checks:
                  - { kind: compare, field: amount, op: ne, value: 0, message: "A payment amount cannot be zero" }
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: date,      type: date }
                  - { name: number,    type: string, length: 20 }
                  - { name: reference, type: string, length: 40 }
                  - { name: amount,    type: decimal, precision: 18, scale: 2, required: true }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }

              - name: InvoicePayment
                # Bookkeeping: the create-from's link row and the settlement write it, nobody over REST (#8503).
                systemWritten: true
                checks:
                  - { kind: compare, field: amount, op: ge, value: 0, message: "An allocation cannot be negative" }
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                  - { name: Payment, kind: manyToOne, to: Payment, required: true, inlineCreate: false }

            rollups:
              # Capacity-bearing: the allocation's repository refuses rows summing above the invoice total.
              - { name: invoicePaid, entity: InvoicePayment, via: Invoice, field: paid, op: sum, of: amount, capacity: total }

            settlements:
              - { name: autoSettle, junction: InvoicePayment, invoice: Invoice, payment: Payment,
                  amount: amount, total: total, paid: paid, pot: amount, order: [date, number],
                  match: [Customer] }

            generates:
              - name: record-payment
                from: Invoice
                to: Payment
                label: Record payment
                map: { Customer: Customer }
                defaults: { date: now }
                prompt:
                  - { field: amount, required: true, default: balance }
                  - { field: reference }
                link:
                  entity: InvoicePayment
                  map: { amount: amount }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void a_payment_recorded_from_the_second_invoice_is_allocated_to_it_and_the_first_is_untouched() {
        generateProject();
        assertGeneratedUi();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        for (int i = 0; i < ITERATIONS; i++) {
            int customer = create(CUSTOMERS, "{\"Name\":\"c" + i + "\"}");
            int first = create(INVOICES, invoiceBody("2026-10-01", "A-" + i, 100, customer));
            int second = create(INVOICES, invoiceBody("2026-10-02", "B-" + i, 70, customer));

            // No amount posted: the prompt's default - the second invoice's balance - applies.
            int recorded = recordPayment(second, "{}");
            assertAllocations(second, List.of(Map.of(recorded, "70")));
            assertEquals(0, new BigDecimal(String.valueOf(fetch(PAYMENTS, recorded).get("Amount"))).compareTo(new BigDecimal("70")));

            // A payment created on its own afterwards is settled by the same listener, oldest first; once
            // it has landed on the first invoice, the recorded payment's event - published earlier - has
            // been handled too, and it must not have moved anything.
            int control = create(PAYMENTS, "{\"Date\":\"2026-10-03\",\"Amount\":10,\"Customer\":" + customer + "}");
            awaitAllocations(first, List.of(Map.of(control, "10")));
            assertAllocations(second, List.of(Map.of(recorded, "70")));
        }
    }

    @Test
    void an_explicit_amount_wins_and_a_refused_link_row_leaves_no_payment_behind() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int customer = create(CUSTOMERS, "{\"Name\":\"explicit\"}");
        int invoice = create(INVOICES, invoiceBody("2026-10-01", "E-1", 70, customer));
        int partial = recordPayment(invoice, "{\"values\":{\"Amount\":30,\"Reference\":\"wire 7\"}}");
        assertAllocations(invoice, List.of(Map.of(partial, "30")));
        assertEquals("wire 7", fetch(PAYMENTS, partial).get("Reference"));

        // More than the invoice can take: its capacity guard refuses the allocation, and the whole unit -
        // the payment included - is rolled back, the caller told why.
        int over = create(INVOICES, invoiceBody("2026-10-01", "O-1", 70, customer));
        int paymentsBefore = count(PAYMENTS);
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + over + ",\"values\":{\"Amount\":100}}")
                                                 .when()
                                                 .post(RECORD_PAYMENT)
                                                 .then()
                                                 .statusCode(400),
                TIMEOUT_SECONDS);
        assertEquals(paymentsBefore, count(PAYMENTS), "a refused allocation must take the payment back with it");
        assertAllocations(over, List.of());
    }

    /**
     * The ungated row checks of the payment and of the allocation hold for a create-from as they do for
     * their REST controllers (#7819): both rows were written through their repositories only, so a
     * payment of 0 or -10 was saved and allocated, the invoice's paid amount dropping with it.
     */
    @Test
    void a_value_the_payment_or_the_allocation_check_refuses_is_a_400_that_writes_nothing() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int customer = create(CUSTOMERS, "{\"Name\":\"checked\"}");
        int invoice = create(INVOICES, invoiceBody("2026-10-01", "C-1", 70, customer));
        int paymentsBefore = count(PAYMENTS);

        // The payment's own check: refused before anything is written.
        assertRefused(invoice, "0", "A payment amount cannot be zero");
        // The payment accepts -10; the allocation's check refuses it, and the payment saved before it in
        // the same unit is taken back.
        assertRefused(invoice, "-10", "An allocation cannot be negative");
        // A typed value that is no amount is the field's 400, as the payment's own controller answers a
        // value of the wrong type (#9009) - not the number parser's message as a 500.
        for (String amount : List.of("\"abc\"", "true", "{\"x\":1}", "[1]")) {
            assertAnswerRefused(invoice, "{\"Amount\":" + amount + "}", "Amount", "application-core:refusals.request.invalidValue");
        }
        // A text longer than its column is refused by the payment's validation, naming it.
        assertAnswerRefused(invoice, "{\"Amount\":5,\"Reference\":\"" + "r".repeat(41) + "\"}", "Reference", ".checks.fieldTooLong");

        assertEquals(paymentsBefore, count(PAYMENTS), "a refused create-from must leave no payment behind");
        assertAllocations(invoice, List.of());
        // A valid amount still goes through.
        int recorded = recordPayment(invoice, "{\"values\":{\"Amount\":20}}");
        assertAllocations(invoice, List.of(Map.of(recorded, "20")));
    }

    /**
     * A run that cannot start says so in its status (#8001): an invoice that does not exist is a 404, a
     * request naming none a 400. Both were answered 200 with an error body, which a client checking
     * {@code response.ok} - the action button included - read as a recorded payment. The body is
     * asserted too, so the 404 is the create-from's and not a route that is not served yet. This
     * create-from declares no {@code fromStatus:}, the shape #7945 reported still answering 200: the
     * source is looked up for every shape since #8488, and an id that is not a number never reaches
     * run() - the body binding refuses it with a 400.
     */
    @Test
    void a_run_for_an_invoice_that_does_not_exist_is_a_404_that_writes_nothing() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int paymentsBefore = count(PAYMENTS);
        assertRunRefused("{\"id\":987654}", 404, "Invoice 987654 does not exist");
        assertRunRefused("{}", 400, "missing source id");
        // a body that does not bind is the input refused, from the platform catalog (#8856)
        assertRunRefused("{\"id\":\"not-a-number\"}", 400, "The value entered is not valid.");
        assertEquals(paymentsBefore, count(PAYMENTS), "a refused run must create no payment");

        // The same endpoint still records a payment for an invoice that exists.
        int customer = create(CUSTOMERS, "{\"Name\":\"missing source\"}");
        int invoice = create(INVOICES, invoiceBody("2026-10-01", "M-1", 40, customer));
        recordPayment(invoice, "{\"values\":{\"Amount\":15}}");
        assertEquals(paymentsBefore + 1, count(PAYMENTS), "a valid run must create exactly one payment");
    }

    /**
     * A system-written junction (#8503): the create-from still writes its link row - through the
     * repository, past its controller's validate - while the junction's controller answers 405 to an
     * ADMINISTRATOR's POST, PUT and DELETE alike, and tells the pages nobody may write it. Before the
     * key, a module said "system-written" with an always-true forbidWhen, which #8449's validate of the
     * link row turned against the create-from itself. The master's delete still cascades to it.
     */
    @Test
    void a_system_written_allocation_is_written_by_the_create_from_and_refused_over_rest() {
        generateProject();
        assertSystemWrittenUi();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int customer = create(CUSTOMERS, "{\"Name\":\"junction\"}");
        int invoice = create(INVOICES, invoiceBody("2026-10-01", "J-1", 70, customer));
        int recorded = recordPayment(invoice, "{\"values\":{\"Amount\":25}}");
        assertAllocations(invoice, List.of(Map.of(recorded, "25")));
        int allocation = allocationId(invoice);

        String row = "{\"Invoice\":" + invoice + ",\"Payment\":" + recorded + ",\"Amount\":5}";
        assertRestWriteRefused("POST", ALLOCATIONS, row, "created");
        assertRestWriteRefused("PUT", ALLOCATIONS + "/" + allocation, row, "updated");
        assertRestWriteRefused("DELETE", ALLOCATIONS + "/" + allocation, null, "deleted");
        assertAllocations(invoice, List.of(Map.of(recorded, "25")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ALLOCATIONS + "/access")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("write", equalTo(false))
                                                 .body("read", equalTo(true)));

        // The composition cascade is a repository write: deleting the invoice takes its allocation along.
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(INVOICES + "/" + invoice)
                                                 .then()
                                                 .statusCode(lessThan(300)),
                TIMEOUT_SECONDS);
        assertAllocations(invoice, List.of());
    }

    private void assertRestWriteRefused(String method, String path, String body, String verb) {
        restAssuredExecutor.execute(() -> {
            RequestSpecification request = given().contentType("application/json");
            if (body != null) {
                request.body(body);
            }
            request.when()
                   .request(method, path)
                   .then()
                   .statusCode(405)
                   .body(containsString("InvoicePayment records are written by the system only - they cannot be " + verb + " over REST"));
        }, TIMEOUT_SECONDS);
    }

    private int allocationId(int invoice) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().when()
                                                        .get(ALLOCATIONS + "?Invoice=" + invoice)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .jsonPath()
                                                        .getInt("[0].Id")));
        return id.get();
    }

    /**
     * The generated pages offer no write on the system-written allocation: its detail panel under the
     * invoice is told so, and its own form page (a composition child has no list page of its own)
     * settles {@code write: false} without asking.
     */
    private void assertSystemWrittenUi() {
        String register = new String(
                repository.getResource(PROJECT_PATH + "/gen/" + PROJECT + "/js/components/pages/Invoice/InvoicePayment.detail.js")
                          .getContent(),
                StandardCharsets.UTF_8);
        assertTrue(register.contains("systemWritten: true"), register);
        Map<String, String> scripts = new java.util.TreeMap<>();
        collectScripts(repository.getCollection(PROJECT_PATH + "/gen"), "InvoicePaymentFormPage", scripts);
        assertEquals(1, scripts.size(), "the allocation's form page: " + scripts.keySet());
        assertTrue(scripts.values()
                          .iterator()
                          .next()
                          .contains("this.access = { read: true, write: false };"),
                "the allocation's form page must settle write: false");
    }

    private static void collectScripts(ICollection collection, String name, Map<String, String> scripts) {
        for (IResource resource : collection.getResources()) {
            if (resource.getName()
                        .equals(name + ".js")) {
                scripts.put(resource.getPath(), new String(resource.getContent(), StandardCharsets.UTF_8));
            }
        }
        for (ICollection child : collection.getCollections()) {
            collectScripts(child, name, scripts);
        }
    }

    private void assertRunRefused(String body, int status, String message) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .post(RECORD_PAYMENT)
                                                 .then()
                                                 .statusCode(status)
                                                 .body(containsString(message)),
                TIMEOUT_SECONDS);
    }

    /**
     * A run whose answers are refused: the field's 400, carrying the sentence's catalog key - the full
     * key, or the end of a model catalog's ({@code .checks.<key>}).
     */
    private void assertAnswerRefused(int invoice, String values, String field, String messageKey) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + invoice + ",\"values\":" + values + "}")
                                                 .when()
                                                 .post(RECORD_PAYMENT)
                                                 .then()
                                                 .statusCode(400)
                                                 .body("field", equalTo(field))
                                                 .body("messageKey",
                                                         messageKey.startsWith(".") ? endsWith(messageKey) : equalTo(messageKey)),
                TIMEOUT_SECONDS);
    }

    private void assertRefused(int invoice, String amount, String message) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + invoice + ",\"values\":{\"Amount\":" + amount + "}}")
                                                 .when()
                                                 .post(RECORD_PAYMENT)
                                                 .then()
                                                 .statusCode(400)
                                                 .body(containsString(message)),
                TIMEOUT_SECONDS);
    }

    /**
     * {@code inlineCreate: false}: no generated page offers "New Payment" beside the allocation's
     * payment picker - neither a form nor the item dialog's metadata - while a picker without the key
     * (the invoice's customer) keeps it.
     */
    private void assertGeneratedUi() {
        List<String> pages = new ArrayList<>();
        collect(repository.getCollection(PROJECT_PATH + "/gen"), pages);
        String all = String.join("\n", pages);
        assertFalse(all.contains("addRelated('Payment',"), "the payment picker must offer no inline create");
        assertTrue(all.contains("addRelated('Customer',"), "a picker without inlineCreate keeps its inline create");
        String register = new String(
                repository.getResource(PROJECT_PATH + "/gen/" + PROJECT + "/js/components/pages/Invoice/InvoicePayment.detail.js")
                          .getContent(),
                StandardCharsets.UTF_8);
        assertTrue(register.contains("entity: 'Payment', creatable: false"), register);
        String descriptor = new String(repository.getResource(PROJECT_PATH + "/record-payment-generate-action.json")
                                                 .getContent(),
                StandardCharsets.UTF_8);
        assertTrue(descriptor.contains("\"default\": \"Balance\"") && descriptor.contains("\"promptColumns\""), descriptor);
    }

    private static void collect(ICollection collection, List<String> pages) {
        for (IResource resource : collection.getResources()) {
            if (resource.getName()
                        .endsWith(".html")) {
                pages.add(new String(resource.getContent(), StandardCharsets.UTF_8));
            }
        }
        for (ICollection child : collection.getCollections()) {
            collect(child, pages);
        }
    }

    private static String invoiceBody(String date, String number, int total, int customer) {
        return "{\"Date\":\"" + date + "\",\"Number\":\"" + number + "\",\"Total\":" + total + ",\"Balance\":" + total + ",\"Customer\":"
                + customer + "}";
    }

    private int recordPayment(int invoice, String body) {
        String request = body.equals("{}") ? "{\"id\":" + invoice + "}" : "{\"id\":" + invoice + "," + body.substring(1);
        AtomicInteger id = new AtomicInteger();
        // The create-from answers its JSON as text, so the body is parsed rather than path-extracted.
        restAssuredExecutor.execute(() -> id.set(JsonPath.from(given().contentType("application/json")
                                                                      .body(request)
                                                                      .when()
                                                                      .post(RECORD_PAYMENT)
                                                                      .then()
                                                                      .statusCode(200)
                                                                      .extract()
                                                                      .asString())
                                                         .getInt("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    /** The invoice's allocations right now, as payment id -> amount, compared exactly. */
    private void assertAllocations(int invoice, List<Map<Integer, String>> expected) {
        restAssuredExecutor.execute(() -> assertAllocationsAs(invoice, expected));
    }

    private void awaitAllocations(int invoice, List<Map<Integer, String>> expected) {
        restAssuredExecutor.execute(() -> assertAllocationsAs(invoice, expected), EVENT_TIMEOUT_SECONDS);
    }

    /** Must run inside the executor, which authenticates the request. */
    private void assertAllocationsAs(int invoice, List<Map<Integer, String>> expected) {
        assertEquals(expected.stream()
                             .map(IntentRecordPaymentFromInvoiceIT::normalise)
                             .toList(),
                allocations(invoice), "allocations of invoice " + invoice);
    }

    private List<Map<Integer, BigDecimal>> allocations(int invoice) {
        List<Map<String, Object>> rows = given().when()
                                                .get(ALLOCATIONS + "?Invoice=" + invoice)
                                                .then()
                                                .statusCode(200)
                                                .extract()
                                                .jsonPath()
                                                .getList("");
        return rows.stream()
                   .map(row -> Map.of(((Number) row.get("Payment")).intValue(),
                           new BigDecimal(String.valueOf(row.get("Amount"))).stripTrailingZeros()))
                   .toList();
    }

    private static Map<Integer, BigDecimal> normalise(Map<Integer, String> allocation) {
        Map.Entry<Integer, String> entry = allocation.entrySet()
                                                     .iterator()
                                                     .next();
        return Map.of(entry.getKey(), new BigDecimal(entry.getValue()).stripTrailingZeros());
    }

    private Map<String, Object> fetch(String controller, int id) {
        AtomicReference<Map<String, Object>> record = new AtomicReference<>();
        restAssuredExecutor.execute(() -> record.set(given().when()
                                                            .get(controller + "/" + id)
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .jsonPath()
                                                            .getMap("")));
        return record.get();
    }

    private int count(String controller) {
        AtomicInteger count = new AtomicInteger();
        restAssuredExecutor.execute(() -> count.set(given().when()
                                                           .get(controller + "/count")
                                                           .then()
                                                           .statusCode(200)
                                                           .extract()
                                                           .jsonPath()
                                                           .getInt("count")));
        return count.get();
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
