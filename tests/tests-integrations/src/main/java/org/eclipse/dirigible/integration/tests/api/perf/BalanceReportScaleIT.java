/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api.perf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * The balance reports ({@code kind: balance}) over one million posted lines of five years
 * (dirigible #9243): the trial balance of one month answers under two seconds, and so does the
 * general ledger - the same balance split by counter-account - within its own limit. The general
 * ledger used to sum the document's totals again for every line.
 */
@DisabledIfSystemProperty(named = "perf.baseline.record", matches = "true")
class BalanceReportScaleIT extends ReportScaleIntegrationTest {

    private static final String PROJECT = "balance-scale";
    private static final String REPORTS = "/services/java/" + PROJECT + "/gen/";
    private static final String TRIAL_BALANCE = REPORTS + "trialbalance/api/reports/TrialBalanceController";
    private static final String GENERAL_LEDGER = REPORTS + "generalledger/api/reports/GeneralLedgerController";

    private static final Duration TRIAL_BALANCE_LIMIT = Duration.ofSeconds(2);
    /**
     * About 1 s on a developer's machine, where the per-line totals took 3 s and more; CI is slower.
     */
    private static final Duration GENERAL_LEDGER_LIMIT = Duration.ofSeconds(5);

    /** Entries of four lines: one million lines. */
    private static final int ENTRIES = 250_000;

    private static final String INTENT = """
            name: books
            entities:
              - name: Account
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
              - name: JournalEntry
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: entryDate, type: date, required: true }
                  - { name: posted,    type: integer }
              - name: JournalEntryItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: JournalEntry, kind: manyToOne, to: JournalEntry, composition: true, required: true }
                  - { name: Account,      kind: manyToOne, to: Account, required: true }
            reports:
              - name: TrialBalance
                kind: balance
                source: JournalEntryItem
                date: JournalEntry.entryDate
                debit: debit
                credit: credit
                dimensions: [Account.code]
                filter: "JournalEntry.posted == 1"
              - name: GeneralLedger
                kind: balance
                source: JournalEntryItem
                date: JournalEntry.entryDate
                debit: debit
                credit: credit
                dimensions: [Account.code]
                correspondence: Account.code
                filter: "JournalEntry.posted == 1"
            """;

    @Test
    void theBalancesOfOneMonthAnswerWithinTheirLimits() throws Exception {
        deploy(PROJECT, INTENT, GENERAL_LEDGER + "?$limit=1");
        fill("""
                INSERT INTO "BOOKS_ACCOUNT" ("ACCOUNT_ID", "ACCOUNT_CODE")
                SELECT g, CASE g WHEN 1 THEN '401' WHEN 2 THEN '4531' ELSE (600 + g)::text END FROM generate_series(1, 200) g""", """
                INSERT INTO "BOOKS_JOURNAL_ENTRY" ("JOURNAL_ENTRY_ID", "JOURNAL_ENTRY_ENTRY_DATE", "JOURNAL_ENTRY_POSTED")
                SELECT g, DATE '2022-01-01' + g %% 1826, 1 FROM generate_series(1, %d) g""".formatted(ENTRIES), """
                INSERT INTO "BOOKS_JOURNAL_ENTRY_ITEM" ("JOURNAL_ENTRY_ITEM_ID", "JOURNAL_ENTRY_ITEM_DEBIT",
                    "JOURNAL_ENTRY_ITEM_CREDIT", "JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY", "JOURNAL_ENTRY_ITEM_ACCOUNT")
                SELECT 4 * (e - 1) + l, CASE l WHEN 1 THEN NULL WHEN 2 THEN 20 ELSE 40 END, CASE l WHEN 1 THEN 100 END, e,
                    CASE l WHEN 1 THEN 1 WHEN 2 THEN 2 ELSE 3 + (e + l) %% 198 END
                FROM generate_series(1, %d) e, generate_series(1, 4) l""".formatted(ENTRIES));
        Map<String, Object> month = Map.of("fromDate", "2026-12-01", "toDate", "2026-12-31");

        Answer trialBalance = read("trial balance", TRIAL_BALANCE + "/search", month);
        Answer generalLedger = read("general ledger", GENERAL_LEDGER + "/search", month);

        JsonArray balances = rows(trialBalance);
        assertEquals(200, balances.size());
        // Every entry credits the account 401 with 100, and the last day of the data is in the window.
        assertEquals(0, BigDecimal.valueOf(100L * ENTRIES)
                                  .compareTo(sum(balances, "Closing Credit", "401")));
        JsonArray buckets = rows(generalLedger);
        assertFalse(buckets.isEmpty());
        for (String column : new String[] {"Opening Credit", "Credit", "Closing Credit"}) {
            assertEquals(sum(balances, column, "401"), sum(buckets, column, "401"), column + ": the buckets add up to the balance");
        }
        assertAnsweredWithin(TRIAL_BALANCE_LIMIT, "the trial balance of one month", trialBalance);
        assertAnsweredWithin(GENERAL_LEDGER_LIMIT, "the general ledger of one month", generalLedger);
    }

    private static JsonArray rows(Answer answer) {
        return new Gson().fromJson(answer.body(), JsonArray.class);
    }

    private static BigDecimal sum(JsonArray rows, String column, String account) {
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonElement element : rows) {
            JsonObject row = element.getAsJsonObject();
            if (account.equals(row.get("Account Code")
                                  .getAsString())) {
                sum = sum.add(row.get(column)
                                 .getAsBigDecimal());
            }
        }
        return sum.setScale(2, RoundingMode.HALF_UP);
    }
}
