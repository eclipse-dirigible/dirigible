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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.Test;

/**
 * A text a posting or a create-from writes into a record is a catalog message (#9697): an
 * interpolated value is seeded under its posting and field, or its create-from, line and field; a
 * copy, a literal and an expression are not texts.
 */
class WrittenTextsTest {

    private static final String MODEL = """
            name: written
            entities:
              - name: Invoice
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20 }
                  - { name: total,  type: decimal, precision: 18, scale: 2 }
              - name: Entry
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: note,  type: string, length: 100 }
                  - { name: kind,  type: string, length: 20 }
                  - { name: ref,   type: string, length: 20 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice }
              - name: EntryLine
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Entry, kind: manyToOne, to: Entry, composition: true, required: true }
              - name: Bill
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20 }
              - name: BillLine
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: name,  type: string, length: 100 }
                  - { name: label, type: string, length: 100 }
                  - { name: price, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }
            postings:
              - name: invoicePosting
                event: { onCreate: Invoice }
                creates: Entry
                backReference: Invoice
                map: { note: "Invoice {number} of {number}", kind: Sale, ref: number }
                items:
                  - { amount: total }
            generates:
              - name: billFromInvoice
                from: Invoice
                to: Bill
                forEntity: Invoice
                map: { number: number }
                items:
                  - { name: "Line for {number}", label: Services, price: total }
            """;

    @Test
    void onlyAnInterpolatedValueIsAText() {
        IntentModel model = IntentParser.parse(MODEL);

        Map<String, Object> texts = WrittenTexts.of(model, model.getGenerates());

        assertEquals(Map.of("invoicePosting", Map.of("note", "Invoice {number} of {number}")), texts.get(WrittenTexts.POSTINGS),
                "a copy (ref) and a literal (kind) are not texts");
        assertEquals(Map.of("billFromInvoice", Map.of("lines", Map.of("1", Map.of("name", "Line for {number}")))),
                texts.get(WrittenTexts.GENERATES), "a literal (label) and an expression (price) are not texts");
    }

    @Test
    void aTokenIsOneParameterHoweverOftenItIsUsed() {
        assertEquals(java.util.List.of("number"), WrittenTexts.tokens("Invoice {number} of {number}"));
        assertTrue(WrittenTexts.isText("Invoice {number}"));
        assertFalse(WrittenTexts.isText("Invoice"));
    }
}
