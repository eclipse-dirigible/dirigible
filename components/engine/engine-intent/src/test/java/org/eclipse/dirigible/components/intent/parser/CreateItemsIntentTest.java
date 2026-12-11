/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.dirigible.components.intent.model.CreateItemsIntent;
import org.junit.jupiter.api.Test;

/**
 * The {@code createItems:} block of an entity (issue #9194): what it parses to, and what is refused
 * by name before anything is generated.
 */
class CreateItemsIntentTest {

    private static final String YAML = """
            name: vat
            entities:
              - name: Bill
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string }
              - name: BillItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                  - { name: quantity, type: decimal }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }
              - name: Protocol
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string }
                relations:
                  - { name: Source, kind: manyToOne, to: Bill }
                createItems:
                  via: Source
                  from: BillItem
                  to: ProtocolItem
                  map:
                    name: name
                    quantity: quantity
                  defaults:
                    note: copied
              - name: ProtocolItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                  - { name: quantity, type: decimal }
                  - { name: note, type: string }
                relations:
                  - { name: Protocol, kind: manyToOne, to: Protocol, composition: true, required: true }
            """;

    @Test
    void theBlockIsParsedOntoItsEntity() {
        CreateItemsIntent declared = IntentParser.parse(YAML)
                                                 .getEntities()
                                                 .get(2)
                                                 .getCreateItems();

        assertEquals("Source", declared.getVia());
        assertEquals("BillItem", declared.getFrom());
        assertEquals("ProtocolItem", declared.getTo());
        assertEquals("quantity", declared.getMap()
                                         .get("quantity"));
        assertEquals("copied", declared.getDefaults()
                                       .get("note"));
    }

    @Test
    void anUnknownRelationIsRefusedByName() {
        assertRefused(YAML.replace("via: Source", "via: Origin"),
                "entity [Protocol] createItems via [Origin] is not a manyToOne/oneToOne relation of [Protocol]");
    }

    @Test
    void aMissingViaIsRefused() {
        assertRefused(YAML.replace("      via: Source\n", ""), "entity [Protocol] createItems has no via relation");
    }

    @Test
    void aMapNamingAMissingSourceFieldIsRefusedByName() {
        assertRefused(YAML.replace("quantity: quantity", "quantity: amount"),
                "entity [Protocol] createItems map source [amount] is not a field or to-one relation of [BillItem]");
    }

    @Test
    void aMapNamingAMissingLineFieldIsRefusedByName() {
        assertRefused(YAML.replace("quantity: quantity", "weight: quantity"),
                "entity [Protocol] createItems map [weight] is not a field or to-one relation of [ProtocolItem]");
    }

    @Test
    void aDefaultNamingAMissingLineFieldIsRefusedByName() {
        assertRefused(YAML.replace("note: copied", "remark: copied"),
                "entity [Protocol] createItems defaults [remark] is not a field or to-one relation of [ProtocolItem]");
    }

    @Test
    void aSourceWithoutThatCollectionIsRefusedByName() {
        // ProtocolItem is an entity, but no line of a Bill.
        assertRefused(YAML.replace("from: BillItem", "from: ProtocolItem"),
                "entity [Protocol] createItems from [ProtocolItem] is not a collection of [Bill]");
        assertRefused(YAML.replace("from: BillItem", "from: Receipt"),
                "entity [Protocol] createItems from references unknown entity [Receipt]");
    }

    @Test
    void aTargetThatIsNotTheEntitysOwnLinesIsRefusedByName() {
        assertRefused(YAML.replace("to: ProtocolItem", "to: BillItem"),
                "entity [Protocol] createItems to [BillItem] is not a line collection of [Protocol]");
    }

    @Test
    void aMapWritingTheLinesOwnMasterReferenceIsRefused() {
        assertRefused(YAML.replace("name: name\n", "Protocol: id\n"), "entity [Protocol] createItems map writes [Protocol]");
    }

    @Test
    void anEmptyMapIsRefused() {
        assertRefused(YAML.replace("""
                      map:
                        name: name
                        quantity: quantity
                """, ""), "entity [Protocol] createItems has no map");
    }

    @Test
    void aKeyOfTheCreateFromThatAPlainCreateDoesNotCarryIsRefused() {
        assertRefused(YAML.replace("      via: Source\n", "      via: Source\n      backLink: Protocol\n"), "backLink");
    }

    private static void assertRefused(String yaml, String expected) {
        IntentValidationException failure = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));

        assertTrue(failure.getMessage()
                          .contains(expected),
                "expected [" + expected + "] in: " + failure.getMessage());
    }
}
