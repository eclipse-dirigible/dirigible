/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.edm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.Test;

/**
 * An entity declaring {@code createItems:} (issue #9194) names, in its {@code .model}, the handler
 * its create controllers hand their save to - and no other entity does.
 */
class CreateItemsModelTest {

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
    void theEntitysModelNamesTheHandlerItsControllersCall() {
        assertEquals("ProtocolCreateItems", entity("Protocol").get("createItemsHandler"));
        assertNull(entity("Bill").get("createItemsHandler"));
        assertNull(entity("ProtocolItem").get("createItemsHandler"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> entity(String name) {
        Map<String, Object> root = (Map<String, Object>) EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(YAML), "vat")
                                                                           .get("model");
        return ((List<Map<String, Object>>) root.get("entities")).stream()
                                                                 .filter(entity -> name.equals(entity.get("name")))
                                                                 .findFirst()
                                                                 .orElseThrow();
    }
}
