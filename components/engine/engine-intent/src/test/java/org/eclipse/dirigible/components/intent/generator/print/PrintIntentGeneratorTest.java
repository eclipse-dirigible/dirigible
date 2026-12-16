/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.print;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.generator.IntentEntities;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.parsers.document.DocumentNode;
import org.eclipse.dirigible.parsers.document.Node;
import org.eclipse.dirigible.parsers.document.binding.DataBinder;
import org.eclipse.dirigible.parsers.document.parser.DocumentParser;
import org.eclipse.dirigible.parsers.document.renderer.XslFoRenderer;
import org.junit.jupiter.api.Test;

class PrintIntentGeneratorTest {

    private static final String INTENT = """
            name: sales
            entities:
              - name: SalesInvoiceStatus
                kind: setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: SalesInvoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, documentTitle: true }
                  - { name: date, type: date, required: true }
                  - { name: net, type: decimal, aggregate: true }
                  - { name: total, type: decimal, aggregate: true }
                relations:
                  - { name: Status, kind: manyToOne, to: SalesInvoiceStatus }
              - name: SalesInvoiceItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                  - { name: quantity, type: decimal, required: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: SalesInvoice, kind: manyToOne, to: SalesInvoice, composition: true, required: true }
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
            """;

    private final IntentModel model = IntentParser.parse(INTENT);

    @Test
    void detectsOnlyDocumentMasters() {
        Map<EntityIntent, EntityIntent> masters = PrintIntentGenerator.documentMasters(model);
        assertEquals(1, masters.size());
        EntityIntent master = masters.keySet()
                                     .iterator()
                                     .next();
        assertEquals("SalesInvoice", master.getName());
        assertEquals("SalesInvoiceItem", masters.get(master)
                                                .getName());
    }

    @Test
    void buildsAParseableStandardTemplate() {
        Map<EntityIntent, EntityIntent> masters = PrintIntentGenerator.documentMasters(model);
        EntityIntent master = masters.keySet()
                                     .iterator()
                                     .next();
        String template = PrintIntentGenerator.buildTemplate(master, masters.get(master), IntentEntities.byName(model));

        // must parse cleanly with the document-template DSL parser
        DocumentNode document = new DocumentParser().parseDocument(template);
        assertEquals("sales-invoice-print", document.attributes()
                                                    .get("id"));

        // title + number subtitle in the header, bound to the document data contract
        assertTrue(template.contains(">Sales Invoice</text>"));
        assertTrue(template.contains("{{document.Number}}"));
        // header fields: date + the Status relation; never the PK or aggregates
        assertTrue(template.contains("<field label=\"Date\">{{document.Date}}</field>"));
        assertTrue(template.contains("<field label=\"Status\">{{document.Status}}</field>"));
        assertFalse(template.contains("{{document.Id}}</field>"));
        // items table bound to the items list, first column wide, numeric right-aligned
        assertTrue(template.contains("<table source=\"items\">"));
        assertTrue(template.contains("<column width=\"3*\" label=\"Name\">{{Name}}</column>"));
        assertTrue(template.contains("<column width=\"*\" align=\"right\" label=\"Quantity\">{{Quantity}}</column>"));
        // header data in two columns: plain fields left, relation labels right
        assertTrue(template.contains("<row gap=\"16\">"));
        // totals: label/value columns (a weighted row with a 2* spacer) so the figures align under
        // each other; the total emphasized after the row, carrying its label
        assertTrue(template.contains("<stack width=\"2*\">"));
        assertTrue(template.contains("<text align=\"right\">Net:</text>"));
        assertTrue(template.contains("<text align=\"right\">{{document.Net}}</text>"));
        assertTrue(template.contains("<total align=\"right\">Total: {{document.Total}}</total>"));
    }

    /**
     * The scaffold carries the issuer's logo slot. It is emitted unconditionally because an image the
     * content store does not hold renders nothing at all, so a deployment that never uploads a logo
     * prints exactly as before - and one that does needs no regeneration of a customized template.
     */
    @Test
    void carriesTheSharedLogoSlotInTheHeader() {
        Map<EntityIntent, EntityIntent> masters = PrintIntentGenerator.documentMasters(model);
        EntityIntent master = masters.keySet()
                                     .iterator()
                                     .next();
        String template = PrintIntentGenerator.buildTemplate(master, masters.get(master), IntentEntities.byName(model));

        assertTrue(template.contains("<image src=\"Templates/Print/logo.png\" width=\"120\"/>"));
        assertTrue(template.indexOf("<image") < template.indexOf(">Sales Invoice</text>"), "the logo belongs above the title");
        new DocumentParser().parseDocument(template);
    }

    private static final String LIBRARY = """
            name: library
            entities:
              - name: Member
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Book
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Shelf
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: code, type: integer }
              - name: Loan
                function: Document
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20, function: DocumentTitle }
                relations:
                  - { name: Member, kind: manyToOne, to: Member, required: true }
              - name: LoanItem
                function: DocumentItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Loan, kind: manyToOne, to: Loan, composition: true, required: true }
                  - { name: Book, kind: manyToOne, to: Book, required: true }
              - name: Shelving
                function: Document
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20, function: DocumentTitle }
              - name: ShelvingItem
                function: DocumentItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Shelving, kind: manyToOne, to: Shelving, composition: true, required: true }
                  - { name: Shelf, kind: manyToOne, to: Shelf }
            """;

    /**
     * A line that is nothing but its links (#9409) prints each to-one relation by its target's label,
     * the composition back-reference to the document aside - and the template renders with lines.
     */
    @Test
    void aLineOfRelationsOnlyPrintsThemByTheirLabel() {
        Map<String, EntityIntent> byName = IntentEntities.byName(IntentParser.parse(LIBRARY));
        String template = PrintIntentGenerator.buildTemplate(byName.get("Loan"), byName.get("LoanItem"), byName);

        assertTrue(template.contains("<column width=\"3*\" label=\"Book\">{{Book}}</column>"), template);
        assertFalse(template.contains("{{Loan}}"), "the back-reference to the document is not a column: " + template);

        Node bound = new DataBinder().bind(new DocumentParser().parse(template),
                Map.of("document", Map.of("Number", "L-1", "Member", Map.of("__label", "Ann")), "items",
                        List.of(Map.of("Book", Map.of("Name", "Dune", "__label", "Dune")))));
        String fo = new XslFoRenderer().renderBound(bound);
        assertTrue(fo.contains("<fo:table-row>\n<fo:table-cell padding=\"2pt\"><fo:block>Dune</fo:block></fo:table-cell>\n</fo:table-row>"),
                fo);
    }

    /**
     * A line with nothing to print - a relation whose target resolves no label is no column either -
     * leaves the items table out instead of emitting one without columns.
     */
    @Test
    void aLineWithNothingToPrintLeavesTheItemsTableOut() {
        Map<String, EntityIntent> byName = IntentEntities.byName(IntentParser.parse(LIBRARY));
        String template = PrintIntentGenerator.buildTemplate(byName.get("Shelving"), byName.get("ShelvingItem"), byName);

        assertFalse(template.contains("<table"), template);
        new DocumentParser().parseDocument(template);
    }

    @Test
    void generationIsDeterministic() {
        Map<EntityIntent, EntityIntent> masters = PrintIntentGenerator.documentMasters(model);
        EntityIntent master = masters.keySet()
                                     .iterator()
                                     .next();
        String first = PrintIntentGenerator.buildTemplate(master, masters.get(master), IntentEntities.byName(model));
        String second = PrintIntentGenerator.buildTemplate(master, masters.get(master), IntentEntities.byName(model));
        assertEquals(first, second);
    }
}
