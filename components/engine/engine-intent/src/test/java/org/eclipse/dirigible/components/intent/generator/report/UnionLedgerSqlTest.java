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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.generator.TestContexts;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * An account analysis ({@code kind: ledger}) over a {@code union:} of the posted lines and an
 * opening-balance register (dirigible #9336), RUN against a real database: the opening row carries
 * the register and everything posted before the window, and the running balance is continuous
 * across the members in one deterministic order.
 */
class UnionLedgerSqlTest {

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
                  - { name: number, type: integer }
                  - { name: documentNumber, type: string }
              - name: JournalEntryItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: debit, type: decimal }
                  - { name: credit, type: decimal }
                  - { name: note, type: string }
                relations:
                  - { name: journalEntry, kind: manyToOne, to: JournalEntry, composition: true }
                  - { name: account, kind: manyToOne, to: Account, required: true }
              - name: OpeningBalance
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: year, type: integer }
                  - { name: debit, type: decimal }
                  - { name: credit, type: decimal }
                  - { name: documentNumber, type: string }
                relations:
                  - { name: account, kind: manyToOne, to: Account, required: true }
            reports:
              - name: AccountCard
                kind: ledger
                union:
                  - { source: JournalEntryItem, date: journalEntry.entryDate, debit: debit, credit: credit,
                      columns: { account: account } }
                  - { source: OpeningBalance, date: "startOfYear(year)", opening: true, debit: debit, credit: credit,
                      columns: { account: account } }
                account: account
                columns: [source]
              - name: AccountAnalysis
                kind: ledger
                union:
                  - { source: JournalEntryItem, date: journalEntry.entryDate, debit: debit, credit: credit,
                      columns: { account: account, number: journalEntry.number, documentNumber: journalEntry.documentNumber,
                                 note: note } }
                  - { source: OpeningBalance, date: "startOfYear(year)", opening: true, debit: debit, credit: credit,
                      columns: { account: account, documentNumber: documentNumber } }
                account: account
                columns: [source, number, documentNumber, note]
                correspondence: account.code
            """;

    private static final String[] SCHEMA = {
            "CREATE TABLE \"LEDGER_ACCOUNT\" (\"ACCOUNT_ID\" INT PRIMARY KEY, \"ACCOUNT_CODE\" VARCHAR(20))",
            "CREATE TABLE \"LEDGER_JOURNAL_ENTRY\" (\"JOURNAL_ENTRY_ID\" INT PRIMARY KEY, \"JOURNAL_ENTRY_ENTRY_DATE\" DATE,"
                    + " \"JOURNAL_ENTRY_NUMBER\" INT, \"JOURNAL_ENTRY_DOCUMENT_NUMBER\" VARCHAR(20))",
            "CREATE TABLE \"LEDGER_JOURNAL_ENTRY_ITEM\" (\"JOURNAL_ENTRY_ITEM_ID\" INT PRIMARY KEY,"
                    + " \"JOURNAL_ENTRY_ITEM_DEBIT\" DECIMAL(19,2), \"JOURNAL_ENTRY_ITEM_CREDIT\" DECIMAL(19,2),"
                    + " \"JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY\" INT, \"JOURNAL_ENTRY_ITEM_ACCOUNT\" INT, \"JOURNAL_ENTRY_ITEM_NOTE\" VARCHAR(100))",
            "CREATE TABLE \"LEDGER_OPENING_BALANCE\" (\"OPENING_BALANCE_ID\" INT PRIMARY KEY, \"OPENING_BALANCE_YEAR\" INT,"
                    + " \"OPENING_BALANCE_DEBIT\" DECIMAL(19,2), \"OPENING_BALANCE_CREDIT\" DECIMAL(19,2), \"OPENING_BALANCE_ACCOUNT\" INT,"
                    + " \"OPENING_BALANCE_DOCUMENT_NUMBER\" VARCHAR(20))",
            "INSERT INTO \"LEDGER_ACCOUNT\" VALUES (1,'4110'), (2,'5010')",
            "INSERT INTO \"LEDGER_JOURNAL_ENTRY\" VALUES (1, DATE '2025-12-31', 1, 'JV-1'), (2, DATE '2026-01-01', 2, 'JV-2'),"
                    + " (3, DATE '2026-03-15', 3, 'JV-3')",
            // Item 1 is of the old year, 4 is posted on the register's own date, 2 and 3 are inside the year.
            "INSERT INTO \"LEDGER_JOURNAL_ENTRY_ITEM\" VALUES (1, 30, NULL, 1, 1, 'carried'), (4, 70, NULL, 2, 1, NULL),"
                    + " (2, 500, NULL, 3, 1, 'sale'), (3, NULL, 200, 3, 2, NULL), (5, NULL, 25, 3, 1, 'discount')",
            // 2026 opens 4110 with 1000 debit and 5010 with 400 credit; 2027 is after every window.
            "INSERT INTO \"LEDGER_OPENING_BALANCE\" VALUES (1, 2026, 1000, NULL, 1, 'OB-2026'), (2, 2026, NULL, 400, 2, 'OB-2026'),"
                    + " (3, 2027, 9999, NULL, 1, 'OB-2027')"};

    /** One ledger row as read back. */
    private record Row(String line, String date, String source, BigDecimal debit, BigDecimal credit, BigDecimal balance) {
    }

    @Test
    void aWindowStartingOnTheFirstOfJanuaryOpensWithTheRegisterAndTheYearsBefore() throws SQLException {
        List<Row> rows = card("2026-01-01", "2026-12-31", 1);

        assertEquals("Opening balance", rows.get(0)
                                            .line());
        assertEquals(new BigDecimal("1030.00"), rows.get(0)
                                                    .balance(),
                "the register row dated 1 January and the 2025 line open the window");
        assertEquals(List.of("JournalEntryItem", "JournalEntryItem", "JournalEntryItem"), rows.subList(1, 4)
                                                                                              .stream()
                                                                                              .map(Row::source)
                                                                                              .toList(),
                "the register is not a line of a window it opens");
        assertEquals(List.of(new BigDecimal("1100.00"), new BigDecimal("1600.00"), new BigDecimal("1575.00")), rows.subList(1, 4)
                                                                                                                   .stream()
                                                                                                                   .map(Row::balance)
                                                                                                                   .toList());
        Row closing = rows.get(4);
        assertEquals("Closing balance", closing.line());
        assertEquals(new BigDecimal("570.00"), closing.debit());
        assertEquals(new BigDecimal("25.00"), closing.credit());
        assertEquals(new BigDecimal("1575.00"), closing.balance(), "closing = opening + debit - credit");
    }

    @Test
    void aMidYearWindowOpensWithTheRegisterAndEverythingPostedBeforeIt() throws SQLException {
        List<Row> rows = card("2026-02-01", "2026-12-31", 1);

        assertEquals(new BigDecimal("1100.00"), rows.get(0)
                                                    .balance(),
                "register 1000 + 2025 line 30 + the 1 January line 70");
        assertEquals(4, rows.size(), "opening, the two March lines of the account, closing");
        assertEquals(List.of("1600.00", "1575.00"), rows.subList(1, 3)
                                                        .stream()
                                                        .map(r -> r.balance()
                                                                   .toPlainString())
                                                        .toList());
        assertEquals(new BigDecimal("1575.00"), rows.get(3)
                                                    .balance(),
                "the running balance of the last line is the closing balance");
    }

    @Test
    void theRegisterRowsComeFirstOnTheirDayAndTheBalanceRunsAcrossTheMembers() throws SQLException {
        List<Row> rows = card("2025-06-01", "2026-12-31", 1);

        assertEquals(0, rows.get(0)
                            .balance()
                            .signum(),
                "nothing is posted or registered before the window");
        assertEquals(List.of("JournalEntryItem", "OpeningBalance", "JournalEntryItem", "JournalEntryItem", "JournalEntryItem"),
                rows.subList(1, 6)
                    .stream()
                    .map(Row::source)
                    .toList(),
                "the register's row precedes the posted line dated the same day");
        assertEquals(List.of("30.00", "1030.00", "1100.00", "1600.00", "1575.00"), rows.subList(1, 6)
                                                                                       .stream()
                                                                                       .map(r -> r.balance()
                                                                                                  .toPlainString())
                                                                                       .toList());
        assertEquals(new BigDecimal("1575.00"), rows.get(6)
                                                    .balance());
    }

    @Test
    void anotherAccountHasItsOwnOpening() throws SQLException {
        List<Row> rows = card("2026-01-01", "2026-12-31", 2);

        assertEquals(new BigDecimal("-400.00"), rows.get(0)
                                                    .balance());
        assertEquals(new BigDecimal("-600.00"), rows.get(rows.size() - 1)
                                                    .balance());
    }

    @Test
    void theAccountMustBeAColumnTheMembersPassThrough() {
        IntentValidationException refused = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(MODEL.replace("account: account", "account: wallet")));
        assertTrue(refused.getMessage()
                          .contains("is not a to-one column of the union"),
                refused.getMessage());
    }

    @Test
    void aRegisterNotMarkedOpeningIsAnOrdinaryDatedLine() throws SQLException {
        List<Row> rows = card(MODEL.replace("opening: true, ", ""), "2026-01-01", "2026-12-31", 1);

        assertEquals(new BigDecimal("30.00"), rows.get(0)
                                                  .balance(),
                "only the line posted before the window opens it");
        assertEquals(List.of("JournalEntryItem", "OpeningBalance"), rows.subList(1, 3)
                                                                        .stream()
                                                                        .map(Row::source)
                                                                        .toList(),
                "the register row is a line of the window it is dated in, after the posted one of its day (member order)");
    }

    @Test
    void anOpeningRegisterNeedsAStartOfYearDate() {
        IntentValidationException refused = assertThrows(IntentValidationException.class, () -> IntentParser.parse(
                MODEL.replace("date: \"startOfYear(year)\", opening: true", "date: journalEntry.entryDate, opening: true")));
        assertTrue(refused.getMessage()
                          .contains("its date must be startOfYear"),
                refused.getMessage());
    }

    @Test
    void anAnalysisCarriesEachLinesDocumentColumnsAndCounterAccountsAndNullForTheRegister() throws SQLException {
        List<Map<String, String>> rows = analysis("2025-06-01", "2026-12-31");

        assertEquals(7, rows.size(), "opening, five lines, closing: " + rows);
        assertEquals(Arrays.asList("Opening balance", null, null, null, null, null), cells(rows.get(0)), "the framing row carries none");
        assertEquals(Arrays.asList(null, "JournalEntryItem", "1", "JV-1", "carried", null), cells(rows.get(1)),
                "an entry of one line faces no account");
        assertEquals(Arrays.asList(null, "OpeningBalance", null, "OB-2026", null, null), cells(rows.get(2)),
                "the register row has no entry number, note or counter-account, and its own document number");
        assertEquals(Arrays.asList(null, "JournalEntryItem", "3", "JV-3", "sale", "4110, 5010"), cells(rows.get(4)),
                "the debit line faces the credit side of its entry");
        assertEquals(Arrays.asList(null, "JournalEntryItem", "3", "JV-3", "discount", "4110"), cells(rows.get(5)),
                "the credit line faces the debit side of its entry");
        assertEquals(List.of("0", "30.00", "1030.00", "1100.00", "1600.00", "1575.00", "1575.00"), rows.stream()
                                                                                                       .map(r -> r.get("Balance"))
                                                                                                       .toList(),
                "the columns change nothing in the running balance");
    }

    @Test
    void anAnalysisOpeningWithTheRegisterShowsItInTheOpeningRowOnly() throws SQLException {
        List<Map<String, String>> rows = analysis("2026-01-01", "2026-12-31");

        assertEquals(Arrays.asList("Opening balance", null, null, null, null, null), cells(rows.get(0)));
        assertEquals("1030.00", rows.get(0)
                                    .get("Balance"));
        assertEquals(List.of("JournalEntryItem"), rows.subList(1, rows.size() - 1)
                                                      .stream()
                                                      .map(r -> r.get("Source"))
                                                      .distinct()
                                                      .toList());
    }

    @Test
    void anIllFormedAnalysisIsRefusedAtParse() {
        assertRefused(
                MODEL.replace("columns: { account: account, documentNumber: documentNumber }",
                        "columns: { account: account, documentNumber: year }"),
                "member [OpeningBalance] column documentNumber reads a [integer] field, but another member's is [string]");
        assertRefused(
                MODEL.replace("columns: { account: account, documentNumber: documentNumber }",
                        "columns: { account: account, documentNumber: documentNumber, note: remark }"),
                "member [OpeningBalance] column note [remark] is neither a field of [OpeningBalance]");
        assertRefused(
                MODEL.replace("    account: account\n    columns: [source, number",
                        "      - { source: JournalEntryItem, date: journalEntry.entryDate, debit: credit, credit: debit,"
                                + " columns: { account: account } }\n    account: account\n    columns: [source, number"),
                "exactly one member of this model must take its date: off its journal entry");
    }

    private static void assertRefused(String intent, String expected) {
        IntentValidationException refused = assertThrows(IntentValidationException.class, () -> IntentParser.parse(intent));
        assertTrue(refused.getMessage()
                          .contains(expected),
                "expected [" + expected + "] in: " + refused.getMessage());
    }

    /** The label, then the per-line columns of an analysis row. */
    private static List<String> cells(Map<String, String> row) {
        return Arrays.asList(row.get("Line"), row.get("Source"), row.get("Number"), row.get("Document Number"), row.get("Note"),
                row.get("Correspondent Accounts"));
    }

    private static List<Row> card(String from, String to, int account) throws SQLException {
        return card(MODEL, from, to, account);
    }

    private static List<Row> card(String intent, String from, String to, int account) throws SQLException {
        return run(intent, 0, from, to, account).stream()
                                                .map(r -> new Row(r.get("Line"), r.get("Date"), r.get("Source"), amount(r.get("Debit")),
                                                        amount(r.get("Credit")), amount(r.get("Balance"))))
                                                .toList();
    }

    private static List<Map<String, String>> analysis(String from, String to) throws SQLException {
        return run(MODEL, 1, from, to, 1);
    }

    private static BigDecimal amount(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    /** The rows of one report of the intent, each as its column labels to their text. */
    private static List<Map<String, String>> run(String intent, int report, String from, String to, int account) throws SQLException {
        IntentModel model = IntentParser.parse(intent);
        String query = (String) ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                     .get(report))
                                                     .get("query");
        query = query.replace(":fromDate", "DATE '" + from + "'")
                     .replace(":toDate", "DATE '" + to + "'")
                     .replace(":account", String.valueOf(account));
        List<Map<String, String>> rows = new ArrayList<>();
        try (Connection connection = database(model, report);
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(query)) {
            while (result.next()) {
                Map<String, String> row = new LinkedHashMap<>();
                for (int column = 1; column <= result.getMetaData()
                                                     .getColumnCount(); column++) {
                    row.put(result.getMetaData()
                                  .getColumnLabel(column),
                            result.getString(column));
                }
                rows.add(row);
            }
        }
        return rows;
    }

    private static Connection database(IntentModel model, int report) throws SQLException {
        Connection connection = DriverManager.getConnection("jdbc:h2:mem:unionledger;DB_CLOSE_DELAY=-1;INIT=SET SCHEMA PUBLIC");
        try (Statement statement = connection.createStatement()) {
            statement.execute("DROP ALL OBJECTS");
            for (String ddl : SCHEMA) {
                statement.execute(ddl);
            }
            for (Map.Entry<String, String> view : ReportIntentGenerator.buildViewsForTest(TestContexts.context(model), model.getReports()
                                                                                                                            .get(report))
                                                                       .entrySet()) {
                statement.execute("CREATE VIEW \"" + view.getKey() + "\" AS " + view.getValue());
            }
        }
        return connection;
    }
}
