/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.dirigible.components.intent.generator.IntentGenerationContext;
import org.eclipse.dirigible.components.intent.generator.TestContexts;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.ReportIntent;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.repository.local.LocalRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.Gson;

/**
 * A {@code kind: statement} over a {@code union:} whose account code is a plain column of the
 * members (dirigible #9840), RUN against a real database: its lines view takes the codes from the
 * members themselves, never from the generated union view, which a later publish has to be able to
 * replace.
 */
class UnionStatementSqlTest {

    private static final String ENTITIES = """
            name: ledger
            entities:
              - name: Account
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string }
              - name: JournalEntry
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: entryDate, type: date }
              - name: JournalEntryItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string }
                  - { name: debit, type: decimal }
                  - { name: credit, type: decimal }
                relations:
                  - { name: journalEntry, kind: manyToOne, to: JournalEntry, composition: true }
                  - { name: account, kind: manyToOne, to: Account }
              - name: OpeningBalance
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: year, type: integer }
                  - { name: code, type: string }
                  - { name: debit, type: decimal }
                  - { name: credit, type: decimal }
                relations:
                  - { name: account, kind: manyToOne, to: Account }
            reports:
            """;

    private static final String UNION = """
                union:
                  - { source: JournalEntryItem, date: journalEntry.entryDate, debit: debit, credit: credit,
                      columns: { #COLUMN#: #COLUMN# } }
                  - { source: OpeningBalance, date: "startOfYear(year)", opening: true, debit: debit, credit: credit,
                      columns: { #COLUMN#: #COLUMN# } }
            """;

    private static final String SINGLE = """
                source: JournalEntryItem
                date: journalEntry.entryDate
                debit: debit
                credit: credit
            """;

    private static final String LINES = """
                lines:
                  - { code: A, label: Receivables, accounts: "41*", measure: closingNetDebit }
                  - { code: B, label: Sales, accounts: "70-79", measure: periodCredit }
                  - { code: C, label: Never posted to, accounts: "99*", measure: closingNetDebit }
                  - { code: D, label: Total, sum: [A], less: [B] }
            """;

    private static final String STATEMENT =
            "  - name: BalanceSheet\n    kind: statement\n" + UNION.replace("#COLUMN#", "code") + "    account: code\n" + LINES;

    private static final String SCHEMA = """
            CREATE TABLE "LEDGER_JOURNAL_ENTRY" ("JOURNAL_ENTRY_ID" INT PRIMARY KEY, "JOURNAL_ENTRY_ENTRY_DATE" DATE);
            CREATE TABLE "LEDGER_JOURNAL_ENTRY_ITEM" ("JOURNAL_ENTRY_ITEM_ID" INT PRIMARY KEY, "JOURNAL_ENTRY_ITEM_CODE" VARCHAR(20),
                "JOURNAL_ENTRY_ITEM_DEBIT" DECIMAL(19,2), "JOURNAL_ENTRY_ITEM_CREDIT" DECIMAL(19,2),
                "JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY" INT);
            CREATE TABLE "LEDGER_OPENING_BALANCE" ("OPENING_BALANCE_ID" INT PRIMARY KEY, "OPENING_BALANCE_YEAR" INT,
                "OPENING_BALANCE_CODE" VARCHAR(20), "OPENING_BALANCE_DEBIT" DECIMAL(19,2), "OPENING_BALANCE_CREDIT" DECIMAL(19,2));
            INSERT INTO "LEDGER_JOURNAL_ENTRY" VALUES (1, DATE '2026-03-15');
            -- 411 in both members and twice in one, 412 in the register only, 702 in the lines only, a line without a code
            INSERT INTO "LEDGER_JOURNAL_ENTRY_ITEM" VALUES (1, '411', 10, NULL, 1), (2, '411', 20, NULL, 1), (3, '702', NULL, 30, 1),
                (4, NULL, 7000, NULL, 1);
            INSERT INTO "LEDGER_OPENING_BALANCE" VALUES (1, 2026, '411', 100, NULL), (2, 2026, '412', 1000, NULL);
            """;

