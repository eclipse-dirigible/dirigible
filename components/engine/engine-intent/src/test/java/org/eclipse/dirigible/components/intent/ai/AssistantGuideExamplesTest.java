/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.dirigible.components.intent.generator.ProcessFieldLoadSupport;
import org.eclipse.dirigible.components.intent.generator.ToolSupport;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * What the assistant guide tells an assistant to write is what the parser reads (#9867): the
 * examples are taken out of the guide itself and parsed over the entities they name, and the rules
 * it states beside them are asked of the parser.
 */
class AssistantGuideExamplesTest {

    /** With the line ends of a Unix checkout, also where git writes others. */
    private static final String GUIDE = AssistantGuide.load("/intent-assistant-guide.md")
                                                      .replace("\r\n", "\n");

    private static final String PURCHASE_REQUEST = """
            name: purchasing
            entities:
              - name: RequestStatus
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: PurchaseRequest
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal }
                relations:
                  - { name: Status, kind: manyToOne, to: RequestStatus, function: EntityStatus, init: DRAFT }
                  - { name: items, kind: oneToMany, to: PurchaseRequestItem }
                checks:
                  - { kind: itemsMin, count: 1, status: SUBMITTED, message: Add a line first }
              - name: PurchaseRequestItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal }
                relations:
                  - { name: PurchaseRequest, kind: manyToOne, to: PurchaseRequest, composition: true, required: true }
                checks:
                  - { kind: forbidWhen, when: "PurchaseRequest.Status != DRAFT", message: Already submitted }
            forms:
              - { name: ApprovePurchaseRequest, forEntity: PurchaseRequest, fields: [total], actions: [approve, reject] }
            seeds:
              - name: statuses
                entity: RequestStatus
                rows:
                  - { id: 1, name: DRAFT }
                  - { id: 2, name: SUBMITTED }
                  - { id: 3, name: APPROVED }
                  - { id: 4, name: REJECTED }
            """;

    private static final String STOCK = """
            name: stock
            entities:
              - name: Product
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
              - name: Store
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
              - name: StockMovement
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: quantity, type: decimal }
                relations:
                  - { name: Product, kind: manyToOne, to: Product }
                  - { name: Store, kind: manyToOne, to: Store }
                checks:
                  - %s
              - name: ProductAvailability
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: onHand, type: decimal }
                relations:
                  - { name: Product, kind: manyToOne, to: Product }
                  - { name: Store, kind: manyToOne, to: Store }
            """;

    private static final String REVENUE = """
            name: sales
            entities:
              - name: Invoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date }
                  - { name: total, type: decimal }
              - name: CreditNote
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date }
                  - { name: total, type: decimal }
            reports:
              - name: NetRevenue
                %s
                union:
                  - { source: Invoice, date: date, amount: total }
                  - { source: CreditNote, date: date, amount: "-total" }
                dimensions: [source]
                measures: ["sum(amount)"]
                parameters:
                  - { name: fromDate, target: date, op: ge }
            tools:
              - { name: net_revenue, description: The revenue net of credit notes., report: NetRevenue }
            """;

    /** The first yaml block after a text of the guide, without the indentation it stands at. */
    private static String exampleAfter(String text) {
        int start = GUIDE.indexOf(text);
        assertTrue(start >= 0, () -> "the guide no longer says: " + text);
        Matcher block = Pattern.compile("(?s)```yaml\\n(.*?)\\n *```")
                               .matcher(GUIDE);
        assertTrue(block.find(start), () -> "no example follows: " + text);
        return block.group(1)
                    .stripIndent()
                + "\n";
    }

    private static List<String> issuesOf(String yaml) {
        return assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml)).getIssues();
    }

    @Test
    void theApprovalByTotalIsReadAndItsDecisionLoadsTheTotal() {
        IntentModel model = IntentParser.parse(PURCHASE_REQUEST + exampleAfter("**An approval that depends on the document's total.**"));

        List<ProcessFieldLoadSupport.FieldLoad> loads = ProcessFieldLoadSupport.fieldLoads(model);
        assertEquals(1, loads.size());
        assertEquals("large", loads.get(0)
                                   .beforeStep());
        assertEquals(List.of("Total"), loads.get(0)
                                            .fields());
    }

    @Test
    void theGuardAndItsKeyedTotalAreRead() {
        String guard = "{ kind: guard, aggregate: onHand, minimum: 0, message: \"Insufficient stock\" }";

        IntentModel model = IntentParser.parse(STOCK.formatted(guard) + exampleAfter("`" + guard + "`"));

        assertEquals("StockMovement", model.getAggregates()
                                           .get(0)
                                           .getOf());
    }

    @Test
    void aNotExistsCheckOverItsOwnEntityIsRefused() {
        String own = "{ kind: notExists, entity: StockMovement, match: { Product: Product }, status: 2, message: No }";

        assertTrue(issuesOf(STOCK.formatted(own)).stream()
                                                 .anyMatch(issue -> issue.contains("reads its own entity [StockMovement]")));
    }

    @Test
    void aUnionReportWithAParameterIsOfferedAsATool() {
        IntentModel model = IntentParser.parse(REVENUE.formatted("description: Year to date"));

        assertEquals(1, ToolSupport.reportTools(model.getReports()
                                                     .get(0),
                model)
                                   .size());
    }

    @Test
    void aReportTakesNoLabel() {
        assertTrue(issuesOf(REVENUE.formatted("label: Net revenue")).stream()
                                                                    .anyMatch(issue -> issue.contains("label")));
    }
}
