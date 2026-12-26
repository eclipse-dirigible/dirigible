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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.dirigible.components.intent.generator.TestContexts;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.ReportIntent;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The general ledger ({@code correspondence:}) and the statements answer row for row what their
 * first form did (dirigible #9243). That form - the document totals summed again for every line,
 * the statement reading every line ever posted - is kept in {@code balance-equivalence/} as the
 * reference, and both run over the same seeded books: entries with several accounts on each side,
 * lines carrying both amounts or none, reversals, zero amounts, drafts, one-line entries and
 * accounts used only after the window. The general ledger's reference states the allocation as two
 * lists - each amount shared over the lines it faces, and each amount facing nothing, whole - since
 * its first form repeated an amount whose counter side totals zero (dirigible #9839).
 *
 * <p>
 * A plain balance and the general ledger also read no line dated after their window. Their
 * reference is the same query without that bound, less the accounts with no line up to it.
 */
class BalanceReportEquivalenceTest {

    private static final String RESOURCES = "/balance-equivalence/";
    private static final String BOOKS = resource("books.intent");
    private static final IntentModel MODEL = IntentParser.parse(BOOKS);

    private static final int ENTRIES = 90;
    private static final int[] LEAVES = {3, 4, 6, 7, 8, 13};
    /** An account whose only lines are after every window that ends. */
    private static final int ACCOUNT_LATER_ONLY = 10;
    /** An account whose only line stands on an entry without a date. */
    private static final int ACCOUNT_UNDATED_ONLY = 9;
    /** The bound on the lines a balance reads: the later end of its window. */
    private static final String READ_BOUND =
            "<= CASE WHEN CAST(:toDate AS DATE) < CAST(:fromDate AS DATE)" + " THEN CAST(:fromDate AS DATE) ELSE CAST(:toDate AS DATE) END";
    /** H2 types the two divisors a digit apart, so a quotient differs around its 70th decimal. */
    private static final int COMPARED_DECIMALS = 30;

    /** A named parameter of a query, but not a cast's double colon. */
    private static final Pattern PARAMETER = Pattern.compile("(?<!:):([A-Za-z]\\w*)");

    private static final String[][] WINDOWS = {{"1900-01-01", "9999-12-31"}, {"2026-01-01", "2026-12-31"}, {"2026-05-01", "2026-07-31"},
            {"2026-01-01", "2026-01-01"}, {"2024-01-01", "2024-12-31"}, {"2026-10-01", "2025-12-01"}};

    private static final String[] SCHEMA = {
            "CREATE TABLE \"BOOKS_ACCOUNT\" (\"ACCOUNT_ID\" INT PRIMARY KEY, \"ACCOUNT_CODE\" VARCHAR(20),"
                    + " \"ACCOUNT_NAME\" VARCHAR(100), \"ACCOUNT_PARENT\" INT)",
            "CREATE TABLE \"BOOKS_JOURNAL_ENTRY\" (\"JOURNAL_ENTRY_ID\" INT PRIMARY KEY, \"JOURNAL_ENTRY_ENTRY_DATE\" DATE,"
                    + " \"JOURNAL_ENTRY_POSTED\" INT)",
            "CREATE TABLE \"BOOKS_JOURNAL_ENTRY_ITEM\" (\"JOURNAL_ENTRY_ITEM_ID\" INT PRIMARY KEY,"
                    + " \"JOURNAL_ENTRY_ITEM_DEBIT\" DECIMAL(18,2), \"JOURNAL_ENTRY_ITEM_CREDIT\" DECIMAL(18,2),"
                    + " \"JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY\" INT, \"JOURNAL_ENTRY_ITEM_ACCOUNT\" INT)",
            "INSERT INTO \"BOOKS_ACCOUNT\" VALUES (3,'411','Customers',NULL), (4,'412','Advances',NULL), (6,'501','Cash',NULL),"
                    + " (7,'701','Sales',NULL), (8,'401','Suppliers',NULL), (9,'999','Undated',NULL), (10,'998','Later',NULL),"
                    + " (13,'411','Customers abroad',NULL)"};

    private static Connection connection;

    @BeforeAll
    static void seed() throws SQLException {
        connection = DriverManager.getConnection("jdbc:h2:mem:balanceequivalence", "sa", "");
        try (Statement statement = connection.createStatement()) {
            for (String sql : SCHEMA) {
                statement.execute(sql);
            }
            for (ReportIntent report : MODEL.getReports()) {
                for (Map.Entry<String, String> view : ReportIntentGenerator.buildViewsForTest(TestContexts.context(MODEL), report)
                                                                           .entrySet()) {
                    statement.execute("CREATE VIEW \"" + view.getKey() + "\" AS " + view.getValue());
                }
            }
            statement.execute("CREATE VIEW \"REFERENCE_CORRESPONDENCE\" AS " + resource("GeneralLedger.view.sql"));
        }
        seedEntries();
        seedUndatedEntry();
    }

    @AfterAll
    static void close() throws SQLException {
        connection.close();
    }

    @Test
    void theGeneralLedgerAnswersWhatItsReferenceDoes() throws SQLException {
        String query = query("GeneralLedger");
        assertTrue(query.contains("\"BOOKS_GENERAL_LEDGER_CORRESPONDENCE\""), query);
        assertEquivalent("GeneralLedger", query.replace("\"BOOKS_GENERAL_LEDGER_CORRESPONDENCE\"", "\"REFERENCE_CORRESPONDENCE\""), query);
    }

    /** Over the same books: reversals, lines carrying both amounts, entries that do not balance. */
    @Test
    void theBucketsOfEveryAccountAddUpToItsBalance() throws SQLException {
        for (String[] window : WINDOWS) {
            assertEquals(rows(perAccount(query("TrialBalance")), window, ""), rows(perAccount(query("GeneralLedger")), window, ""),
                    String.join("..", window));
        }
    }

    private static String perAccount(String query) {
        StringBuilder sums = new StringBuilder("SELECT \"Account Code\"");
        for (String total : new String[] {"Opening Debit", "Opening Credit", "Debit", "Credit", "Closing Debit", "Closing Credit"}) {
            sums.append(", ROUND(SUM(\"" + total + "\"), 6) as \"" + total + "\"");
        }
        return sums + " FROM (" + query + ") as Report GROUP BY \"Account Code\"";
    }

    @Test
    void aBalanceAnswersWhatItDidLessTheAccountsUsedOnlyAfterTheWindow() throws SQLException {
        assertBoundedAs("TrialBalance", "JournalEntry.\"JOURNAL_ENTRY_ENTRY_DATE\"", " AND ");
        assertBoundedAs("CashMovement", "JournalEntry.\"JOURNAL_ENTRY_ENTRY_DATE\"", " AND ");
        assertBoundedAs("GeneralLedger", "JournalEntryItem.\"ENTRY_DATE\"", "");
    }

    @Test
    void anAccountUsedOnlyAfterTheWindowIsNotListed() throws SQLException {
        String query = query("TrialBalance");
        String[] year = {"2026-01-01", "2026-12-31"};
        assertFalse(rows(query, year, "").toString()
                                         .contains("[998, "));
        assertTrue(rows(query, new String[] {"1900-01-01", "9999-12-31"}, "").toString()
                                                                             .contains("[998, "));
        assertTrue(rows(query.replaceFirst("(?m)^WHERE .*$", ""), year, "").toString()
                                                                           .contains("[998, "),
                "without the bound it is a row of zeros");
    }

    @Test
    void aBalanceReadsOnlyTheLinesUpToTheEndOfItsWindow() throws SQLException {
        String query = query("TrialBalance");
        String read = "SELECT COUNT(*)" + query.substring(query.indexOf("\nFROM "), query.indexOf("\nGROUP BY "));
        String upTo = """
                SELECT COUNT(*) FROM "BOOKS_JOURNAL_ENTRY_ITEM" JOIN "BOOKS_JOURNAL_ENTRY"
                    ON "JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY" = "JOURNAL_ENTRY_ID"
                WHERE "JOURNAL_ENTRY_POSTED" = 1 AND "JOURNAL_ENTRY_ENTRY_DATE" <= DATE '2025-12-31'""";
        assertEquals(rows(upTo), rows(read, new String[] {"2025-12-01", "2025-12-31"}, ""));
    }

    @Test
    void theBalanceSheetAnswersWhatItsReferenceDoes() throws SQLException {
        assertEquivalent("BalanceSheet", resource("BalanceSheet.sql"), query("BalanceSheet"));
    }

    @Test
    void theCashFlowAnswersWhatItsReferenceDoes() throws SQLException {
        assertEquivalent("CashFlow", resource("CashFlow.sql"), query("CashFlow"));
    }

    @Test
    void theDocumentTotalsAreComputedOnce() {
        for (String type : new String[] {"decimal", "double"}) {
            String view = correspondenceView(IntentParser.parse(BOOKS.replace("type: decimal", "type: " + type)));
            assertFalse(view.contains("(SELECT SUM("), "no total is summed per line: " + view);
            assertEquals(1, view.split("GROUP BY", -1).length - 1, view);
        }
    }

    /**
     * The total less the line's own amount is exactly the others' total only for amounts read exactly.
     */
    @Test
    void floatingAmountsAreReadExactly() {
        String view = correspondenceView(IntentParser.parse(BOOKS.replace("type: decimal", "type: double")));
        assertTrue(view.contains("SUM(CAST(COALESCE(JournalEntryItemDocumentTotal.\"JOURNAL_ENTRY_ITEM_DEBIT\", 0) AS DECIMAL(34,12)))"),
                view);
        assertFalse(correspondenceView(MODEL).contains("SUM(CAST("), "a decimal needs no cast");
    }

    @Test
    void aStatementReadsNoLinePastItsWindow() {
        assertTrue(query("BalanceSheet").contains("AND (JournalEntry.\"JOURNAL_ENTRY_ENTRY_DATE\" <= :toDate"
                + " OR JournalEntry.\"JOURNAL_ENTRY_ENTRY_DATE\" <= :fromDate)\nGROUP BY"), query("BalanceSheet"));
    }

    private static void assertEquivalent(String report, String reference, String generated) throws SQLException {
        int compared = 0;
        for (String[] window : WINDOWS) {
            for (String search : new String[] {"", "41"}) {
                List<String> rows = rows(literal(reference, window, search));
                compared += rows.size() - 1;
                assertEquals(rows, rows(generated, window, search), report + " " + String.join("..", window) + " [" + search + "]");
            }
        }
        assertTrue(compared > 20, "the comparison read only " + compared + " rows");
    }

    /**
     * The report's rows are those of its query without the bound on the lines it reads, less the groups
     * with no line up to that bound.
     */
    private static void assertBoundedAs(String report, String date, String joined) throws SQLException {
        String query = query(report);
        String bound = date + " " + READ_BOUND;
        assertTrue(query.contains(bound), query);
        String unbounded =
                query.contains(joined + bound) && !joined.isEmpty() ? query.replace(joined + bound, "") : query.replace(bound, "TRUE");
        assertFalse(unbounded.contains(READ_BOUND), unbounded);
        assertEquivalent(report, unbounded + "\nHAVING MIN(" + date + ") " + READ_BOUND, query);
    }

    /**
     * The query with its parameters as literals: a statement of its own, so nothing of it is reused.
     */
    private static String literal(String query, String[] window, String search) {
        return query.replace(":accountCode", "'" + search + "'")
                    .replace(":fromDate", "DATE '" + window[0] + "'")
                    .replace(":toDate", "DATE '" + window[1] + "'");
    }

    private static String query(String name) {
        return (String) ReportIntentGenerator.buildForTest(TestContexts.context(MODEL), report(MODEL, name))
                                             .get("query");
    }

    private static String correspondenceView(IntentModel model) {
        return ReportIntentGenerator.buildViewsForTest(TestContexts.context(model), report(model, "GeneralLedger"))
                                    .values()
                                    .iterator()
                                    .next();
    }

    private static ReportIntent report(IntentModel model, String name) {
        return model.getReports()
                    .stream()
                    .filter(candidate -> name.equals(candidate.getName()))
                    .findFirst()
                    .orElseThrow();
    }

    /** Runs the query as the generated repository does, its named parameters bound to a statement. */
    private static List<String> rows(String query, String[] window, String search) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(PARAMETER.matcher(query)
                                                                                .replaceAll("?"))) {
            Matcher parameters = PARAMETER.matcher(query);
            for (int index = 1; parameters.find(); index++) {
                statement.setObject(index, switch (parameters.group(1)) {
                    case "fromDate" -> Date.valueOf(window[0]);
                    case "toDate" -> Date.valueOf(window[1]);
                    case "accountCode" -> search;
                    default -> throw new IllegalArgumentException("Unknown parameter [" + parameters.group(1) + "]");
                });
            }
            try (ResultSet result = statement.executeQuery()) {
                return rows(result);
            }
        }
    }

    private static List<String> rows(String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            return rows(result);
        }
    }

    /** The result as text in a fixed order, the column names first. */
    private static List<String> rows(ResultSet result) throws SQLException {
        int columns = result.getMetaData()
                            .getColumnCount();
        List<String> names = new ArrayList<>();
        for (int column = 1; column <= columns; column++) {
            names.add(result.getMetaData()
                            .getColumnLabel(column));
        }
        List<String> rows = new ArrayList<>();
        while (result.next()) {
            List<String> cells = new ArrayList<>();
            for (int column = 1; column <= columns; column++) {
                cells.add(result.getObject(column) instanceof BigDecimal number ? number.setScale(COMPARED_DECIMALS, RoundingMode.HALF_UP)
                                                                                        .toPlainString()
                        : result.getString(column));
            }
            rows.add(cells.toString());
        }
        rows.sort(null);
        rows.add(0, names.toString());
        return rows;
    }

    private static String resource(String name) {
        try (InputStream in = BalanceReportEquivalenceTest.class.getResourceAsStream(RESOURCES + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot read [" + name + "]", ex);
        }
    }

    /** An account's only line, on a posted entry that has no date yet. */
    private static void seedUndatedEntry() throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("INSERT INTO \"BOOKS_JOURNAL_ENTRY\" VALUES (" + (ENTRIES + 1) + ", NULL, 1)");
            statement.execute(
                    "INSERT INTO \"BOOKS_JOURNAL_ENTRY_ITEM\" VALUES (0, 5, NULL, " + (ENTRIES + 1) + ", " + ACCOUNT_UNDATED_ONLY + ")");
        }
    }

    /** Entries over 2025 - 2027 of one to seven lines each - the same ones on every run. */
    private static void seedEntries() throws SQLException {
        Random random = new Random(9243);
        LocalDate firstDay = LocalDate.of(2025, 1, 1);
        try (PreparedStatement entry = connection.prepareStatement("INSERT INTO \"BOOKS_JOURNAL_ENTRY\" VALUES (?, ?, ?)");
                PreparedStatement line = connection.prepareStatement("INSERT INTO \"BOOKS_JOURNAL_ENTRY_ITEM\" VALUES (?, ?, ?, ?, ?)")) {
            int lineId = 0;
            for (int entryId = 1; entryId <= ENTRIES; entryId++) {
                LocalDate date = firstDay.plusDays(random.nextInt(3 * 365));
                boolean later = entryId <= 2;
                if (later) {
                    date = LocalDate.of(2027, 3, entryId);
                } else if (entryId <= 5) {
                    // Both bounds of the 2026 window, one of them twice.
                    date = entryId == 5 ? LocalDate.of(2026, 12, 31) : LocalDate.of(2026, 1, 1);
                }
                entry.setInt(1, entryId);
                entry.setDate(2, Date.valueOf(date));
                entry.setInt(3, later || random.nextInt(12) != 0 ? 1 : 0);
                entry.executeUpdate();

                int lines = entryId % 30 == 0 ? 1 : 2 + random.nextInt(6);
                for (int index = 0; index < lines; index++) {
                    BigDecimal amount = BigDecimal.valueOf(random.nextInt(100_000) - (random.nextInt(8) == 0 ? 100_000 : 0), 2);
                    if (random.nextInt(20) == 0) {
                        amount = BigDecimal.ZERO;
                    }
                    boolean debit = index == 0 || index > 1 && random.nextBoolean();
                    boolean both = random.nextInt(12) == 0;
                    line.setInt(1, ++lineId);
                    line.setBigDecimal(2, debit || both ? amount : null);
                    line.setBigDecimal(3, !debit || both ? amount : null);
                    line.setInt(4, entryId);
                    line.setInt(5, later && index == 0 ? ACCOUNT_LATER_ONLY : LEAVES[random.nextInt(LEAVES.length)]);
                    line.executeUpdate();
                }
            }
        }
    }
}