    @Test
    void theStatementReadsTheCodesOfEveryMemberOnce() throws SQLException {
        IntentModel model = IntentParser.parse(ENTITIES + STATEMENT);
        IntentGenerationContext context = TestContexts.context(model);
        ReportIntent report = model.getReports()
                                   .get(0);
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:"); Statement statement = connection.createStatement()) {
            statement.execute(SCHEMA);
            // The lines view does not need the union view, so either can be created - and replaced - first.
            Map<String, String> views = ReportIntentGenerator.buildViewsForTest(context, report);
            create(statement, views, "LEDGER_BALANCE_SHEET_LINES");
            create(statement, views, "LEDGER_BALANCE_SHEET_UNION");
            statement.execute("DROP VIEW \"LEDGER_BALANCE_SHEET_UNION\"");
            create(statement, views, "LEDGER_BALANCE_SHEET_UNION");

            String query = ((String) ReportIntentGenerator.buildForTest(context, report)
                                                          .get("query")).replace(":fromDate", "DATE '2026-01-01'")
                                                                        .replace(":toDate", "DATE '2026-12-31'");
            Map<String, String> amounts = new LinkedHashMap<>();
            try (ResultSet rows = statement.executeQuery(query)) {
                while (rows.next()) {
                    amounts.put(rows.getString("Code"), rows.getBigDecimal("Amount")
                                                            .stripTrailingZeros()
                                                            .toPlainString());
                }
            }
            assertEquals(Map.of("A", "1130", "B", "30", "C", "0", "D", "1100"), amounts);
        }
    }

    /**
     * What may be older than its file in a database an earlier release published to is published once
     * more.
     */
    @Test
    void theUnionViewOfSuchAStatementDiffersFromAnEarlierReleases(@TempDir Path root) {
        assertTrue(written(root, STATEMENT, "BalanceSheetUnion.view").get("description") instanceof String);

        String toOne = "  - name: BalanceSheet\n    kind: statement\n" + UNION.replace("#COLUMN#", "account")
                + "    account: account.code\n" + LINES;
        assertNull(written(root, toOne, "BalanceSheetUnion.view").get("description"), "a union view nothing read is not touched");
    }

    /**
     * Over every ledger shape, single-sourced and over a union: a view that is read cannot be replaced.
     */
    @Test
    void noGeneratedViewReadsAnotherOne() {
        String toOneUnion = UNION.replace("#COLUMN#", "account");
        String reports = STATEMENT + "  - name: SheetByAccount\n    kind: statement\n" + toOneUnion + "    account: account.code\n" + LINES
                + "  - name: SheetOfItems\n    kind: statement\n" + SINGLE + "    account: code\n" + LINES
                + "  - name: CashFlow\n    kind: statement\n" + SINGLE + "    account: account.code\n    cashAccounts: \"50*\"\n"
                + LINES.replaceAll("closingNetDebit", "periodDebit") + "  - name: TrialBalance\n    kind: balance\n" + toOneUnion
                + "    dimensions: [account.code]\n" + "  - name: GeneralLedger\n    kind: balance\n" + toOneUnion
                + "    dimensions: [account.code]\n    correspondence: account.code\n" + "  - name: LedgerOfItems\n    kind: balance\n"
                + SINGLE + "    dimensions: [account.code]\n    correspondence: account.code\n"
                + "  - name: AccountCard\n    kind: ledger\n" + toOneUnion + "    account: account\n    columns: [date]\n";
        IntentModel model = IntentParser.parse(ENTITIES + reports);
        IntentGenerationContext context = TestContexts.context(model);
        Map<String, String> views = new HashMap<>();
        for (ReportIntent report : model.getReports()) {
            views.putAll(ReportIntentGenerator.buildViewsForTest(context, report));
        }

        assertTrue(views.size() > 8, views.keySet()
                                          .toString());
        views.forEach((name, query) -> views.keySet()
                                            .forEach(other -> assertFalse(query.contains('"' + other + '"'), name + " reads " + other)));
    }

    private static void create(Statement statement, Map<String, String> views, String name) throws SQLException {
        statement.execute("CREATE VIEW \"" + name + "\" AS " + views.get(name));
    }

    private static Map<?, ?> written(Path root, String report, String file) {
        LocalRepository repository = new LocalRepository(root.toString(), true);
        new ReportIntentGenerator().generate(TestContexts.context(IntentParser.parse(ENTITIES + report), repository, "/proj", "app"));
        return new Gson().fromJson(new String(repository.getResource("/proj/" + file)
                                                        .getContent(),
                StandardCharsets.UTF_8), Map.class);
    }
}
