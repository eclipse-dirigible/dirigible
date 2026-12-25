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

import java.io.IOException;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * The account card ({@code kind: ledger}) of a control account with 50 000 posted lines in the
 * window and 200 000 before it, one million lines in the journal (dirigible #9242): whole, a page
 * and the count each answer under two seconds, and with as many statements as over a hundredth of
 * the lines. The card used to run a correlated subquery per line and to sum the opening balance
 * three times.
 */
@DisabledIfSystemProperty(named = "perf.baseline.record", matches = "true")
class LedgerReportScaleIT extends ReportScaleIntegrationTest {

    private static final String PROJECT = "ledger-scale";
    private static final String CARD = "/services/java/" + PROJECT + "/gen/accountcard/api/reports/AccountCardController";

    private static final Duration LIMIT = Duration.ofSeconds(2);

    /**
     * Entries before the window and in it; each has one line of the control account and three others.
     */
    private static final int BEFORE = 200_000;
    private static final int IN_WINDOW = 50_000;
    private static final int SMALL_FILL_DIVISOR = 100;

    private static final String INTENT = """
            name: books
            entities:
              - name: Account
                hierarchy: parent
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
                relations:
                  - { name: parent, kind: manyToOne, to: Account }
              - name: Partner
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
              - name: JournalEntry
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: entryDate, type: date, required: true }
                  - { name: reference, type: string, length: 50 }
                  - { name: posted,    type: integer }
              - name: JournalEntryItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: JournalEntry, kind: manyToOne, to: JournalEntry, composition: true, required: true }
                  - { name: Account,      kind: manyToOne, to: Account, required: true }
                  - { name: Customer,     kind: manyToOne, to: Partner }
                  - { name: Supplier,     kind: manyToOne, to: Partner }
            reports:
              - name: AccountCard
                kind: ledger
                source: JournalEntryItem
                date: JournalEntry.entryDate
                debit: debit
                credit: credit
                account: Account
                columns: [JournalEntry.reference, Customer.name, Supplier.name]
                correspondence: Account.code
                filter: "JournalEntry.posted == 1"
            """;

    @Test
    void theCardOfAControlAccountAnswersWithinTwoSeconds() throws Exception {
        deploy(PROJECT, INTENT, CARD + "?$limit=1");
        fill("""
                INSERT INTO "BOOKS_ACCOUNT" ("ACCOUNT_ID", "ACCOUNT_CODE", "ACCOUNT_PARENT")
                SELECT g, CASE g WHEN 1 THEN '40' WHEN 2 THEN '401' WHEN 3 THEN '4531' ELSE (600 + g)::text END,
                    CASE g WHEN 2 THEN 1 END
                FROM generate_series(1, 200) g""", """
                INSERT INTO "BOOKS_PARTNER" ("PARTNER_ID", "PARTNER_NAME") SELECT g, 'Partner ' || g FROM generate_series(1, 2000) g""");
        post(0, BEFORE / SMALL_FILL_DIVISOR, IN_WINDOW / SMALL_FILL_DIVISOR);
        Map<String, Answer> small = readCard("@small", BEFORE / SMALL_FILL_DIVISOR, IN_WINDOW / SMALL_FILL_DIVISOR);

        post((BEFORE + IN_WINDOW) / SMALL_FILL_DIVISOR, BEFORE - BEFORE / SMALL_FILL_DIVISOR, IN_WINDOW - IN_WINDOW / SMALL_FILL_DIVISOR);
        Map<String, Answer> full = readCard("", BEFORE, IN_WINDOW);

        full.forEach((step, answer) -> {
            assertAnsweredWithin(LIMIT, "the account card, " + step, answer);
            assertEquals(small.get(step)
                              .statements(),
                    answer.statements(), step + ": the statements follow the number of lines");
        });
    }

    /**
     * Reads the card of the account 401 over 2026 as the report page and an export do, checking its
     * figures: every entry credits it with 100.
     */
    private Map<String, Answer> readCard(String suffix, int before, int inWindow) throws IOException, InterruptedException {
        Map<String, Object> window = Map.of("fromDate", "2026-01-01", "toDate", "2026-12-31", "account", 2);
        Map<String, Object> page = new HashMap<>(window);
        page.put("$limit", 20);
        page.put("$offset", 0);

        Answer whole = read("whole" + suffix, CARD + "/export", window);
        JsonArray rows = new Gson().fromJson(whole.body(), JsonArray.class);
        assertEquals(inWindow + 2, rows.size());
        assertAmount(-100L * before, rows.get(0), "Balance");
        JsonObject line = rows.get(1)
                              .getAsJsonObject();
        assertAmount(-100L * (before + 1), line, "Balance");
        assertEquals("4531, 610, 611", line.get("Correspondent Accounts")
                                           .getAsString());
        assertAmount(100L * inWindow, rows.get(inWindow + 1), "Credit");
        assertAmount(-100L * (before + inWindow), rows.get(inWindow + 1), "Balance");

        Answer first = read("page" + suffix, CARD + "/search", page);
        assertEquals(20, new Gson().fromJson(first.body(), JsonArray.class)
                                   .size());
        Answer count = read("count" + suffix, CARD + "/count", window);
        assertEquals(inWindow + 2, new Gson().fromJson(count.body(), JsonObject.class)
                                             .get("count")
                                             .getAsInt());
        return Map.of("whole", whole, "page", first, "count", count);
    }

    private static void assertAmount(long expected, JsonElement row, String column) {
        BigDecimal actual = row.getAsJsonObject()
                               .get(column)
                               .getAsBigDecimal();
        assertEquals(0, BigDecimal.valueOf(expected)
                                  .compareTo(actual),
                column + " " + actual + ", expected " + expected);
    }

    /**
     * Posts entries of four lines after the first {@code posted} ones: {@code before} of them over the
     * four years before 2026, {@code inWindow} over 2026.
     */
    private void post(int posted, int before, int inWindow) throws SQLException {
        List<String> statements = List.of("""
                INSERT INTO "BOOKS_JOURNAL_ENTRY"
                    ("JOURNAL_ENTRY_ID", "JOURNAL_ENTRY_ENTRY_DATE", "JOURNAL_ENTRY_REFERENCE", "JOURNAL_ENTRY_POSTED")
                SELECT %1$d + g, CASE WHEN g <= %2$d THEN DATE '2022-01-01' + g %% 1461 ELSE DATE '2026-01-01' + g %% 365 END,
                    'R' || (%1$d + g), 1
                FROM generate_series(1, %3$d) g""".formatted(posted, before, before + inWindow), """
                INSERT INTO "BOOKS_JOURNAL_ENTRY_ITEM" ("JOURNAL_ENTRY_ITEM_ID", "JOURNAL_ENTRY_ITEM_DEBIT",
                    "JOURNAL_ENTRY_ITEM_CREDIT", "JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY", "JOURNAL_ENTRY_ITEM_ACCOUNT",
                    "JOURNAL_ENTRY_ITEM_SUPPLIER")
                SELECT 4 * (e - 1) + l, CASE l WHEN 1 THEN NULL WHEN 2 THEN 20 ELSE 40 END, CASE l WHEN 1 THEN 100 END, e,
                    CASE l WHEN 1 THEN 2 WHEN 2 THEN 3 WHEN 3 THEN 10 ELSE 11 END, CASE l WHEN 1 THEN 1 + e %% 2000 END
                FROM generate_series(%d, %d) e, generate_series(1, 4) l""".formatted(posted + 1, posted + before + inWindow));
        fill(statements.toArray(String[]::new));
    }
}
