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
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.IntFunction;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.data.store.java.store.JavaEntityStore;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.engine.java.controller.ControllerInvoker;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import io.restassured.response.Response;

/**
 * A create naming the parents of a document whose approval is still being posted saves (dirigible
 * #9483).
 *
 * <p>
 * One client, one call after another: create a bill for a company, a supplier and a currency, add
 * its item (the bill's total is a roll-up), approve it, and at once create the next bill of the
 * same parents. The approval is posted asynchronously into four documents, and each posting names
 * the bill's parents in another order than the bill does - its header the currency and the
 * supplier, its lines, after a slow step, the company. The reference check of a write locks the
 * rows it names, and on H2 that lock is exclusive, so the create and the postings deadlock; H2
 * rolls back the youngest transaction, which is the create every time - each repeat of it is
 * younger still. The create lost to one posting after another and spent its five attempts while
 * they still ran: 409 "changed by another write" on a record nothing else writes. It must save,
 * every posting must be booked and the roll-ups must add up.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentCreateAfterApprovalIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "approvenext";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String COMPANIES = API + "/company/CompanyController";
    private static final String SUPPLIERS = API + "/supplier/SupplierController";
    private static final String CURRENCIES = API + "/currency/CurrencyController";
    private static final String BILLS = API + "/bill/BillController";
    private static final String ITEMS = API + "/bill/BillItemController";
    private static final String CREDIT_NOTES = API + "/creditnote/CreditNoteController";
    private static final String CLAIMS = API + "/claim/ClaimController";
    private static final String CLAIM_LINES = API + "/claim/ClaimLineController";
    private static final String TRANSITIONS = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/";
    private static final long TIMEOUT_SECONDS = 90;
    private static final long DERIVED_WRITES_TIMEOUT_SECONDS = 120;
    private static final int ROUNDS = 6;

    /**
     * The documents the approval of a bill posts, each by its own asynchronous posting: a journal
     * entry, a payables register row, an accrual and a notice.
     */
    private static final List<String> POSTED = List.of("Entry", "Payable", "Accrual", "Notice");

    private static final String INTENT_YAML = """
            name: approvenext
            description: a create naming the parents of a document whose approval is still being posted

            entities:
              - name: BillStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Company
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: name,  type: string, length: 50 }
                  - { name: bills, type: integer, readOnly: true }
              - name: Supplier
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: name,    type: string, length: 50 }
                  - { name: balance, type: decimal, precision: 18, scale: 2, readOnly: true }
              - name: Currency
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 3 }
              # The create names its company, then its supplier and its currency. An approved bill is
              # frozen, so a PUT of one is the locked update (#8109).
              - name: Bill
                immutableWhen: "Status == 2"
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: note,  type: string, length: 50 }
                  - { name: total, type: decimal, precision: 18, scale: 2, readOnly: true }
                relations:
                  - { name: Company,  kind: manyToOne, to: Company, required: true }
                  - { name: Supplier, kind: manyToOne, to: Supplier, required: true }
                  - { name: Currency, kind: manyToOne, to: Currency, required: true }
                  - { name: Status,   kind: manyToOne, to: BillStatus, function: EntityStatus, init: 1 }
              - name: BillItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }
              # Two creates that open a unit of their own around the reference check (#9618): an entity
              # with a gated duplicate check, and a document line, which moves its header's total.
              - name: CreditNote
                checks:
                  - { kind: duplicate, fields: [Supplier, reference], status: Approved, among: [Approved], severity: error,
                      message: "This credit note is already approved: {match}" }
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: reference, type: string, length: 50 }
                relations:
                  - { name: Company,  kind: manyToOne, to: Company, required: true }
                  - { name: Supplier, kind: manyToOne, to: Supplier, required: true }
                  - { name: Currency, kind: manyToOne, to: Currency, required: true }
                  - { name: Status,   kind: manyToOne, to: BillStatus, function: EntityStatus, init: 1 }
              - name: Claim
                function: Document
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2, aggregate: true }
              - name: ClaimLine
                function: DocumentItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Claim,    kind: manyToOne, to: Claim, composition: true, required: true }
                  - { name: Company,  kind: manyToOne, to: Company, required: true }
                  - { name: Supplier, kind: manyToOne, to: Supplier, required: true }
                  - { name: Currency, kind: manyToOne, to: Currency, required: true }
            %s
            transitions:
              - { name: ApproveBill, forEntity: Bill, from: [1], setStatus: 2, label: Approve }
              - { name: ApproveCreditNote, forEntity: CreditNote, from: [1], setStatus: 2, label: Approve }

            rollups:
              - { name: billTotal,       entity: BillItem, via: Bill,     field: total,   op: sum, of: amount }
              - { name: supplierBalance, entity: Bill,     via: Supplier, field: balance, op: sum, of: total }
              - { name: companyBills,    entity: Bill,     via: Company,  field: bills,   op: count }

            postings:
            %s
            seeds:
              - name: bill-statuses
                entity: BillStatus
                rows:
                  - { id: 1, name: Draft }
                  - { id: 2, name: Approved }
            """.formatted(POSTED.stream()
                                .map(IntentCreateAfterApprovalIT::postedEntities)
                                .collect(Collectors.joining()),
            POSTED.stream()
                  .map(IntentCreateAfterApprovalIT::posting)
                  .collect(Collectors.joining()));

    /**
     * A posted document names the bill's parents in another order than the bill does: its header the
     * currency and the supplier, each of its lines - after a slow step - the company.
     */
    private static String postedEntities(String name) {
        return """
                  - name: %1$s
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Currency, kind: manyToOne, to: Currency }
                      - { name: Supplier, kind: manyToOne, to: Supplier }
                      - { name: Bill,     kind: manyToOne, to: Bill }
                  - name: %1$sLine
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal, precision: 18, scale: 2 }
                      - { name: memo,   type: string, length: 20, calculatedActionOnCreate: custom.SlowLineAction }
                    relations:
                      - { name: %1$s,    kind: manyToOne, to: %1$s, composition: true, required: true }
                      - { name: Company, kind: manyToOne, to: Company }
                """.formatted(name);
    }

    private static String posting(String name) {
        return """
                  - name: post%1$s
                    event: { onTransition: Bill, when: "Status == 2" }
                    creates: %1$s
                    backReference: Bill
                    map: { Supplier: Supplier, Currency: Currency }
                    items:
                      - { amount: "Total", Company: "Company" }
                      - { amount: "Total", Company: "Company" }
                """.formatted(name);
    }

    /** The postings' slow step: inside the posting's transaction, before the line locks the company. */
    private static final String SLOW_LINE_ACTION = """
            package custom;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.db.CalculatedField;

            @Component
            public class SlowLineAction implements CalculatedField<Object, String> {

                @Override
                public String calculate(Object line) {
                    try {
                        Thread.sleep(700);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    return "posted";
                }
            }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    /**
     * The loggers that say why a write was refused (with its cause) and that a deadlock victim was run
     * again - both at DEBUG - and their levels before this test.
     */
    private final Map<Logger, Level> diagnostics = new LinkedHashMap<>();

    @BeforeEach
    void logRefusalsAndRepeats() {
        for (String name : List.of(ControllerInvoker.class.getName(), JavaEntityStore.class.getName())) {
            Logger logger = (Logger) LoggerFactory.getLogger(name);
            diagnostics.put(logger, logger.getLevel());
            logger.setLevel(Level.DEBUG);
        }
    }

    @Test
    void the_next_document_of_the_same_parents_saves_while_the_previous_approval_is_posted() {
        deploy();
        int company = create(COMPANIES, "{\"Name\":\"Home\"}");
        int supplier = create(SUPPLIERS, "{\"Name\":\"ACME\"}");
        int currency = create(CURRENCIES, "{\"Code\":\"EUR\"}");
        Map<String, Integer> before = postedCounts();
        String bill = bill(company, supplier, currency);

        List<String> refused = new ArrayList<>();
        int previous = create(BILLS, bill);
        for (int round = 1; round <= ROUNDS; round++) {
            approve(previous);
            Response next = restAssuredExecutor.executeWithResult(() -> given().contentType("application/json")
                                                                               .body(bill)
                                                                               .post(BILLS));
            if (next.statusCode() != 200) {
                refused.add("round " + round + ": POST bill answered " + next.statusCode() + " " + next.body()
                                                                                                       .asString());
                previous = create(BILLS, bill);
            } else {
                previous = next.path("Id");
            }
        }
        assertEquals(List.of(), refused, "a create naming the parents of the previous, approved bill was refused");
        awaitPostings(supplier, before);
    }

    /**
     * The locked update of a generated controller (#9521): a draft moved onto the parents of the bill
     * just approved, while its postings run, locks those parents in its own reference check - inside
     * the unit the controller opened, not the repository.
     */
    @Test
    void a_draft_moved_onto_the_same_parents_saves_while_the_previous_approval_is_posted() {
        deploy();
        int company = create(COMPANIES, "{\"Name\":\"Home\"}");
        int supplier = create(SUPPLIERS, "{\"Name\":\"ACME\"}");
        int currency = create(CURRENCIES, "{\"Code\":\"EUR\"}");
        Map<String, Integer> before = postedCounts();
        int otherCompany = create(COMPANIES, "{\"Name\":\"Branch\"}");
        int otherSupplier = create(SUPPLIERS, "{\"Name\":\"Other\"}");
        int otherCurrency = create(CURRENCIES, "{\"Code\":\"USD\"}");
        String bill = bill(company, supplier, currency);

        List<String> refused = new ArrayList<>();
        for (int round = 1; round <= ROUNDS; round++) {
            int approved = create(BILLS, bill);
            int draft = create(BILLS, bill(otherCompany, otherSupplier, otherCurrency));
            approve(approved);
            String moved = "{\"Id\":" + draft + ",\"Note\":\"moved\",\"Company\":" + company + ",\"Supplier\":" + supplier
                    + ",\"Currency\":" + currency + "}";
            Response update = restAssuredExecutor.executeWithResult(() -> given().contentType("application/json")
                                                                                 .body(moved)
                                                                                 .put(BILLS + "/" + draft));
            if (update.statusCode() != 200) {
                refused.add("round " + round + ": PUT bill answered " + update.statusCode() + " " + update.body()
                                                                                                          .asString());
            }
        }
        assertEquals(List.of(), refused, "an update naming the parents of the previous, approved bill was refused");
        awaitPostings(supplier, before);
    }

    /**
     * The create of an entity with a status-gated duplicate check (#9618): its save opens a unit around
     * the reference check, so that one is what has to repeat.
     */
    @Test
    void a_record_with_a_gated_duplicate_check_saves_while_the_previous_approval_is_posted() {
        createWhilePosting(round -> CREDIT_NOTES, (round, parents) -> "{\"Reference\":\"CN-" + round + "\"," + parents + "}");
        assertEquals(ROUNDS, count("CreditNote") - countedBefore, "every credit note is stored once");
    }

    /** The create of a document line (#9618), one unit with the header total it moves. */
    @Test
    void a_document_line_saves_while_the_previous_approval_is_posted() {
        AtomicInteger claim = new AtomicInteger();
        createWhilePosting(round -> {
            if (round == 1) {
                claim.set(create(CLAIMS, "{}"));
            }
            return CLAIM_LINES;
        }, (round, parents) -> "{\"Amount\":1,\"Claim\":" + claim.get() + "," + parents + "}");
        awaitBody(CLAIMS + "/" + claim.get(), "Amount", (float) ROUNDS);
    }

    /** The credit notes an earlier test method left behind - the tables outlive the project. */
    private int countedBefore;

    private void createWhilePosting(IntFunction<String> controller, BiFunction<Integer, String, String> body) {
        deploy();
        int company = create(COMPANIES, "{\"Name\":\"Home\"}");
        int supplier = create(SUPPLIERS, "{\"Name\":\"ACME\"}");
        int currency = create(CURRENCIES, "{\"Code\":\"EUR\"}");
        countedBefore = count("CreditNote");
        Map<String, Integer> before = postedCounts();
        String parents = "\"Company\":" + company + ",\"Supplier\":" + supplier + ",\"Currency\":" + currency;

        List<String> refused = new ArrayList<>();
        for (int round = 1; round <= ROUNDS; round++) {
            String target = controller.apply(round);
            String record = body.apply(round, parents);
            approve(create(BILLS, bill(company, supplier, currency)));
            Response created = restAssuredExecutor.executeWithResult(() -> given().contentType("application/json")
                                                                                  .body(record)
                                                                                  .post(target));
            if (created.statusCode() != 200) {
                refused.add("round " + round + ": POST " + target + " answered " + created.statusCode() + " " + created.body()
                                                                                                                       .asString());
            }
        }
        assertEquals(List.of(), refused, "a create naming the parents of the previous, approved bill was refused");
        awaitPostings(supplier, before);
    }

    private int count(String entity) {
        AtomicInteger count = new AtomicInteger();
        restAssuredExecutor.execute(() -> count.set(given().get(countOf(entity))
                                                           .then()
                                                           .statusCode(200)
                                                           .extract()
                                                           .path("count")),
                TIMEOUT_SECONDS);
        return count.get();
    }

    private Map<String, Integer> postedCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String posted : POSTED) {
            restAssuredExecutor.execute(() -> counts.put(posted, given().when()
                                                                        .get(countOf(posted))
                                                                        .then()
                                                                        .statusCode(200)
                                                                        .extract()
                                                                        .path("count")),
                    TIMEOUT_SECONDS);
        }
        return counts;
    }

    private static String countOf(String posted) {
        return API + "/" + posted.toLowerCase() + "/" + posted + "Controller/count";
    }

    private void deploy() {
        write(PROJECT_PATH + "/custom/SlowLineAction.java", SLOW_LINE_ACTION);
        write(PROJECT_PATH + "/app.intent", INTENT_YAML);
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private static String bill(int company, int supplier, int currency) {
        return "{\"Note\":\"bill\",\"Company\":" + company + ",\"Supplier\":" + supplier + ",\"Currency\":" + currency + "}";
    }

    /** Gives the bill its item, waits for the roll-up of its total, and approves it. */
    private void approve(int bill) {
        create(ITEMS, "{\"Amount\":1,\"Bill\":" + bill + "}");
        awaitBody(BILLS + "/" + bill, "Total", 1.0f);
        transition("ApproveBill", bill);
    }

    /**
     * Every approval is booked by every posting, and the approved totals reach the supplier. The tables
     * outlive the project between the test methods, so the counts are taken from where the test found
     * them.
     */
    private void awaitPostings(int supplier, Map<String, Integer> before) {
        for (String posted : POSTED) {
            awaitBody(countOf(posted), "count", before.get(posted) + ROUNDS);
        }
        awaitBody(SUPPLIERS + "/" + supplier, "Balance", (float) ROUNDS);
    }

    private void awaitBody(String path, String property, Object expected) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(path)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(property, equalTo(expected)),
                DERIVED_WRITES_TIMEOUT_SECONDS);
    }

    private void transition(String name, int id) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + id + "}")
                                                 .when()
                                                 .post(TRANSITIONS + name + "Transition/run")
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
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
        diagnostics.forEach(Logger::setLevel);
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
