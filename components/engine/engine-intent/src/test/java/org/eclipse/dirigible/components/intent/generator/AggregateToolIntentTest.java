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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * An aggregate among the tools an application offers to assistants ({@code aggregate:}) - dirigible
 * #9352.
 *
 * <p>
 * An assistant asked for revenue by month had a page of records to add up, or a report somebody had
 * declared for exactly that question. An aggregate is the question left open: the intent declares
 * what the records of an entity may be grouped by and what is summed, and the call chooses.
 */
class AggregateToolIntentTest {

    private static final String MODEL = """
            name: sales
            uses:
              - { model: partners }
            entities:
              - name: InvoiceStatus
                function: Setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
              - name: Clerk
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100, tools: false }
              - name: Channel
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
              - name: Invoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: issuedOn, type: date }
                  - { name: paidAt, type: timestamp }
                  - { name: city, type: string, length: 100 }
                  - { name: urgent, type: boolean }
                  - { name: notes, type: text }
                  - { name: total, type: decimal }
                  - { name: discount, type: decimal, tools: false }
                relations:
                  - { name: customer, kind: manyToOne, to: Customer }
                  - { name: clerk, kind: manyToOne, to: Clerk }
                  - { name: partner, kind: manyToOne, to: Partner, model: partners }
                  - { name: channels, kind: subset, to: Channel }
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
              - name: Note
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: writtenOn, type: date }
            seeds:
              - name: invoice-statuses
                entity: InvoiceStatus
                rows:
                  - { id: 1, name: DRAFT, stage: draft }
                  - { id: 3, name: ISSUED, stage: live }
                  - { id: 7, name: PAID, stage: live }
                  - { id: 8, name: CANCELLED, stage: cancelled }
            """;

    private static final String TOOL = """
              - name: sales_analysis
                description: Counts invoices and sums their totals by month, customer or city.
                aggregate: Invoice
            """;

    private static IntentModel parse(String tools) {
        return IntentParser.parse(MODEL + "tools:\n" + tools);
    }

    private static void assertRefused(String tools, String... fragments) {
        List<String> issues = assertThrows(IntentValidationException.class, () -> parse(tools)).getIssues();
        for (String fragment : fragments) {
            assertTrue(issues.stream()
                             .anyMatch(issue -> issue.contains(fragment)),
                    "no issue containing [" + fragment + "] in " + issues);
        }
    }

    private static Map<String, Object> tool(IntentModel model, String entity) {
        List<Map<String, Object>> tools = ToolSupport.entityTools(IntentEntities.byName(model)
                                                                                .get(entity),
                model, relation -> null);
        assertEquals(1, tools.size());
        return tools.get(0);
    }

    @Test
    void anAggregateLandsOnItsEntityWithWhatItGroupsByAndComputes() {
        IntentModel model = parse(TOOL + """
                    dimensions: [issuedOn, paidAt, customer, city, urgent, Status]
                    measures: ["sum(total)", "avg(total)"]
                    date: issuedOn
                    minGroup: 3
                """);

        Map<String, Object> tool = tool(model, "Invoice");
        assertEquals("sales_analysis", tool.get("name"));
        assertEquals("aggregate", tool.get("kind"));
        assertEquals(
                List.of(Map.of("name", "IssuedOn", "grouping", "period"), Map.of("name", "PaidAt", "grouping", "period"),
                        Map.of("name", "Customer", "grouping", "relation"), Map.of("name", "City", "grouping", "value"),
                        Map.of("name", "Urgent", "grouping", "value"), Map.of("name", "Status", "grouping", "relation")),
                tool.get("dimensions"));
        assertEquals(List.of(Map.of("name", "SumTotal", "function", "sum", "property", "Total"),
                Map.of("name", "AvgTotal", "function", "avg", "property", "Total")), tool.get("measures"));
        assertEquals("IssuedOn", tool.get("date"));
        assertEquals(3, tool.get("minGroup"));
        // an aggregate answers no record, so it carries none of a read's or a search's lists
        assertNull(tool.get("fields"));
        assertNull(tool.get("by"));
    }

    @Test
    void theRecordsOfALifecycleAreTheLiveOnesUnlessTheScopeSaysOtherwise() {
        Map<String, Object> live = tool(parse(TOOL + "    dimensions: [city]\n"), "Invoice");
        assertEquals("Status", live.get("scopeProperty"));
        assertEquals(List.of(3, 7), live.get("scopeValues"));

        Map<String, Object> drafts = tool(parse(TOOL + "    dimensions: [city]\n    scope: draft\n"), "Invoice");
        assertEquals(List.of(1), drafts.get("scopeValues"));

        Map<String, Object> all = tool(parse(TOOL + "    dimensions: [city]\n    scope: all\n"), "Invoice");
        assertNull(all.get("scopeProperty"));
        assertNull(all.get("scopeValues"));

        // an entity without a lifecycle has no stage to keep
        Map<String, Object> notes = tool(parse("""
                  - { name: notes_by_day, description: Counts notes by day., aggregate: Note, dimensions: [writtenOn] }
                """), "Note");
        assertNull(notes.get("scopeProperty"));
        assertNull(notes.get("minGroup"));
        assertNull(notes.get("date"));
        assertEquals(List.of(), notes.get("measures"));
    }

