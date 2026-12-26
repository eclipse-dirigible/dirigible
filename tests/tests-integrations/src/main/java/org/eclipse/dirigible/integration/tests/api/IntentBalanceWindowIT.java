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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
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

import io.restassured.common.config.NumberReturnType;
import io.restassured.config.JsonConfig;
import io.restassured.config.RestAssuredConfig;

/**
 * The {@code kind: balance} reports read no line dated after their window (dirigible #9243),
 * generated, published and read over HTTP on the database the suite runs on: the trial balance, the
 * balances of a counterparty, a cash movement whose filter is an {@code OR}, and the general
 * ledger. Entries booked after the window change neither rows nor totals nor the count, and an
 * account used only after it is not listed. An entry whose counter side totals zero is counted once
 * in the general ledger, and its cash is in the cash-flow statement.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentBalanceWindowIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "balwindow";
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String REPORTS = "/services/java/" + PROJECT + "/gen/";
    private static final String TRIAL_BALANCE = REPORTS + "trialbalance/api/reports/TrialBalanceController";
    private static final String CUSTOMER_BALANCES = REPORTS + "customerbalances/api/reports/CustomerBalancesController";
    private static final String CASH_MOVEMENT = REPORTS + "cashmovement/api/reports/CashMovementController";
    private static final String GENERAL_LEDGER = REPORTS + "generalledger/api/reports/GeneralLedgerController";
    private static final String CASH_FLOW = REPORTS + "cashflow/api/reports/CashFlowController";
    private static final List<String> BALANCES = List.of(TRIAL_BALANCE, CUSTOMER_BALANCES, CASH_MOVEMENT, GENERAL_LEDGER);
    private static final long TIMEOUT_SECONDS = 90;
    private static final RestAssuredConfig EXACT = RestAssuredConfig.config()
                                                                    .jsonConfig(JsonConfig.jsonConfig()
                                                                                          .numberReturnType(NumberReturnType.BIG_DECIMAL));

    private static final Map<String, Object> JANUARY = Map.of("fromDate", "2026-01-01", "toDate", "2026-01-31");

    private static final String INTENT = """
            name: balwindow
            description: a balance reads the lines up to the end of its window

            entities:
              - name: Account
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, required: true, length: 20 }
              - name: Customer
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 40 }
              - name: JournalEntry
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: entryDate, type: date }
              - name: JournalEntryItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: JournalEntry, kind: manyToOne, to: JournalEntry }
                  - { name: Account, kind: manyToOne, to: Account, required: true }
                  - { name: Customer, kind: manyToOne, to: Customer }

            reports:
              - name: TrialBalance
                kind: balance
                source: JournalEntryItem
                date: JournalEntry.entryDate
                debit: debit
                credit: credit
                dimensions: [Account.code]
              - name: CustomerBalances
                kind: balance
                source: JournalEntryItem
                date: JournalEntry.entryDate
                debit: debit
                credit: credit
                dimensions: [Customer.name]
                filter: "Account.code == '411'"
              - name: CashMovement
                kind: balance
                source: JournalEntryItem
                date: JournalEntry.entryDate
                debit: debit
                credit: credit
                dimensions: [Account.code]
                filter: "Account.code == '501' OR Account.code == '503'"
              - name: GeneralLedger
                kind: balance
                source: JournalEntryItem
                date: JournalEntry.entryDate
                debit: debit
                credit: credit
                dimensions: [Account.code]
                correspondence: Account.code
              - name: CashFlow
                kind: statement
                source: JournalEntryItem
                date: JournalEntry.entryDate
                debit: debit
                credit: credit
                account: Account.code
                cashAccounts: "50*"
                lines:
                  - { code: IN,    label: Receipts from customers, accounts: "41*", measure: periodCredit }
                  - { code: OUT,   label: Payments to customers,   accounts: "41*", measure: periodDebit }
                  - { code: SALES, label: Cash sales,              accounts: "70*", measure: periodCredit }
                  - { code: NET,   label: Net cash flow,           sum: [IN, SALES], less: [OUT] }
            """;

    @Autowired
    private IRepository repository;
    @Autowired
    private RestAssuredExecutor restAssuredExecutor;
    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void entries_after_the_window_change_nothing_and_list_no_account() {
        generateAndPublish();
        int customers = account("411");
        int sales = account("701");
        int cash = account("501");
        int bank = account("503");
        int acme = createRecord(API + "/customer/CustomerController", "{\"Name\":\"Acme\"}");
        int later = createRecord(API + "/customer/CustomerController", "{\"Name\":\"Later\"}");
        book("\"2025-12-31\"", customers, sales, acme, 30);
        book("\"2026-01-01\"", customers, sales, acme, 100);
        // The last day of the window belongs to it.
        book("\"2026-01-31\"", cash, customers, acme, 60);

        Map<String, List<Map<String, Object>>> before = new LinkedHashMap<>();
        for (String report : BALANCES) {
            before.put(report, search(report, JANUARY));
        }
        Map<String, Object> receivables = row(before.get(TRIAL_BALANCE), "Account Code", "411");
        assertAmount("30", receivables, "Opening Debit");
        assertAmount("100", receivables, "Debit");
        assertAmount("60", receivables, "Credit");
        assertAmount("130", receivables, "Closing Debit");
        assertAmount("60", receivables, "Closing Credit");
        assertAmount("130", row(before.get(CUSTOMER_BALANCES), "Customer Name", "Acme"), "Closing Debit");
        assertAmount("60", row(before.get(CASH_MOVEMENT), "Account Code", "501"), "Debit");

        // The first day after the window; an account and a customer used only there; an entry without a
        // date.
        book("\"2026-02-01\"", customers, sales, later, 7);
        book("\"2026-06-30\"", bank, customers, acme, 9);
        book("null", bank, sales, later, 11);

        for (String report : BALANCES) {
            assertEquals(before.get(report), search(report, JANUARY), report);
            assertEquals(before.get(report)
                               .size(),
                    count(report, JANUARY), report + ": the count agrees with the rows");
            assertEquals(before.get(report), post(report + "/export", JANUARY, "$"), report + ": the export agrees with the rows");
        }
        assertEquals(List.of("411", "501", "701"), values(before.get(TRIAL_BALANCE), "Account Code"));
        // What a dashboard tile over the report reads: one total, and the count of the rows it matches.
        Map<String, Object> total = new LinkedHashMap<>(JANUARY);
        total.put("column", "Closing Debit");
        assertEquals(0,
                new BigDecimal("190").compareTo(new BigDecimal(String.valueOf(this.<Object>post(TRIAL_BALANCE + "/sum", total, "sum")))));
        Map<String, Object> bankOnly = new LinkedHashMap<>(JANUARY);
        bankOnly.put("conditions", List.of(Map.of("column", "Account Code", "operator", "EQ", "value", "503")));
        assertEquals(0, count(TRIAL_BALANCE, bankOnly));

        // An open end reads every dated line, so the account used later is listed there.
        List<Map<String, Object>> open = search(TRIAL_BALANCE, Map.of("fromDate", "2026-01-01"));
        assertEquals(List.of("411", "501", "503", "701"), values(open, "Account Code"));
        assertAmount("9", row(open, "Account Code", "503"), "Debit");
        assertAmount("107", row(open, "Account Code", "411"), "Debit");
        assertEquals(4, count(TRIAL_BALANCE, Map.of()));

        // An open start leaves nothing to open with; the end still bounds the accounts listed.
        List<Map<String, Object>> fromTheStart = search(TRIAL_BALANCE, Map.of("toDate", "2026-01-31"));
        assertEquals(List.of("411", "501", "701"), values(fromTheStart, "Account Code"));
        assertAmount("0", row(fromTheStart, "Account Code", "411"), "Opening Debit");
        assertAmount("130", row(fromTheStart, "Account Code", "411"), "Debit");

        // A window given backwards still opens with everything before its fromDate.
        List<Map<String, Object>> backwards = search(TRIAL_BALANCE, Map.of("fromDate", "2026-03-01", "toDate", "2026-01-31"));
        assertAmount("137", row(backwards, "Account Code", "411"), "Opening Debit");
        assertAmount("130", row(backwards, "Account Code", "411"), "Closing Debit");
        assertFalse(values(backwards, "Account Code").contains("503"), "an account used after both dates is not listed");

        // The debit facing a credit and its reversal in one entry counts once, facing no account (#9839).
        int supplies = account("601");
        int entry = createRecord(API + "/journalentry/JournalEntryController", "{\"EntryDate\":\"2026-08-10\"}");
        String line = "{\"JournalEntry\":" + entry + ",\"Customer\":" + acme + ",\"Account\":";
        String items = API + "/journalentryitem/JournalEntryItemController";
        createRecord(items, line + supplies + ",\"Debit\":5}");
        createRecord(items, line + account("453") + ",\"Credit\":2}");
        createRecord(items, line + account("603") + ",\"Credit\":-2}");
        List<Map<String, Object>> august = search(GENERAL_LEDGER, Map.of("fromDate", "2026-08-01", "toDate", "2026-08-31"));
        assertEquals(1, Collections.frequency(values(august, "Account Code"), "601"), "one row for the account: " + august);
        Map<String, Object> faced = row(august, "Account Code", "601");
        assertNull(faced.get("Correspondent Account Code"));
        assertAmount("5", faced, "Debit");

        // The cash of an entry whose sides both total zero is attributed to the postings beside it, so
        // the statement adds up to the change in the cash accounts (#9856).
        int refund = createRecord(API + "/journalentry/JournalEntryController", "{\"EntryDate\":\"2026-09-10\"}");
        line = "{\"JournalEntry\":" + refund + ",\"Customer\":" + acme + ",\"Account\":";
        createRecord(items, line + cash + ",\"Debit\":5}");
        createRecord(items, line + customers + ",\"Debit\":-5}");
        createRecord(items, line + sales + ",\"Credit\":2}");
        createRecord(items, line + sales + ",\"Credit\":-2}");
        Map<String, Object> september = Map.of("fromDate", "2026-09-01", "toDate", "2026-09-30");
        List<Map<String, Object>> flows = search(CASH_FLOW, september);
        assertAmount("5", row(flows, "Code", "IN"), "Amount");
        assertAmount("0", row(flows, "Code", "OUT"), "Amount");
        assertAmount("0", row(flows, "Code", "SALES"), "Amount");
        assertAmount("5", row(flows, "Code", "NET"), "Amount");
        assertAmount("5", row(search(CASH_MOVEMENT, september), "Account Code", "501"), "Debit");
        // 60 in January and 9 in June, with this one's 5.
        assertAmount("74", row(search(CASH_FLOW, Map.of("fromDate", "2026-01-01", "toDate", "2026-12-31")), "Code", "NET"), "Amount");
    }

    private int account(String code) {
        return createRecord(API + "/account/AccountController", "{\"Code\":\"" + code + "\"}");
    }

    /** An entry of two lines, both carrying the customer. */
    private void book(String date, int debited, int credited, int customer, int amount) {
        int entry = createRecord(API + "/journalentry/JournalEntryController", "{\"EntryDate\":" + date + "}");
        String items = API + "/journalentryitem/JournalEntryItemController";
        String line = "{\"JournalEntry\":" + entry + ",\"Customer\":" + customer + ",\"Account\":";
        createRecord(items, line + debited + ",\"Debit\":" + amount + "}");
        createRecord(items, line + credited + ",\"Credit\":" + amount + "}");
    }

    /** The report's rows for a window. */
    private List<Map<String, Object>> search(String report, Map<String, Object> filter) {
        return post(report + "/search", filter, "$");
    }

    private int count(String report, Map<String, Object> filter) {
        Number count = post(report + "/count", filter, "count");
        return count.intValue();
    }

    @SuppressWarnings("unchecked")
    private <T> T post(String path, Map<String, Object> body, String answer) {
        AtomicReference<Object> value = new AtomicReference<>();
        restAssuredExecutor.execute(() -> value.set(given().config(EXACT)
                                                           .contentType("application/json")
                                                           .body(body)
                                                           .when()
                                                           .post(path)
                                                           .then()
                                                           .statusCode(200)
                                                           .extract()
                                                           .jsonPath()
                                                           .get(answer)),
                TIMEOUT_SECONDS);
        if (value.get() instanceof List<?> rows) {
            return (T) rows.stream()
                           .sorted(Comparator.comparing(String::valueOf))
                           .toList();
        }
        return (T) value.get();
    }

    private static List<String> values(List<Map<String, Object>> rows, String column) {
        return rows.stream()
                   .map(row -> String.valueOf(row.get(column)))
                   .sorted()
                   .toList();
    }

    private static Map<String, Object> row(List<Map<String, Object>> rows, String column, String value) {
        return rows.stream()
                   .filter(row -> value.equals(row.get(column)))
                   .findFirst()
                   .orElseThrow(() -> new AssertionError("no row [" + value + "] in " + rows));
    }

    private static void assertAmount(String expected, Map<String, Object> row, String column) {
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(String.valueOf(row.get(column)))),
                column + " of " + row + " should be " + expected);
    }

    private void generateAndPublish() {
        String path = projectPath() + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(INTENT.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, INTENT.getBytes(StandardCharsets.UTF_8));
        }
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
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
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

    private static String projectPath() {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    }

    @AfterEach
    void cleanup() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(both(greaterThanOrEqualTo(200)).and(lessThan(300))));
        if (repository.hasCollection(projectPath())) {
            repository.removeCollection(projectPath());
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
