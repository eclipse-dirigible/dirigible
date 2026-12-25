/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * Verifies the {@code generates} entries the {@link GlueIntentGenerator} emits: the pre-rendered
 * field assignment expressions (source copy vs {@code now} / literal), the composition-item foreign
 * keys, and the cross-model target gen folder resolution.
 */
class GlueGeneratesTest {

    private static final String YAML = """
            name: sales
            entities:
              - name: Quote
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, documentTitle: true }
                  - { name: note, type: string }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
              - name: QuoteItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: Quote, kind: manyToOne, to: Quote, composition: true, required: true }
              - name: Order
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, documentTitle: true }
                  - { name: note, type: string }
                  - { name: date, type: date }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
              - name: OrderItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: Order, kind: manyToOne, to: Order, composition: true, required: true }
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
            generates:
              - name: order-from-quote
                from: Quote
                to: Order
                map:
                  Customer: Customer
                  Note: note
                defaults:
                  Date: now
                  Note: "from quote"
                items:
                  from: QuoteItem
                  to: OrderItem
                  map:
                    Amount: amount
            """;

    /** A year close (issue #8329): a journal whose lines are the rows of a balance report. */
    private static final String YEAR_CLOSE = """
            name: ledger
            entities:
              - name: JournalStatus
                function: Setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Account
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string }
                relations:
                  - { name: ClosingAccount, kind: manyToOne, to: Account }
              - name: FiscalYear
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: startDate, type: date }
                  - { name: endDate, type: date }
              - name: Journal
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date }
                relations:
                  - { name: Status, kind: manyToOne, to: JournalStatus, function: EntityStatus, init: 1 }
                  - { name: Year, kind: manyToOne, to: FiscalYear }
                  - { name: Storno, kind: manyToOne, to: Journal }
                  - { name: ReversedBy, kind: manyToOne, to: Journal }
              - name: JournalLine
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: debit, type: decimal }
                  - { name: credit, type: decimal }
                  - { name: memo, type: string }
                relations:
                  - { name: Journal, kind: manyToOne, to: Journal, composition: true, required: true }
                  - { name: Account, kind: manyToOne, to: Account }
            seeds:
              - name: journal-statuses
                entity: JournalStatus
                rows:
                  - { id: 1, name: DRAFT }
                  - { id: 2, name: POSTED }
            reports:
              - name: YearBalance
                kind: balance
                source: JournalLine
                date: Journal.date
                debit: debit
                credit: credit
                dimensions: [Account.id, Account.ClosingAccount]
            reversals:
              - name: reverseJournal
                forEntity: Journal
                when: "Status == POSTED"
                link: Storno
                backLink: ReversedBy
                negate: [debit, credit]
            generates:
              - name: closeYear
                from: FiscalYear
                to: Journal
                map: { Year: id, date: endDate }
                items:
                  fromReport: YearBalance
                  parameters: { fromDate: startDate, toDate: endDate }
                  to: JournalLine
                  where:
                    - { field: Account.ClosingAccount, op: ne, value: null }
                  map: { Account: Account.id, debit: closingCredit, credit: closingDebit }
                  counter: { Account: Account.ClosingAccount, debit: closingDebit, credit: closingCredit }
                undo: reverse
            """;

    /** Next year's opening balances (issue #8329): one row per balance-sheet row of the same report. */
    private static final String YEAR_OPEN = YEAR_CLOSE.replace("""
              - name: JournalLine
            """, """
              - name: OpeningBalance
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: debit, type: decimal }
                  - { name: credit, type: decimal }
                relations:
                  - { name: Year, kind: manyToOne, to: FiscalYear }
                  - { name: Account, kind: manyToOne, to: Account }
              - name: JournalLine
            """) + """
              - name: openYear
                from: FiscalYear
                to: OpeningBalance
                fromReport: YearBalance
                parameters: { fromDate: startDate, toDate: endDate }
                where:
                  - { field: Account.ClosingAccount, op: eq, value: null }
                  - { field: closingBalance, op: ne, value: 0 }
                backReference: Year
                map: { Account: Account.id, debit: closingNetDebit, credit: closingNetCredit }
                undo: delete
            """;

