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
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.Test;

/**
 * The {@code .model} carries the tools an entity offers to assistants ({@code tools:}, dirigible
 * #9351) - and nothing about them when the intent declares none, so that a model without tools
 * generates as it did.
 */
class EdmToolsTest {

    private static final String MODEL = """
            name: crm
            entities:
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
                  - { name: taxNumber, type: string, length: 20, tools: false }
              - name: Product
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
            """;

    private static final String TOOLS = """
            tools:
              - { name: find_customers, description: Finds customers by a part of their name., search: Customer, text: [name] }
            """;

    @SuppressWarnings("unchecked")
    private static Map<String, Object> entity(String yaml, String name) {
        IntentModel model = IntentParser.parse(yaml);
        Map<String, Object> root = (Map<String, Object>) EdmIntentGenerator.buildModelJsonForTest(model, "crm")
                                                                           .get("model");
        return ((List<Map<String, Object>>) root.get("entities")).stream()
                                                                 .filter(entity -> name.equals(entity.get("name")))
                                                                 .findFirst()
                                                                 .orElseThrow();
    }

    @Test
    void theEntityAToolIsOverCarriesIt() {
        Map<String, Object> tool = new java.util.LinkedHashMap<>();
        tool.put("name", "find_customers");
        tool.put("description", "Finds customers by a part of their name.");
        tool.put("kind", "search");
        tool.put("fields", List.of("Id", "Name"));
        tool.put("by", List.of());
        tool.put("text", List.of("Name"));

        assertEquals(List.of(tool), entity(MODEL + TOOLS, "Customer").get("tools"));
    }

    @Test
    void anEntityNoToolIsOverCarriesNoKey() {
        assertFalse(entity(MODEL + TOOLS, "Product").containsKey("tools"));
        assertFalse(entity(MODEL, "Customer").containsKey("tools"));
    }

    @Test
    void aFieldKeptOutOfToolsLeavesNoMarkOnItsProperty() {
        // the tools carry what they answer; the property itself says nothing, so no template has to
        // remember to leave it out
        assertEquals(entity(MODEL.replace(", tools: false", ""), "Customer").get("properties"),
                entity(MODEL, "Customer").get("properties"));
    }
}