    @Test
    void anUnclassifiedLifecycleIsToldToItsAuthor() {
        String unclassified = MODEL.replace(", stage: draft", "")
                                   .replace(", stage: live", "")
                                   .replace(", stage: cancelled", "");
        IntentModel model = IntentParser.parse(unclassified + "tools:\n" + TOOL + "    dimensions: [city]\n");

        List<String> advice = ToolSupport.unscopedAggregates(IntentEntities.byName(model)
                                                                           .get("Invoice"),
                model);
        assertEquals(1, advice.size());
        assertTrue(advice.get(0)
                         .contains("tool [sales_analysis] aggregates [Invoice]"),
                advice.get(0));
        assertTrue(advice.get(0)
                         .contains("scope: all"));

        assertFalse(ToolSupport.unscopedAggregates(IntentEntities.byName(parse(TOOL + "    dimensions: [city]\n"))
                                                                 .get("Invoice"),
                parse(TOOL + "    dimensions: [city]\n"))
                               .iterator()
                               .hasNext(),
                "a classified lifecycle needs no advice");
    }

    @Test
    void anAggregateGroupsByWhatItDeclaresAndOnlyByWhatIsAGroup() {
        assertRefused(TOOL, "tool [sales_analysis] aggregates [Invoice] by nothing");
        assertRefused(TOOL + "    dimensions: [town]\n", "dimensions [town] is not a field or a to-one relation of [Invoice]");
        assertRefused(TOOL + "    dimensions: [id]\n", "dimensions [id] is the key of [Invoice]");
        assertRefused(TOOL + "    dimensions: [total]\n", "dimensions [total] is a [decimal] field");
        assertRefused(TOOL + "    dimensions: [notes]\n", "dimensions [notes] is a [text] field");
        assertRefused(TOOL + "    dimensions: [channels]\n", "dimensions [channels] is a subset relation");
        assertRefused(TOOL + "    dimensions: [partner]\n", "dimensions [partner] is a relation to [Partner] of model [partners]");
        assertRefused(TOOL + "    dimensions: [city, city]\n", "dimensions names [city] more than once");
    }

    @Test
    void whatIsKeptOutOfToolsIsNoDimensionNoMeasureAndNoDate() {
        assertRefused(TOOL + "    dimensions: [city]\n    measures: [\"sum(discount)\"]\n",
                "measures [discount] is kept out of tools (tools: false on [Invoice])");
        // the clerk is answered by a name no tool may answer
        assertRefused(TOOL + "    dimensions: [clerk]\n",
                "dimensions [clerk] is answered by the label of [Clerk], which is kept out of tools");
    }

    @Test
    void aMeasureIsASumOrAnAverageOfANumber() {
        assertRefused(TOOL + "    dimensions: [city]\n    measures: [\"max(total)\"]\n",
                "measures [max(total)] is not a measure of an aggregate");
        assertRefused(TOOL + "    dimensions: [city]\n    measures: [\"count(*)\"]\n", "the number of records is always answered");
        assertRefused(TOOL + "    dimensions: [city]\n    measures: [total]\n", "measures [total] is not a measure of an aggregate");
        assertRefused(TOOL + "    dimensions: [city]\n    measures: [\"sum(city)\"]\n",
                "measures [sum(city)] is not over a numeric field of [Invoice]");
        assertRefused(TOOL + "    dimensions: [city]\n    measures: [\"sum(id)\"]\n",
                "measures [sum(id)] is not over a numeric field of [Invoice]");
        assertRefused(TOOL + "    dimensions: [city]\n    measures: [\"sum(total)\", \"SUM( total )\"]\n",
                "measures names [sum(total)] more than once");
    }

    @Test
    void theWindowTheGroupSizeAndTheScopeAreHeldToWhatTheyMean() {
        assertRefused(TOOL + "    dimensions: [city]\n    date: city\n", "date [city] is not a date or timestamp field of [Invoice]");
        assertRefused(TOOL + "    dimensions: [city]\n    minGroup: 0\n", "minGroup [0] is not a group size");
        assertRefused(TOOL + "    dimensions: [city]\n    scope: open\n", "scope [open] is unknown");
        assertRefused(TOOL + "    dimensions: [city]\n    scope: void\n", "scope [void] matches no seed row of [InvoiceStatus]");
        assertRefused("""
                  - { name: notes_by_day, description: Counts notes., aggregate: Note, dimensions: [writtenOn], scope: live }
                """, "scope [live] requires [Note] to declare a `function: EntityStatus` relation");
    }

    @Test
    void theKeysOfAnAggregateBelongToAnAggregate() {
        assertRefused("""
                  - { name: invoice, description: Reads one invoice., read: Invoice, dimensions: [city], minGroup: 2 }
                """, "tool [invoice] declares dimensions, but only an aggregate groups and counts records",
                "tool [invoice] declares minGroup");
        assertRefused(TOOL + "    dimensions: [city]\n    by: [city]\n    fields: [city]\n",
                "declares by, but only a search is narrowed by arguments", "declares fields");
        assertRefused(TOOL + "    dimensions: [city]\n    search: Invoice\n", "declares search, aggregate",
                "a tool offers exactly one of read, search, aggregate, report, endpoint, create, update or action");
        assertRefused("""
                  - { name: totals, description: Counts., aggregate: Ledger, dimensions: [city] }
                """, "tool [totals] references unknown entity [Ledger]");
    }
}
