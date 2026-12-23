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
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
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
 * The generated {@code kind: ledger} query answers row for row what its first form did (dirigible
 * #9242): that form - one correlated subquery per line, the opening balance computed in each arm -
 * says what each cell means, so it is kept as the reference in
 * {@code ledger-equivalence/<Report>.sql} and both run over the same seeded books.
 *
 * <p>
 * The books hold what the two forms could disagree on: entries with several accounts on each side,
 * lines carrying both amounts or none, negative (reversal) and zero amounts, drafts, one-line
 * entries, missing partners, accounts with no lines at all or only before / after the window, two
 * accounts of one code, and an opening register.
 */
class LedgerReportEquivalenceTest {

    private static final String RESOURCES = "/ledger-equivalence/";
    private static final IntentModel MODEL = IntentParser.parse(resource("books.intent"));

    private static final int ENTRIES = 90;
    private static final int[] LEAVES = {3, 4, 6, 7, 8, 13};
    private static final int LAST_ACCOUNT = 13;
    /** Accounts whose lines are all after the windows below, all drafts, all before them. */
    private static final int ACCOUNT_LATER_ONLY = 10;
    private static final int ACCOUNT_DRAFT_ONLY = 11;
    private static final int ACCOUNT_EARLIER_ONLY = 12;

    /** A named parameter of a query, but not a cast's double colon. */
    private static final Pattern PARAMETER = Pattern.compile("(?<!:):([A-Za-z]\\w*)");
    private static final String PAGE = " LIMIT 5 OFFSET 3";

    private static final String[][] WINDOWS = {{"1900-01-01", "9999-12-31"}, {"2026-01-01", "2026-12-31"}, {"2026-05-01", "2026-07-31"},
            {"2026-01-01", "2026-01-01"}, {"2030-01-01", "2030-12-31"}, {"2026-12-31", "2026-01-01"}};

    private static final String[] SCHEMA = {
            "CREATE TABLE \"BOOKS_ACCOUNT\" (\"ACCOUNT_ID\" INT PRIMARY KEY, \"ACCOUNT_CODE\" VARCHAR(20),"
                    + " \"ACCOUNT_NAME\" VARCHAR(100), \"ACCOUNT_PARENT\" INT)",
            "CREATE TABLE \"BOOKS_ACCOUNT_LANG\" (\"Id\" INT, \"Language\" VARCHAR(20), \"Name\" VARCHAR(100))",
            "CREATE TABLE \"BOOKS_PARTNER\" (\"PARTNER_ID\" INT PRIMARY KEY, \"PARTNER_NAME\" VARCHAR(100))",
            "CREATE TABLE \"BOOKS_JOURNAL_ENTRY\" (\"JOURNAL_ENTRY_ID\" INT PRIMARY KEY, \"JOURNAL_ENTRY_ENTRY_DATE\" DATE,"
                    + " \"JOURNAL_ENTRY_REFERENCE\" VARCHAR(20), \"JOURNAL_ENTRY_POSTED\" INT)",
            "CREATE TABLE \"BOOKS_JOURNAL_ENTRY_ITEM\" (\"JOURNAL_ENTRY_ITEM_ID\" INT PRIMARY KEY,"
                    + " \"JOURNAL_ENTRY_ITEM_DEBIT\" DECIMAL(18,2), \"JOURNAL_ENTRY_ITEM_CREDIT\" DECIMAL(18,2),"
                    + " \"JOURNAL_ENTRY_ITEM_NOTE\" VARCHAR(100), \"JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY\" INT,"
                    + " \"JOURNAL_ENTRY_ITEM_ACCOUNT\" INT, \"JOURNAL_ENTRY_ITEM_CUSTOMER\" INT, \"JOURNAL_ENTRY_ITEM_SUPPLIER\" INT)",
            "CREATE TABLE \"BOOKS_OPENING_BALANCE\" (\"OPENING_BALANCE_ID\" INT PRIMARY KEY, \"OPENING_BALANCE_YEAR\" INT,"
                    + " \"OPENING_BALANCE_DEBIT\" DECIMAL(18,2), \"OPENING_BALANCE_CREDIT\" DECIMAL(18,2), \"OPENING_BALANCE_ACCOUNT\" INT)",
            "INSERT INTO \"BOOKS_ACCOUNT\" VALUES (1,'4','Settlements',NULL), (2,'41','Receivables',1), (3,'411','Customers',2),"
                    + " (4,'412','Advances',2), (5,'50','Money',NULL), (6,'501','Cash',5), (7,'701','Sales',NULL),"
                    + " (8,'401','Suppliers',1), (9,'999','Unused',NULL), (10,'998','Later',NULL), (11,'997','Drafts',NULL),"
                    + " (12,'996','Earlier',NULL), (13,'411','Customers abroad',NULL)",
            "INSERT INTO \"BOOKS_ACCOUNT_LANG\" VALUES (3,'bg','Клиенти'), (8,'bg','Доставчици')",
            "INSERT INTO \"BOOKS_PARTNER\" VALUES (1,'Alpha'), (2,'Beta'), (3,NULL), (4,'Alpha')",
            "INSERT INTO \"BOOKS_OPENING_BALANCE\" VALUES (1,2025,500,NULL,3), (2,2026,1000.55,NULL,3), (3,2026,NULL,400,8),"
                    + " (4,2027,77,NULL,3), (5,2026,3,NULL,9)"};

    private static Connection connection;

    @BeforeAll
    static void seed() throws SQLException {
        connection = DriverManager.getConnection("jdbc:h2:mem:ledgerequivalence", "sa", "");
        try (Statement statement = connection.createStatement()) {
            for (String sql : SCHEMA) {
                statement.execute(sql);
            }
            for (ReportIntent report : MODEL.getReports()) {
                for (Map.Entry<String, String> view : ReportIntentGenerator.buildViewsForTest(TestContexts.context(MODEL), report)
                                                                           .entrySet()) {
                    // Both forms read the same account tree; kept as rows, H2 does not recurse per query.
                    String kind = view.getKey()
                                      .endsWith("_ACCOUNT_TREE") ? "TABLE" : "VIEW";
                    statement.execute("CREATE " + kind + " \"" + view.getKey() + "\" AS " + view.getValue());
                }
            }
        }
        seedEntries();
    }

    @AfterAll
    static void close() throws SQLException {
        connection.close();
    }

    @Test
    void theAccountAnalysisAnswersWhatItsReferenceDoes() throws SQLException {
        assertEquivalent("AccountAnalysis", new String[] {""}, new String[] {"", "bg"});
    }

    @Test
    void theAnalysisOfAnotherRelationWithParametersAnswersWhatItsReferenceDoes() throws SQLException {
        assertEquivalent("PartnerAnalysis", new String[] {"", "41", "none"}, new String[] {""});
    }

    @Test
    void theCardOverAnOpeningRegisterAnswersWhatItsReferenceDoes() throws SQLException {
        assertEquivalent("AccountCard", new String[] {""}, new String[] {""});
    }

    /**
     * One prepared statement answering several accounts in turn, as a connection of the pool does. H2
     * reuses the last result of a part of a query whose own text binds no changed parameter: with the
     * lines in a common table expression the closing row of a chart without groups stayed the previous
     * account's.
     */
    @Test
    void aReusedStatementAnswersTheAccountItIsAskedFor() throws SQLException {
        IntentModel flatChart = IntentParser.parse(resource("books.intent").replace("hierarchy: parent", ""));
        for (String report : new String[] {"AccountAnalysis", "AccountCard"}) {
            String query = query(flatChart, report);
            assertFalse(query.contains("ACCOUNT_TREE"), query);
            for (String[] window : WINDOWS) {
                for (int account : new int[] {3, 8, 9, 3}) {
                    assertEquals(rows(literal(query, window, account, "", "")), rows(query, window, account, "", ""),
                            report + " " + String.join("..", window) + " account " + account);
                }
            }
        }
    }

    @Test
    void theOpeningBalanceIsComputedOnceWithoutTheTablesOnlyTheColumnsRead() {
        String query = query(MODEL, "AccountAnalysis");
        assertEquals(1, occurrences(query, "\"JOURNAL_ENTRY_ENTRY_DATE\" < :fromDate"));
        assertFalse(openingArm(query).contains("BOOKS_PARTNER"), query);
        // A parameter reading a partner's name keeps the partner in the opening balance it narrows.
        String filtered = query(MODEL, "PartnerAnalysis");
        assertTrue(openingArm(filtered).contains("BOOKS_PARTNER"), filtered);
    }

    private static String openingArm(String query) {
        return query.substring(0, query.indexOf("UNION ALL"));
    }

    /**
     * A parameter on a translated column compares the translation (#9610), so the opening balance it
     * narrows needs the language table too - without it the whole report failed.
     */
    @Test
    void aParameterOnATranslatedColumnNarrowsTheOpeningBalanceToo() throws SQLException {
        String query = query(MODEL, "NamedAccountAnalysis").replace(":accountName", "'Клиенти'");
        List<String> rows = rows(literal(query, WINDOWS[1], 1, "", "bg"));
        String expected = "SELECT SUM(COALESCE(I.\"JOURNAL_ENTRY_ITEM_DEBIT\", 0) - COALESCE(I.\"JOURNAL_ENTRY_ITEM_CREDIT\", 0))"
                + " FROM \"BOOKS_JOURNAL_ENTRY_ITEM\" I JOIN \"BOOKS_JOURNAL_ENTRY\" E"
                + " ON E.\"JOURNAL_ENTRY_ID\" = I.\"JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY\" WHERE I.\"JOURNAL_ENTRY_ITEM_ACCOUNT\" = 3"
                + " AND I.\"JOURNAL_ENTRY_ITEM_CUSTOMER\" = 1 AND E.\"JOURNAL_ENTRY_ENTRY_DATE\" < DATE '2026-01-01'";
        assertEquals("[" + rows(expected).get(1)
                                         .replaceAll("[\\[\\]]", "")
                + "]",
                "[" + rows.get(1)
                          .replaceAll(".*, |]", "")
                        + "]");
    }

    /**
     * A filter that is an alternative is one condition beside the window: read as
     * {@code window AND a OR
     * b}, a hierarchical account's card listed lines of other years and opened with them.
     */
    @Test
    void anAlternativeInTheFilterKeepsTheWindow() throws SQLException {
        List<String> rows = rows(literal(query(MODEL, "EitherStateAnalysis"), WINDOWS[1], 1, "", ""));

        assertTrue(rows.size() > 10, "lines in the window: " + rows);
        String balance =
                "SELECT COALESCE(SUM(COALESCE(I.\"JOURNAL_ENTRY_ITEM_DEBIT\", 0) - COALESCE(I.\"JOURNAL_ENTRY_ITEM_CREDIT\", 0)), 0),"
                        + " COUNT(*) FROM \"BOOKS_JOURNAL_ENTRY_ITEM\" I JOIN \"BOOKS_JOURNAL_ENTRY\" E"
                        + " ON E.\"JOURNAL_ENTRY_ID\" = I.\"JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY\""
                        + " WHERE I.\"JOURNAL_ENTRY_ITEM_ACCOUNT\" IN (1, 2, 3, 4, 8) AND E.\"JOURNAL_ENTRY_ENTRY_DATE\" ";
        String before = rows(balance + "< DATE '2026-01-01'").get(1);
        String inWindow = rows(balance + "BETWEEN DATE '2026-01-01' AND DATE '2026-12-31'").get(1);
        assertTrue(rows.get(1)
                       .endsWith(", " + before.substring(1, before.indexOf(',')) + "]"),
                "the opening balance: " + rows.get(1));
        assertEquals(inWindow.substring(inWindow.indexOf(',') + 2, inWindow.length() - 1), String.valueOf(rows.size() - 3),
                "the lines of the window");
    }

    /**
     * Compares the generated query with its reference over every window, account, search and language -
     * the rows in their order, and the two shapes the generated repository wraps a query in: a later
     * page and the count of a filtered report.
     */
    private static void assertEquivalent(String report, String[] searches, String[] languages) throws SQLException {
        String generated = query(MODEL, report);
        String reference = resource(report + ".sql").trim();
        int lines = 0;
        for (String[] window : WINDOWS) {
            for (int account = 0; account <= LAST_ACCOUNT; account++) {
                for (String search : searches) {
                    for (String language : languages) {
                        String expected = literal(reference, window, account, search, language);
                        String described =
                                report + " " + String.join("..", window) + " account " + account + " [" + search + "] " + language;
                        List<String> rows = rows(expected);
                        lines += rows.size() - 3;
                        assertEquals(rows, rows(generated, window, account, search, language), described);
                        assertEquals(rows(expected + PAGE), rows(generated + PAGE, window, account, search, language),
                                described + ", a page");
                        assertEquals(rows(filteredCount(expected)), rows(filteredCount(generated), window, account, search, language),
                                described + ", the filtered count");
                    }
                }
            }
        }
        assertTrue(lines > 300, "the comparison read only " + lines + " ledger lines");
    }

    private static String filteredCount(String query) {
        return "SELECT COUNT(*) AS \"REPORT_COUNT\" FROM (SELECT * FROM (" + query
                + ") AS \"REPORT_DATA\" WHERE \"Balance\" > 0) AS \"REPORT_TOTAL\"";
    }

    private static String query(IntentModel model, String name) {
        ReportIntent report = model.getReports()
                                   .stream()
                                   .filter(candidate -> name.equals(candidate.getName()))
                                   .findFirst()
                                   .orElseThrow();
        return (String) ReportIntentGenerator.buildForTest(TestContexts.context(model), report)
                                             .get("query");
    }

    /**
     * The query with its parameters as literals: a statement of its own, so nothing of it is reused.
     */
    private static String literal(String query, String[] window, int account, String search, String language) {
        return PARAMETER.matcher(query)
                        .replaceAll(match -> {
                            Object value = value(match.group(1), window, account, search, language);
                            return value instanceof Integer ? value.toString() : (value instanceof Date ? "DATE '" : "'") + value + "'";
                        });
    }

    /** Runs the query as the generated repository does, its named parameters bound to a statement. */
    private static List<String> rows(String query, String[] window, int account, String search, String language) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(PARAMETER.matcher(query)
                                                                                .replaceAll("?"))) {
            Matcher parameters = PARAMETER.matcher(query);
            for (int index = 1; parameters.find(); index++) {
                statement.setObject(index, value(parameters.group(1), window, account, search, language));
            }
            try (ResultSet result = statement.executeQuery()) {
                return rows(result);
            }
        }
    }

    private static Object value(String parameter, String[] window, int account, String search, String language) {
        return switch (parameter) {
            case "fromDate" -> Date.valueOf(window[0]);
            case "toDate" -> Date.valueOf(window[1]);
            case "account" -> account;
            case "accountCode" -> search;
            case "supplierName" -> "none".equals(search) ? search : "";
            case "language" -> language;
            default -> throw new IllegalArgumentException("Unknown parameter [" + parameter + "]");
        };
    }

    /** The result as text, the column names first. */
    private static List<String> rows(String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            return rows(result);
        }
    }

    private static List<String> rows(ResultSet result) throws SQLException {
        int columns = result.getMetaData()
                            .getColumnCount();
        List<String> rows = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int column = 1; column <= columns; column++) {
            names.add(result.getMetaData()
                            .getColumnLabel(column));
        }
        rows.add(names.toString());
        while (result.next()) {
            List<String> cells = new ArrayList<>();
            for (int column = 1; column <= columns; column++) {
                cells.add(result.getString(column));
            }
            rows.add(cells.toString());
        }
        return rows;
    }

    private static int occurrences(String text, String part) {
        return text.split(Pattern.quote(part), -1).length - 1;
    }

    private static String resource(String name) {
        try (InputStream in = LedgerReportEquivalenceTest.class.getResourceAsStream(RESOURCES + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot read [" + name + "]", ex);
        }
    }

    /** Entries over 2025 - 2027 of one to seven lines each - the same ones on every run. */
    private static void seedEntries() throws SQLException {
        Random random = new Random(9242);
        LocalDate firstDay = LocalDate.of(2025, 1, 1);
        try (PreparedStatement entry = connection.prepareStatement("INSERT INTO \"BOOKS_JOURNAL_ENTRY\" VALUES (?, ?, ?, ?)");
                PreparedStatement line =
                        connection.prepareStatement("INSERT INTO \"BOOKS_JOURNAL_ENTRY_ITEM\" VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            int lineId = 0;
            for (int entryId = 1; entryId <= ENTRIES; entryId++) {
                LocalDate date = firstDay.plusDays(random.nextInt(3 * 365));
                boolean posted = random.nextInt(12) != 0;
                int onlyAccount = 0;
                if (entryId <= 2) {
                    onlyAccount = ACCOUNT_LATER_ONLY;
                    date = LocalDate.of(2027, 3, entryId);
                    posted = true;
                } else if (entryId <= 4) {
                    onlyAccount = ACCOUNT_DRAFT_ONLY;
                    posted = false;
                } else if (entryId <= 6) {
                    onlyAccount = ACCOUNT_EARLIER_ONLY;
                    date = LocalDate.of(2025, 3, entryId);
                    posted = true;
                } else if (entryId <= 9) {
                    // Both bounds of the 2026 window, one of them twice.
                    date = entryId == 9 ? LocalDate.of(2026, 12, 31) : LocalDate.of(2026, 1, 1);
                }
                entry.setInt(1, entryId);
                entry.setDate(2, Date.valueOf(date));
                entry.setString(3, "R" + entryId);
                entry.setInt(4, posted ? 1 : 0);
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
                    line.setString(4, "line " + lineId);
                    line.setInt(5, entryId);
                    line.setInt(6, onlyAccount != 0 && index == 0 ? onlyAccount : LEAVES[random.nextInt(LEAVES.length)]);
                    setOptional(line, 7, random.nextInt(6));
                    setOptional(line, 8, random.nextInt(6));
                    line.executeUpdate();
                }
            }
        }
    }

    /** A partner's key, or none for a value no partner has. */
    private static void setOptional(PreparedStatement statement, int index, int partner) throws SQLException {
        if (partner >= 1 && partner <= 4) {
            statement.setInt(index, partner);
        } else {
            statement.setNull(index, Types.INTEGER);
        }
    }
}
