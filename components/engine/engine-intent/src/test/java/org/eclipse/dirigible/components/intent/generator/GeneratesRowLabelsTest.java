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

import java.util.Map;

import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.Test;

/**
 * dirigible #9548: a create-from's refusals name a row by its label - a document's number, a name -
 * so the glue carries the label property of the target, of the source and of the source line, and
 * "" where the entity has nothing to label a row by, which keeps the key.
 */
class GeneratesRowLabelsTest {

    private static final String INTENT = """
            name: billing
            entities:
              - name: Order
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20, function: DocumentTitle }
                  - { name: note,   type: string }
              - name: OrderLine
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: quantity, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Order, kind: manyToOne, to: Order, composition: true, required: true }
              - name: Invoice
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: InvoiceLine
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: quantity, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
            generates:
              - name: invoice-from-order
                from: Order
                to: Invoice
                map: { name: number }
                items:
                  from: OrderLine
                  to: InvoiceLine
                  map: { quantity: quantity }
            """;

    @Test
    void theGlueCarriesTheLabelPropertyOfEachRowARefusalNames() {
        Map<String, Object> e = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(INTENT))
                                                   .get(0);

        assertEquals("Name", e.get("toLabelProperty"), "the target is named by its name field");
        assertEquals("Number", e.get("fromLabelProperty"), "the source is named by its document title, not its first string");
        assertEquals("", e.get("fromItemLabelProperty"), "a line with no string field keeps its key");
    }
}