    /**
     * dirigible #8646: a create-from's refusals are translated through the intent's model catalog, so
     * the glue entry names the catalog, the keys the en-US catalog writes the entities' and the
     * action's labels under, and the key of the authored refuse: sentence.
     */
    @Test
    void theRefusalNamesAreTheModelCatalogsKeys() {
        String refusing = YAML.replace("      to: OrderItem\n      map:",
                "      to: OrderItem\n      where:\n        - { field: amount, op: gt, value: 0 }\n"
                        + "      refuse: A quote line carries no amount\n      map:");
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(refusing))
                                                   .get(0);
        assertEquals("sales:sales-model", g.get("refusalCatalog"));
        assertEquals("Quote", g.get("fromEntityLabel"));
        assertEquals("sales:sales-model.t.SALES_QUOTE", g.get("fromEntityLabelKey"));
        assertEquals("Quote Item", g.get("fromItemEntityLabel"));
        assertEquals("sales:sales-model.t.SALES_QUOTE_ITEM", g.get("fromItemEntityLabelKey"));
        assertEquals("sales:sales-model.t.SALES_ORDER", g.get("toEntityLabelKey"));
        assertEquals("Order From Quote", g.get("actionLabel"));
        assertEquals("sales:sales-model.actions.order-from-quote", g.get("actionLabelKey"));
        assertEquals("sales:sales-model.checks.orderFromQuoteItemsRefused", g.get("itemRefuseKey"));
    }

    @Test
    void oneRowPerReportRowCarriesTheBackReferenceAndTheDeleteUndo() {
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(YEAR_OPEN))
                                                   .stream()
                                                   .filter(entry -> "openYear".equals(entry.get("name")))
                                                   .findFirst()
                                                   .orElseThrow();
        assertEquals(true, g.get("hasReportRows"));
        assertEquals(null, g.get("hasReportItems"));
        assertEquals("Year", g.get("backRefProperty"));
        assertEquals(true, g.get("undoDelete"));
        // A net side is the closing debit and credit read together, exactly.
        assertEquals(Map.of("targetProp", "Debit", "alias", "Closing Debit", "minusAlias", "Closing Credit", "derive", "netDebit", "kind",
                "decimal", "scale", 2, "sourceScale", 2), ((List<?>) g.get("reportCells")).get(1));
        assertEquals("signed", ((Map<?, ?>) ((List<?>) g.get("reportWhere")).get(1)).get("derive"));
        // Its map reads the report, so the header assignments carry nothing of it.
        assertTrue(((List<?>) g.get("fieldAssignments")).isEmpty());
    }

    @Test
    void refusesARowsShapeWithoutItsBackReferenceOrWithTheOtherUndo() {
        assertRefused(YEAR_OPEN.replace("backReference: Year", "backReference: Account"), "backReference [Account] is not a to-one");
        assertRefused(YEAR_OPEN.replace("undo: delete", "undo: reverse"), "undo [reverse] is not supported here (supported: delete");
        assertRefused(YEAR_OPEN.replace("map: { Account: Account.id,", "map: { Year: Account.id, Account: Account.id,"),
                "maps the backReference [Year]");
        assertRefused(YEAR_OPEN.replace("debit: closingNetDebit", "debit: Account.id"), "an amount column");
    }

    @Test
    void parsesAYearCloseFromABalanceReport() {
        org.eclipse.dirigible.components.intent.model.GeneratesIntent close = IntentParser.parse(YEAR_CLOSE)
                                                                                          .getGenerates()
                                                                                          .stream()
                                                                                          .filter(g -> "closeYear".equals(g.getName()))
                                                                                          .findFirst()
                                                                                          .orElseThrow();
        assertTrue(close.hasReportItems());
        assertTrue(close.hasUndo());
        assertEquals("YearBalance", close.getItems()
                                         .getFromReport());
        assertEquals("endDate", close.getItems()
                                     .getParameters()
                                     .get("toDate"));
        assertEquals("Account.ClosingAccount", close.getItems()
                                                    .getCounter()
                                                    .get("Account"));
    }

    @Test
    void refusesAReportLineShapeItCannotBookExactlyOrUndo() {
        assertRefused(YEAR_CLOSE.replace("map: { Year: id, date: endDate }", "map: { date: endDate }"),
                "its map copies no source key onto the target");
        assertRefused(YEAR_CLOSE.replace("parameters: { fromDate: startDate, toDate: endDate }", "parameters: { fromDate: startDate }"),
                "binds no [toDate]");
        assertRefused(YEAR_CLOSE.replace("debit: closingCredit, credit: closingDebit", "debit: Account.id, credit: closingDebit"),
                "an amount column");
        assertRefused(YEAR_CLOSE.replace("debit: closingCredit, credit: closingDebit", "memo: closingCredit, credit: closingDebit"),
                "an amount column");
        assertRefused(YEAR_CLOSE.replace("credit: closingDebit }", "credit: closingTotal }"), "is not a column of the report");
        assertRefused(YEAR_CLOSE.replace("op: ne, value: null", "op: gt, value: null"), "an ordering compares a number");
        assertRefused(YEAR_CLOSE.replace("    backLink: ReversedBy\n", ""),
                "undo: reverse needs a reversals: entry on [Journal] declaring backLink");
        assertRefused(YEAR_CLOSE.replace("kind: balance", "kind: ledger"), "is not a kind: balance report");
    }

    private static void assertRefused(String yaml, String message) {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getMessage()
                     .contains(message),
                "expected [" + message + "] in: " + ex.getMessage());
    }

    @Test
    void aYearCloseCarriesItsReportCellsGuardAndUndo() {
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(YEAR_CLOSE))
                                                   .stream()
                                                   .filter(entry -> "closeYear".equals(entry.get("name")))
                                                   .findFirst()
                                                   .orElseThrow();
        assertEquals(true, g.get("hasReportItems"));
        assertEquals("YearBalance", g.get("reportName"));
        assertEquals(List.of(Map.of("name", "fromDate", "property", "StartDate"), Map.of("name", "toDate", "property", "EndDate")),
                g.get("reportParameters"));
        // Each cell reads the row's column alias, an amount converted at the line field's scale and the
        // ledger's own.
        List<?> cells = (List<?>) g.get("reportCells");
        assertEquals(Map.of("targetProp", "Account", "alias", "Account Id", "kind", "integer", "scale", 2, "sourceScale", 2), cells.get(0));
        assertEquals(Map.of("targetProp", "Debit", "alias", "Closing Credit", "kind", "decimal", "scale", 2, "sourceScale", 2),
                cells.get(1));
        // A relation reached through a relation shows its target's label; the run reads its key (#9321).
        assertEquals("Account Closing Account Id", ((Map<?, ?>) ((List<?>) g.get("counterCells")).get(0)).get("alias"));
        assertEquals(List.of(Map.of("alias", "Account Closing Account Id", "op", "ne", "value", "", "isNull", true, "sourceScale", 2)),
                g.get("reportWhere"));
        // The back-reference a second run is refused over, and the reversal the undo books.
        assertEquals("Year", g.get("backRefProperty"));
        assertEquals("JournalLine", g.get("toItemEntity"));
        assertEquals("Journal", g.get("toFkProperty"));
        assertTrue(String.valueOf(g.get("liveCondition"))
                         .contains("candidate.Storno != null"));
        assertEquals(true, g.get("hasUndo"));
        assertEquals("ReverseJournal", g.get("undoReversalClass"));
        assertEquals("ReversedBy", g.get("undoBackLinkProperty"));
        assertEquals("undoStatus == 2", g.get("undoStatusExpr"));
    }

    /**
     * The motivating shape of issue #6711: a fine arrives by webhook, the responsible person is
     * identified (a status transition), and the declaration document is minted from it with nobody
     * clicking. The status is named, not numbered - the resolver turns it into the seed id before the
     * typed mapping.
     */
    private static final String EVENT_YAML = """
            name: fines
            entities:
              - name: FineStatus
                function: Setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Fine
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string }
                relations:
                  - { name: Status, kind: manyToOne, to: FineStatus, function: EntityStatus, init: 1 }
              - name: Declaration
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string }
                relations:
                  - { name: Fine, kind: manyToOne, to: Fine }
            generates:
              - name: declaration-from-fine
                from: Fine
                to: Declaration
                forEntity: Fine
                event: { onTransition: Fine, when: "Status == POSTED" }
                map:
                  Fine: id
                  Note: note
            seeds:
              - name: fine-statuses
                entity: FineStatus
                rows:
                  - { id: 1, name: DRAFT }
                  - { id: 2, name: POSTED }
            """;

    /**
     * The step-axis + append shape of issue #6800: a log row appended every time the activate step of a
     * process that runs on the source completes.
     */
    private static final String STEP_APPEND_YAML = """
            name: claims
            entities:
              - name: Claim
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: note,   type: string }
                  - { name: amount, type: decimal }
              - name: LogEntry
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: step,   type: string }
                  - { name: amount, type: decimal }
                relations:
                  - { name: Claim, kind: manyToOne, to: Claim }
            processes:
              - name: ClaimApproval
                trigger: { onCreate: Claim }
                steps:
                  - { name: review,   kind: userTask,    args: { assignee: approver, next: activate } }
                  - { name: activate, kind: serviceTask, args: { setField: note, value: activated, next: done } }
                  - { name: done,     kind: end }
            generates:
              - name: log-activation
                from: Claim
                to: LogEntry
                forEntity: Claim
                event: { onStepCompleted: { process: ClaimApproval, step: activate }, mode: append }
                map:
                  Claim: id
                  Amount: amount
                defaults:
                  Step: "activate"
            """;

    /**
     * The same create-from, with the target carrying a lifecycle of its own whose seeds say what each
     * status MEANS: the declaration can be voided or cancelled, and a retired one must stop consuming
     * the fine's one-shot slot (issue #6814). The status property is named State, not Status - the
     * guard reads the relation the author named, never a convention.
     */
    private static final String RETIRING_YAML = """
            name: fines
            entities:
              - name: FineStatus
                function: Setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: DeclarationState
                function: Setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Fine
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string }
                relations:
                  - { name: Status, kind: manyToOne, to: FineStatus, function: EntityStatus, init: 1 }
              - name: Declaration
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string }
                relations:
                  - { name: Fine, kind: manyToOne, to: Fine }
                  - { name: State, kind: manyToOne, to: DeclarationState, function: EntityStatus, init: 1 }
            generates:
              - name: declaration-from-fine
                from: Fine
                to: Declaration
                forEntity: Fine
                event: { onTransition: Fine, when: "Status == POSTED" }
                map:
                  Fine: id
                  Note: note
            seeds:
              - name: fine-statuses
                entity: FineStatus
                rows:
                  - { id: 1, name: DRAFT }
                  - { id: 2, name: POSTED }
              - name: declaration-states
                entity: DeclarationState
                rows:
                  - { id: 1, name: DRAFT,     stage: draft }
                  - { id: 2, name: FILED,     stage: live }
                  - { id: 3, name: CANCELLED, stage: cancelled }
                  - { id: 4, name: VOIDED,    stage: void }
            """;

    /**
     * The same retiring model with the reopen declared (issue #6868): the fine flips to DECLARED once
     * the declaration exists, and returns to POSTED - the status its own trigger qualifies on - the
     * moment that declaration is cancelled or voided.
     */
    private static final String REOPEN_YAML = RETIRING_YAML.replace("""
                  - { id: 2, name: POSTED }
            """, """
                  - { id: 2, name: POSTED }
                  - { id: 3, name: DECLARED }
            """)
                                                           .replace("""
                                                                       map:
                                                                         Fine: id
                                                                         Note: note
                                                                   """, """
                                                                       map:
                                                                         Fine: id
                                                                         Note: note
                                                                       sourceStatus: 3
                                                                       sourceStatusOnRetire: 2
                                                                   """);

    /**
     * The same reopen on a BUTTON create-from (#7647): no {@code event:}, so no at-most-once guard to
     * make stage-aware - but the completion hook still flips the fine off the status the button is
     * offered from, so the reopen is the only thing that can bring it back.
     */
    private static final String BUTTON_REOPEN_YAML = REOPEN_YAML.replace("""
                event: { onTransition: Fine, when: "Status == POSTED" }
            """, "");

    @SuppressWarnings("unchecked")
    @Test
    void rendersHeaderAssignmentsItemsAndKeys() {
        IntentModel model = IntentParser.parse(YAML);
        List<Map<String, Object>> generates = GlueIntentGenerator.buildGeneratesForTest(model);
        assertEquals(1, generates.size());
        Map<String, Object> g = generates.get(0);

        assertEquals("OrderFromQuote", g.get("className"));
        assertEquals("Quote", g.get("fromEntity"));
        assertEquals("Order", g.get("toEntity"));
        assertEquals(false, g.get("crossModel"));
        assertEquals(true, g.get("hasItems"));
        // A document child's FK back to its master is, by convention, the master entity's name.
        assertEquals("Quote", g.get("srcFkProperty"));
        assertEquals("Order", g.get("toFkProperty"));

        List<Map<String, Object>> fields = (List<Map<String, Object>>) g.get("fieldAssignments");
        // map first (source copy), then defaults (now / literal).
        assertTrue(GlueRendering.rendered(fields)
                                .contains(Map.of("targetProp", "Customer", "expr", "source.Customer")));
        assertTrue(GlueRendering.rendered(fields)
                                .contains(Map.of("targetProp", "Note", "expr", "source.Note")));
        assertTrue(GlueRendering.rendered(fields)
                                .contains(Map.of("targetProp", "Date", "expr", "java.time.LocalDate.now()")));
        assertTrue(GlueRendering.rendered(fields)
                                .contains(Map.of("targetProp", "Note", "expr", "\"from quote\"")));

        List<Map<String, Object>> itemFields = (List<Map<String, Object>>) g.get("itemFieldAssignments");
        assertTrue(GlueRendering.rendered(itemFields)
                                .contains(Map.of("targetProp", "Amount", "expr", "srcItem.Amount")));

        // No completion hook declared - the template's #if renders nothing.
        assertEquals("", g.get("sourceStatusProperty"));
        assertEquals("", g.get("sourceStatusValue"));
    }

    @Test
    void completionHookResolvesTheSourceStatusRelation() {
        IntentModel model = IntentParser.parse("""
                name: sales
                entities:
                  - name: ProformaStatus
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Proforma
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                    relations:
                      - { name: Status, kind: manyToOne, to: ProformaStatus, function: EntityStatus, init: 1 }
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                generates:
                  - name: invoice-from-proforma
                    from: Proforma
                    to: Invoice
                    forEntity: Proforma
                    sourceStatus: 3
                """);
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(model)
                                                   .get(0);

        // Pre-resolved to the EntityStatus FK property + the seed id the source flips to.
        assertEquals("Status", g.get("sourceStatusProperty"));
        assertEquals("3", g.get("sourceStatusValue"));
        assertEquals("Proforma", g.get("fromPerspective"));

        // ...and the completion hook IMPLIES the from-status guard (issue #7068): a proforma already
        // standing at the status the hook writes has been invoiced, so the endpoint refuses the run.
        assertEquals(true, g.get("hasStatusGuard"));
        assertEquals("Status", g.get("guardStatusProperty"));
        assertEquals("currentStatus != 3", g.get("guardStatusExpr"));
        assertEquals("3", g.get("guardStatuses"));
    }

    @Test
    void authoredFromStatusBecomesTheAllowList() {
        IntentModel model = IntentParser.parse("""
                name: sales
                entities:
                  - name: ProformaStatus
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Proforma
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                    relations:
                      - { name: Status, kind: manyToOne, to: ProformaStatus, function: EntityStatus, init: 1 }
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                generates:
                  - name: invoice-from-proforma
                    from: Proforma
                    to: Invoice
                    forEntity: Proforma
                    fromStatus: [CONFIRMED]
                    sourceStatus: INVOICED
                seeds:
                  - name: proforma-statuses
                    entity: ProformaStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: CONFIRMED }
                      - { id: 3, name: INVOICED }
                """);
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(model)
                                                   .get(0);

        // The authored list wins over the implied deny-list, and the names are seed ids by now.
        assertEquals(true, g.get("hasStatusGuard"));
        assertEquals("currentStatus == 2", g.get("guardStatusExpr"));
        assertEquals("2", g.get("guardStatuses"));
        assertTrue(String.valueOf(g.get("guardStatusText"))
                         .contains("allowed only from status [2]"));
    }

    @Test
    void anAuthoredFromStatusResolvesTheStatusPropertyWithNoCompletionHook() {
        // The guard-only path: no `sourceStatus:`, so nothing pre-resolved the source's status FK and
        // GeneratesGuardSupport has to find it itself. It reads THE status the same way every other
        // reader does - LifecycleStages.statusRelation, the first (and, per the parser, only)
        // `function: EntityStatus` relation - so the button's guard and the controller's 409 are read
        // off one column (issue #7150).
        IntentModel model = IntentParser.parse("""
                name: sales
                entities:
                  - name: ProformaStatus
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Proforma
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                    relations:
                      - { name: Stage, kind: manyToOne, to: ProformaStatus, function: EntityStatus, init: 1 }
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                generates:
                  - name: invoice-from-proforma
                    from: Proforma
                    to: Invoice
                    forEntity: Proforma
                    fromStatus: [2]
                """);
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(model)
                                                   .get(0);

        assertEquals("", g.get("sourceStatusProperty"));
        assertEquals(true, g.get("hasStatusGuard"));
        assertEquals("Stage", g.get("guardStatusProperty"));
        assertEquals("currentStatus == 2", g.get("guardStatusExpr"));
    }

    @Test
    void aCreateFromWithNoStatusAtAllKeepsNoGuard() {
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(YAML))
                                                   .get(0);

        assertEquals(false, g.get("hasStatusGuard"));
        assertEquals("", g.get("guardStatusExpr"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void resolvesCrossModelTargetGenFolderAndFlag() {
        String yaml = """
                name: timesheets
                uses:
                  - { model: sales }
                entities:
                  - name: ProjectTimesheet
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: note, type: string }
                generates:
                  - name: invoice-from-timesheet
                    from: ProjectTimesheet
                    to: SalesInvoice
                    uses: sales
                    map:
                      Note: note
                """;
        IntentModel model = IntentParser.parse(yaml);
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(model)
                                                   .get(0);
        assertEquals(true, g.get("crossModel"));
        assertEquals("sales", g.get("toModel"));
        // With no repository, the cross-model perspective falls back to the entity name (convention).
        assertEquals("SalesInvoice", g.get("toPerspective"));
        assertEquals(false, ((Boolean) g.get("hasItems")).booleanValue());

        List<Map<String, Object>> fields = (List<Map<String, Object>>) g.get("fieldAssignments");
        assertTrue(GlueRendering.rendered(fields)
                                .contains(Map.of("targetProp", "Note", "expr", "source.Note")));
    }

    /**
     * A cross-model SOURCE ({@code fromUses:}) is what lets a create-from be authored on the module
     * owning the TARGET, so only that module references the other and the pair stays independently
     * compilable (and jar-packageable). The glue must therefore point the SOURCE half at the owner's
     * gen folder / project while the generated controller itself stays in this project.
     */
    @SuppressWarnings("unchecked")
    @Test
    void resolvesCrossModelSourceGenFolderAndOwningProject() {
        IntentModel model = IntentParser.parse("""
                name: delivery-notes
                uses:
                  - { model: inventory }
                entities:
                  - name: DeliveryNote
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, documentTitle: true }
                    relations:
                      - { name: GoodsIssue, kind: manyToOne, to: GoodsIssue, model: inventory }
                generates:
                  - name: delivery-note-from-goods-issue
                    from: GoodsIssue
                    fromUses: inventory
                    to: DeliveryNote
                    forEntity: GoodsIssue
                    map:
                      GoodsIssue: id
                """);
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(model)
                                                   .get(0);

        assertEquals(true, g.get("crossModelSource"));
        assertEquals("inventory", g.get("fromModel"));
        // The project owning the source's views and its "-transitioned" topic (alias, no project:).
        assertEquals("inventory", g.get("fromProject"));
        assertEquals("GoodsIssue", g.get("fromEntity"));
        // With no repository the owner perspective falls back to the entity name (convention).
        assertEquals("GoodsIssue", g.get("fromPerspective"));
        // The TARGET is local here - the exact mirror of the usual cross-model-target case.
        assertEquals(false, g.get("crossModel"));
        assertEquals("DeliveryNote", g.get("toEntity"));
        assertEquals("", g.get("toModel"));

        List<Map<String, Object>> fields = (List<Map<String, Object>>) g.get("fieldAssignments");
        assertTrue(GlueRendering.rendered(fields)
                                .contains(Map.of("targetProp", "GoodsIssue", "expr", "source.Id")));
    }

    /** A purely local generate keeps the cross-model-source markers empty (backward compatibility). */
    @Test
    void localSourceLeavesTheCrossModelSourceMarkersEmpty() {
        IntentModel model = IntentParser.parse(YAML);
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(model)
                                                   .get(0);
        assertFalse(((Boolean) g.get("crossModelSource")).booleanValue());
        assertEquals("", g.get("fromModel"));
        assertEquals("", g.get("fromProject"));
    }

    /**
     * Issue #7392: {@code now} renders in the TARGET field's own shape for every temporal kind, not
     * only the two that happen to be Strings. A {@code timestamp} property is a
     * {@code java.time.Instant} on the generated entity, so the untyped {@code LocalDate.now()} the
     * fall-through emitted did not compile - and the client-Java batch compiles as one unit, so the
     * whole module failed to publish. The items child is the sibling site of the same rule.
     */
    @Test
    void nowOnATimestampFieldRendersAnInstant() {
        String yaml = """
                name: sales
                entities:
                  - name: Quote
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: QuoteItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Quote, kind: manyToOne, to: Quote, composition: true, required: true }
                  - name: Approval
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: approvedAt, type: timestamp }
                      - { name: approvedOn, type: date }
                  - name: ApprovalLine
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: seenAt, type: timestamp }
                    relations:
                      - { name: Approval, kind: manyToOne, to: Approval, composition: true, required: true }
                generates:
                  - name: approval-from-quote
                    from: Quote
                    to: Approval
                    defaults:
                      ApprovedAt: now
                      ApprovedOn: now
                    items:
                      from: QuoteItem
                      to: ApprovalLine
                      defaults:
                        SeenAt: now
                """;
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(yaml))
                                                   .get(0);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fields = (List<Map<String, Object>>) g.get("fieldAssignments");
        assertTrue(GlueRendering.rendered(fields)
                                .contains(Map.of("targetProp", "ApprovedAt", "expr", "java.time.Instant.now()")),
                "a timestamp field's now must be the Instant of the moment: " + fields);
        assertTrue(GlueRendering.rendered(fields)
                                .contains(Map.of("targetProp", "ApprovedOn", "expr", "java.time.LocalDate.now()")),
                "a date field keeps today's LocalDate: " + fields);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> itemFields = (List<Map<String, Object>>) g.get("itemFieldAssignments");
        assertTrue(GlueRendering.rendered(itemFields)
                                .contains(Map.of("targetProp", "SeenAt", "expr", "java.time.Instant.now()")),
                "an items child's timestamp cell follows the same rule: " + itemFields);
    }

    @Test
    void integerDecimalAndBooleanLiteralsRenderTyped() {
        String yaml = """
                name: sales
                entities:
                  - name: Quote
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Order
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: rate, type: decimal }
                      - { name: qty, type: integer }
                      - { name: active, type: boolean }
                generates:
                  - name: order-from-quote
                    from: Quote
                    to: Order
                    defaults:
                      Qty: "3"
                      Rate: "1.5"
                      Active: "true"
                """;
        IntentModel model = IntentParser.parse(yaml);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fields = (List<Map<String, Object>>) GlueIntentGenerator.buildGeneratesForTest(model)
                                                                                          .get(0)
                                                                                          .get("fieldAssignments");
        assertTrue(GlueRendering.rendered(fields)
                                .contains(Map.of("targetProp", "Qty", "expr", "3")));
        assertTrue(GlueRendering.rendered(fields)
                                .contains(Map.of("targetProp", "Rate", "expr", "new java.math.BigDecimal(\"1.5\")")));
        assertTrue(GlueRendering.rendered(fields)
                                .contains(Map.of("targetProp", "Active", "expr", "true")));
        assertFalse(fields.isEmpty());
    }

    /**
     * The source item may be a SEPARATE primary entity that references the source document by FK (an
     * aggregate document whose per-line detail is its own entity), not a composition child. Its package
     * must resolve from its OWN perspective (not the source document's), and a numeric item default
     * must render as {@code BigDecimal} for the decimal line column.
     */
    @SuppressWarnings("unchecked")
    @Test
    void nonCompositionSourceItemResolvesItsOwnPackageAndDecimalDefaults() {
        IntentModel model = IntentParser.parse("""
                name: work
                uses:
                  - { model: sales-invoices }
                entities:
                  - name: Sheet
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, documentTitle: true }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer, model: sales-invoices }
                  - name: Line
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                      - { name: amount, type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Sheet, kind: manyToOne, to: Sheet, required: true }
                generates:
                  - name: invoice-from-sheet
                    from: Sheet
                    to: SalesInvoice
                    uses: sales-invoices
                    forEntity: Sheet
                    map:
                      Customer: Customer
                    items:
                      from: Line
                      to: SalesInvoiceItem
                      map:
                        name: number
                        price: amount
                      defaults:
                        quantity: 1
                """);
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(model)
                                                   .get(0);
        assertEquals(true, g.get("hasItems"));
        assertEquals("Line", g.get("fromItemEntity"));
        // The source document's perspective is `Sheet`; the item's OWN perspective is `Line` - the
        // template must qualify srcItem with the latter (sanitized to the `line` package), or it
        // references a non-existent class. (For a composition-child item these two coincide.)
        assertEquals("Sheet", g.get("fromPerspective"));
        assertEquals("Line", g.get("fromItemPerspective"));
        // The FK the item loop queries by is the source document entity name.
        assertEquals("Sheet", g.get("srcFkProperty"));

        List<Map<String, Object>> itemFields = (List<Map<String, Object>>) g.get("itemFieldAssignments");
        assertTrue(GlueRendering.rendered(itemFields)
                                .contains(Map.of("targetProp", "Name", "expr", "srcItem.Number")));
        assertTrue(GlueRendering.rendered(itemFields)
                                .contains(Map.of("targetProp", "Price", "expr", "srcItem.Amount")));
        // The decimal `quantity` default renders as BigDecimal (a bare `1` would not compile).
        assertTrue(GlueRendering.rendered(itemFields)
                                .contains(Map.of("targetProp", "Quantity", "expr", "new java.math.BigDecimal(\"1\")")));
    }

    /**
     * An item default naming a TO-ONE RELATION of the item target (a required classifier the map has no
     * source for - a line's TaxRate) is a foreign-key ID: it must stay a bare integer literal. The
     * decimal-column BigDecimal wrap would not compile against the generated Integer FK field - the
     * exact miss that made invoice-from-timesheet emit header-only invoices (every line insert violated
     * the NOT NULL tax-rate column, uncoverable by the map).
     */
    @SuppressWarnings("unchecked")
    @Test
    void relationItemDefaultStaysAnIntegerForeignKey() {
        IntentModel model = IntentParser.parse("""
                name: work
                entities:
                  - name: Sheet
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, documentTitle: true }
                  - name: Line
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                      - { name: amount, type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Sheet, kind: manyToOne, to: Sheet, required: true }
                  - name: TaxRate
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Invoice
                    function: Document
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, documentTitle: true }
                  - name: InvoiceItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                      - { name: quantity, type: decimal, precision: 18, scale: 3 }
                      - { name: price, type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                      - { name: TaxRate, kind: manyToOne, to: TaxRate, required: true }
                generates:
                  - name: invoice-from-sheet
                    from: Sheet
                    to: Invoice
                    forEntity: Sheet
                    items:
                      from: Line
                      to: InvoiceItem
                      map:
                        name: number
                        price: amount
                      defaults:
                        quantity: 1
                        TaxRate: 1
                """);
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(model)
                                                   .get(0);
        assertEquals(true, g.get("hasItems"));

        List<Map<String, Object>> itemFields = (List<Map<String, Object>>) g.get("itemFieldAssignments");
        // The decimal default keeps the BigDecimal wrap...
        assertTrue(GlueRendering.rendered(itemFields)
                                .contains(Map.of("targetProp", "Quantity", "expr", "new java.math.BigDecimal(\"1\")")));
        // ...but the relation default is the FK id, assigned as the bare integer.
        assertTrue(GlueRendering.rendered(itemFields)
                                .contains(Map.of("targetProp", "TaxRate", "expr", "1")));
    }

    /**
     * The computed line-items form (issue #6555): a list-valued {@code items:} builds a fixed set of
     * synthetic target lines whose cells are expressions over the SOURCE master - a numeric cell runs
     * through {@code Calc} rounded to the target field's scale (a bare literal is a trivial
     * expression), a {@code {field}} string cell interpolates the source, a to-one relation copies the
     * source FK, and a {@code when} cell becomes a null-safe {@code Calc} row guard. The target items
     * child is resolved automatically (never named). No source item repository is iterated - the mirror
     * keys stay empty.
     */
    @SuppressWarnings("unchecked")
    @Test
    void computedItemLinesRenderExpressionsOverTheSource() {
        IntentModel model = IntentParser.parse("""
                name: sales
                entities:
                  - name: Timesheet
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, documentTitle: true }
                      - { name: period, type: month }
                      - { name: billableAmount, type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                      - { name: Product, kind: manyToOne, to: Product }
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, documentTitle: true }
                      - { name: date, type: date }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                  - name: InvoiceItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                      - { name: quantity, type: decimal, precision: 18, scale: 3 }
                      - { name: price, type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                      - { name: Product, kind: manyToOne, to: Product }
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Product
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                generates:
                  - name: invoice-from-timesheet
                    from: Timesheet
                    to: Invoice
                    forEntity: Timesheet
                    map:
                      Customer: Customer
                    defaults:
                      Date: now
                    items:
                      - name: "Services for {period}"
                        quantity: 1
                        price: BillableAmount
                        Product: Product
                        when: "BillableAmount != 0"
                """);
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(model)
                                                   .get(0);

        assertEquals(false, g.get("hasItems"));
        assertEquals(true, g.get("hasItemLines"));
        // The target items child + its master FK are resolved automatically - the intent never names them.
        assertEquals("InvoiceItem", g.get("toItemEntity"));
        assertEquals("Invoice", g.get("toFkProperty"));
        // The mirror-form keys stay empty (no source item repository is iterated).
        assertEquals("", g.get("fromItemEntity"));
        assertTrue(((List<?>) g.get("itemFieldAssignments")).isEmpty());

        List<Map<String, Object>> lines = (List<Map<String, Object>>) g.get("itemLines");
        assertEquals(1, lines.size());
        Map<String, Object> row = lines.get(0);
        // The `when` cell becomes a null-safe Calc row guard (the postings guard convention).
        assertEquals("Calc.eval(\"BillableAmount\", source, 6).compareTo(new java.math.BigDecimal(\"0\")) != 0", GlueRendering.guard(row));

        List<Map<String, Object>> assigns = (List<Map<String, Object>>) row.get("assigns");
        // String cell: a text over the source master is a catalog message, keyed by its line (#9697).
        assertTrue(GlueRendering.rendered(assigns)
                                .stream()
                                .anyMatch(a -> "Name".equals(a.get("targetProp")) && String.valueOf(a.get("expr"))
                                                                                           .endsWith(
                                                                                                   ".generates.invoice-from-timesheet.lines.1.name\", \"Services for {period}\", \"period\", source.Period)")),
                "the line's text: " + GlueRendering.rendered(assigns));
        // Numeric cells run through Calc rounded to the TARGET field's scale (quantity 3, price 2).
        assertTrue(GlueRendering.rendered(assigns)
                                .contains(Map.of("targetProp", "Quantity", "expr", "Calc.eval(\"1\", source, 3)")));
        assertTrue(GlueRendering.rendered(assigns)
                                .contains(Map.of("targetProp", "Price", "expr", "Calc.eval(\"BillableAmount\", source, 2)")));
        // A to-one relation cell copies the raw source foreign key (issue #6533 parity), not a Calc value.
        assertTrue(GlueRendering.rendered(assigns)
                                .contains(Map.of("targetProp", "Product", "expr", "source.Product")));
    }

    /**
     * A string cell that is neither a {@code {}} template nor a source property is a plain literal (a
     * caption is not mistaken for a field), and a {@code double} target narrows the {@code Calc}
     * result.
     */
    /**
     * The event trigger (issue #6711): an {@code onTransition} create-from binds the source's
     * {@code -transitioned} topic through the {@code isCreate: false} marker, guards on the status the
     * seeded NAME resolved to, and derives its at-most-once back-reference from the {@code map} entry
     * that copies the source key. With no {@code button:} declared it is event-only, so no endpoint and
     * no button are emitted - and it lands in the event-driven subset the listener template renders.
     */
    @Test
    void eventDrivenGenerateCarriesTheTriggerGuardAndBackReference() {
        IntentModel model = IntentParser.parse(EVENT_YAML);
        List<Map<String, Object>> generates = GlueIntentGenerator.buildGeneratesForTest(model);
        Map<String, Object> g = generates.get(0);

        assertEquals(true, g.get("hasEvent"));
        assertEquals(false, g.get("isCreate"));
        assertEquals(true, g.get("eventOnly"));
        // The guard is the SOURCE's status FK against the id its seeded name resolved to.
        assertEquals("Status", g.get("guardProperty"));
        assertEquals("2", g.get("guardValue"));
        // Derived from `map: { Fine: id }` - never declared twice.
        assertEquals("Fine", g.get("backRefProperty"));
        assertEquals("Id", g.get("fromPk"));
    }

    /**
     * {@code onCreate} binds the source's bare create topic (the platform publishes creates unsuffixed)
     * and needs no status guard; an explicit {@code button: true} keeps the click as well, and the
     * button then shares the event's at-most-once guard.
     */
    @Test
    void onCreateEventNeedsNoGuardAndAnExplicitButtonIsKept() {
        IntentModel model = IntentParser.parse(EVENT_YAML.replace("event: { onTransition: Fine, when: \"Status == POSTED\" }",
                "event: { onCreate: Fine }\n    button: true"));
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(model)
                                                   .get(0);

        assertEquals(true, g.get("hasEvent"));
        assertEquals(true, g.get("isCreate"));
        assertEquals(false, g.get("eventOnly"));
        assertEquals("", g.get("guardProperty"));
        assertEquals("", g.get("guardValue"));
        assertEquals("Fine", g.get("backRefProperty"));
    }

    /**
     * A create-from with no event keeps every event marker empty - the template then renders exactly
     * what it rendered before the trigger existed, including no at-most-once guard (minting several
     * targets from one source by clicking twice is a legitimate manual act).
     */
    /**
     * #8510: the listener judges its moment on the event's payload, so it needs to know which statuses
     * WITHDRAW a source that moved on before it ran - the source nomenclature's cancelled and void
     * stages. A rule fired by a withdrawal itself, and a nomenclature with no stages, keep no veto.
     */
    @Test
    void anEventDrivenCreateFromCarriesTheStatusesThatWithdrawItsSource() {
        String rows = "      - { id: 1, name: DRAFT }\n      - { id: 2, name: POSTED }\n";
        assertTrue(EVENT_YAML.endsWith(rows));
        String staged =
                EVENT_YAML.replace(rows, "      - { id: 1, name: DRAFT, stage: draft }\n      - { id: 2, name: POSTED, stage: live }\n"
                        + "      - { id: 3, name: CANCELLED, stage: cancelled }\n      - { id: 4, name: VOIDED, stage: void }\n");
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(staged))
                                                   .get(0);
        assertEquals("Status", g.get("withdrawnStatusProperty"));
        assertEquals("3,4", g.get("withdrawnStatusValues"));

        Map<String, Object> onCancel =
                GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(staged.replace("Status == POSTED", "Status == CANCELLED")))
                                   .get(0);
        assertEquals("", onCancel.get("withdrawnStatusProperty"), "a rule fired by the withdrawal itself must not veto it");
        assertEquals("", onCancel.get("withdrawnStatusValues"));

        Map<String, Object> unstaged = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(EVENT_YAML))
                                                          .get(0);
        assertEquals("", unstaged.get("withdrawnStatusValues"));

        assertFalse(GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(YAML))
                                       .get(0)
                                       .containsKey("withdrawnStatusValues"),
                "a create-from with no event has no listener to veto anything");
    }

    @Test
    void aCreateFromWithoutAnEventCarriesNoTriggerAndNoGuard() {
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(YAML))
                                                   .get(0);
        assertEquals(false, g.get("hasEvent"));
        assertEquals(false, g.get("eventOnly"));
        assertEquals("", g.get("backRefProperty"));
        assertEquals("", g.get("guardProperty"));
        // There being no guard at all, there is nothing for a retired target to release.
        assertEquals(false, g.get("hasRetiredStatus"));
    }

    /**
     * A CROSS-MODEL source's key field is only known once the owner model resolves, so the missing
     * back-reference is caught here rather than by the parser - loudly, because without it the
     * create-from cannot recognize its own output and every event redelivery would mint another
     * document.
     */
    @Test
    void anEventDrivenGenerateWithoutABackReferenceFailsLoudly() {
        IntentModel model = IntentParser.parse("""
                name: declarations
                uses:
                  - { model: fines }
                entities:
                  - name: Declaration
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: note, type: string }
                    relations:
                      - { name: Fine, kind: manyToOne, to: Fine, model: fines }
                generates:
                  - name: declaration-from-fine
                    from: Fine
                    fromUses: fines
                    to: Declaration
                    forEntity: Fine
                    event: { onTransition: Fine, when: "Status == 2" }
                    map:
                      Note: note
                """);
        IntentValidationException failure =
                assertThrows(IntentValidationException.class, () -> GlueIntentGenerator.buildGeneratesForTest(model));
        assertTrue(failure.getMessage()
                          .contains("back-reference"),
                "the failure must name the missing back-reference: " + failure.getMessage());
    }

    @SuppressWarnings("unchecked")
    @Test
    void computedItemLineStringLiteralAndDoubleNarrowing() {
        IntentModel model = IntentParser.parse("""
                name: sales
                entities:
                  - name: Timesheet
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: hours, type: decimal, precision: 18, scale: 2 }
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: InvoiceItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                      - { name: factor, type: double }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                generates:
                  - name: invoice-from-timesheet
                    from: Timesheet
                    to: Invoice
                    items:
                      - name: "Consulting services"
                        factor: "Hours * 2"
                """);
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(model)
                                                   .get(0);
        List<Map<String, Object>> assigns = (List<Map<String, Object>>) ((List<Map<String, Object>>) g.get("itemLines")).get(0)
                                                                                                                        .get("assigns");
        assertTrue(GlueRendering.rendered(assigns)
                                .contains(Map.of("targetProp", "Name", "expr", "\"Consulting services\"")));
        assertTrue(GlueRendering.rendered(assigns)
                                .contains(Map.of("targetProp", "Factor", "expr", "Calc.eval(\"Hours * 2\", source, 2).doubleValue()")));
    }

    /**
     * The {@code prompt:} inputs (issue #6685) render per prompted TARGET property: its PascalCase
     * name, the required flag, and a typed conversion expression over the posted {@code Object raw} - a
     * to-one relation converts to its integer FK, a decimal field to BigDecimal.
     */
    @SuppressWarnings("unchecked")
    @Test
    void promptFieldsRenderTypedConversions() {
        IntentModel model = IntentParser.parse("""
                name: sales
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: CustomerPayment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                  - name: SalesInvoiceCustomerPayment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal, required: true }
                      - { name: note, type: string }
                    relations:
                      - { name: SalesInvoice, kind: manyToOne, to: SalesInvoice, composition: true, required: true }
                      - { name: CustomerPayment, kind: manyToOne, to: CustomerPayment, required: true }
                generates:
                  - name: allocate-payment
                    from: SalesInvoice
                    to: SalesInvoiceCustomerPayment
                    map:
                      SalesInvoice: id
                    prompt:
                      - { field: CustomerPayment, required: true }
                      - { field: amount, required: true }
                      - { field: note }
                """);
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(model)
                                                   .get(0);
        assertEquals(true, g.get("hasPrompt"));
        List<Map<String, Object>> prompt = (List<Map<String, Object>>) g.get("promptFields");
        assertEquals(3, prompt.size());
        // Each input carries the label and catalog key a missing required value is refused with (#8646).
        String labels = "sales:sales-model.t.SALES_INVOICE_CUSTOMER_PAYMENT_";
        assertTrue(GlueRendering.rendered(prompt)
                                .contains(Map.of("prop", "CustomerPayment", "required", true, "defaultProp", "", "label",
                                        "Customer Payment", "labelKey", labels + "CUSTOMER_PAYMENT", "expr",
                                        "Integer.valueOf(new java.math.BigDecimal(String.valueOf(raw)).intValueExact())")));
        assertTrue(GlueRendering.rendered(prompt)
                                .contains(Map.of("prop", "Amount", "required", true, "defaultProp", "", "label", "Amount", "labelKey",
                                        labels + "AMOUNT", "expr", "new java.math.BigDecimal(String.valueOf(raw))")));
        assertTrue(GlueRendering.rendered(prompt)
                                .contains(Map.of("prop", "Note", "required", false, "defaultProp", "", "label", "Note", "labelKey",
                                        labels + "NOTE", "expr", "String.valueOf(raw)")));
    }

    /**
     * Record a payment FROM the invoice it pays (issue #7748): the prompt's amount defaults to the
     * invoice's balance, and the link row - the invoice's own allocation child - is carried with the
     * foreign keys it sets and the created-target values it copies.
     */
    @SuppressWarnings("unchecked")
    @Test
    void aLinkAndAPromptDefaultAreCarriedOnTheEntry() {
        IntentModel model = IntentParser.parse("""
                name: sales
                entities:
                  - name: CustomerPayment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal, required: true }
                      - { name: reference, type: string }
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: balance, type: decimal }
                  - name: SalesInvoicePayment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: allocated, type: decimal, required: true }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: SalesInvoice, composition: true, required: true }
                      - { name: Payment, kind: manyToOne, to: CustomerPayment, required: true }
                generates:
                  - name: record-payment
                    from: SalesInvoice
                    to: CustomerPayment
                    prompt:
                      - { field: amount, required: true, default: balance }
                      - { field: reference }
                    link:
                      entity: SalesInvoicePayment
                      map: { allocated: amount }
                """);
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(model)
                                                   .get(0);
        List<Map<String, Object>> prompt = (List<Map<String, Object>>) g.get("promptFields");
        assertEquals("Balance", prompt.get(0)
                                      .get("defaultProp"));
        assertEquals("", prompt.get(1)
                               .get("defaultProp"));
        assertEquals(true, g.get("hasLink"));
        assertEquals("SalesInvoicePayment", g.get("linkEntity"));
        // A composition child lives under its master's perspective.
        assertEquals("SalesInvoice", g.get("linkPerspective"));
        assertEquals("Invoice", g.get("linkParentFk"));
        assertEquals("Payment", g.get("linkTargetFk"));
        assertEquals(List.of(Map.of("linkProp", "Allocated", "targetProp", "Amount")), g.get("linkAssignments"));
    }

    /** No link declared - the flag is off and the template renders the create-from it always did. */
    @Test
    void noLinkLeavesTheFlagOff() {
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(YAML))
                                                   .get(0);
        assertEquals(false, g.get("hasLink"));
    }

    /** An action without a prompt keeps the flag off so the template renders nothing new. */
    @Test
    void noPromptLeavesTheFlagOff() {
        IntentModel model = IntentParser.parse(YAML);
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(model)
                                                   .get(0);
        assertEquals(false, g.get("hasPrompt"));
        assertTrue(((List<?>) g.get("promptFields")).isEmpty());
    }

    /**
     * A step-bound create-from (issue #6800) binds the step-scoped topic the generated emitter
     * publishes the trigger entity on, and carries the append cardinality that drops the
     * existing-target lookup. The payload shape is unchanged - the emitter publishes the same entity
     * JSON a lifecycle event does.
     */
    @Test
    void aStepBoundAppendingGenerateCarriesTheStepTopicAndDropsTheLookup() {
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(STEP_APPEND_YAML))
                                                   .get(0);

        assertEquals(true, g.get("hasEvent"));
        assertEquals(true, g.get("isStep"));
        assertEquals(false, g.get("isCreate"));
        assertEquals("ClaimApproval", g.get("stepProcess"));
        assertEquals("activate", g.get("stepName"));
        assertEquals("-step-ClaimApproval-activate-completed", g.get("topicSuffix"));
        // The cardinality: the create-from renders without its existing-target lookup.
        assertEquals(true, g.get("appendMode"));
        // The back-reference is still derived and emitted - the appended row's provenance.
        assertEquals("Claim", g.get("backRefProperty"));
        // The step IS the moment, so no per-record guard is required.
        assertEquals("", g.get("guardProperty"));
    }

    /**
     * The step moment gets its emitter even when a create-from is its ONLY consumer - otherwise the
     * listener would bind a topic nothing ever publishes to.
     */
    @Test
    void aGeneratesOnlyStepMomentStillGetsItsEmitter() {
        List<Map<String, Object>> stepEvents = GlueIntentGenerator.buildStepEventsForTest(IntentParser.parse(STEP_APPEND_YAML));

        assertEquals(1, stepEvents.size());
        Map<String, Object> emitter = stepEvents.get(0);
        assertEquals("ClaimApprovalActivateCompleted", emitter.get("className"));
        assertEquals("Claim", emitter.get("entity"), "a step event is about the process's trigger entity");
        assertEquals("-step-ClaimApproval-activate-completed", emitter.get("topicSuffix"));
    }

    /**
     * The default cardinality and both lifecycle axes are unchanged: the same topics the create-from
     * bound before {@code mode:}/the step axis existed, and the at-most-once lookup still rendered.
     */
    @Test
    void theLifecycleAxesAndTheDefaultCardinalityAreUnchanged() {
        Map<String, Object> transitioned = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(EVENT_YAML))
                                                              .get(0);
        assertEquals("-transitioned", transitioned.get("topicSuffix"));
        assertEquals(false, transitioned.get("isStep"));
        assertEquals(false, transitioned.get("appendMode"));

        Map<String, Object> created = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(
                EVENT_YAML.replace("event: { onTransition: Fine, when: \"Status == POSTED\" }", "event: { onCreate: Fine }")))
                                                         .get(0);
        assertEquals("", created.get("topicSuffix"), "the platform publishes creates unsuffixed");
        assertEquals(false, created.get("appendMode"));

        Map<String, Object> clickOnly = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(YAML))
                                                           .get(0);
        assertEquals("", clickOnly.get("topicSuffix"));
        assertEquals(false, clickOnly.get("isStep"));
        assertEquals(false, clickOnly.get("appendMode"));
    }

    /**
     * The lifecycle a create-from's target carries, classified where its nomenclature is seeded, IS the
     * state half of the at-most-once guard (issue #6814): the ids classified {@code cancelled} and
     * {@code void} are the ones the guard steps over, so a voided document stops blocking the
     * replacement its source is entitled to. Nothing new is declared on the create-from - a second way
     * to say "this row no longer counts" could only drift from the first.
     */
    @Test
    void aStageClassifiedTargetLifecycleRetiresTheGuardedDocument() {
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(RETIRING_YAML))
                                                   .get(0);

        assertEquals(true, g.get("hasRetiredStatus"));
        assertEquals("State", g.get("retiredStatusProperty"));
        // Both retiring stages, in seed order - and NOT the draft/live ones, which still block.
        assertEquals("candidate.State == 3 || candidate.State == 4", g.get("retiredStatusCondition"));
    }

    /**
     * A target whose lifecycle nobody classified keeps the guard it always had - existence-only - and
     * is told so: that is the silent combination, where a voided document goes on blocking its
     * replacement and the generated code gives no sign of it.
     */
    @Test
    void anUnclassifiedTargetLifecycleWarnsAndKeepsTheExistenceOnlyGuard() {
        IntentGenerationContext context =
                new IntentGenerationContext(null, "/users/admin/workspace/fines", "fines", "workspace", "fines", null);
        Map<String, Object> g =
                GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(RETIRING_YAML.replaceAll(",\\s+stage: \\w+", "")), context)
                                   .get(0);

        assertEquals(false, g.get("hasRetiredStatus"));
        assertEquals("", g.get("retiredStatusCondition"));
        assertEquals(1, context.getIssues()
                               .size());
        String warning = context.getIssues()
                                .get(0);
        assertTrue(warning.contains("declaration-from-fine") && warning.contains("DeclarationState") && warning.contains("stage:"),
                "the warning must name the create-from, the nomenclature to classify and the key to classify it with: " + warning);
    }

    /**
     * A target with no lifecycle at all has no state to read, so the guard stays existence-only and
     * there is nothing to warn about - a document nothing can retire is blocked by its own existence
     * for good reason.
     */
    @Test
    void aTargetWithoutALifecycleNeitherRetiresNorWarns() {
        IntentGenerationContext context =
                new IntentGenerationContext(null, "/users/admin/workspace/fines", "fines", "workspace", "fines", null);
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(EVENT_YAML), context)
                                                   .get(0);

        assertEquals(true, g.get("hasEvent"));
        assertEquals(false, g.get("hasRetiredStatus"));
        assertEquals("", g.get("retiredStatusProperty"));
        assertTrue(context.getIssues()
                          .isEmpty(),
                "a target with no lifecycle must not be warned about: " + context.getIssues());
    }

    /**
     * An appending create-from (issue #6800) carries no existing-target lookup at all, so nothing can
     * block and nothing has to be released - and the unclassified-nomenclature warning would be noise
     * about a guard that does not exist.
     */
    @Test
    void anAppendingGenerateNeitherRetiresNorWarns() {
        IntentGenerationContext context =
                new IntentGenerationContext(null, "/users/admin/workspace/fines", "fines", "workspace", "fines", null);
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(
                IntentParser.parse(RETIRING_YAML.replace("event: { onTransition: Fine, when: \"Status == POSTED\" }",
                        "event: { onTransition: Fine, when: \"Status == POSTED\", mode: append }")),
                context)
                                                   .get(0);

        assertEquals(true, g.get("appendMode"));
        assertEquals(false, g.get("hasRetiredStatus"));
        assertTrue(context.getIssues()
                          .isEmpty(),
                "an appending create-from must not be warned about: " + context.getIssues());
    }

    /**
     * The SAME classification read from the other end (issue #6868): the guard asks whether the
     * document that exists is retired, the declared reopen asks whether the transition it just saw is
     * what retired it - so the two can never disagree about what "retired" means, and the reopen adds
     * no vocabulary of its own to say it. What it does add is the status the SOURCE returns to, which
     * is what lets the ordinary trigger re-fire and mint the replacement.
     */
    @Test
    void aDeclaredReopenEmitsTheInverseOfTheCompletionHook() {
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(REOPEN_YAML))
                                                   .get(0);

        // The completion hook forward...
        assertEquals("Status", g.get("sourceStatusProperty"));
        assertEquals("3", g.get("sourceStatusValue"));
        // ...and its inverse, fired by the target's retirement.
        assertEquals(true, g.get("hasReopen"));
        assertEquals("2", g.get("reopenStatusValue"));
        // The retiring test rendered against the reopen listener's own local - the same ids, in seed
        // order, as the guard's `candidate` form.
        assertEquals("target.State == 3 || target.State == 4", g.get("reopenRetiredCondition"));
        assertEquals("candidate.State == 3 || candidate.State == 4", g.get("retiredStatusCondition"));
    }

    /**
     * The key is opt-in: the same model without it keeps exactly the descriptor it had, so a
     * create-from written before the key existed regenerates byte-identical output and contributes no
     * listener.
     */
    /**
     * A button create-from emits the reopen but not the stage-aware step-over (#7647): the guard the
     * step-over belongs to is the event trigger's, and this shape has none. The source is stuck all the
     * same - the hook flips it off the status the button is offered from, and the implied fromStatus
     * deny refuses the second click - so the inverse is exactly what is missing.
     */
    @Test
    void aButtonCreateFromEmitsTheReopenWithoutTheStageAwareGuard() {
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(BUTTON_REOPEN_YAML))
                                                   .get(0);

        assertEquals(true, g.get("hasReopen"));
        assertEquals("2", g.get("reopenStatusValue"));
        assertEquals("target.State == 3 || target.State == 4", g.get("reopenRetiredCondition"));
        assertEquals(false, g.get("hasRetiredStatus"), "there is no at-most-once guard here to step a retired target over");
        // The reopen reaches the fine through the map's back-reference, as the event shape does - left
        // empty it rendered `target. == null` and did not compile (#7985).
        assertEquals("Fine", g.get("backRefProperty"));
    }

    @Test
    void withoutTheKeyNoReopenIsEmitted() {
        Map<String, Object> g = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(RETIRING_YAML))
                                                   .get(0);

        assertEquals(false, g.get("hasReopen"));
        assertEquals("", g.get("reopenStatusValue"));
        assertEquals("", g.get("reopenRetiredCondition"));
    }
}
