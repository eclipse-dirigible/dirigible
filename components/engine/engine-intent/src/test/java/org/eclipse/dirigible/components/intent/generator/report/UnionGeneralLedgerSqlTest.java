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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.eclipse.dirigible.components.intent.generator.TestContexts;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.ReportIntent;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * The general ledger - {@code kind: balance} with {@code correspondence:} - over a {@code union:}
 * of the posted lines and an opening-balance register (dirigible #9567), RUN against a real
 * database. For every window its buckets must add up to the trial balance over the same union, the
 * posted lines must split over the counter-accounts of their own entry, and the register, which has
 * no document, must land whole in the bucket without a counter-account.
 */
class UnionGeneralLedgerSqlTest {

    private static final String MODEL = """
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
                  - { name: debit, type: decimal }
                  - { name: credit, type: decimal }
                relations:
                  - { name: journalEntry, kind: manyToOne, to: JournalEntry, composition: true }
                  - { name: account, kind: manyToOne, to: Account, required: true }
              - name: OpeningBalance
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: year, type: integer }
                  - { name: debit, type: decimal }
                  - { name: credit, type: decimal }
                relations:
                  - { name: account, kind: manyToOne, to: Account, required: true }
            reports:
              - name: TrialBalance
                kind: balance
                union:
                  - { source: JournalEntryItem, date: journalEntry.entryDate, debit: debit, credit: credit,
                      columns: { account: account } }
                  - { source: OpeningBalance, date: "startOfYear(year)", opening: true, debit: debit, credit: credit,
                      columns: { account: account } }
                dimensions: [account.code]
              - name: GeneralLedger
                kind: balance
                union:
                  - { source: JournalEntryItem, date: journalEntry.entryDate, debit: debit, credit: credit,
                      columns: { account: account } }
                  - { source: OpeningBalance, date: "startOfYear(year)", opening: true, debit: debit, credit: credit,
                      columns: { account: account } }
                dimensions: [account.code]
                correspondence: account.code
            """;

    private static final String SCHEMA = """
            CREATE TABLE "LEDGER_ACCOUNT" ("ACCOUNT_ID" INT PRIMARY KEY, "ACCOUNT_CODE" VARCHAR(20));
            CREATE TABLE "LEDGER_JOURNAL_ENTRY" ("JOURNAL_ENTRY_ID" INT PRIMARY KEY, "JOURNAL_ENTRY_ENTRY_DATE" DATE);
            CREATE TABLE "LEDGER_JOURNAL_ENTRY_ITEM" ("JOURNAL_ENTRY_ITEM_ID" INT PRIMARY KEY,
                "JOURNAL_ENTRY_ITEM_DEBIT" #AMOUNT#, "JOURNAL_ENTRY_ITEM_CREDIT" #AMOUNT#,
                "JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY" INT, "JOURNAL_ENTRY_ITEM_ACCOUNT" INT);
            CREATE TABLE "LEDGER_OPENING_BALANCE" ("OPENING_BALANCE_ID" INT PRIMARY KEY, "OPENING_BALANCE_YEAR" INT,
                "OPENING_BALANCE_DEBIT" #AMOUNT#, "OPENING_BALANCE_CREDIT" #AMOUNT#, "OPENING_BALANCE_ACCOUNT" INT);
            INSERT INTO "LEDGER_ACCOUNT" VALUES (1, '411'), (2, '702'), (3, '4532'), (4, '412'), (5, '101'), (6, '401'), (7, '4531'),
                (8, '603');
            INSERT INTO "LEDGER_JOURNAL_ENTRY" VALUES (1, DATE '2025-12-31'), (2, DATE '2026-01-01'), (3, DATE '2026-03-15'),
                (4, DATE '2026-04-20'), (5, DATE '2026-03-01'), (6, DATE '2026-03-02'), (7, DATE '2026-03-03');
            -- entry 1, of the old year: 411 debit 100 against 702 credit 100
            INSERT INTO "LEDGER_JOURNAL_ENTRY_ITEM" VALUES (1, 100, NULL, 1, 1), (2, NULL, 100, 1, 2);
            -- entry 2, posted on the register's own date: 411 debit 300 against 702 credit 200 and 4532 credit 100
            INSERT INTO "LEDGER_JOURNAL_ENTRY_ITEM" VALUES (3, 300, NULL, 2, 1), (4, NULL, 200, 2, 2), (5, NULL, 100, 2, 3);
            -- entry 3, M against N: 411 debit 60 and 412 debit 40 against 702 credit 70 and 4532 credit 30
            INSERT INTO "LEDGER_JOURNAL_ENTRY_ITEM" VALUES (6, 60, NULL, 3, 1), (7, 40, NULL, 3, 4), (8, NULL, 70, 3, 2),
                (9, NULL, 30, 3, 3);
            -- entry 4, one-sided: 411 debit 0.1, 0.2 and 0.3 with nothing on the counter side
            INSERT INTO "LEDGER_JOURNAL_ENTRY_ITEM" VALUES (10, 0.1, NULL, 4, 1), (11, 0.2, NULL, 4, 1), (12, 0.3, NULL, 4, 1);
            -- entries 5 and 6: 401 debit 5 and credit 7, each against an amount and its reversal
            INSERT INTO "LEDGER_JOURNAL_ENTRY_ITEM" VALUES (13, 5, NULL, 5, 6), (14, NULL, 0.1, 5, 7), (15, NULL, 0.2, 5, 7),
                (16, NULL, -0.3, 5, 8), (17, NULL, 7, 6, 6), (18, 3, NULL, 6, 7), (19, -3, NULL, 6, 8);
            -- entry 7: a line of 401 carrying 90 debit and 40 credit; the credits it faces cancel out, the debits are 30 and 10
            INSERT INTO "LEDGER_JOURNAL_ENTRY_ITEM" VALUES (20, 90, 40, 7, 6), (21, 30, 20, 7, 7), (22, 10, -20, 7, 8);
            -- The register: 2026 opens 411 with 1000 debit, 702 with 400 credit and 101, never posted to, with 250
            -- debit; its keys are those of posted lines and of entries. 2027 is after every window.
            INSERT INTO "LEDGER_OPENING_BALANCE" VALUES (1, 2026, 1000, NULL, 1), (2, 2026, NULL, 400, 2), (3, 2026, 250, NULL, 5),
                (4, 2027, 9999, NULL, 1);
            """;

    private static final List<String> TOTALS =
            List.of("Opening Debit", "Opening Credit", "Debit", "Credit", "Closing Debit", "Closing Credit");

    /** The bucket of the rows facing no account. */
    private static final String NONE = "-";

    @Test
    void theBucketsOfEveryWindowAddUpToTheTrialBalance() throws SQLException {
        assertReconciles(MODEL, "DECIMAL(19,2)");
    }

    @Test
    void amountsStoredAsDoubleReconcileToo() throws SQLException {
        assertReconciles(MODEL.replace("type: decimal", "type: double"), "DOUBLE PRECISION");
    }

    @Test
    void aWindowStartingOnTheFirstOfJanuaryOpensWithTheRegisterFacingNoAccount() throws SQLException {
        Map<String, Map<String, String>> rows = generalLedger("2026-01-01", "2026-12-31");

        assertEquals(
                Map.of(NONE, "1000.00 0.00 0.60 0.00 1000.60 0.00", "702", "100.00 0.00 242.00 0.00 342.00 0.00", "4532",
                        "0.00 0.00 118.00 0.00 118.00 0.00"),
                rows.get("411"), "the register opens the bucket without an account; 300 splits 200:100 and 60 splits 70:30");
        assertEquals(Map.of(NONE, "0.00 400.00 0.00 0.00 0.00 400.00", "411", "0.00 100.00 0.00 242.00 0.00 342.00", "412",
                "0.00 0.00 0.00 28.00 0.00 28.00"), rows.get("702"));
        assertEquals(Map.of(NONE, "250.00 0.00 0.00 0.00 250.00 0.00"), rows.get("101"), "an account only the register knows is listed");
    }

    @Test
    void anAmountWhoseCounterSideCancelsOutIsCountedOnceFacingNoAccount() throws SQLException {
        for (String amountType : List.of("DECIMAL(19,2)", "DOUBLE PRECISION")) {
            String intent = amountType.startsWith("DOUBLE") ? MODEL.replace("type: decimal", "type: double") : MODEL;
            try (Connection connection = database(amountType); Statement statement = connection.createStatement()) {
                assertEquals(
                        Map.of(NONE, "0.00 0.00 95.00 7.00 95.00 7.00", "4531", "0.00 0.00 0.00 30.00 0.00 30.00", "603",
                                "0.00 0.00 0.00 10.00 0.00 10.00"),
                        rows(statement, intent, 1, new String[] {"2026-01-01", "2026-12-31"}).get("401"), amountType);
            }
        }
    }

    /**
     * Three thirds of 10 and their reversal cancel out, though the rounded thirds leave a remainder.
     */
    @Test
    void theRemainderOfRoundedAmountsIsNoCounterSide() throws SQLException {
        String intent = MODEL.replace("type: decimal", "type: double");
        try (Connection connection = database("DOUBLE PRECISION"); Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO \"LEDGER_JOURNAL_ENTRY\" VALUES (8, DATE '2027-03-01')");
            statement.execute("INSERT INTO \"LEDGER_JOURNAL_ENTRY_ITEM\" VALUES (23, 100, NULL, 8, 6), (24, NULL, 1E1 / 3, 8, 7),"
                    + " (25, NULL, 1E1 / 3, 8, 7), (26, NULL, 1E1 / 3, 8, 7), (27, NULL, -10, 8, 8)");
            Map<String, String> buckets = rows(statement, intent, 1, new String[] {"2027-02-01", "2027-12-31"}).get("401");

            assertEquals("95.00 7.00 100.00 0.00 195.00 7.00", buckets.get(NONE));
        }
    }

    @Test
    void aLaterWindowMovesThePostedLinesToTheOpeningOfTheirOwnBuckets() throws SQLException {
        Map<String, Map<String, String>> rows = generalLedger("2026-02-01", "2026-12-31");

        assertEquals(Map.of(NONE, "1000.00 0.00 0.60 0.00 1000.60 0.00", "702", "300.00 0.00 42.00 0.00 342.00 0.00", "4532",
                "100.00 0.00 18.00 0.00 118.00 0.00"), rows.get("411"));
    }

    @Test
    void theYearBeforeTheRegisterDoesNotSeeIt() throws SQLException {
        Map<String, Map<String, String>> rows = generalLedger("2025-01-01", "2025-12-31");

        assertEquals(Set.of("411", "702"), rows.keySet());
        assertEquals(Map.of("702", "0.00 0.00 100.00 0.00 100.00 0.00"), rows.get("411"));
    }

    /** Without the register's rows the report is the general ledger of the posted lines alone. */
    @Test
    void thePostedLinesSplitAsUnderASingleSource() throws SQLException {
        String single = MODEL.substring(0, MODEL.indexOf("  - name: GeneralLedger")) + """
                  - name: GeneralLedger
                    kind: balance
                    source: JournalEntryItem
                    date: journalEntry.entryDate
                    debit: debit
                    credit: credit
                    dimensions: [account.code]
                    correspondence: account.code
                """;
        for (String[] window : windows()) {
            Map<String, Map<String, String>> union;
            Map<String, Map<String, String>> lines;
            try (Connection connection = database("DECIMAL(19,2)"); Statement statement = connection.createStatement()) {
                statement.execute("DELETE FROM \"LEDGER_OPENING_BALANCE\"");
                union = rows(statement, MODEL, 1, window);
                lines = rows(statement, single, 1, window);
            }
            assertEquals(lines, union, "window " + String.join(" to ", window));
        }
    }

    /**
     * The report has one view of its own: a view another one reads cannot be dropped, so it could not
     * follow a change of the model.
     */
    @Test
    void theUnionIsDeclaredInsideTheCorrespondenceView() {
        IntentModel model = IntentParser.parse(MODEL);
        ReportIntent ledger = model.getReports()
                                   .get(1);

        assertEquals(Set.of("LEDGER_GENERAL_LEDGER_CORRESPONDENCE"),
                ReportIntentGenerator.buildViewsForTest(TestContexts.context(model), ledger)
                                     .keySet());
        Map<String, Object> document = ReportIntentGenerator.buildForTest(TestContexts.context(model), ledger);
        assertEquals("LEDGER_GENERAL_LEDGER_CORRESPONDENCE", document.get("table"));
        ReportEditorRoundTripTest.assertRoundTrips(document);
    }

    /**
     * A report that was a plain balance, or an account card, over the union keeps its {@code _UNION}
     * view in the database when it becomes a general ledger; the general ledger never reads it.
     */
    @Test
    void theUnionViewOfAnEarlierVersionOfTheReportIsNotRead() throws SQLException {
        String[] window = {"2026-01-01", "2026-12-31"};
        Map<String, Map<String, String>> expected = generalLedger(window[0], window[1]);
        String plain = MODEL.substring(0, MODEL.lastIndexOf("    correspondence:"));
        int ledger = plain.indexOf("  - name: GeneralLedger");
        String card = plain.substring(0, ledger) + plain.substring(ledger)
                                                        .replace("kind: balance", "kind: ledger")
                                                        .replace("dimensions: [account.code]", "account: account");
        for (String earlier : List.of(plain, card)) {
            // The earlier version read only the entries of the old year.
            String narrower = earlier.replace("source: JournalEntryItem,", "source: JournalEntryItem, filter: \"id < 3\",");
            try (Connection connection = database("DECIMAL(19,2)"); Statement statement = connection.createStatement()) {
                IntentModel model = IntentParser.parse(narrower);
                Map<String, String> views = ReportIntentGenerator.buildViewsForTest(TestContexts.context(model), model.getReports()
                                                                                                                      .get(1));
                assertEquals(Set.of("LEDGER_GENERAL_LEDGER_UNION"), views.keySet());
                statement.execute("CREATE VIEW \"LEDGER_GENERAL_LEDGER_UNION\" AS " + views.get("LEDGER_GENERAL_LEDGER_UNION"));

                assertEquals(expected, rows(statement, MODEL, 1, window));
            }
        }
    }

    /** A member's filter narrows its rows, so also the counter-side the others of an entry can face. */
    @Test
    void aMemberFilterNarrowsTheCounterSide() throws SQLException {
        String filtered = replaceInLedger("source: JournalEntryItem,", "source: JournalEntryItem, filter: \"id != 5\",");
        try (Connection connection = database("DECIMAL(19,2)"); Statement statement = connection.createStatement()) {
            Map<String, String> buckets = rows(statement, filtered, 1, new String[] {"2026-01-01", "2026-01-31"}).get("411");

            assertEquals(Map.of(NONE, "1000.00 0.00 0.00 0.00 1000.00 0.00", "702", "100.00 0.00 300.00 0.00 400.00 0.00"), buckets,
                    "without the line of 4532 the whole 300 faces 702");
        }
    }

    /** A scalar column of the union as a second dimension: empty on the register's rows. */
    @Test
    void aScalarColumnIsADimensionBesideTheAccount() throws SQLException {
        String dated = replaceInLedger(
                "date: journalEntry.entryDate, debit: debit, credit: credit,\n          columns: { account: account }",
                "date: journalEntry.entryDate, debit: debit, credit: credit,\n          columns: { account: account, number: journalEntry.id }").replace(
                        "dimensions: [account.code]\n    correspondence", "dimensions: [account.code, number]\n    correspondence");
        IntentModel model = IntentParser.parse(dated);
        ReportIntent report = model.getReports()
                                   .get(1);
        try (Connection connection = database("DECIMAL(19,2)"); Statement statement = connection.createStatement()) {
            for (Map.Entry<String, String> view : ReportIntentGenerator.buildViewsForTest(TestContexts.context(model), report)
                                                                       .entrySet()) {
                statement.execute("CREATE VIEW \"" + view.getKey() + "\" AS " + view.getValue());
            }
            String query = ((String) ReportIntentGenerator.buildForTest(TestContexts.context(model), report)
                                                          .get("query")).replace(":fromDate", "DATE '2026-01-01'")
                                                                        .replace(":toDate", "DATE '2026-01-31'");
            Map<String, String> closing = new TreeMap<>();
            try (ResultSet result = statement.executeQuery(query)) {
                while (result.next()) {
                    if ("411".equals(result.getString("Account Code"))) {
                        closing.put(result.getString("Number") + "/" + result.getString("Correspondent Account Code"),
                                result.getBigDecimal("Closing Debit")
                                      .setScale(2, RoundingMode.HALF_UP)
                                      .toString());
                    }
                }
            }
            assertEquals(Map.of("null/null", "1000.00", "1/702", "100.00", "2/702", "200.00", "2/4532", "100.00"), closing);
        }
    }

    /** The report's own filter and parameters choose the lines, not the accounts those lines faced. */
    @Test
    void theReportFilterDoesNotHideTheCounterSide() throws SQLException {
        String filtered = MODEL + """
                    filter: "account.code == '411'"
                    parameters:
                      - { name: member, target: source, op: eq, initial: JournalEntryItem }
                """;
        try (Connection connection = database("DECIMAL(19,2)"); Statement statement = connection.createStatement()) {
            Map<String, Map<String, String>> rows = rows(statement, filtered, 1, new String[] {"2026-01-01", "2026-12-31"});

            assertEquals(Set.of("411"), rows.keySet());
            assertEquals(Map.of(NONE, "0.00 0.00 0.60 0.00 0.60 0.00", "702", "100.00 0.00 242.00 0.00 342.00 0.00", "4532",
                    "0.00 0.00 118.00 0.00 118.00 0.00"), rows.get("411"), "the parameter leaves the register out");
        }
    }

    @Test
    void exactlyOneMemberHangsOffADocument() {
        String register = "{ source: OpeningBalance, date: \"startOfYear(year)\", opening: true, debit: debit, credit: credit,";
        assertRefused(replaceInLedger(register, "{ source: JournalEntryItem, date: journalEntry.entryDate, debit: credit, credit: debit,"),
                "exactly one member of this model must take its date: off its journal entry (<relation>.<field> over a to-one relation) - found"
                        + " [JournalEntryItem, JournalEntryItem]");
        assertRefused(
                replaceInLedger("{ source: JournalEntryItem, date: journalEntry.entryDate, debit: debit, credit: credit,",
                        "{ source: OpeningBalance, date: \"startOfYear(year)\", debit: debit, credit: credit,"),
                "exactly one member of this model must take its date: off its journal entry (<relation>.<field> over a to-one relation) - found []");
    }

    @Test
    void theColumnsAndKeysTheCounterSideIsFoundByAreChecked() {
        for (String column : List.of("entry", "Entry", "Line", "Debit")) {
            assertRefused(replaceInLedger("columns: { account: account }", "columns: { account: account, " + column + ": account }"),
                    "union column [" + column + "] is a name the union's own columns take");
        }
        assertRefused(MODEL.replace("""
                  - name: OpeningBalance
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                """, """
                  - name: OpeningBalance
                    fields:
                """),
                "member [OpeningBalance] needs a primaryKey on [OpeningBalance] - correspondence tells a member's lines apart by their key");
        assertRefused(MODEL.replace("correspondence: account.code", "correspondence: account.name"),
                "correspondence [account.name] does not resolve to a field of [Account]");
    }

    @Test
    void theCashBasisStaysRefusedOverAUnion() {
        String statement = MODEL.substring(0, MODEL.indexOf("  - name: GeneralLedger")) + """
                  - name: CashFlow
                    kind: statement
                    union:
                      - { source: JournalEntryItem, date: journalEntry.entryDate, debit: debit, credit: credit,
                          columns: { account: account } }
                      - { source: OpeningBalance, date: "startOfYear(year)", opening: true, debit: debit, credit: credit,
                          columns: { account: account } }
                    account: account.code
                    cashAccounts: "50*"
                    lines:
                      - { code: A, label: Received, accounts: "41*", measure: periodCredit }
                """;
        assertRefused(statement, "union cannot be combined with cashAccounts - it reads the sibling lines of one source's document");
        assertRefused(statement.replace("cashAccounts: \"50*\"", "correspondence: account.code"),
                "must not declare correspondence - the general ledger axis belongs to kind: balance");
    }

    private static void assertRefused(String intent, String expected) {
        IntentValidationException refused = assertThrows(IntentValidationException.class, () -> IntentParser.parse(intent));
        assertTrue(refused.getMessage()
                          .contains(expected),
                "expected [" + expected + "] in: " + refused.getMessage());
    }

    /** The model with a text of its general ledger replaced. */
    private static String replaceInLedger(String text, String replacement) {
        int ledger = MODEL.indexOf("  - name: GeneralLedger");
        return MODEL.substring(0, ledger) + MODEL.substring(ledger)
                                                 .replace(text, replacement);
    }

    /**
     * From New Year, mid-year, the old year, across the register's date, and a window given backwards.
     */
    private static List<String[]> windows() {
        return List.of(new String[] {"2026-01-01", "2026-12-31"}, new String[] {"2026-02-01", "2026-12-31"},
                new String[] {"2025-01-01", "2025-12-31"}, new String[] {"2025-06-01", "2026-03-31"},
                new String[] {"2026-03-31", "2026-01-01"});
    }

    private static void assertReconciles(String intent, String amountType) throws SQLException {
        for (String[] window : windows()) {
            try (Connection connection = database(amountType); Statement statement = connection.createStatement()) {
                Map<String, String> balance = new TreeMap<>();
                rows(statement, intent, 0, window).forEach((account, buckets) -> balance.put(account, buckets.get(NONE)));
                Map<String, String> ledger = new TreeMap<>();
                rows(statement, intent, 1, window).forEach((account, buckets) -> ledger.put(account, sum(buckets)));

                assertEquals(balance, ledger, "window " + String.join(" to ", window));
                if (window[0].compareTo(window[1]) < 0) {
                    ledger.forEach(UnionGeneralLedgerSqlTest::assertOpeningPlusPeriodIsClosing);
                }
            }
        }
    }

    private static void assertOpeningPlusPeriodIsClosing(String account, String totals) {
        String[] cells = totals.split(" ");
        for (int side = 0; side < 2; side++) {
            assertEquals(new BigDecimal(cells[4 + side]), new BigDecimal(cells[side]).add(new BigDecimal(cells[2 + side])),
                    account + ": opening + period should equal closing in " + totals);
        }
    }

    private static String sum(Map<String, String> buckets) {
        BigDecimal[] sums = new BigDecimal[TOTALS.size()];
        for (String totals : buckets.values()) {
            String[] cells = totals.split(" ");
            for (int i = 0; i < sums.length; i++) {
                BigDecimal cell = new BigDecimal(cells[i]);
                sums[i] = sums[i] == null ? cell : sums[i].add(cell);
            }
        }
        return join(sums);
    }

    private static String join(BigDecimal[] totals) {
        StringBuilder joined = new StringBuilder();
        for (BigDecimal total : totals) {
            joined.append(joined.isEmpty() ? "" : " ")
                  .append(total.setScale(2, RoundingMode.HALF_UP));
        }
        return joined.toString();
    }

    private static Map<String, Map<String, String>> generalLedger(String from, String to) throws SQLException {
        try (Connection connection = database("DECIMAL(19,2)"); Statement statement = connection.createStatement()) {
            return rows(statement, MODEL, 1, new String[] {from, to});
        }
    }

    /**
     * One report's six totals per account and counter-account, its views created as the platform does.
     */
    private static Map<String, Map<String, String>> rows(Statement statement, String intent, int report, String[] window)
            throws SQLException {
        IntentModel model = IntentParser.parse(intent);
        ReportIntent declared = model.getReports()
                                     .get(report);
        for (Map.Entry<String, String> view : ReportIntentGenerator.buildViewsForTest(TestContexts.context(model), declared)
                                                                   .entrySet()) {
            statement.execute("DROP VIEW IF EXISTS \"" + view.getKey() + "\"");
            statement.execute("CREATE VIEW \"" + view.getKey() + "\" AS " + view.getValue());
        }
        String query = ((String) ReportIntentGenerator.buildForTest(TestContexts.context(model), declared)
                                                      .get("query")).replace(":fromDate", "DATE '" + window[0] + "'")
                                                                    .replace(":toDate", "DATE '" + window[1] + "'")
                                                                    .replace(":member", "'JournalEntryItem'");
        Map<String, Map<String, String>> rows = new TreeMap<>();
        try (ResultSet result = statement.executeQuery(query)) {
            while (result.next()) {
                BigDecimal[] totals = new BigDecimal[TOTALS.size()];
                for (int i = 0; i < totals.length; i++) {
                    totals[i] = result.getBigDecimal(TOTALS.get(i));
                }
                String counterAccount = declared.hasCorrespondence() ? result.getString("Correspondent Account Code") : null;
                String duplicate = rows.computeIfAbsent(result.getString("Account Code"), key -> new TreeMap<>())
                                       .put(counterAccount == null ? NONE : counterAccount, join(totals));
                assertEquals(null, duplicate, "one row per account and counter-account");
            }
        }
        return rows;
    }

    private static Connection database(String amountType) throws SQLException {
        Connection connection = DriverManager.getConnection("jdbc:h2:mem:uniongeneralledger;DB_CLOSE_DELAY=-1");
        try (Statement statement = connection.createStatement()) {
            statement.execute("DROP ALL OBJECTS");
            statement.execute(SCHEMA.replace("#AMOUNT#", amountType));
        }
        return connection;
    }
}
