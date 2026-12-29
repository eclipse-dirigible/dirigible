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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.generator.TestContexts;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.ReportIntent;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * The widget block a report-attached KPI emits into the {@code .report}: authored expressions are
 * resolved to the report's own column aliases (the tracking maps {@code build} assembles), the
 * {@code now} token stays symbolic, defaults apply. The full build path (alias tracking inside the
 * dimension/measure loops) is covered end-to-end by {@code IntentEngineIT}.
 */
class ReportIntentGeneratorTest {

    private static final String INTENT = """
            name: sales
            entities:
              - name: Invoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: issuedOn, type: date }
                  - { name: total, type: decimal }
            reports:
              - name: RevenueByMonth
                source: Invoice
                dimensions: ["month(issuedOn)"]
                measures: ["sum(total)"]
                widget:
                  value: "sum(total)"
                  at: { "month(issuedOn)": now }
                  label: Revenue (this month)
                  icon: banknote
            """;

    private static ReportIntent report() {
        IntentModel model = IntentParser.parse(INTENT);
        return model.getReports()
                    .get(0);
    }

    /** The column maps as {@code build} tracks them for the widget resolution. */
    private static Map<String, Object> column(String alias, String type, String pattern) {
        Map<String, Object> column = new LinkedHashMap<>();
        column.put("alias", alias);
        column.put("type", type);
        if (pattern != null) {
            column.put("pattern", pattern);
        }
        return column;
    }

    @Test
    void chartKindParsesOntoTheReport() {
        IntentModel model = IntentParser.parse("""
                name: sales
                entities:
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: issuedOn, type: date }
                      - { name: total, type: decimal }
                reports:
                  - name: MonthlyRevenue
                    source: Invoice
                    dimensions: ["month(issuedOn)"]
                    measures: ["sum(total)"]
                    chart: bar
                """);
        assertEquals("bar", model.getReports()
                                 .get(0)
                                 .getChart());
    }

    @Test
    void unknownChartKindIsRejected() {
        assertThrows(IntentValidationException.class, () -> IntentParser.parse("""
                name: sales
                entities:
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: total, type: decimal }
                reports:
                  - name: Revenue
                    source: Invoice
                    measures: ["sum(total)"]
                    chart: bogus
                """));
    }

