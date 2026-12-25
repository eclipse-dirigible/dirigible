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
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.engine.mcp.administration.McpTenantAccessService;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;

import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import io.restassured.path.json.JsonPath;

/**
 * An action runs on a record whatever the type of the record's own key (#9826): the keys here start
 * above 2^31, where no int holds them, and every generated class that is handed a record's id is
 * run on one - through the published applications.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentLongRecordKeyIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String ADMIN = "admin";
    private static final String DESK = "longrecorddesk";
    private static final String LEDGER = "longrecordledger";
    private static final String YEARS = "longrecordyears";
    private static final long KEY_FLOOR = 3_000_000_000L;
    private static final long TIMEOUT_SECONDS = 90;
    private static final String PROPOSALS = "/services/security/mcp/proposals";

    /** A move with a tool, a create-from with lines and a print. */
    private static final String DESK_YAML = """
            name: longrecorddesk
            description: documents whose own keys no int holds

            entities:
              - name: OrderStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Order
                function: Document
                fields:
                  - { name: id,    type: long, primaryKey: true, generated: { from: 3000000000 } }
                  - { name: title, type: string, length: 80, function: DocumentTitle }
                  - { name: note,  type: string, length: 80 }
                relations:
                  - { name: Status, kind: manyToOne, to: OrderStatus, function: EntityStatus, init: 1 }
              - name: OrderItem
                function: DocumentItem
                fields:
                  - { name: id,   type: long, primaryKey: true, generated: { from: 4000000000 } }
                  - { name: note, type: string, length: 80 }
                relations:
                  - { name: Order, kind: manyToOne, to: Order, composition: true, required: true }
              - name: Delivery
                fields:
                  - { name: id,    type: long, primaryKey: true, generated: { from: 5000000000 } }
                  - { name: title, type: string, length: 80 }
                relations:
                  - { name: Order, kind: manyToOne, to: Order }
              - name: DeliveryItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 80 }
                relations:
                  - { name: Delivery, kind: manyToOne, to: Delivery, composition: true, required: true }

            transitions:
              - { name: SendOrder, forEntity: Order, from: [1], setStatus: 2, label: Send, prompt: [{ field: note }] }

            generates:
              - name: DeliverOrder
                from: Order
                to: Delivery
                map: { Order: id, title: title }
                items: { from: OrderItem, to: DeliveryItem, map: { note: note } }

            tools:
              - { name: send_order, description: Sends an order., action: SendOrder }

            seeds:
              - name: order-statuses
                entity: OrderStatus
                rows:
                  - { id: 1, name: New }
                  - { id: 2, name: Sent }
            """;

    /** A document its process numbers, settles and copies, and an event-driven create-from. */
    private static final String LEDGER_YAML = """
            name: longrecordledger
            description: invoices and payments whose own keys no int holds

            entities:
              - name: InvoiceStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Customer
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Invoice
                function: Document
                fields:
                  - { name: id,     type: long, primaryKey: true, generated: { from: 3000000000 } }
                  - { name: number, type: string, length: 100, function: DocumentTitle, number: { series: Long Invoice, stampOn: issue } }
                  - { name: date,   type: date }
                  - { name: total,  type: decimal, precision: 18, scale: 2 }
                  - { name: paid,   type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
                  - { name: Status,   kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
              - name: InvoiceItem
                function: DocumentItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
              - name: InvoiceCopy
                function: Snapshot
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
              - name: Payment
                fields:
                  - { name: id,     type: long, primaryKey: true, generated: { from: 4000000000 } }
                  - { name: date,   type: date }
                  - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
              - name: InvoicePayment
                fields:
                  - { name: id,     type: long, primaryKey: true, generated: { from: 5000000000 } }
                  - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                  - { name: Payment, kind: manyToOne, to: Payment, required: true }
              - name: Dispatch
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice }

            generates:
              - name: DispatchInvoice
                from: Invoice
                to: Dispatch
                event: { onTransition: Invoice, when: "Status == 2" }
                map: { Invoice: id }

            rollups:
              - { name: invoicePaid, entity: InvoicePayment, via: Invoice, field: paid, op: sum, of: amount, capacity: total }

            settlements:
              - { name: autoSettle, junction: InvoicePayment, invoice: Invoice, payment: Payment,
                  amount: amount, total: total, paid: paid, pot: amount, order: date,
                  match: [Customer], status: Status, payableStatuses: [2] }

            processes:
              - name: InvoiceIssue
                trigger: { onCreate: Invoice }
                steps:
                  - { name: generateNumber,   kind: serviceTask, args: { delegate: gen.events.InvoiceNumberStamp, next: markIssued } }
                  - { name: markIssued,       kind: serviceTask, args: { setRelationField: Status, value: 2, next: allocatePayments } }
                  - { name: allocatePayments, kind: serviceTask, args: { delegate: gen.events.AutoSettleOnInvoice, next: copy } }
                  - { name: copy,             kind: serviceTask, args: { delegate: gen.events.InvoiceSnapshotGenerator, next: done } }
                  - { name: done,             kind: end }

            seeds:
              - name: invoice-statuses
                entity: InvoiceStatus
                rows:
                  - { id: 1, name: Draft }
                  - { id: 2, name: Issued }
            """;

    private static final String LEDGER_NUMBERS = """
            {"series": [{"name": "Long Invoice", "prefix": "LI", "size": 8}]}
            """;

    /** Create-froms over a report's rows, each with its undo, and the reversal one of them books. */
    private static final String YEARS_YAML = """
            name: longrecordyears
            description: years and journals whose own keys no int holds

            entities:
              - name: EntryStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: FiscalYear
                fields:
                  - { name: id,        type: long, primaryKey: true, generated: { from: 3000000000 } }
                  - { name: startDate, type: date, required: true }
                  - { name: endDate,   type: date, required: true }
              - name: Account
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, required: true, length: 20 }
              - name: Journal
                fields:
                  - { name: id,   type: long, primaryKey: true, generated: { from: 4000000000 } }
                  - { name: date, type: date, required: true }
                relations:
                  - { name: Status,     kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                  - { name: Year,       kind: manyToOne, to: FiscalYear }
                  - { name: Storno,     kind: manyToOne, to: Journal }
                  - { name: ReversedBy, kind: manyToOne, to: Journal }
              - name: JournalLine
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Journal, kind: manyToOne, to: Journal, composition: true, required: true }
                  - { name: Account, kind: manyToOne, to: Account, required: true }
              - name: OpeningBalance
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: debit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Year,    kind: manyToOne, to: FiscalYear }
                  - { name: Account, kind: manyToOne, to: Account, required: true }

            transitions:
              - { name: PostJournal, forEntity: Journal, from: [DRAFT], setStatus: POSTED }

            reports:
              - name: YearBalance
                kind: balance
                source: JournalLine
                date: Journal.date
                debit: debit
                credit: credit
                dimensions: [Account.id]

            generates:
              - name: closeYear
                from: FiscalYear
                to: Journal
                map: { Year: id, date: endDate }
                items:
                  fromReport: YearBalance
                  parameters: { fromDate: startDate, toDate: endDate }
                  to: JournalLine
                  map: { Account: Account.id, debit: closingCredit, credit: closingDebit }
                undo: reverse
              - name: openingBalances
                from: FiscalYear
                to: OpeningBalance
                fromReport: YearBalance
                parameters: { fromDate: startDate, toDate: endDate }
                backReference: Year
                map: { Account: Account.id, debit: closingDebit }
                undo: delete

            reversals:
              - name: reverseJournal
                forEntity: Journal
                when: "Status == POSTED"
                link: Storno
                backLink: ReversedBy
                negate: [debit, credit]

            seeds:
              - name: entry-statuses
                entity: EntryStatus
                rows:
                  - { id: 1, name: DRAFT,     stage: draft }
                  - { id: 2, name: POSTED,    stage: live }
                  - { id: 3, name: CANCELLED, stage: cancelled }
            """;

    @LocalServerPort
    private int port;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private McpTenantAccessService assistantAccess;

    @Test
    void a_record_with_a_key_no_int_holds_is_moved_copied_and_printed() {
        deploy(DESK, DESK_YAML);
        String orders = api(DESK) + "order/OrderController";

        long byButton = create(orders, "{\"Title\":\"By button\"}");
        assertThat(byButton).isGreaterThanOrEqualTo(KEY_FLOOR);
        run(DESK, "SendOrderTransition/run", byButton);
        awaitField(orders, byButton, "Status", 2);

        // the tool takes the key, its proposal is reviewed by the record's label and confirmed
        long byProposal = create(orders, "{\"Title\":\"By proposal\"}");
        assistantAccess.set(DirigibleTestTenant.createDefaultTenant()
                                               .getId(),
                true, List.of(), "long-record-key-it");
        long proposal = proposalOf(assistant(), byProposal);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PROPOSALS + "/" + proposal)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("reviewError", nullValue())
                                                 .body(containsString("By proposal")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(PROPOSALS + "/" + proposal + "/confirm")
                                                 .then()
                                                 .statusCode(200));
        awaitField(orders, byProposal, "Status", 2);

        create(api(DESK) + "order/OrderItemController", "{\"Order\":" + byButton + ",\"Note\":\"Bolts, M8\"}");
        JsonPath delivery = run(DESK, "DeliverOrderGenerate/run", byButton);
        assertEquals(byButton, delivery.getLong("Order"));
        awaitRows(api(DESK) + "delivery/DeliveryItemController?Delivery=" + delivery.getLong("Id"), 1);

        restAssuredExecutor.execute(() -> {
            // the feeder answers its JSON without a JSON content type
            JsonPath print = JsonPath.from(given().when()
                                                  .get(events(DESK) + "OrderPrintFeeder/" + byButton)
                                                  .then()
                                                  .statusCode(200)
                                                  .extract()
                                                  .asString());
            assertEquals("By button", print.getString("document.Title"));
            assertEquals("Bolts, M8", print.getString("items[0].Note"));
        });
    }

    @Test
    void a_document_with_a_key_no_int_holds_is_numbered_settled_and_copied() {
        writeProjectFile(LEDGER, LEDGER + ".numbers", LEDGER_NUMBERS);
        deploy(LEDGER, LEDGER_YAML);
        String invoices = api(LEDGER) + "invoice/InvoiceController";
        String allocations = api(LEDGER) + "invoice/InvoicePaymentController";
        String payments = api(LEDGER) + "payment/PaymentController";
        long customer = create(api(LEDGER) + "customer/CustomerController", "{\"Name\":\"O'Neil, Ltd\"}");

        // the money is on account before the invoice: the process draws on it
        long early = create(payments, payment(customer, "40"));
        long invoice = create(invoices, "{\"Date\":\"2026-09-10\",\"Total\":100,\"Customer\":" + customer + "}");
        assertThat(List.of(early, invoice)).allMatch(key -> key >= KEY_FLOOR);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(invoices + "/" + invoice)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(2))
                                                 .body("Number", matchesPattern("LI0*1")),
                TIMEOUT_SECONDS);
        awaitAllocated(allocations, invoice, early, "40");
        awaitRows(api(LEDGER) + "invoice/InvoiceCopyController?Invoice=" + invoice, 1);
        awaitRows(api(LEDGER) + "dispatch/DispatchController?Invoice=" + invoice, 1);

        // a payment made afterwards is applied to the invoice, and gives back what a correction takes off
        // it
        long late = create(payments, payment(customer, "50"));
        awaitAllocated(allocations, invoice, late, "50");
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + late + "," + payment(customer, "20").substring(1))
                                                 .when()
                                                 .put(payments + "/" + late)
                                                 .then()
                                                 .statusCode(200));
        awaitAllocated(allocations, invoice, late, "20");
    }

    @Test
    void a_year_with_a_key_no_int_holds_is_closed_from_its_report_and_reopened() {
        deploy(YEARS, YEARS_YAML);
        String journals = api(YEARS) + "journal/JournalController";
        String openings = api(YEARS) + "openingbalance/OpeningBalanceController";
        long account = create(api(YEARS) + "account/AccountController", "{\"Code\":\"600\"}");
        long year = create(api(YEARS) + "fiscalyear/FiscalYearController", "{\"StartDate\":\"2020-01-01\",\"EndDate\":\"2020-12-31\"}");
        long journal = create(journals, "{\"Date\":\"2020-03-01\"}");
        assertThat(List.of(year, journal)).allMatch(key -> key >= KEY_FLOOR);
        create(api(YEARS) + "journal/JournalLineController", "{\"Journal\":" + journal + ",\"Account\":" + account + ",\"Debit\":150.25}");
        run(YEARS, "PostJournalTransition/run", journal);

        run(YEARS, "OpeningBalancesGenerate/run", year);
        awaitRows(openings + "?Year=" + year, 1);
        run(YEARS, "OpeningBalancesGenerate/undo", year);
        awaitRows(openings + "?Year=" + year, 0);

        long closing = run(YEARS, "CloseYearGenerate/run", year).getLong("Id");
        run(YEARS, "PostJournalTransition/run", closing);
        JsonPath reversals = run(YEARS, "CloseYearGenerate/undo", year);
        assertEquals(closing, reversals.getLong("[0].Storno"));
        awaitField(journals, closing, "ReversedBy", reversals.getLong("[0].Id"));
    }

    private static String payment(long customer, String amount) {
        return "{\"Date\":\"2026-09-20\",\"Amount\":" + amount + ",\"Customer\":" + customer + "}";
    }

    private static String api(String project) {
        return "/services/java/" + project + "/gen/" + project + "/api/";
    }

    private static String events(String project) {
        return "/services/java/" + project + "/gen/events/" + project + "/";
    }

    /** One run of an action on a record, made exactly once, and what it answers. */
    private JsonPath run(String project, String endpoint, long id) {
        AtomicReference<String> answer = new AtomicReference<>();
        restAssuredExecutor.execute(() -> answer.set(given().contentType("application/json")
                                                            .body("{\"id\":" + id + "}")
                                                            .when()
                                                            .post(events(project) + endpoint)
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .asString()));
        return JsonPath.from(answer.get());
    }

    private void awaitField(String controller, long id, String field, Object value) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(controller + "/" + id)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(field, equalTo(value)),
                TIMEOUT_SECONDS);
    }

    private void awaitRows(String list, int count) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(list)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("", hasSize(count)),
                TIMEOUT_SECONDS);
    }

    /** What the invoice's allocations take from the payment. */
    private void awaitAllocated(String allocations, long invoice, long payment, String expected) {
        restAssuredExecutor.execute(() -> {
            JsonPath rows = given().when()
                                   .get(allocations + "?Invoice=" + invoice)
                                   .then()
                                   .statusCode(200)
                                   .extract()
                                   .jsonPath();
            List<Object> amounts = rows.getList("findAll { it.Payment == " + payment + "L }.Amount");
            BigDecimal sum = amounts.stream()
                                    .map(amount -> new BigDecimal(String.valueOf(amount)))
                                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            assertThat(sum).as("allocated from payment " + payment)
                           .isEqualByComparingTo(expected);
        }, TIMEOUT_SECONDS);
    }

    private long create(String controller, String body) {
        AtomicReference<Number> id = new AtomicReference<>();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")));
        return id.get()
                 .longValue();
    }

    private static long proposalOf(McpSyncClient assistant, long order) {
        CallToolResult proposed = assistant.tool("send_order")
                                           .arguments(Map.of("id", order))
                                           .call();
        assertThat(proposed.isError()).as(String.valueOf(proposed.content()))
                                      .isNotEqualTo(Boolean.TRUE);
        return ((Number) ((Map<?, ?>) proposed.structuredContent()).get("proposalId")).longValue();
    }

    private McpSyncClient assistant() {
        String basic = "Basic " + Base64.getEncoder()
                                        .encodeToString((ADMIN + ":" + ADMIN).getBytes(StandardCharsets.UTF_8));
        return McpClient.sync(HttpClientMcpTransport.builder("http://localhost:" + port + "/services/mcp/" + DESK)
                                                    .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                                            (request, headers, context) -> headers.set("Authorization", basic)))
                                                    .build())
                        .build();
    }

    /** Generates, publishes and compiles a project; no problem of it is left. */
    private void deploy(String project, String intent) {
        writeProjectFile(project, "app.intent", intent);
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + project + "&path=app.intent")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        assertThat(plan.get()).isNotEmpty();
        for (Map<String, Object> codeGeneration : plan.get()) {
            assertEquals(Boolean.TRUE, codeGeneration.get("generated"),
                    "generating code from " + codeGeneration.get("path") + " failed: " + codeGeneration.get("error"));
        }
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + project + "/")
                                                 .then()
                                                 .statusCode(200));
        // a scheduled pass may have compiled a half-copied project: the next one heals what it reported
        restAssuredExecutor.execute(() -> {
            synchronizationProcessor.forceProcessSynchronizers();
            given().when()
                   .get("/services/ide/problems")
                   .then()
                   .statusCode(200)
                   .body("findAll { it.location.startsWith('/" + project + "/') }", empty());
        }, TIMEOUT_SECONDS);
    }

    private void writeProjectFile(String project, String relativePath, String content) {
        String path = projectPath(project) + "/" + relativePath;
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String projectPath(String project) {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + project;
    }

    @AfterEach
    void cleanup() {
        for (String project : List.of(DESK, LEDGER, YEARS)) {
            if (!repository.hasCollection(projectPath(project))) {
                continue;
            }
            restAssuredExecutor.execute(() -> given().when()
                                                     .delete("/services/ide/publisher/" + WORKSPACE + "/" + project)
                                                     .then()
                                                     .statusCode(greaterThanOrEqualTo(200)));
            repository.removeCollection(projectPath(project));
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
