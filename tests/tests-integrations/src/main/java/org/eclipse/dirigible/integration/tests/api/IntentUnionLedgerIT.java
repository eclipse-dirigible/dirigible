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
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * dirigible #9336: an account card ({@code kind: ledger}) over a {@code union:} of the posted lines
 * and an opening-balance register keyed by fiscal year, end to end - generated, compiled, published
 * and called over HTTP against the database the suite runs on. A window starting on 1 January opens
 * with the year's register rows and everything posted before it, a mid-year window with those and
 * the lines posted since, and the running balance is continuous across the two members. The account
 * analysis over the same union (dirigible #9567) shows each posted line's entry number, document
 * number, note and counter-accounts, and NULL where the register has none. The general ledger over
 * it ({@code kind: balance} with {@code correspondence:}) splits each posted line over the accounts
 * it faced, shows the register without a counter-account, and adds up to the trial balance.
 */
class IntentUnionLedgerIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "union-ledger";
    private static final String MODEL = "books";
    private static final String CARD = "/services/java/" + PROJECT + "/gen/accountcard/api/reports/AccountCardController";
    private static final String ANALYSIS = "/services/java/" + PROJECT + "/gen/accountanalysis/api/reports/AccountAnalysisController";
    private static final String TRIAL_BALANCE = "/services/java/" + PROJECT + "/gen/trialbalance/api/reports/TrialBalanceController";
    private static final String GENERAL_LEDGER = "/services/java/" + PROJECT + "/gen/generalledger/api/reports/GeneralLedgerController";
    private static final List<String> TOTALS =
            List.of("Opening Debit", "Opening Credit", "Debit", "Credit", "Closing Debit", "Closing Credit");

    private static final String INTENT = """
            name: books
            description: account card over the posted lines and an opening register

            entities:
              - name: Account
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, required: true, length: 20 }
              - name: JournalEntry
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: entryDate, type: date, required: true }
                  - { name: number,         type: integer }
                  - { name: documentNumber, type: string, length: 20 }
              - name: JournalEntryItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                  - { name: note,   type: string, length: 100 }
                relations:
                  - { name: JournalEntry, kind: manyToOne, to: JournalEntry, composition: true, required: true }
                  - { name: Account,      kind: manyToOne, to: Account, required: true }
              - name: OpeningBalance
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: year,   type: integer, required: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                  - { name: documentNumber, type: string, length: 20 }
                relations:
                  - { name: Account, kind: manyToOne, to: Account, required: true }

            reports:
              - name: AccountCard
                kind: ledger
                union:
                  - { source: JournalEntryItem, date: JournalEntry.entryDate, debit: debit, credit: credit,
                      columns: { account: Account } }
                  - { source: OpeningBalance, date: "startOfYear(year)", opening: true, debit: debit, credit: credit,
                      columns: { account: Account } }
                account: account
                columns: [source]
              - name: AccountAnalysis
                kind: ledger
                union:
                  - { source: JournalEntryItem, date: JournalEntry.entryDate, debit: debit, credit: credit,
                      columns: { account: Account, number: JournalEntry.number, documentNumber: JournalEntry.documentNumber,
                                 note: note } }
                  - { source: OpeningBalance, date: "startOfYear(year)", opening: true, debit: debit, credit: credit,
                      columns: { account: Account, documentNumber: documentNumber } }
                account: account
                columns: [source, number, documentNumber, note]
                correspondence: account.code
              - name: TrialBalance
                kind: balance
                union:
                  - { source: JournalEntryItem, date: JournalEntry.entryDate, debit: debit, credit: credit,
                      columns: { account: Account } }
                  - { source: OpeningBalance, date: "startOfYear(year)", opening: true, debit: debit, credit: credit,
                      columns: { account: Account } }
                dimensions: [account.code]
              - name: GeneralLedger
                kind: balance
                union:
                  - { source: JournalEntryItem, date: JournalEntry.entryDate, debit: debit, credit: credit,
                      columns: { account: Account } }
                  - { source: OpeningBalance, date: "startOfYear(year)", opening: true, debit: debit, credit: credit,
                      columns: { account: Account } }
                dimensions: [account.code]
                correspondence: account.code
            """;

    @Autowired
    private IRepository repository;
    @Autowired
    private RestAssuredExecutor restAssuredExecutor;
    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Test
    void the_card_opens_with_the_register_and_runs_its_balance_across_both_members() {
        writeResource("app.intent", INTENT);
        generateProject();
        // The card's Bulgarian catalog, as a translator writes it, keyed as the generated en-US one.
        writeResource("i18n/bg-BG/AccountCard.report.json",
                "{ \"AccountCard-report\": { \"t\": { \"paramFromDate\": \"От дата\", \"paramAccount\": \"Сметка\" } } }");
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        String api = "/services/java/" + PROJECT + "/gen/" + MODEL + "/api";
        int receivables = create(api + "/account/AccountController", "{\"Code\":\"4110\"}");
        int other = create(api + "/account/AccountController", "{\"Code\":\"5010\"}");
        String entries = api + "/journalentry/JournalEntryController";
        int previousYear = create(entries, "{\"EntryDate\":\"2025-12-31\",\"Number\":1,\"DocumentNumber\":\"JV-1\"}");
        int newYearsDay = create(entries, "{\"EntryDate\":\"2026-01-01\",\"Number\":2,\"DocumentNumber\":\"JV-2\"}");
        int march = create(entries, "{\"EntryDate\":\"2026-03-15\",\"Number\":3,\"DocumentNumber\":\"JV-3\"}");
        String items = api + "/journalentry/JournalEntryItemController";
        create(items, item(previousYear, receivables, "\"Debit\":30,\"Note\":\"carried\""));
        create(items, item(newYearsDay, receivables, "\"Debit\":70"));
        create(items, item(march, receivables, "\"Debit\":500,\"Note\":\"sale\""));
        create(items, item(march, other, "\"Credit\":200"));
        create(items, item(march, receivables, "\"Credit\":25,\"Note\":\"discount\""));
        String register = api + "/openingbalance/OpeningBalanceController";
        create(register, "{\"Year\":2026,\"Account\":" + receivables + ",\"Debit\":1000,\"DocumentNumber\":\"OB-2026\"}");
        create(register, "{\"Year\":2026,\"Account\":" + other + ",\"Credit\":400,\"DocumentNumber\":\"OB-2026\"}");
        create(register, "{\"Year\":2027,\"Account\":" + receivables + ",\"Debit\":9999}");
        int capital = create(api + "/account/AccountController", "{\"Code\":\"1010\"}");
        create(register, "{\"Year\":2026,\"Account\":" + capital + ",\"Credit\":250}");

        // A window starting on 1 January opens with the register row dated then and the year before.
        List<Map<String, Object>> january = card("2026-01-01", "2026-12-31", receivables);
        assertBalances(List.of("1030", "1100", "1600", "1575", "1575"), january);
        assertEquals(List.of("Opening balance", "Closing balance"), List.of(january.get(0)
                                                                                   .get("Line"),
                january.get(4)
                       .get("Line")));
        assertAmount("570", january.get(4), "Debit");
        assertAmount("25", january.get(4), "Credit");

        // A mid-year window adds the line posted on 1 January to the opening.
        assertBalances(List.of("1100", "1600", "1575", "1575"), card("2026-02-01", "2026-12-31", receivables));

        // A window reaching back before the register's date lists its row, ahead of that day's posted line.
        List<Map<String, Object>> wide = card("2025-06-01", "2026-12-31", receivables);
        assertBalances(List.of("0", "30", "1030", "1100", "1600", "1575", "1575"), wide);
        assertEquals(List.of("JournalEntryItem", "OpeningBalance", "JournalEntryItem"), List.of(wide.get(1)
                                                                                                    .get("Source"),
                wide.get(2)
                    .get("Source"),
                wide.get(3)
                    .get("Source")));

        // Another account carries its own register row as its opening.
        assertBalances(List.of("-400", "-600", "-600"), card("2026-01-01", "2026-12-31", other));

        // The analysis over the same union (#9567): the posted lines carry their entry's number and
        // document
        // number, their note and the accounts of the other side of their entry; the register row only its
        // own
        // document number, and the framing rows nothing.
        List<Map<String, Object>> analysis = report(ANALYSIS, "2025-06-01", "2026-12-31", receivables);
        assertBalances(List.of("0", "30", "1030", "1100", "1600", "1575", "1575"), analysis);
        assertCells(Arrays.asList("Opening balance", null, null, null, null, null), analysis.get(0));
        assertCells(Arrays.asList(null, "JournalEntryItem", 1, "JV-1", "carried", null), analysis.get(1));
        assertCells(Arrays.asList(null, "OpeningBalance", null, "OB-2026", null, null), analysis.get(2));
        assertCells(Arrays.asList(null, "JournalEntryItem", 2, "JV-2", null, null), analysis.get(3));
        assertCells(Arrays.asList(null, "JournalEntryItem", 3, "JV-3", "sale", "4110, 5010"), analysis.get(4));
        assertCells(Arrays.asList(null, "JournalEntryItem", 3, "JV-3", "discount", "4110"), analysis.get(5));
        assertCells(Arrays.asList("Closing balance", null, null, null, null, null), analysis.get(6));
        // A window opening with the register carries it in the opening row, which shows no document.
        List<Map<String, Object>> fromJanuary = report(ANALYSIS, "2026-01-01", "2026-12-31", other);
        assertBalances(List.of("-400", "-600", "-600"), fromJanuary);
        assertCells(Arrays.asList("Opening balance", null, null, null, null, null), fromJanuary.get(0));
        assertCells(Arrays.asList(null, "JournalEntryItem", 3, "JV-3", null, "4110"), fromJanuary.get(1));

        assertGeneralLedger();

        // A credit and its reversal in one entry (#9839): the debit counts once, facing no account, as in
        // the plain balance. The account card still names the accounts of the other side.
        int supplies = create(api + "/account/AccountController", "{\"Code\":\"6010\"}");
        int vat = create(api + "/account/AccountController", "{\"Code\":\"4531\"}");
        int costs = create(api + "/account/AccountController", "{\"Code\":\"6030\"}");
        int reversed = create(entries, "{\"EntryDate\":\"2026-04-10\",\"Number\":4,\"DocumentNumber\":\"JV-4\"}");
        create(items, item(reversed, supplies, "\"Debit\":5"));
        create(items, item(reversed, vat, "\"Credit\":2"));
        create(items, item(reversed, costs, "\"Credit\":-2"));
        Map<String, String> ledger = generalLedger("2026-04-01", "2026-04-30");
        ledger.keySet()
              .removeIf(row -> !row.matches("(6010|4531|6030) / .*"));
        assertEquals(Map.of("6010 / -", "0.00 0.00 5.00 0.00 5.00 0.00", //
                "4531 / 6010", "0.00 0.00 0.00 2.00 0.00 2.00", //
                "6030 / 6010", "0.00 0.00 0.00 -2.00 0.00 -2.00"), ledger);
        assertEquals(totalsByAccount(TRIAL_BALANCE, "2026-04-01", "2026-04-30"),
                totalsByAccount(GENERAL_LEDGER, "2026-04-01", "2026-04-30"), "the buckets of each account add up to its balance");
        assertCells(Arrays.asList(null, "JournalEntryItem", 4, "JV-4", null, "4531, 6030"),
                report(ANALYSIS, "2026-04-01", "2026-04-30", supplies).get(1));

        // An unreadable parameter is named in the reader's language, as the page labels its input (#9617).
        assertRefusedInBulgarian("fromDate", "„abc“ не е валидна стойност за „От дата“");
        assertRefusedInBulgarian("account", "„abc“ не е валидна стойност за „Сметка“");
    }

    /** The general ledger over the union against the trial balance over the same one. */
    private void assertGeneralLedger() {
        // From New Year the register is in the opening totals, facing no account - beside the entries with
        // nothing on the counter side - and March's debit of 500 splits over the 200 and the 25 it faced.
        assertEquals(Map.of("4110 / -", "1030.00 0.00 70.00 0.00 1100.00 0.00", //
                "4110 / 5010", "0.00 0.00 444.44 0.00 444.44 0.00", //
                "4110 / 4110", "0.00 0.00 55.56 25.00 55.56 25.00", //
                "5010 / -", "0.00 400.00 0.00 0.00 0.00 400.00", //
                "5010 / 4110", "0.00 0.00 0.00 200.00 0.00 200.00", //
                "1010 / -", "0.00 250.00 0.00 0.00 0.00 250.00"), generalLedger("2026-01-01", "2026-12-31"));
        // The year before does not see the register.
        assertEquals(Map.of("4110 / -", "0.00 0.00 30.00 0.00 30.00 0.00"), generalLedger("2025-01-01", "2025-12-31"));

        for (String[] window : new String[][] {{"2026-01-01", "2026-12-31"}, {"2026-02-01", "2026-12-31"}, {"2025-06-01", "2026-12-31"}}) {
            assertEquals(totalsByAccount(TRIAL_BALANCE, window[0], window[1]), totalsByAccount(GENERAL_LEDGER, window[0], window[1]),
                    "the buckets of each account add up to its balance from " + window[0] + " to " + window[1]);
        }
    }

    /** The six totals of each general ledger row, by its account and the account it faced. */
    private Map<String, String> generalLedger(String from, String to) {
        Map<String, String> rows = new TreeMap<>();
        for (Map<String, Object> row : report(GENERAL_LEDGER, from, to, 0)) {
            Object counterAccount = row.get("Correspondent Account Code");
            rows.put(row.get("Account Code") + " / " + (counterAccount == null ? "-" : counterAccount), rounded(totals(row)));
        }
        return rows;
    }

    private Map<String, String> totalsByAccount(String controller, String from, String to) {
        Map<String, List<BigDecimal>> sums = new TreeMap<>();
        for (Map<String, Object> row : report(controller, from, to, 0)) {
            sums.merge(String.valueOf(row.get("Account Code")), totals(row), (left, right) -> IntStream.range(0, left.size())
                                                                                                       .mapToObj(i -> left.get(i)
                                                                                                                          .add(right.get(
                                                                                                                                  i)))
                                                                                                       .toList());
        }
        Map<String, String> totals = new TreeMap<>();
        sums.forEach((account, sum) -> totals.put(account, rounded(sum)));
        return totals;
    }

    private static List<BigDecimal> totals(Map<String, Object> row) {
        return TOTALS.stream()
                     .map(column -> new BigDecimal(String.valueOf(row.get(column))))
                     .toList();
    }

    private static String rounded(List<BigDecimal> totals) {
        return totals.stream()
                     .map(total -> total.setScale(2, RoundingMode.HALF_UP)
                                        .toPlainString())
                     .collect(Collectors.joining(" "));
    }

    private void assertRefusedInBulgarian(String parameter, String message) {
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "bg-BG")
                                                 .queryParam(parameter, "abc")
                                                 .when()
                                                 .get(CARD)
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo(message)),
                60);
    }

    private static String item(int entry, int account, String side) {
        return "{\"JournalEntry\":" + entry + ",\"Account\":" + account + "," + side + "}";
    }

    /** The label, the source and the per-line columns of an analysis row. */
    private static void assertCells(List<Object> expected, Map<String, Object> row) {
        assertEquals(expected, Arrays.asList(row.get("Line"), row.get("Source"), row.get("Number"), row.get("Document Number"),
                row.get("Note"), row.get("Correspondent Accounts")), "row " + row);
    }

    /** The account card of the window, in the order the report returns it. */
    private List<Map<String, Object>> card(String from, String to, int account) {
        return report(CARD, from, to, account);
    }

    private List<Map<String, Object>> report(String controller, String from, String to, int account) {
        AtomicReference<List<Map<String, Object>>> rows = new AtomicReference<>();
        restAssuredExecutor.execute(() -> rows.set(given().queryParam("fromDate", from)
                                                          .queryParam("toDate", to)
                                                          .queryParam("account", account)
                                                          .when()
                                                          .get(controller)
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("$")),
                60);
        return rows.get();
    }

    private static void assertBalances(List<String> expected, List<Map<String, Object>> rows) {
        assertEquals(expected.size(), rows.size(), "rows " + rows);
        for (int i = 0; i < expected.size(); i++) {
            assertAmount(expected.get(i), rows.get(i), "Balance");
        }
    }

    private static void assertAmount(String expected, Map<String, Object> row, String column) {
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(String.valueOf(row.get(column)))), column + " in " + row);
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
                60);
        return id.get();
    }

    /**
     * Generate the model files from the intent and drive model-to-code from the response's own plan.
     */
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

    private void writeResource(String file, String content) {
        String path = projectPath() + "/" + file;
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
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
    }
}
