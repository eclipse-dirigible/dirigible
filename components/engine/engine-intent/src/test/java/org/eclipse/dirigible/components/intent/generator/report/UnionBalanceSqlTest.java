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
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.dirigible.components.intent.generator.TestContexts;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * A ledger kind over a {@code union:} of the posted lines and an opening-balance register kept
 * outside them (dirigible #8298), RUN against a real database: the opening columns must carry the
 * register's rows, and opening + period = closing must still hold for every account.
 */
class UnionBalanceSqlTest {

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
            #REPORT#
            """;

    private static final String TRIAL_BALANCE = """
              - name: TrialBalance
                kind: balance
                union:
                  - { source: JournalEntryItem, date: journalEntry.entryDate, debit: debit, credit: credit,
                      columns: { account: account } }
                  - { source: OpeningBalance, date: "startOfYear(year)", opening: true, debit: debit, credit: credit,
                      columns: { account: account } }
                dimensions: [account.code]
            """;

    private static final String BALANCE_SHEET = """
              - name: BalanceSheet
                kind: statement
                union:
                  - { source: JournalEntryItem, date: journalEntry.entryDate, debit: debit, credit: credit,
                      columns: { account: account } }
                  - { source: OpeningBalance, date: "startOfYear(year)", opening: true, debit: debit, credit: credit,
                      columns: { account: account } }
                account: account.code
                lines:
                  - { code: A, label: Receivables, accounts: "41*", measure: closingNetDebit }
                  - { code: B, label: Opening receivables, accounts: "41*", measure: openingNetDebit }
            """;

    private static final String[] SCHEMA = {
            "CREATE TABLE \"LEDGER_ACCOUNT\" (\"ACCOUNT_ID\" INT PRIMARY KEY, \"ACCOUNT_CODE\" VARCHAR(20))",
            "CREATE TABLE \"LEDGER_JOURNAL_ENTRY\" (\"JOURNAL_ENTRY_ID\" INT PRIMARY KEY, \"JOURNAL_ENTRY_ENTRY_DATE\" DATE)",
            "CREATE TABLE \"LEDGER_JOURNAL_ENTRY_ITEM\" (\"JOURNAL_ENTRY_ITEM_ID\" INT PRIMARY KEY,"
                    + " \"JOURNAL_ENTRY_ITEM_DEBIT\" DECIMAL(19,2), \"JOURNAL_ENTRY_ITEM_CREDIT\" DECIMAL(19,2),"
                    + " \"JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY\" INT, \"JOURNAL_ENTRY_ITEM_ACCOUNT\" INT)",
            "CREATE TABLE \"LEDGER_OPENING_BALANCE\" (\"OPENING_BALANCE_ID\" INT PRIMARY KEY, \"OPENING_BALANCE_YEAR\" INT,"
                    + " \"OPENING_BALANCE_DEBIT\" DECIMAL(19,2), \"OPENING_BALANCE_CREDIT\" DECIMAL(19,2), \"OPENING_BALANCE_ACCOUNT\" INT)",
            "INSERT INTO \"LEDGER_ACCOUNT\" VALUES (1,'4110'), (2,'5010')",
            "INSERT INTO \"LEDGER_JOURNAL_ENTRY\" VALUES (1, DATE '2025-12-31'), (2, DATE '2026-03-15')",
            // A line of the old year, and one inside the window.
            "INSERT INTO \"LEDGER_JOURNAL_ENTRY_ITEM\" VALUES (1, 30, NULL, 1, 1), (2, 500, NULL, 2, 1), (3, NULL, 200, 2, 2)",
            // The register: 2026 opens 4110 with 1000 debit and 5010 with 400 credit; 2027 is after the window.
            "INSERT INTO \"LEDGER_OPENING_BALANCE\" VALUES (1, 2026, 1000, NULL, 1), (2, 2026, NULL, 400, 2), (3, 2027, 9999, NULL, 1)"};

    @Test
    void aWindowStartingOnTheFirstOfJanuaryReadsTheRegisterInTheOpeningColumns() throws SQLException {
        Map<String, Map<String, BigDecimal>> rows = run(TRIAL_BALANCE, "2026-01-01", "2026-12-31", "Account Code");

        assertEquals(new BigDecimal("1030.00"), rows.get("4110")
                                                    .get("Opening Debit"),
                "the 2025 line and the register's 2026 row should be the opening debit");
        assertEquals(new BigDecimal("500.00"), rows.get("4110")
                                                   .get("Debit"),
                "only the March line is the period - the register row is not turnover");
        assertEquals(new BigDecimal("1530.00"), rows.get("4110")
                                                    .get("Closing Debit"),
                "closing is opening plus period, the 2027 row being after the window");
        assertEquals(new BigDecimal("400.00"), rows.get("5010")
                                                   .get("Opening Credit"));
        assertEquals(new BigDecimal("200.00"), rows.get("5010")
                                                   .get("Credit"));
        assertOpeningPlusPeriodIsClosing(rows);
    }

    @Test
    void theYearBeforeTheRegisterDoesNotSeeItsRows() throws SQLException {
        Map<String, Map<String, BigDecimal>> rows = run(TRIAL_BALANCE, "2025-01-01", "2025-12-31", "Account Code");

        assertEquals(0, BigDecimal.ZERO.compareTo(rows.get("4110")
                                                      .get("Opening Debit")));
        assertEquals(new BigDecimal("30.00"), rows.get("4110")
                                                  .get("Debit"));
        assertEquals(new BigDecimal("30.00"), rows.get("4110")
                                                  .get("Closing Debit"),
                "the 2026 register row must not leak into the previous year's window");
        assertOpeningPlusPeriodIsClosing(rows);
    }

    @Test
    void aWindowSpanningTheRegisterDateCountsItOnceAsPeriod() throws SQLException {
        Map<String, Map<String, BigDecimal>> rows = run(TRIAL_BALANCE, "2025-01-01", "2026-12-31", "Account Code");

        assertEquals(new BigDecimal("1530.00"), rows.get("4110")
                                                    .get("Debit"));
        assertEquals(new BigDecimal("1530.00"), rows.get("4110")
                                                    .get("Closing Debit"));
        assertOpeningPlusPeriodIsClosing(rows);
    }

    @Test
    void aStatementFromTheFirstOfJanuaryReadsTheRegisterAsOpening() throws SQLException {
        Map<String, Map<String, BigDecimal>> rows = run(BALANCE_SHEET, "2026-01-01", "2026-12-31", "Code");

        assertEquals(new BigDecimal("1530.00"), rows.get("A")
                                                    .get("Amount"));
        assertEquals(new BigDecimal("1030.00"), rows.get("B")
                                                    .get("Amount"));
    }

    @Test
    void anOpeningRegisterNeedsAStartOfYearDate() {
        String report = TRIAL_BALANCE.replace("date: \"startOfYear(year)\", opening: true", "date: journalEntry.entryDate, opening: true");
        IntentValidationException refused =
                assertThrows(IntentValidationException.class, () -> IntentParser.parse(MODEL.replace("#REPORT#", report)));
        assertTrue(refused.getMessage()
                          .contains("its date must be startOfYear"),
                refused.getMessage());
    }

    private static void assertOpeningPlusPeriodIsClosing(Map<String, Map<String, BigDecimal>> rows) {
        for (Map<String, BigDecimal> row : rows.values()) {
            assertEquals(0, row.get("Opening Debit")
                               .add(row.get("Debit"))
                               .compareTo(row.get("Closing Debit")),
                    "opening + period should equal closing");
            assertEquals(0, row.get("Opening Credit")
                               .add(row.get("Credit"))
                               .compareTo(row.get("Closing Credit")),
                    "opening + period should equal closing");
        }
    }

    @Test
    void aWindowStartingAfterTheRegisterDateReadsItInTheOpeningColumns() throws SQLException {
        Map<String, Map<String, BigDecimal>> rows = run(TRIAL_BALANCE, "2026-02-01", "2026-12-31", "Account Code");

        assertEquals(new BigDecimal("1030.00"), rows.get("4110")
                                                    .get("Opening Debit"),
                "the register row and the 2025 line should be the opening debit");
        assertEquals(new BigDecimal("400.00"), rows.get("5010")
                                                   .get("Opening Credit"),
                "the register's credit side should be the opening credit");
        assertEquals(new BigDecimal("500.00"), rows.get("4110")
                                                   .get("Debit"));
        assertEquals(new BigDecimal("200.00"), rows.get("5010")
                                                   .get("Credit"));
        for (Map<String, BigDecimal> row : rows.values()) {
            assertEquals(0, row.get("Opening Debit")
                               .add(row.get("Debit"))
                               .compareTo(row.get("Closing Debit")),
                    "opening + period should equal closing");
            assertEquals(0, row.get("Opening Credit")
                               .add(row.get("Credit"))
                               .compareTo(row.get("Closing Credit")),
                    "opening + period should equal closing");
        }
    }

    @Test
    void aStatementReadsTheRegisterToo() throws SQLException {
        Map<String, Map<String, BigDecimal>> rows = run(BALANCE_SHEET, "2026-02-01", "2026-12-31", "Code");

        assertEquals(new BigDecimal("1530.00"), rows.get("A")
                                                    .get("Amount"));
        assertEquals(new BigDecimal("1030.00"), rows.get("B")
                                                    .get("Amount"));
    }

    @Test
    void anAccountAnalysisCannotReadAUnion() {
        String report = TRIAL_BALANCE.replace("kind: balance", "kind: ledger");
        IntentValidationException refused =
                assertThrows(IntentValidationException.class, () -> IntentParser.parse(MODEL.replace("#REPORT#", report)));
        assertTrue(refused.getMessage()
                          .contains("cannot be combined with kind [ledger]"),
                "an account analysis needs one source's key order: " + refused.getMessage());
    }

    @Test
    void aMemberMapsDebitAndCreditNotAnAmount() {
        String report = TRIAL_BALANCE.replaceFirst("debit: debit, credit: credit,", "amount: debit,");
        IntentValidationException refused =
                assertThrows(IntentValidationException.class, () -> IntentParser.parse(MODEL.replace("#REPORT#", report)));
        assertTrue(refused.getMessage()
                          .contains("maps amount, but under kind: balance or statement a member maps debit and credit"),
                refused.getMessage());
    }

    @Test
    void startOfYearNeedsAnIntegerField() {
        String report = TRIAL_BALANCE.replace("startOfYear(year)", "startOfYear(debit)");
        IntentValidationException refused =
                assertThrows(IntentValidationException.class, () -> IntentParser.parse(MODEL.replace("#REPORT#", report)));
        assertTrue(refused.getMessage()
                          .contains("must be an integer field"),
                refused.getMessage());
    }

    private static Map<String, Map<String, BigDecimal>> run(String report, String from, String to, String key) throws SQLException {
        IntentModel model = IntentParser.parse(MODEL.replace("#REPORT#", report));
        String query = (String) ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                     .get(0))
                                                     .get("query");
        query = query.replace(":fromDate", "DATE '" + from + "'")
                     .replace(":toDate", "DATE '" + to + "'");
        Map<String, Map<String, BigDecimal>> rows = new LinkedHashMap<>();
        try (Connection connection = database(model);
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(query)) {
            java.sql.ResultSetMetaData meta = result.getMetaData();
            while (result.next()) {
                Map<String, BigDecimal> row = new LinkedHashMap<>();
                for (int i = 1; i <= meta.getColumnCount(); i++) {
                    if (!meta.getColumnLabel(i)
                             .equals(key)
                            && meta.getColumnType(i) != java.sql.Types.VARCHAR) {
                        row.put(meta.getColumnLabel(i), result.getBigDecimal(i));
                    }
                }
                rows.put(result.getString(key), row);
            }
        }
        return rows;
    }

    private static Connection database(IntentModel model) throws SQLException {
        Connection connection = DriverManager.getConnection("jdbc:h2:mem:unionbalance;DB_CLOSE_DELAY=-1;INIT=SET SCHEMA PUBLIC");
        try (Statement statement = connection.createStatement()) {
            statement.execute("DROP ALL OBJECTS");
            for (String ddl : SCHEMA) {
                statement.execute(ddl);
            }
            for (Map.Entry<String, String> view : ReportIntentGenerator.buildViewsForTest(TestContexts.context(model), model.getReports()
                                                                                                                            .get(0))
                                                                       .entrySet()) {
                statement.execute("CREATE VIEW \"" + view.getKey() + "\" AS " + view.getValue());
            }
        }
        return connection;
    }
}