    @Test
    void valueWidgetResolvesMeasureColumnAndPinsTheBucketDimension() {
        Map<String, ReportIntentGenerator.WidgetDimension> dimensions = new LinkedHashMap<>();
        dimensions.put("month(issuedon)", new ReportIntentGenerator.WidgetDimension(column("Month Issued On", "INTEGER", null), "month"));
        Map<String, Map<String, Object>> measures = new LinkedHashMap<>();
        measures.put("sum(total)", column("Sum Total", "DECIMAL", "### ### ### ##0.00"));

        Map<String, Object> widget = ReportIntentGenerator.widget(report(), dimensions, measures);

        assertEquals("value", widget.get("kind"));
        assertEquals("Revenue (this month)", widget.get("label"));
        assertEquals("banknote", widget.get("icon"));
        assertEquals("widgetRevenueByMonth", widget.get("tId"));
        assertEquals("Sum Total", widget.get("valueColumn"));
        assertEquals("DECIMAL", widget.get("valueType"));
        assertEquals("### ### ### ##0.00", widget.get("pattern"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> pins = (List<Map<String, Object>>) widget.get("at");
        assertEquals(1, pins.size());
        Map<String, Object> pin = pins.get(0);
        assertEquals("Month Issued On", pin.get("column"));
        assertEquals("INTEGER", pin.get("type"));
        assertEquals("month", pin.get("bucket"));
        assertEquals("now", pin.get("token"));
        assertNull(pin.get("value"));
    }

    @Test
    void countWidgetDefaultsKindLabelAndIcon() {
        ReportIntent report = report();
        // Un-aggregated: a count over an aggregating report resolves a count column of its own, which
        // the two tests below cover - here only the defaults are under test.
        report.setMeasures(null);
        report.getWidget()
              .setValue(null);
        report.getWidget()
              .setKind(null);
        report.getWidget()
              .setLabel(null);
        report.getWidget()
              .setIcon(null);
        report.getWidget()
              .setAt(null);

        Map<String, Object> widget = ReportIntentGenerator.widget(report, new LinkedHashMap<>(), new LinkedHashMap<>());

        assertEquals("count", widget.get("kind"));
        assertEquals("Revenue By Month", widget.get("label"));
        assertEquals("gauge", widget.get("icon"));
        assertFalse(widget.containsKey("valueColumn"));
        assertFalse(widget.containsKey("at"));
        assertFalse(widget.containsKey("limit"));
    }

    @Test
    void listWidgetCarriesTheLimitAndLiteralPinsKeepTheirValue() {
        ReportIntent report = report();
        report.getWidget()
              .setValue(null);
        report.getWidget()
              .setKind("list");
        report.getWidget()
              .setLimit(3);
        report.getWidget()
              .getAt()
              .put("month(issuedOn)", 202601L);

        Map<String, ReportIntentGenerator.WidgetDimension> dimensions = new LinkedHashMap<>();
        dimensions.put("month(issuedon)", new ReportIntentGenerator.WidgetDimension(column("Month Issued On", "INTEGER", null), "month"));

        Map<String, Object> widget = ReportIntentGenerator.widget(report, dimensions, new LinkedHashMap<>());

        assertEquals("list", widget.get("kind"));
        assertEquals(3, widget.get("limit"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> pins = (List<Map<String, Object>>) widget.get("at");
        // A non-`now` pin is a literal: it keeps its value instead of becoming a token.
        assertEquals(1, pins.size());
        assertEquals(202601L, pins.get(0)
                                  .get("value"));
        assertNull(pins.get(0)
                       .get("token"));
    }

    private static final String COUNT_INTENT = """
            name: sales
            entities:
              - name: InvoiceStatus
                kind: setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Invoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
            reports:
              - name: InvoicesByStatus
                source: Invoice
                dimensions: [Status]
                measures: ["count(*)", "sum(total)"]
                widget: { kind: count, label: Invoices, icon: file-text }
              - name: OpenInvoices
                source: Invoice
                dimensions: [total]
                widget: { kind: count }
            """;

    @Test
    void countWidgetOverAnAggregatingReportSumsItsCountMeasure() {
        // One row per status: the record count is the count(*) column summed over the rows, so the
        // widget names that column instead of leaving the dashboard to count rows (dirigible #7102).
        IntentModel model = IntentParser.parse(COUNT_INTENT);
        Map<String, Map<String, Object>> measures = new LinkedHashMap<>();
        measures.put("count(*)", column("Count", "INTEGER", null));
        measures.put("sum(total)", column("Sum Total", "DECIMAL", "### ### ### ##0.00"));

        Map<String, Object> widget = ReportIntentGenerator.widget(model.getReports()
                                                                       .get(0),
                new LinkedHashMap<>(), measures);

        assertEquals("count", widget.get("kind"));
        assertEquals("Count", widget.get("countColumn"));
    }

    @Test
    void countWidgetOverAnUnaggregatedReportKeepsTheRowCount() {
        IntentModel model = IntentParser.parse(COUNT_INTENT);

        Map<String, Object> widget = ReportIntentGenerator.widget(model.getReports()
                                                                       .get(1),
                new LinkedHashMap<>(), new LinkedHashMap<>());

        assertEquals("count", widget.get("kind"));
        assertFalse(widget.containsKey("countColumn"));
    }

    @Test
    void aWidgetCarriesItsDashboardPlacement() {
        IntentModel model = IntentParser.parse(COUNT_INTENT.replace("widget: { kind: count, label: Invoices, icon: file-text }",
                "widget: { kind: count, label: Invoices, icon: file-text, section: Sales, order: 2 }"));
        Map<String, Map<String, Object>> measures = new LinkedHashMap<>();
        measures.put("count(*)", column("Count", "INTEGER", null));
        measures.put("sum(total)", column("Sum Total", "DECIMAL", "### ### ### ##0.00"));

        Map<String, Object> placed = ReportIntentGenerator.widget(model.getReports()
                                                                       .get(0),
                new LinkedHashMap<>(), measures);
        Map<String, Object> unplaced = ReportIntentGenerator.widget(model.getReports()
                                                                         .get(1),
                new LinkedHashMap<>(), new LinkedHashMap<>());

        assertEquals("Sales", placed.get("section"));
        assertEquals(2, placed.get("order"));
        assertFalse(unplaced.containsKey("section") || unplaced.containsKey("order") || unplaced.containsKey("size"),
                "an absent key is not written: " + unplaced);
    }

    private static final String STATUS_FILTER_INTENT = """
            name: billing
            entities:
              - name: InvoiceStatus
                kind: setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Invoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string }
                  - { name: due, type: date }
                  - { name: balance, type: decimal }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
                  - { name: Customer, kind: manyToOne, to: Customer }
            reports:
              - name: OverdueInvoices
                source: Invoice
                dimensions: [number, due, Customer.name]
                filter: "due <= CURRENT_DATE AND Customer.name != 'X' AND Status != 8"
            """;

    @Test
    void filterTranslatesABareToOneRelationToItsFkColumn() {
        IntentModel model = IntentParser.parse(STATUS_FILTER_INTENT);
        Map<String, Object> document = ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                            .get(0));
        String query = (String) document.get("query");
        // A bare to-one relation name filters by its FK column - previously it passed through
        // untranslated (`AND Status != 8`) and broke the generated SQL.
        assertTrue(query.contains("Invoice.\"INVOICE_STATUS\" != 8"), query);
        // The dotted ref keeps its join-alias form - the bare-relation pass must not mangle the
        // alias token it produced.
        assertTrue(query.contains("Customer.\"CUSTOMER_NAME\" != 'X'"), query);
        assertTrue(!query.contains(" Status "), query);
    }

    private static final String LITERAL_FILTER_INTENT = """
            name: desk
            entities:
              - name: SignalType
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Signal
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string }
                relations:
                  - { name: Type, kind: manyToOne, to: SignalType }
                  - { name: Problem, kind: manyToOne, to: Signal }
            reports:
              - name: Signals
                source: Signal
                dimensions: [id, subject]
                filter: "%s"
            """;

    /** The WHERE predicate a filter over the {@code Signal} source compiles to. */
    private static String predicateOf(String filter) {
        IntentModel model = IntentParser.parse(LITERAL_FILTER_INTENT.formatted(filter));
        String query = (String) ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                     .get(0))
                                                     .get("query");
        return query.substring(query.indexOf("WHERE ") + "WHERE ".length());
    }

    @Test
    void aQuotedLiteralThatSpellsANameStaysAValue() {
        // A to-one relation of the source, then a field of it (dirigible #9553).
        assertEquals("SignalType.\"SIGNAL_TYPE_NAME\" = 'Problem'", predicateOf("Type.name == 'Problem'"));
        assertEquals("SignalType.\"SIGNAL_TYPE_NAME\" = 'subject'", predicateOf("Type.name == 'subject'"));
        // The names around the literals are still columns, a bare relation included.
        assertEquals("Signal_.\"SIGNAL_SUBJECT\" <> 'the subject' and Signal_.\"SIGNAL_PROBLEM\" = 2",
                predicateOf("subject <> 'the subject' and Problem == 2"));
        // A doubled quote does not end the literal.
        assertEquals("Signal_.\"SIGNAL_SUBJECT\" = 'the desk''s Problem' and Signal_.\"SIGNAL_ID\" > 2",
                predicateOf("subject == 'the desk''s Problem' and id > 2"));
    }

    @Test
    void aQuotedLiteralThatSpellsAPathJoinsNothing() {
        IntentModel model = IntentParser.parse(LITERAL_FILTER_INTENT.formatted("subject == 'Type.name'"));
        String query = (String) ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                     .get(0))
                                                     .get("query");
        assertTrue(query.endsWith("WHERE Signal_.\"SIGNAL_SUBJECT\" = 'Type.name'"), query);
        assertFalse(query.contains("JOIN"), query);
    }

    @Test
    @SuppressWarnings("unchecked")
    void correspondenceBucketsTheCounterSideOfTheSameDocumentAndAllocatesProportionally() {
        IntentModel model = IntentParser.parse(GENERAL_LEDGER_INTENT);
        Map<String, Object> document = ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                            .get(0));
        Map<String, String> views = ReportIntentGenerator.buildViewsForTest(TestContexts.context(model), model.getReports()
                                                                                                              .get(0));

        // The parameter-free structure is a generated .view artifact (#6938): the .report reads it as
        // its base table, so the self-join and the allocation never reach the generated repository.
        assertEquals(List.of("LEDGER_TRIAL_BALANCE_CORRESPONDENCE"), new ArrayList<>(views.keySet()));
        assertEquals("LEDGER_TRIAL_BALANCE_CORRESPONDENCE", document.get("table"));
        String view = views.get("LEDGER_TRIAL_BALANCE_CORRESPONDENCE");

        // The counter-side line is a LEFT self-join on the document (the first hop of `date`), with the
        // pairing restricted to the opposite side, where that side totals an amount - so no bucket is
        // emitted for a same-side sibling, and an amount with nothing to face keeps one row (#9839).
        assertTrue(view.contains(
                "LEFT JOIN \"LEDGER_JOURNAL_ENTRY_ITEM\" as JournalEntryItemCorrespondent ON JournalEntryItemCorrespondent.\"JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY\" = JournalEntryItem.\"JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY\""
                        + " AND ((JournalEntryItemCorrespondent.\"JOURNAL_ENTRY_ITEM_ID\" <> JournalEntryItem.\"JOURNAL_ENTRY_ITEM_ID\""
                        + " AND ((COALESCE(JournalEntryItem.\"JOURNAL_ENTRY_ITEM_DEBIT\", 0) <> 0 AND COALESCE(JournalEntryItemCorrespondent.\"JOURNAL_ENTRY_ITEM_CREDIT\", 0) <> 0"
                        + " AND DocumentTotals.\"TOTAL_CREDIT\" - COALESCE(JournalEntryItem.\"JOURNAL_ENTRY_ITEM_CREDIT\", 0) <> 0)"),
                view);
        // The bucket path is resolved a SECOND time, against that line - so the account it joins must
        // carry its own alias, or it would collide with the dimension's account and be dropped.
        assertTrue(view.contains(
                "LEFT JOIN \"LEDGER_ACCOUNT\" as AccountCorrespondent ON JournalEntryItemCorrespondent.\"JOURNAL_ENTRY_ITEM_ACCOUNT\" = AccountCorrespondent.\"ACCOUNT_ID\""
                        + " AND JournalEntryItemCorrespondent.\"JOURNAL_ENTRY_ITEM_ID\" <> JournalEntryItem.\"JOURNAL_ENTRY_ITEM_ID\""),
                view);
        assertTrue(view.contains("AccountCorrespondent.\"ACCOUNT_CODE\" as \"CORRESPONDENT_ACCOUNT_CODE\""), view);
        // Line-level rows: the entry date is a plain column the thin query windows over.
        assertTrue(view.contains("JournalEntry.\"JOURNAL_ENTRY_ENTRY_DATE\" as \"ENTRY_DATE\""), view);

        // A debit line's share of a bucket is that bucket's CREDIT over the document's total credit
        // (excluding the line itself); the cast makes the share a fraction rather than integer division,
        // and the row without a counter-line takes the full amount when there is no total to share it over.
        // The totals are aggregated once per document and joined, never summed per line (#9243).
        String documentCredit = "DocumentTotals.\"TOTAL_CREDIT\" - COALESCE(JournalEntryItem.\"JOURNAL_ENTRY_ITEM_CREDIT\", 0)";
        assertTrue(
                view.contains(") as DocumentTotals ON DocumentTotals.\"DOCUMENT\" = JournalEntryItem.\"JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY\""),
                view);
        assertTrue(view.contains("THEN COALESCE(CAST(COALESCE(JournalEntryItem.\"JOURNAL_ENTRY_ITEM_DEBIT\", 0) AS DECIMAL(34,12))"
                + " * COALESCE(JournalEntryItemCorrespondent.\"JOURNAL_ENTRY_ITEM_CREDIT\", 0) / NULLIF(" + documentCredit + ", 0), 0)"
                + " WHEN " + documentCredit + " <> 0 THEN 0"
                + " ELSE COALESCE(JournalEntryItem.\"JOURNAL_ENTRY_ITEM_DEBIT\", 0) END as \"ALLOCATED_DEBIT\""), view);
        // ... and a credit line's share is the mirror image - the bucket's DEBIT over the total debit.
        assertTrue(view.contains(
                "* COALESCE(JournalEntryItemCorrespondent.\"JOURNAL_ENTRY_ITEM_DEBIT\", 0) / NULLIF(DocumentTotals.\"TOTAL_DEBIT\" - "),
                view);
        // The split IS the parameter boundary: nothing in the view binds a named marker.
        assertFalse(view.contains(":fromDate") || view.contains(":toDate") || view.contains(":language"), view);

        // The .report keeps the thin windowed aggregation over the view.
        String query = (String) document.get("query");
        assertTrue(query.contains("FROM \"LEDGER_TRIAL_BALANCE_CORRESPONDENCE\" as JournalEntryItem"), query);
        assertTrue(query.contains("SUM(CASE WHEN JournalEntryItem.\"ENTRY_DATE\" >= :fromDate AND JournalEntryItem.\"ENTRY_DATE\""
                + " <= :toDate THEN JournalEntryItem.\"ALLOCATED_DEBIT\" ELSE 0 END) as \"Debit\""), query);
        assertTrue(query.contains(
                "GROUP BY JournalEntryItem.\"ACCOUNT_CODE\", JournalEntryItem.\"ACCOUNT_NAME\", JournalEntryItem.\"CORRESPONDENT_ACCOUNT_CODE\""),
                query);
        assertFalse(query.contains("JournalEntryItemCorrespondent"), "the structure must not be re-shipped in the query: " + query);

        // The correspondence bucket is a dimension: it groups, and it sits before the six totals.
        List<Map<String, Object>> columns = (List<Map<String, Object>>) document.get("columns");
        assertEquals(9, columns.size());
        Map<String, Object> bucket = columns.get(2);
        assertEquals("Correspondent Account Code", bucket.get("alias"));
        assertEquals("JournalEntryItem", bucket.get("table"));
        assertEquals("CORRESPONDENT_ACCOUNT_CODE", bucket.get("name"));
        assertEquals("NONE", bucket.get("aggregate"));
        assertEquals(Boolean.TRUE, bucket.get("grouping"));
        assertEquals("Debit", columns.get(5)
                                     .get("alias"));
    }

    @Test
    void correspondenceNeedsADocumentReachingDateAndAResolvablePath() {
        IntentValidationException error = assertThrows(IntentValidationException.class, () -> IntentParser.parse("""
                name: ledger
                entities:
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: entryDate, type: date }
                      - { name: debit, type: decimal }
                      - { name: credit, type: decimal }
                reports:
                  - name: GeneralLedger
                    kind: balance
                    source: JournalEntryItem
                    date: entryDate
                    debit: debit
                    credit: credit
                    dimensions: [debit]
                    correspondence: account.code
                """));
        String message = error.getMessage();
        // The document the lines share IS the first hop of `date`, so a line-local date has none.
        assertTrue(message.contains("correspondence needs the document its lines share"), message);
        assertTrue(message.contains("correspondence [account.code] does not start with a to-one relation of [JournalEntryItem]"), message);
    }

    /**
     * A statement's rows are its declared lines, so it has no account axis to bucket - declaring the
     * general ledger's correspondence there is a mistake, not a silently ignored key.
     */
    @Test
    void correspondenceOnAStatementIsRejected() {
        IntentValidationException error = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(GENERAL_LEDGER_INTENT.replace("kind: balance", "kind: statement")));
        assertTrue(error.getMessage()
                        .contains("must not declare correspondence - the general ledger axis belongs to kind: balance"),
                error.getMessage());
    }

    private static final String LEDGER_INTENT = """
            name: ledger
            entities:
              - name: Account
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string }
                  - { name: name, type: string }
              - name: JournalEntry
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: entryDate, type: date }
                relations:
                  - { name: items, kind: oneToMany, to: JournalEntryItem }
              - name: JournalEntryItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: debit, type: decimal }
                  - { name: credit, type: decimal }
                relations:
                  - { name: journalEntry, kind: manyToOne, to: JournalEntry, composition: true }
                  - { name: account, kind: manyToOne, to: Account, required: true }
            reports:
              - name: TrialBalance
                kind: balance
                source: JournalEntryItem
                date: journalEntry.entryDate
                debit: debit
                credit: credit
                dimensions: [account.code, account.name]
                filter: "credit == 0"
            """;

    private static final String GENERAL_LEDGER_INTENT = LEDGER_INTENT.replace("""
                dimensions: [account.code, account.name]
                filter: "credit == 0"
            """, """
                dimensions: [account.code, account.name]
                correspondence: account.code
            """);

    /**
     * #8102 across the split: a bare-relation dimension AND a bare-relation correspondence axis each
     * show the account's name, so the view exposes each one's key and the thin query groups by it
     * without selecting it - two accounts sharing a name stay two rows on both axes.
     */
    @Test
    void correspondenceGroupsBareRelationAxesByTheirKey() {
        IntentModel model = IntentParser.parse(GENERAL_LEDGER_INTENT.replace("""
                    dimensions: [account.code, account.name]
                    correspondence: account.code
                """, """
                    dimensions: [account]
                    correspondence: account
                """));
        Map<String, Object> document = ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                            .get(0));
        String view = ReportIntentGenerator.buildViewsForTest(TestContexts.context(model), model.getReports()
                                                                                                .get(0))
                                           .get("LEDGER_TRIAL_BALANCE_CORRESPONDENCE");
        assertTrue(view.contains("Account_.\"ACCOUNT_ID\" as \"ACCOUNT_KEY\""), view);
        assertTrue(view.contains("AccountCorrespondent.\"ACCOUNT_ID\" as \"CORRESPONDENT_ACCOUNT_KEY\""), view);
        String query = (String) document.get("query");
        assertTrue(query.endsWith("\nGROUP BY JournalEntryItem.\"ACCOUNT\", JournalEntryItem.\"CORRESPONDENT_ACCOUNT\", "
                + "JournalEntryItem.\"ACCOUNT_KEY\", JournalEntryItem.\"CORRESPONDENT_ACCOUNT_KEY\""), query);
        assertFalse(query.substring(0, query.indexOf("\nFROM "))
                         .contains("_KEY"),
                query);
    }

    /**
     * #9560: the correspondence view bakes the parameter's left side, so it lowercases it there and the
     * thin query lowercases the bound marker too - a like search ignores case on this path as well.
     */
    @Test
    void aLikeParameterOnACorrespondenceReportIgnoresCase() {
        IntentModel model = IntentParser.parse(GENERAL_LEDGER_INTENT.replace("correspondence: account.code",
                "correspondence: account.code\n    parameters:\n      - { name: accountCode, target: account.code, op: like }"));
        Map<String, Object> document = ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                            .get(0));
        String view = ReportIntentGenerator.buildViewsForTest(TestContexts.context(model), model.getReports()
                                                                                                .get(0))
                                           .get("LEDGER_TRIAL_BALANCE_CORRESPONDENCE");
        assertTrue(view.contains("LOWER(COALESCE(Account_.\"ACCOUNT_CODE\", '')) as \"PARAM_ACCOUNT_CODE\""), view);
        String query = (String) document.get("query");
        assertTrue(query.contains("LIKE '%' || LOWER(:accountCode) || '%'"), query);
    }

    /** #8102 for a cross-model target: its key comes from the owner model, like its table and label. */
    @Test
    void aCrossModelRelationDimensionGroupsByTheOwnersKey() {
        IntentModel model = IntentParser.parse("""
                name: sales
                uses:
                  - { model: crm }
                entities:
                  - name: Order
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer, model: crm }
                reports:
                  - name: OrdersByCustomer
                    source: Order
                    dimensions: [Customer]
                    measures: ["count(*)"]
                  - name: OrderList
                    source: Order
                    dimensions: [Customer]
                """);
        String query = (String) ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                     .get(0))
                                                     .get("query");
        assertTrue(query.startsWith("SELECT Customer.\"CUSTOMER_NAME\" as \"Customer\", COUNT(*) as \"Count\"\n"), query);
        assertTrue(query.endsWith("\nGROUP BY Customer.\"CUSTOMER_NAME\", Customer.\"CUSTOMER_ID\""), query);
        // A listing groups by nothing, so it carries no key column at all.
        Map<String, Object> listing = ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                           .get(1));
        assertEquals(1, ((List<?>) listing.get("columns")).size(), String.valueOf(listing.get("columns")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void balanceReportEmitsTheWindowedTotalsQueryAndTheDateParameters() {
        IntentModel model = IntentParser.parse(LEDGER_INTENT);
        Map<String, Object> document = ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                            .get(0));

        assertEquals("balance", document.get("kind"));

        String query = (String) document.get("query");
        // The window: opening strictly before :fromDate, period inclusive, closing up to :toDate.
        assertTrue(query.contains(
                "SUM(CASE WHEN JournalEntry.\"JOURNAL_ENTRY_ENTRY_DATE\" < :fromDate THEN COALESCE(JournalEntryItem.\"JOURNAL_ENTRY_ITEM_DEBIT\", 0) ELSE 0 END) as \"Opening Debit\""),
                query);
        assertTrue(query.contains(
                "SUM(CASE WHEN JournalEntry.\"JOURNAL_ENTRY_ENTRY_DATE\" >= :fromDate AND JournalEntry.\"JOURNAL_ENTRY_ENTRY_DATE\" <= :toDate THEN COALESCE(JournalEntryItem.\"JOURNAL_ENTRY_ITEM_CREDIT\", 0) ELSE 0 END) as \"Credit\""),
                query);
        assertTrue(query.contains(
                "SUM(CASE WHEN JournalEntry.\"JOURNAL_ENTRY_ENTRY_DATE\" <= :toDate THEN COALESCE(JournalEntryItem.\"JOURNAL_ENTRY_ITEM_DEBIT\", 0) ELSE 0 END) as \"Closing Debit\""),
                query);
        // The date rides in over the composition join; the dimensions join the account.
        assertTrue(query.contains("INNER JOIN \"LEDGER_JOURNAL_ENTRY\" as JournalEntry"), query);
        assertTrue(query.contains("INNER JOIN \"LEDGER_ACCOUNT\" as Account_"), query);
        assertTrue(query.contains("GROUP BY Account_.\"ACCOUNT_CODE\", Account_.\"ACCOUNT_NAME\""), query);
        // The intent-guard-style `==` is normalized to SQL's single `=` (PostgreSQL rejects `==`).
        assertTrue(query.contains("WHERE JournalEntryItem.\"JOURNAL_ENTRY_ITEM_CREDIT\" = 0"), query);

        List<Map<String, Object>> parameters = (List<Map<String, Object>>) document.get("parameters");
        assertEquals(2, parameters.size());
        assertEquals("fromDate", parameters.get(0)
                                           .get("name"));
        assertEquals("DATE", parameters.get(0)
                                       .get("type"));
        assertEquals("1900-01-01", parameters.get(0)
                                             .get("initial"));
        assertEquals("toDate", parameters.get(1)
                                         .get("name"));
        assertEquals("9999-12-31", parameters.get(1)
                                             .get("initial"));

        // Two dimensions + the six totals, all SUM DECIMAL with the money pattern.
        List<Map<String, Object>> columns = (List<Map<String, Object>>) document.get("columns");
        assertEquals(8, columns.size());
        List<String> totals = List.of("Opening Debit", "Opening Credit", "Debit", "Credit", "Closing Debit", "Closing Credit");
        for (int i = 0; i < totals.size(); i++) {
            Map<String, Object> column = columns.get(2 + i);
            assertEquals(totals.get(i), column.get("alias"));
            assertEquals("SUM", column.get("aggregate"));
            assertEquals("DECIMAL", column.get("type"));
            assertEquals("### ### ### ##0.00", column.get("pattern"));
        }
    }

    @Test
    void balanceReportRequiresItsInputsAndForbidsMeasures() {
        IntentValidationException error = assertThrows(IntentValidationException.class, () -> IntentParser.parse("""
                name: ledger
                entities:
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: debit, type: decimal }
                      - { name: postedAt, type: timestamp }
                reports:
                  - name: TrialBalance
                    kind: balance
                    source: JournalEntryItem
                    date: postedAt
                    debit: debit
                    measures: ["sum(debit)"]
                """));
        String message = error.getMessage();
        assertTrue(message.contains("must not declare measures"), message);
        assertTrue(message.contains("needs at least one dimension"), message);
        assertTrue(message.contains("date [postedAt] must be a date field (found [timestamp])"), message);
        assertTrue(message.contains("needs credit"), message);
    }

    @Test
    void balanceInputsWithoutTheKindAndAnUnknownKindAreRejected() {
        IntentValidationException error = assertThrows(IntentValidationException.class, () -> IntentParser.parse("""
                name: ledger
                entities:
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: debit, type: decimal }
                reports:
                  - name: Totals
                    source: JournalEntryItem
                    debit: debit
                  - name: Weird
                    kind: pivot
                    source: JournalEntryItem
                """));
        String message = error.getMessage();
        assertTrue(message.contains("declares date/debit/credit/correspondence but is not kind: balance"), message);
        assertTrue(message.contains("unknown kind [pivot]"), message);
    }

    private static final String STATEMENT_INTENT = """
            name: ledger
            entities:
              - name: Account
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string }
                  - { name: name, type: string }
              - name: JournalEntry
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: entryDate, type: date }
                relations:
                  - { name: items, kind: oneToMany, to: JournalEntryItem }
              - name: JournalEntryItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: debit, type: decimal }
                  - { name: credit, type: decimal }
                relations:
                  - { name: journalEntry, kind: manyToOne, to: JournalEntry, composition: true }
                  - { name: account, kind: manyToOne, to: Account, required: true }
            reports:
              - name: BalanceSheet
                kind: statement
                source: JournalEntryItem
                date: journalEntry.entryDate
                debit: debit
                credit: credit
                account: account.code
                lines:
                  - { code: A.I,  label: Fixed assets, accounts: "20*,21*", measure: closingNetDebit }
                  - { code: A.II, label: Receivables,  accounts: "41*",     measure: closingNetDebit }
                  - { code: A,    label: Total assets, sum: [A.I, A.II] }
            """;

    @Test
    @SuppressWarnings("unchecked")
    void statementReportEmitsOneRowPerLineOverThePerAccountBalances() {
        IntentModel model = IntentParser.parse(STATEMENT_INTENT);
        Map<String, Object> document = ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                            .get(0));

        assertEquals("statement", document.get("kind"));

        String query = (String) document.get("query");
        // The ledger is reduced to one balance per account FIRST: a net measure nets an account's two
        // sides before a line sums it, so the reduction cannot happen per line.
        assertTrue(query.contains("WITH \"ACCOUNT_BALANCES\" as (\nSELECT Account_.\"ACCOUNT_CODE\" as \"ACCOUNT_CODE\""), query);
        assertTrue(query.contains("GROUP BY Account_.\"ACCOUNT_CODE\""), query);
        // The windows are the balance report's, to the token.
        assertTrue(query.contains(
                "SUM(CASE WHEN JournalEntry.\"JOURNAL_ENTRY_ENTRY_DATE\" <= :toDate THEN COALESCE(JournalEntryItem.\"JOURNAL_ENTRY_ITEM_DEBIT\", 0) ELSE 0 END) as \"CLOSING_DEBIT\""),
                query);
        // The line classification is a generated .view artifact (#6938): the query joins it LEFT (so a
        // line whose accounts never posted still renders) and decodes each row's measure - a net one
        // floors the account at zero. No selector and no label literal is left in the query.
        assertTrue(query.contains("FROM \"LEDGER_BALANCE_SHEET_LINES\" as \"STATEMENT_LINES\""), query);
        assertTrue(
                query.contains(
                        "LEFT JOIN \"ACCOUNT_BALANCES\" ON \"ACCOUNT_BALANCES\".\"ACCOUNT_CODE\" = \"STATEMENT_LINES\".\"ACCOUNT_CODE\""),
                query);
        assertTrue(query.contains("COALESCE(SUM(\"STATEMENT_LINES\".\"TERM_SIGN\" * CASE \"STATEMENT_LINES\".\"TERM_MEASURE\""
                + " WHEN 'closingNetDebit' THEN CASE WHEN \"CLOSING_DEBIT\" - \"CLOSING_CREDIT\" > 0"
                + " THEN \"CLOSING_DEBIT\" - \"CLOSING_CREDIT\" ELSE 0 END ELSE 0 END), 0) as \"Amount\""), query);
        assertFalse(query.contains("LIKE"), "the selectors belong to the view, not the query: " + query);
        assertFalse(query.contains("Total assets"), "the labels belong to the view, not the query: " + query);
        assertTrue(query.endsWith("ORDER BY \"STATEMENT_LINES\".\"LINE_ORDINAL\""), query);

        // The view: per line one head arm (what keeps an unmatched line rendering) plus one DISTINCT
        // arm per flattened term, enumerating codes from the account nomenclature the account path
        // points at. A comma-separated selector is an OR of prefixes.
        Map<String, String> views = ReportIntentGenerator.buildViewsForTest(TestContexts.context(model), model.getReports()
                                                                                                              .get(0));
        assertEquals(List.of("LEDGER_BALANCE_SHEET_LINES"), new ArrayList<>(views.keySet()));
        String view = views.get("LEDGER_BALANCE_SHEET_LINES");
        assertTrue(view.contains("SELECT 1 as \"LINE_ORDINAL\", CAST('A.I' AS VARCHAR(255)) as \"LINE_CODE\","
                + " CAST('Fixed assets' AS VARCHAR(4000)) as \"LINE_LABEL\", 0 as \"TERM_SIGN\","
                + " CAST(NULL AS VARCHAR(255)) as \"TERM_MEASURE\", CAST(NULL AS VARCHAR(255)) as \"ACCOUNT_CODE\""), view);
        assertTrue(view.contains("SELECT DISTINCT 1 as \"LINE_ORDINAL\", CAST('A.I' AS VARCHAR(255)) as \"LINE_CODE\","
                + " CAST('Fixed assets' AS VARCHAR(4000)) as \"LINE_LABEL\", 1 as \"TERM_SIGN\","
                + " CAST('closingNetDebit' AS VARCHAR(255)) as \"TERM_MEASURE\", Account_.\"ACCOUNT_CODE\" as \"ACCOUNT_CODE\""
                + "\nFROM \"LEDGER_ACCOUNT\" as Account_"
                + "\nWHERE (Account_.\"ACCOUNT_CODE\" LIKE '20%' OR Account_.\"ACCOUNT_CODE\" LIKE '21%')"), view);
        // A computed line is FLATTENED into its leaves' own terms, so no line waits for another.
        assertTrue(view.contains("SELECT DISTINCT 3 as \"LINE_ORDINAL\", CAST('A' AS VARCHAR(255)) as \"LINE_CODE\","
                + " CAST('Total assets' AS VARCHAR(4000)) as \"LINE_LABEL\", 1 as \"TERM_SIGN\","
                + " CAST('closingNetDebit' AS VARCHAR(255)) as \"TERM_MEASURE\", Account_.\"ACCOUNT_CODE\" as \"ACCOUNT_CODE\""
                + "\nFROM \"LEDGER_ACCOUNT\" as Account_" + "\nWHERE Account_.\"ACCOUNT_CODE\" LIKE '41%'"), view);
        // ... and the split IS the parameter boundary: nothing in the view binds a named marker.
        assertFalse(view.contains(":fromDate") || view.contains(":toDate"), view);

        // Code / Label / Amount - the amount right-aligned and money-formatted like every decimal.
        List<Map<String, Object>> columns = (List<Map<String, Object>>) document.get("columns");
        assertEquals(3, columns.size());
        assertEquals(List.of("Code", "Label", "Amount"), columns.stream()
                                                                .map(column -> column.get("alias"))
                                                                .toList());
        assertEquals("DECIMAL", columns.get(2)
                                       .get("type"));
        assertEquals("### ### ### ##0.00", columns.get(2)
                                                  .get("pattern"));

        // The window parameters are the balance report's, so a statement is queried the same way.
        List<Map<String, Object>> parameters = (List<Map<String, Object>>) document.get("parameters");
        assertEquals(2, parameters.size());
        assertEquals("fromDate", parameters.get(0)
                                           .get("name"));
        assertEquals("toDate", parameters.get(1)
                                         .get("name"));

        // A statement's joins live inside its own subquery, so the builder-owned model is deliberately
        // absent and the report editor opens it free-style rather than rewriting it into a flat SELECT.
        assertFalse(document.containsKey("joins"), "a statement must not claim builder-owned joins");
        assertFalse(document.containsKey("conditions"), "a statement must not claim builder-owned conditions");
    }

    @Test
    void statementLinesMustBeWellFormed() {
        IntentValidationException error = assertThrows(IntentValidationException.class, () -> IntentParser.parse("""
                name: ledger
                entities:
                  - name: Account
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: code, type: integer }
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: debit, type: decimal }
                      - { name: credit, type: decimal }
                      - { name: entryDate, type: date }
                    relations:
                      - { name: account, kind: manyToOne, to: Account, required: true }
                reports:
                  - name: BalanceSheet
                    kind: statement
                    source: JournalEntryItem
                    date: entryDate
                    debit: debit
                    credit: credit
                    account: account.code
                    dimensions: [debit]
                    lines:
                      - { code: A, label: Assets, accounts: "20*", measure: closingBalance }
                      - { code: A, label: Repeat, accounts: "21*", measure: closingNetDebit }
                      - { code: B, label: Both,   accounts: "22*", measure: closingNetDebit, sum: [A] }
                      - { code: C, label: Neither }
                      - { code: D, label: Missing, sum: [Nope] }
                      - { code: E, label: Bad range, accounts: "60-699", measure: closingNetDebit }
                      - { code: F, label: Injected, accounts: "20';DROP", measure: closingNetDebit }
                """));
        String message = error.getMessage();
        assertTrue(message.contains("must not declare dimensions"), message);
        assertTrue(message.contains("account [account.code] must be a string field"), message);
        assertTrue(message.contains("unknown measure [closingBalance]"), message);
        assertTrue(message.contains("declares the line code [A] twice"), message);
        assertTrue(message.contains("both selects accounts and sums other lines"), message);
        assertTrue(message.contains("line [C] neither selects accounts"), message);
        assertTrue(message.contains("references the line [Nope], which the statement does not declare"), message);
        assertTrue(message.contains("bounds are of different length"), message);
        assertTrue(message.contains("contains [']"), message);
    }

    @Test
    void statementLineArithmeticMustNotFormACycle() {
        IntentValidationException error = assertThrows(IntentValidationException.class, () -> IntentParser.parse("""
                name: ledger
                entities:
                  - name: Account
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: code, type: string }
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: debit, type: decimal }
                      - { name: credit, type: decimal }
                      - { name: entryDate, type: date }
                    relations:
                      - { name: account, kind: manyToOne, to: Account, required: true }
                reports:
                  - name: BalanceSheet
                    kind: statement
                    source: JournalEntryItem
                    date: entryDate
                    debit: debit
                    credit: credit
                    account: account.code
                    lines:
                      - { code: A, label: A, sum: [B] }
                      - { code: B, label: B, sum: [A] }
                """));
        assertTrue(error.getMessage()
                        .contains("cycle in its line arithmetic"),
                error.getMessage());
    }

    @Test
    void statementInputsWithoutTheKindAreRejected() {
        IntentValidationException error = assertThrows(IntentValidationException.class, () -> IntentParser.parse("""
                name: ledger
                entities:
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: code, type: string }
                reports:
                  - name: Totals
                    source: JournalEntryItem
                    account: code
                """));
        assertTrue(error.getMessage()
                        .contains("declares account/lines/cashAccounts but is not kind: statement"),
                error.getMessage());
    }

    /**
     * A ledger's rows are one account's lines, so the aggregating constructs are refused, the account
     * must be the RELATION the lines are selected by (it binds as the account's key), and every column
     * must resolve like a dimension.
     */
    @Test
    void ledgerReportRefusesWhatItCannotRender() {
        IntentValidationException error = assertThrows(IntentValidationException.class, () -> IntentParser.parse("""
                name: ledger
                entities:
                  - name: Account
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: code, type: string }
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: debit, type: decimal }
                      - { name: credit, type: decimal }
                      - { name: entryDate, type: date }
                    relations:
                      - { name: account, kind: manyToOne, to: Account, required: true }
                reports:
                  - name: AccountCard
                    kind: ledger
                    source: JournalEntryItem
                    date: entryDate
                    debit: debit
                    credit: credit
                    account: account.code
                    dimensions: [account.code]
                    measures: ["sum(debit)"]
                    columns: [nothing, account.nope]
                    chart: bar
                    parameters:
                      - { name: account, target: debit, op: ge, initial: "0" }
                """));
        String message = error.getMessage();
        assertTrue(message.contains("ledger report [AccountCard] must not declare measures"), message);
        assertTrue(message.contains("ledger report [AccountCard] must not declare dimensions"), message);
        assertTrue(message.contains("account [account.code] is not a to-one relation of [JournalEntryItem]"), message);
        assertTrue(message.contains("column [nothing] field [nothing] is not a field of [JournalEntryItem]"), message);
        assertTrue(message.contains("column [account.nope] field [account.nope] is not a field of [Account]"), message);
        assertTrue(message.contains("must not declare widget/chart"), message);
        assertTrue(message.contains("collides with the account parameter a ledger report declares on its own behalf"), message);
    }

    @Test
    void ledgerColumnsWithoutTheKindAreRejected() {
        IntentValidationException error = assertThrows(IntentValidationException.class, () -> IntentParser.parse("""
                name: ledger
                entities:
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: note, type: string }
                reports:
                  - name: Totals
                    source: JournalEntryItem
                    dimensions: [note]
                    measures: ["count(*)"]
                    columns: [note]
                """));
        assertTrue(error.getMessage()
                        .contains("declares columns but is not kind: ledger"),
                error.getMessage());
    }

    /**
     * Without a {@code hierarchy} on the account entity there is no tree to walk: the account is
     * matched by its key and no closure view is emitted.
     */
    @Test
    void aLedgerOverAFlatChartMatchesTheAccountByKey() {
        IntentModel model = IntentParser.parse("""
                name: ledger
                entities:
                  - name: Account
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: code, type: string }
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: debit, type: decimal }
                      - { name: credit, type: decimal }
                      - { name: entryDate, type: date }
                    relations:
                      - { name: account, kind: manyToOne, to: Account, required: true }
                reports:
                  - name: AccountCard
                    kind: ledger
                    source: JournalEntryItem
                    date: entryDate
                    debit: debit
                    credit: credit
                    account: account
                """);
        ReportIntent report = model.getReports()
                                   .get(0);
        String query = (String) ReportIntentGenerator.buildForTest(TestContexts.context(model), report)
                                                     .get("query");
        assertTrue(query.contains("JournalEntryItem.\"JOURNAL_ENTRY_ITEM_ACCOUNT\" = :account"), query);
        assertTrue(ReportIntentGenerator.buildViewsForTest(TestContexts.context(model), report)
                                        .isEmpty());
    }

    private static final String AGEING_INTENT = """
            name: billing
            entities:
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Invoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: due, type: date }
                  - { name: balance, type: decimal }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
            reports:
              - name: Receivables
                source: Invoice
                dimensions: ["ageing(due, [30, 60, 90])"]
                measures: ["sum(balance)"]
            """;

    /**
     * The ageing bucket must be emitted as a CASE over DATE BOUNDARIES. Day-count arithmetic
     * (`CURRENT_DATE - due`) is not portable - PostgreSQL yields an integer, H2 an INTERVAL - and the
     * .report query is a static string with no dialect to switch on.
     */
    @Test
    void ageingDimensionEmitsPortableDateBoundaryBuckets() {
        IntentModel model = IntentParser.parse(AGEING_INTENT);
        Map<String, Object> document = ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                            .get(0));
        String query = (String) document.get("query");
        assertTrue(query.contains("CASE WHEN Invoice.\"INVOICE_DUE\" IS NULL THEN 'n/a'"),
                "a null date must bucket as n/a, not as maximally overdue: " + query);
        assertTrue(query.contains("Invoice.\"INVOICE_DUE\" > CURRENT_DATE - INTERVAL '30' DAY THEN '0-30'"), query);
        assertTrue(query.contains("Invoice.\"INVOICE_DUE\" > CURRENT_DATE - INTERVAL '60' DAY THEN '31-60'"), query);
        assertTrue(query.contains("Invoice.\"INVOICE_DUE\" > CURRENT_DATE - INTERVAL '90' DAY THEN '61-90'"), query);
        assertTrue(query.contains("ELSE '90+' END"), query);
        // Never day-count arithmetic - that is the non-portable form.
        assertTrue(!query.contains("CURRENT_DATE - Invoice"), query);
        // An aggregated report must GROUP BY the whole bucket expression, not the raw column.
        assertTrue(query.contains("GROUP BY CASE WHEN"), query);
    }

    @Test
    void ageingThresholdsMustAscendAndBePositive() {
        String yaml = AGEING_INTENT.replace("[30, 60, 90]", "[60, 30]");
        org.eclipse.dirigible.components.intent.parser.IntentValidationException ex = org.junit.jupiter.api.Assertions.assertThrows(
                org.eclipse.dirigible.components.intent.parser.IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(issue -> issue.contains("thresholds must ascend")),
                "expected an ascending-thresholds issue, got: " + ex.getIssues());
    }

    /**
     * A report has no field-level scoping, so one that sums a {@code visibleTo:} field serves that
     * restricted figure to everyone who may open the report. Legitimate to author, so it is reported as
     * a generation warning naming the report, the field and the roles - never silently.
     */
    @Test
    void aReportOverARestrictedFieldIsReported() {
        String yaml = """
                name: hr
                permissions:
                  - { role: Payroll }
                entities:
                  - name: Department
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, length: 100 }
                  - name: Employee
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: dailyRate, type: decimal, visibleTo: [Payroll] }
                      - { name: headcount, type: integer }
                    relations:
                      - { name: Department, kind: manyToOne, to: Department }
                reports:
                  - name: PayrollByDepartment
                    source: Employee
                    dimensions: ["Department.name"]
                    measures: ["sum(dailyRate)"]
                  - name: HeadcountByDepartment
                    source: Employee
                    dimensions: ["Department.name"]
                    measures: ["sum(headcount)"]
                """;
        IntentModel model = IntentParser.parse(yaml);
        org.eclipse.dirigible.components.intent.generator.IntentGenerationContext context = TestContexts.context(model);
        ReportIntentGenerator.buildForTest(context, model.getReports()
                                                         .get(0));
        assertTrue(context.getIssues()
                          .stream()
                          .anyMatch(issue -> issue.contains("PayrollByDepartment") && issue.contains("Employee.dailyRate")
                                  && issue.contains("[Payroll]")),
                "the re-exposing report should be reported, got: " + context.getIssues());

        org.eclipse.dirigible.components.intent.generator.IntentGenerationContext plain = TestContexts.context(model);
        ReportIntentGenerator.buildForTest(plain, model.getReports()
                                                       .get(1));
        assertTrue(plain.getIssues()
                        .isEmpty(),
                "a report touching no restricted field has nothing to report, got: " + plain.getIssues());
    }

    /**
     * The counter-account of a balance or a ledger is shown like any other column (dirigible #9846).
     */
    @Test
    void aReportFacingARestrictedFieldIsReported() {
        for (String kind : List.of("kind: balance\n    dimensions: [account.id]",
                "kind: ledger\n    account: account\n    columns: [id]")) {
            String yaml = """
                    name: books
                    permissions:
                      - { role: Auditor }
                    entities:
                      - name: Account
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: code, type: string, visibleTo: [Auditor] }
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
                          - { name: journalEntry, kind: manyToOne, to: JournalEntry }
                          - { name: account, kind: manyToOne, to: Account }
                    reports:
                      - name: Ledger
                        source: JournalEntryItem
                        date: journalEntry.entryDate
                        debit: debit
                        credit: credit
                    """ + "    " + kind + "\n";
            IntentModel plain = IntentParser.parse(yaml);
            var quiet = TestContexts.context(plain);
            ReportIntentGenerator.buildForTest(quiet, plain.getReports()
                                                           .get(0));
            assertTrue(quiet.getIssues()
                            .isEmpty(),
                    kind + ": " + quiet.getIssues());

            // a bare account is shown by its label, which is the code (dirigible #9870)
            for (String correspondence : List.of("account.code", "account")) {
                IntentModel facing = IntentParser.parse(yaml + "    correspondence: " + correspondence + "\n");
                var context = TestContexts.context(facing);
                ReportIntentGenerator.buildForTest(context, facing.getReports()
                                                                  .get(0));
                assertTrue(context.getIssues()
                                  .stream()
                                  .anyMatch(issue -> issue.contains("[Ledger]") && issue.contains("Account.code")
                                          && issue.contains("[Auditor]")),
                        kind + ", " + correspondence + ": " + context.getIssues());
            }
        }
    }

    /** A parameter compares a field, and a union's member maps its own: both are read all the same. */
    @Test
    void aRestrictedFieldBehindAParameterOrAUnionIsReported() {
        String yaml = """
                name: sales
                permissions:
                  - { role: Finance }
                entities:
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: issued, type: date }
                      - { name: margin, type: decimal, visibleTo: [Finance] }
                reports:
                  - name: InvoicesByMargin
                    source: Invoice
                    dimensions: [issued]
                    parameters:
                      - { name: above, target: margin, op: ge, initial: 0 }
                  - name: Margins
                    union:
                      - { source: Invoice, date: issued, amount: margin }
                    dimensions: [source]
                    measures: ["sum(amount)"]
                """;
        IntentModel model = IntentParser.parse(yaml);
        for (ReportIntent report : model.getReports()) {
            var context = TestContexts.context(model);
            ReportIntentGenerator.buildForTest(context, report);
            assertEquals(1, context.getIssues()
                                   .stream()
                                   .filter(issue -> issue.contains("[" + report.getName() + "]") && issue.contains("[Invoice.margin]"))
                                   .count(),
                    report.getName() + ": " + context.getIssues());
        }
    }

    /**
     * What a {@code notExists:} compares decides which rows the report lists (dirigible #9859): each
     * match value and the between value, an own field or one hop away. A bare to-one is compared by its
     * key, so a restricted label behind it is not read.
     */
    @Test
    void aRestrictedFieldBehindANotExistsIsReported() {
        assertEquals(List.of("[Account.iban]"), restrictedReads("match: { account: iban }"));
        assertEquals(List.of("[Account.opened]"),
                restrictedReads("match: { account: number }, between: { start: validFrom, end: validTo, value: opened }"));
        assertEquals(List.of("[Holder.name]"), restrictedReads("match: { account: holder.name }"));
        assertEquals(List.of(), restrictedReads("match: { account: number, holder: holder }"));
    }

    /**
     * A bare to-one a report shows is shown by its target's label field (dirigible #9870), so a
     * restricted label is read - and only the label: the target's other restricted fields are not. A
     * filter compares the relation's key and reads no label.
     */
    @Test
    void aRestrictedLabelBehindABareToOneIsReported() {
        IntentModel model = IntentParser.parse("""
                name: sales
                permissions:
                  - { role: Auditor }
                entities:
                  - name: Region
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, visibleTo: [Auditor] }
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, visibleTo: [Auditor] }
                    relations:
                      - { name: region, kind: manyToOne, to: Region }
                  - name: Supplier
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: code, type: string }
                      - { name: iban, type: string, visibleTo: [Auditor] }
                  - name: SalesOrder
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: total, type: decimal }
                    relations:
                      - { name: customer, kind: manyToOne, to: Customer }
                      - { name: supplier, kind: manyToOne, to: Supplier }
                reports:
                  - name: ByCustomer
                    source: SalesOrder
                    dimensions: [customer]
                    measures: ["sum(total)"]
                  - name: BySupplier
                    source: SalesOrder
                    dimensions: [supplier]
                    measures: ["sum(total)"]
                  - name: OfOneCustomer
                    source: SalesOrder
                    dimensions: [id]
                    filter: "customer == 1"
                  - name: ByRegion
                    source: SalesOrder
                    dimensions: [customer.region]
                    measures: ["sum(total)"]
                """);
        Map<String, List<String>> issues = new LinkedHashMap<>();
        for (ReportIntent report : model.getReports()) {
            var context = TestContexts.context(model);
            ReportIntentGenerator.buildForTest(context, report);
            issues.put(report.getName(), context.getIssues());
        }
        assertEquals(1, issues.get("ByCustomer")
                              .size(),
                issues.toString());
        assertTrue(issues.get("ByCustomer")
                         .get(0)
                         .contains("reads [Customer.name], which [Customer] restricts to [Auditor]"),
                issues.toString());
        assertEquals(List.of(), issues.get("BySupplier"), "the supplier is shown by its code");
        assertEquals(List.of(), issues.get("OfOneCustomer"), "a filter compares the customer's key");
        assertEquals(1, issues.get("ByRegion")
                              .size(),
                issues.toString());
        assertTrue(issues.get("ByRegion")
                         .get(0)
                         .contains("reads [Region.name]"),
                "a relation.relation dimension shows the region's label: " + issues);
    }

    /** The restricted fields a report over accounts without a matching statement is warned about. */
    private static List<String> restrictedReads(String notExists) {
        IntentModel model = IntentParser.parse("""
                name: bank
                permissions:
                  - { role: Auditor }
                entities:
                  - name: Holder
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, visibleTo: [Auditor] }
                  - name: Account
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                      - { name: iban, type: string, visibleTo: [Auditor] }
                      - { name: opened, type: date, visibleTo: [Auditor] }
                    relations:
                      - { name: holder, kind: manyToOne, to: Holder }
                  - name: Statement
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: account, type: string }
                      - { name: validFrom, type: date }
                      - { name: validTo, type: date }
                    relations:
                      - { name: holder, kind: manyToOne, to: Holder }
                reports:
                  - name: AccountsWithoutStatement
                    source: Account
                    dimensions: [number]
                    notExists: { entity: Statement, %s }
                """.formatted(notExists));
        var context = TestContexts.context(model);
        ReportIntentGenerator.buildForTest(context, model.getReports()
                                                         .get(0));
        return context.getIssues()
                      .stream()
                      .map(issue -> issue.substring(issue.indexOf("reads ") + 6, issue.indexOf(", which")))
                      .toList();
    }

    @Test
    void ageingRequiresATemporalField() {
        String yaml = AGEING_INTENT.replace("ageing(due, [30, 60, 90])", "ageing(balance, [30, 60, 90])");
        org.eclipse.dirigible.components.intent.parser.IntentValidationException ex = org.junit.jupiter.api.Assertions.assertThrows(
                org.eclipse.dirigible.components.intent.parser.IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(issue -> issue.contains("must be a date/timestamp field")),
                "expected a temporal-field issue, got: " + ex.getIssues());
    }

    /**
     * A multilingual nomenclature reported on from both sides: as a related label and as the source.
     */
    private static final String MULTILINGUAL_INTENT = """
            name: shop
            entities:
              - name: Unit
                kind: setting
                multilingual: true
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                  - { name: code, type: string }
                  - { name: factor, type: decimal }
              - name: Line
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string }
                  - { name: quantity, type: decimal }
                relations:
                  - { name: Unit, kind: manyToOne, to: Unit }
            reports:
              - name: QuantityByUnit
                source: Line
                dimensions: [Unit, Unit.code, Unit.factor, note]
                measures: ["sum(quantity)"]
                filter: "Unit.code != 'X'"
              - name: UnitFactors
                source: Unit
                dimensions: [name, factor]
            """;

    @Test
    void translatableColumnsOfAMultilingualEntityAreOverlaidForTheRequestLanguage() {
        IntentModel model = IntentParser.parse(MULTILINGUAL_INTENT);
        String query = (String) ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                     .get(0))
                                                     .get("query");

        // One LEFT join to the language table, keyed on the base row and the request language - LEFT so
        // an untranslated row (or a caller with no language) still shows, with its base value. (The
        // optional Unit relation itself is left-joined too - dirigible #7105 - so count the _LANG one.)
        assertEquals(1, query.split("LEFT JOIN \"SHOP_UNIT_LANG\"", -1).length - 1, query);
        assertTrue(query.contains(
                "LEFT JOIN \"SHOP_UNIT_LANG\" as Unit_LANG ON Unit_LANG.\"Id\" = Unit.\"UNIT_ID\" AND Unit_LANG.\"Language\" = :language"),
                query);
        // The related nomenclature's label - the column the issue was raised about.
        assertTrue(query.contains("COALESCE(Unit_LANG.\"Name\", Unit.\"UNIT_NAME\") as \"Unit\""), query);
        // ... and any other translatable property reached through the relation.
        assertTrue(query.contains("COALESCE(Unit_LANG.\"Code\", Unit.\"UNIT_CODE\") as \"Unit Code\""), query);
        // A non-translatable property has no language column, so it stays on the base table.
        assertTrue(query.contains("Unit.\"UNIT_FACTOR\" as \"Unit Factor\""), query);
        assertFalse(query.contains("Unit_LANG.\"Factor\""), query);
        // The source entity is not multilingual, so its own columns are untouched.
        assertTrue(query.contains("Line.\"LINE_NOTE\" as \"Note\""), query);
        // An aggregated report groups by what it selects, or the translated column is not grouped at all.
        assertTrue(query.contains(
                "GROUP BY COALESCE(Unit_LANG.\"Name\", Unit.\"UNIT_NAME\"), COALESCE(Unit_LANG.\"Code\", Unit.\"UNIT_CODE\"), Unit.\"UNIT_FACTOR\", Line.\"LINE_NOTE\""),
                query);
        // The overlay belongs to the SELECT list only: the filter still compiles against the BASE
        // table, which is why translating a nomenclature can never change what a report matches.
        assertTrue(query.contains("WHERE Unit.\"UNIT_CODE\" != 'X'"), query);
    }

    /**
     * #9610: a parameter's value is typed by the reader, looking at the translated column - so a
     * parameter on a translated target compares the same COALESCE the column shows. A parameter on an
     * untranslated column and the author's filter stay on the base table.
     */
    @Test
    void aParameterOnATranslatedColumnComparesTheTranslation() {
        IntentModel model = IntentParser.parse(MULTILINGUAL_INTENT.replace("""
                    filter: "Unit.code != 'X'"
                """, """
                    filter: "Unit.code != 'X'"
                    parameters:
                      - { name: unitName, target: Unit.name, op: like }
                      - { name: lineNote, target: note, op: like }
                """));
        String query = (String) ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                     .get(0))
                                                     .get("query");

        assertTrue(
                query.contains("LOWER(COALESCE(COALESCE(Unit_LANG.\"Name\", Unit.\"UNIT_NAME\"), '')) LIKE '%' || LOWER(:unitName) || '%'"),
                query);
        assertTrue(query.contains("LOWER(COALESCE(Line.\"LINE_NOTE\", '')) LIKE '%' || LOWER(:lineNote) || '%'"), query);
        assertTrue(query.contains("Unit.\"UNIT_CODE\" != 'X'"), query);
        assertEquals(1, query.split("LEFT JOIN \"SHOP_UNIT_LANG\"", -1).length - 1,
                "the parameter shares the column's language join: " + query);
    }

    /**
     * A key is not a label: {@code code} on the unit nomenclature is what a determination rule and a
     * report filter match on, so it declares {@code translatable: false} and has no language column at
     * all. The report must then read it from the base table like any other untranslated property -
     * COALESCE-ing over a column the schema never emitted would fail the query outright (#6545).
     */
    @Test
    void aKeyMarkedNonTranslatableIsReadFromTheBaseTable() {
        IntentModel model = IntentParser.parse(
                MULTILINGUAL_INTENT.replace("{ name: code, type: string }", "{ name: code, type: string, translatable: false }"));
        String query = (String) ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                     .get(0))
                                                     .get("query");

        assertTrue(query.contains("Unit.\"UNIT_CODE\" as \"Unit Code\""), query);
        assertFalse(query.contains("Unit_LANG.\"Code\""), query);
        // The label next to it is untouched - the marker is per field, not per entity.
        assertTrue(query.contains("COALESCE(Unit_LANG.\"Name\", Unit.\"UNIT_NAME\") as \"Unit\""), query);
    }

    @Test
    void aPlainFieldOfAMultilingualSourceIsOverlaidToo() {
        IntentModel model = IntentParser.parse(MULTILINGUAL_INTENT);
        String query = (String) ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                     .get(1))
                                                     .get("query");

        assertTrue(query.contains(
                "LEFT JOIN \"SHOP_UNIT_LANG\" as Unit_LANG ON Unit_LANG.\"Id\" = Unit.\"UNIT_ID\" AND Unit_LANG.\"Language\" = :language"),
                query);
        assertTrue(query.contains("COALESCE(Unit_LANG.\"Name\", Unit.\"UNIT_NAME\") as \"Name\""), query);
        assertTrue(query.contains("Unit.\"UNIT_FACTOR\" as \"Factor\""), query);
    }

    @Test
    void aReportOverAPlainEntityBindsNoLanguageParameter() {
        IntentModel model = IntentParser.parse(MULTILINGUAL_INTENT.replace("    multilingual: true\n", ""));
        String query = (String) ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                     .get(0))
                                                     .get("query");

        // Nothing to overlay, nothing to bind: the generated repository keys its language binding off
        // the query itself, so an unchanged model must stay byte-identical to what it emitted before.
        assertFalse(query.contains(":language"), query);
        assertFalse(query.contains("_LANG"), query);
    }

    /**
     * A document with the three kinds of to-one relation a report can cross: optional, required and
     * composition.
     */
    private static final String OPTIONAL_RELATION_INTENT = """
            name: purchasing
            entities:
              - name: Supplier
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Store
                kind: setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true }
              - name: PurchaseOrder
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string }
                  - { name: total, type: decimal }
                relations:
                  - { name: Supplier, kind: manyToOne, to: Supplier, required: true }
                  - { name: Store, kind: manyToOne, to: Store }
              - name: PurchaseOrderLine
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: quantity, type: decimal }
                relations:
                  - { name: PurchaseOrder, kind: manyToOne, to: PurchaseOrder, composition: true }
                  - { name: Store, kind: manyToOne, to: Store }
            reports:
              - name: OpenPurchaseOrders
                source: PurchaseOrder
                dimensions: [number, Supplier, Store, total]
                widget: { kind: count, label: Open Purchase Orders }
              - name: LinesByStore
                source: PurchaseOrderLine
                dimensions: [PurchaseOrder.number, Store.name]
                measures: ["sum(quantity)"]
                filter: "Store.name <> 'X'"
              - name: LinesForStore
                source: PurchaseOrderLine
                dimensions: [quantity]
                parameters:
                  - { name: store, target: Store.name, op: like }
            """;

    @Test
    @SuppressWarnings("unchecked")
    void anOptionalRelationIsLeftJoinedSoRowsWithoutItStayInTheReport() {
        IntentModel model = IntentParser.parse(OPTIONAL_RELATION_INTENT);
        Map<String, Object> document = ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                            .get(0));
        String query = (String) document.get("query");

        // Two confirmed orders without a store made the "Open Purchase Orders" tile read 0: the optional
        // Store dimension was INNER JOINed and dropped them (dirigible #7105). Optional -> LEFT.
        assertTrue(query.contains("LEFT JOIN \"PURCHASING_STORE\" as Store ON PurchaseOrder.\"PURCHASE_ORDER_STORE\" = Store.\"STORE_ID\""),
                query);
        // A required relation is still an inner join - its FK column is NOT NULL, nothing to lose.
        assertTrue(query.contains(
                "INNER JOIN \"PURCHASING_SUPPLIER\" as Supplier ON PurchaseOrder.\"PURCHASE_ORDER_SUPPLIER\" = Supplier.\"SUPPLIER_ID\""),
                query);
        // The structured model the editor owns says the same as the query.
        List<Map<String, Object>> joins = (List<Map<String, Object>>) document.get("joins");
        Map<String, String> types = new java.util.HashMap<>();
        for (Map<String, Object> join : joins) {
            types.put((String) join.get("alias"), (String) join.get("type"));
        }
        assertEquals("INNER", types.get("Supplier"), joins.toString());
        assertEquals("LEFT", types.get("Store"), joins.toString());
    }

    @Test
    void aCompositionParentIsInnerJoinedAndTheFilterPathFollowsTheSameRule() {
        IntentModel model = IntentParser.parse(OPTIONAL_RELATION_INTENT);
        String query = (String) ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                     .get(1))
                                                     .get("query");

        // A composition child cannot exist without its parent (the EDM makes that FK NOT NULL), so the
        // parent hop stays INNER even without `required: true`.
        assertTrue(query.contains("INNER JOIN \"PURCHASING_PURCHASE_ORDER\" as PurchaseOrder ON "
                + "PurchaseOrderLine.\"PURCHASE_ORDER_LINE_PURCHASE_ORDER\" = PurchaseOrder.\"PURCHASE_ORDER_ID\""), query);
        // The relation reached from both a dimension and the filter is joined once, LEFT - the filter
        // predicate itself decides what a store-less line does, as authored.
        assertEquals(1, query.split("JOIN \"PURCHASING_STORE\"", -1).length - 1, query);
        assertTrue(
                query.contains(
                        "LEFT JOIN \"PURCHASING_STORE\" as Store ON PurchaseOrderLine.\"PURCHASE_ORDER_LINE_STORE\" = Store.\"STORE_ID\""),
                query);
        assertTrue(query.contains("WHERE Store.\"STORE_NAME\" <> 'X'"), query);
    }

    @Test
    void aParameterOverAnOptionalRelationCoalescesTheLeftJoinedColumn() {
        IntentModel model = IntentParser.parse(OPTIONAL_RELATION_INTENT);
        String query = (String) ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                     .get(2))
                                                     .get("query");

        // Store.name is `required` on Store, but the Store hop is optional: the left-joined column is
        // empty for a store-less line, so the parameter predicate coalesces it like any nullable column
        // and an unset parameter keeps those lines.
        assertTrue(
                query.contains(
                        "LEFT JOIN \"PURCHASING_STORE\" as Store ON PurchaseOrderLine.\"PURCHASE_ORDER_LINE_STORE\" = Store.\"STORE_ID\""),
                query);
        assertTrue(query.contains("LOWER(COALESCE(Store.\"STORE_NAME\", '')) LIKE '%' || LOWER(:store) || '%'"), query);
    }

    /**
     * A shipment with TWO compositions - only the first of which the EDM makes NOT NULL - and two
     * separate hops to one and the same target entity.
     */
    private static final String AMBIGUOUS_RELATION_INTENT = """
            name: shipping
            entities:
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true }
              - name: Order
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string }
              - name: Batch
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string }
              - name: Shipment
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: weight, type: decimal }
                relations:
                  - { name: order, kind: manyToOne, to: Order, composition: true }
                  - { name: batch, kind: manyToOne, to: Batch, composition: true }
                  - { name: billTo, kind: manyToOne, to: Customer }
                  - { name: shipTo, kind: manyToOne, to: Customer, required: true }
            reports:
              - name: ShipmentsByBatch
                source: Shipment
                dimensions: [order.number, batch.code, billTo.name, shipTo.name]
                measures: ["sum(weight)"]
              - name: ShipmentsForBillTo
                source: Shipment
                dimensions: [batch.code]
                measures: ["sum(weight)"]
                filter: "billTo.name <> 'X' and shipTo.name <> 'Y'"
            """;

    @Test
    @SuppressWarnings("unchecked")
    void onlyTheFirstCompositionIsInnerJoined() {
        IntentModel model = IntentParser.parse(AMBIGUOUS_RELATION_INTENT);
        Map<String, Object> document = ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                            .get(0));
        String query = (String) document.get("query");

        // The FIRST composition is the one the EDM emits NOT NULL, so its hop stays INNER...
        assertTrue(query.contains("INNER JOIN \"SHIPPING_ORDER\" as Order_ ON Shipment.\"SHIPMENT_ORDER\" = Order_.\"ORDER_ID\""), query);
        // ...and the second one is a plain nullable association in the schema: INNER JOINing it dropped
        // every shipment with no batch, which is #7105 all over again (dirigible #7140).
        assertTrue(query.contains("LEFT JOIN \"SHIPPING_BATCH\" as Batch ON Shipment.\"SHIPMENT_BATCH\" = Batch.\"BATCH_ID\""), query);

        List<Map<String, Object>> joins = (List<Map<String, Object>>) document.get("joins");
        Map<String, String> types = new LinkedHashMap<>();
        for (Map<String, Object> join : joins) {
            types.put((String) join.get("alias"), (String) join.get("type"));
        }
        assertEquals("INNER", types.get("Order_"), joins.toString());
        assertEquals("LEFT", types.get("Batch"), joins.toString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void twoRelationsToTheSameTargetAreJoinedSeparately() {
        IntentModel model = IntentParser.parse(AMBIGUOUS_RELATION_INTENT);
        Map<String, Object> document = ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                            .get(0));
        String query = (String) document.get("query");

        // billTo and shipTo both reach Customer: one alias per RELATION, each with its own ON condition.
        // Keyed on the target entity they collapsed onto a single join - the first ON won, both columns
        // read the same row, and the first-resolved relation decided INNER vs LEFT for both.
        assertEquals(2, query.split("JOIN \"SHIPPING_CUSTOMER\"", -1).length - 1, query);
        assertTrue(query.contains("LEFT JOIN \"SHIPPING_CUSTOMER\" as Customer_BillTo ON "
                + "Shipment.\"SHIPMENT_BILL_TO\" = Customer_BillTo.\"CUSTOMER_ID\""), query);
        assertTrue(query.contains("INNER JOIN \"SHIPPING_CUSTOMER\" as Customer_ShipTo ON "
                + "Shipment.\"SHIPMENT_SHIP_TO\" = Customer_ShipTo.\"CUSTOMER_ID\""), query);
        // Each dimension selects from ITS own join, so the two customers can differ on a row.
        assertTrue(query.contains("Customer_BillTo.\"CUSTOMER_NAME\""), query);
        assertTrue(query.contains("Customer_ShipTo.\"CUSTOMER_NAME\""), query);

        List<Map<String, Object>> joins = (List<Map<String, Object>>) document.get("joins");
        Map<String, String> types = new LinkedHashMap<>();
        for (Map<String, Object> join : joins) {
            types.put((String) join.get("alias"), (String) join.get("type"));
        }
        // The optional hop is LEFT and the required one INNER even though they share a target.
        assertEquals("LEFT", types.get("Customer_BillTo"), joins.toString());
        assertEquals("INNER", types.get("Customer_ShipTo"), joins.toString());
    }

    @Test
    void aFilterOverTwoRelationsToTheSameTargetQualifiesEachWithItsOwnAlias() {
        IntentModel model = IntentParser.parse(AMBIGUOUS_RELATION_INTENT);
        String query = (String) ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                     .get(1))
                                                     .get("query");

        // The filter path builds its joins itself - it must key them the same way, or a two-hop filter
        // compares both predicates against one and the same joined row.
        assertEquals(2, query.split("JOIN \"SHIPPING_CUSTOMER\"", -1).length - 1, query);
        assertTrue(query.contains("WHERE Customer_BillTo.\"CUSTOMER_NAME\" <> 'X' and Customer_ShipTo.\"CUSTOMER_NAME\" <> 'Y'"), query);
    }

    // --- drill: a report row opens the records it counts (#8374) ---

    private static final String TICKETS = """
            name: helpdesk
            entities:
              - name: TicketPriority
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: TicketStatus
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Ticket
                list: [subject, priority, status, escalated, effort]
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: subject,   type: string }
                  - { name: escalated, type: boolean }
                  - { name: effort,    type: integer }
                  - { name: openedOn,  type: date }
                  - { name: hours,     type: decimal }
                relations:
                  - { name: priority, kind: manyToOne, to: TicketPriority }
                  - { name: status,   kind: manyToOne, to: TicketStatus, function: EntityStatus }
              - name: TicketNote
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: score, type: integer }
                relations:
                  - { name: ticket, kind: manyToOne, to: Ticket, composition: true, required: true }
            reports:
              - name: TicketsByStatus
                source: Ticket
                dimensions: [priority, status]
                measures: ["count(*)"]
                widget: { kind: list, limit: 5 }
            seeds:
              - name: ticket-statuses
                entity: TicketStatus
                rows:
                  - { id: 1, name: OPEN }
                  - { id: 2, name: REOPENED }
            """;

    @SuppressWarnings("unchecked")
    private static Map<String, Object> drillOf(String yaml) {
        IntentModel model = IntentParser.parse(yaml);
        return (Map<String, Object>) ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                                          .get(0))
                                                          .get("drill");
    }

    private static String withReport(String report) {
        return TICKETS.substring(0, TICKETS.indexOf("reports:")) + "reports:\n" + report + TICKETS.substring(TICKETS.indexOf("seeds:"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aReportOverPlainDimensionsCarriesItsDrill() {
        Map<String, Object> drill = drillOf(withReport("""
                  - name: TicketsByEscalation
                    source: Ticket
                    dimensions: [escalated, effort]
                    measures: ["count(*)"]
                """));
        assertEquals("/services/web/proj/gen/helpdesk/index.html", drill.get("app"));
        assertEquals("/Ticket", drill.get("route"));
        List<Map<String, Object>> columns = (List<Map<String, Object>>) drill.get("columns");
        assertEquals(2, columns.size(), columns.toString());
        assertEquals("Escalated", columns.get(0)
                                         .get("property"));
        assertEquals("value", columns.get(0)
                                     .get("by"));
        assertEquals("Effort", columns.get(1)
                                      .get("alias"));
        assertEquals("value", columns.get(1)
                                     .get("by"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRelationDimensionDrillsByLabel() {
        Map<String, Object> drill = drillOf(TICKETS);
        List<Map<String, Object>> columns = (List<Map<String, Object>>) drill.get("columns");
        assertEquals(List.of("Priority", "Status"), columns.stream()
                                                           .map(c -> c.get("property"))
                                                           .toList());
        assertEquals(List.of("label", "label"), columns.stream()
                                                       .map(c -> c.get("by"))
                                                       .toList());
        // The alias is the row key the report page and the tile read the cell by.
        assertEquals("Priority", columns.get(0)
                                        .get("alias"));
    }

    @Test
    void aBucketOrPathDimensionLeavesNoDrill() {
        assertNull(drillOf(withReport("""
                  - name: TicketsByMonth
                    source: Ticket
                    dimensions: ["month(openedOn)", status]
                    measures: ["count(*)"]
                """)), "a month() bucket cannot be a list filter");
        assertNull(drillOf(withReport("""
                  - name: TicketsByPriorityName
                    source: Ticket
                    dimensions: [priority.name]
                    measures: ["count(*)"]
                """)), "a relation.field path cannot be a list filter");
        assertNull(drillOf(withReport("""
                  - name: TicketsBySubject
                    source: Ticket
                    dimensions: [subject]
                    measures: ["count(*)"]
                """)), "a string dimension is out of scope");
    }

    @Test
    void aFilterScopeOrParameterLeavesNoDrill() {
        assertNull(drillOf(withReport("""
                  - name: EscalatedByStatus
                    source: Ticket
                    filter: "escalated == true"
                    dimensions: [status]
                    measures: ["count(*)"]
                """)), "the list cannot repeat a filter it does not know");
        assertNull(drillOf(withReport("""
                  - name: OpenedSince
                    source: Ticket
                    dimensions: [status]
                    measures: ["count(*)"]
                    parameters:
                      - { name: fromDate, target: openedOn, op: ge }
                """)), "the list cannot repeat a window over a date it does not show");
        String staged = withReport("""
                  - name: LiveByPriority
                    source: Ticket
                    dimensions: [priority]
                    measures: ["count(*)"]
                """).replace("- { id: 1, name: OPEN }", "- { id: 1, name: OPEN, stage: live }");
        assertNull(drillOf(staged), "a lifecycle scope in force narrows the rows the list would show");
        assertNull(drillOf(withReport("""
                  - name: AllTickets
                    source: Ticket
                    dimensions: [status]
                """)), "a report without measures lists records, it does not count them");
    }

    @Test
    void anUnlistedDimensionLeavesNoDrill() {
        assertNull(drillOf(withReport("""
                  - name: TicketsByHours
                    source: Ticket
                    dimensions: [hours]
                    measures: ["count(*)"]
                """)), "hours is no column of the Ticket list");
    }

    @Test
    void aCompositionChildSourceLeavesNoDrill() {
        assertNull(drillOf(withReport("""
                  - name: NotesByScore
                    source: TicketNote
                    dimensions: [score]
                    measures: ["count(*)"]
                """)), "a composition child has no browse route of its own");
    }

    @Test
    void aCalendarSourceDrillsToItsListRoute() {
        String yaml = TICKETS.replace("  - name: Ticket\n    list:",
                "  - name: Ticket\n    view: calendar\n    calendar: { start: openedOn, title: subject }\n    list:");
        assertTrue(yaml.contains("view: calendar"), yaml);
        assertEquals("/Ticket/list", drillOf(yaml).get("route"));
    }

    // --- drill through a date window (#9080) ---

    /** The tickets model with {@code openedOn} among the list's columns, and one report. */
    private static String withListedDateAndReport(String report) {
        return withReport(report).replace("list: [subject, priority, status, escalated, effort]",
                "list: [subject, priority, status, escalated, effort, openedOn]");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aPeriodOverAListedDateKeepsTheDrillAndCarriesTheWindow() {
        Map<String, Object> drill = drillOf(withListedDateAndReport("""
                  - name: TicketsByStatus
                    source: Ticket
                    dimensions: [status]
                    measures: ["count(*)"]
                    period: { target: openedOn }
                """));
        assertNotNull(drill, "a period is a narrowing the list can repeat with its date-range filter");
        assertEquals("/Ticket", drill.get("route"));
        assertEquals(1, ((List<Map<String, Object>>) drill.get("columns")).size());
        assertEquals(Map.of("property", "OpenedOn", "from", "fromDate", "fromInitial", "CURRENT_DATE-P29D", "to", "toDate", "toInitial",
                "CURRENT_DATE"), drill.get("window"));
    }

    @Test
    void anAuthoredDateBoundDrillsWithItsOwnWindow() {
        Map<String, Object> open = drillOf(withListedDateAndReport("""
                  - name: OpenedSince
                    source: Ticket
                    dimensions: [status]
                    measures: ["count(*)"]
                    parameters:
                      - { name: since, target: openedOn, op: ge }
                """));
        assertEquals(Map.of("property", "OpenedOn", "from", "since"), open.get("window"),
                "a bound without an initial is all time until the user sets it");
        Map<String, Object> fixed = drillOf(withListedDateAndReport("""
                  - name: OpenedIn2026
                    source: Ticket
                    dimensions: [status]
                    measures: ["count(*)"]
                    parameters:
                      - { name: fromDate, target: openedOn, op: ge, initial: "2026-01-01" }
                      - { name: toDate,   target: openedOn, op: le, initial: "start_of_year + P1Y - P1D" }
                """));
        assertEquals(Map.of("property", "OpenedOn", "from", "fromDate", "fromInitial", "2026-01-01", "to", "toDate", "toInitial",
                "START_OF_YEAR+P1Y-P1D"), fixed.get("window"));
    }

    @Test
    void aReportWithoutParametersCarriesNoWindow() {
        assertFalse(drillOf(TICKETS).containsKey("window"));
    }

    @Test
    void aParameterTheListCannotRepeatLeavesNoDrill() {
        assertNull(drillOf(withListedDateAndReport("""
                  - name: BySubject
                    source: Ticket
                    dimensions: [status]
                    measures: ["count(*)"]
                    parameters:
                      - { name: subject, target: subject, op: like }
                """)), "a like search is no date window");
        assertNull(drillOf(withListedDateAndReport("""
                  - name: WindowAndEffort
                    source: Ticket
                    dimensions: [status]
                    measures: ["count(*)"]
                    period: { target: openedOn }
                    parameters:
                      - { name: minEffort, target: effort, op: ge, initial: "0" }
                """)), "a second narrowing beside the window");
        assertNull(drillOf(withListedDateAndReport("""
                  - name: TwoLowerBounds
                    source: Ticket
                    dimensions: [status]
                    measures: ["count(*)"]
                    parameters:
                      - { name: a, target: openedOn, op: ge }
                      - { name: b, target: openedOn, op: ge }
                """)), "the list's range has one lower bound");
    }
}
