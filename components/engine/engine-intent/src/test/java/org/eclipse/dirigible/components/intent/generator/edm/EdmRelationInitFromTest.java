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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * A to-one relation's {@code init: { from: <to-one>, valueFrom: <its to-one> }} (#9305): a new
 * order's start status is the one its payment kind names, so the FK carries
 * {@code relationshipInitFrom} / {@code relationshipInitValueFrom} and no column DEFAULT.
 */
class EdmRelationInitFromTest {

    private static final String YAML = """
            name: shop
            entities:
              - name: ShopOrderStatus
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 30 }
              - name: Warehouse
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
              - name: ShopPaymentKind
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 30 }
                relations:
                  - { name: StartStatus, kind: manyToOne, to: ShopOrderStatus }
                  - { name: Warehouse, kind: manyToOne, to: Warehouse }
              - name: ShopOrder
                lifecycle:
                  edges:
                    - { from: PLACED, to: [PAID] }
                    - { from: AWAITING_PAYMENT, to: [PAID] }
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: kindName, type: string, length: 30 }
                relations:
                  - { name: Kind, kind: manyToOne, to: ShopPaymentKind }
                  - { name: Status, kind: manyToOne, to: ShopOrderStatus, function: EntityStatus,
                      init: { from: Kind, valueFrom: StartStatus } }
            seeds:
              - name: statuses
                entity: ShopOrderStatus
                rows:
                  - { id: 1, name: PLACED }
                  - { id: 2, name: AWAITING_PAYMENT }
                  - { id: 3, name: PAID }
              - name: kinds
                entity: ShopPaymentKind
                rows:
                  - { id: 1, name: Card, StartStatus: 2 }
                  - { id: 2, name: Cash, StartStatus: 1 }
                  - { id: 3, name: Voucher }
            """;

    private static final String INIT = "init: { from: Kind, valueFrom: StartStatus }";

    @Test
    void theForeignKeyNamesTheRelatedValueAndCarriesNoDefault() {
        Map<String, Object> status = property(YAML, "ShopOrder", "Status");
        assertEquals("Kind", status.get("relationshipInitFrom"));
        assertEquals("StartStatus", status.get("relationshipInitValueFrom"));
        assertFalse(status.containsKey("dataDefaultValue"), "a related row's value is no column DEFAULT: " + status);
        assertFalse(status.containsKey("relationshipInitFlag"), "no flag: " + status);
    }

    @Test
    void aScalarInitIsUnchanged() {
        Map<String, Object> status = property(YAML.replace(INIT, "init: PLACED"), "ShopOrder", "Status");
        assertEquals("1", status.get("dataDefaultValue"));
        assertFalse(status.containsKey("relationshipInitFrom"));
        assertFalse(status.containsKey("relationshipInitValueFrom"));
    }

    @Test
    void refusesAFromThatIsNotAToOneOfTheEntity() {
        assertIssue(YAML.replace(INIT, "init: { from: KindName, valueFrom: StartStatus }"),
                "entity [ShopOrder] relation [Status] init from [KindName] is not a manyToOne or oneToOne relation of [ShopOrder]");
    }

    @Test
    void refusesAValueFromThatIsNotAToOneOfTheRelatedEntity() {
        assertIssue(YAML.replace(INIT, "init: { from: Kind, valueFrom: name }"),
                "entity [ShopOrder] relation [Status] init from [Kind] valueFrom [name] is not a manyToOne or oneToOne relation of [ShopPaymentKind]");
    }

    @Test
    void refusesAValueFromOntoAnotherTarget() {
        assertIssue(YAML.replace(INIT, "init: { from: Kind, valueFrom: Warehouse }"),
                "entity [ShopOrder] relation [Status] init from [Kind] valueFrom [Warehouse] points to [Warehouse], not to [ShopOrderStatus]");
    }

    @Test
    void refusesASeededRelatedRowNamingAStatusThatIsNotSeeded() {
        assertIssue(YAML.replace("{ id: 3, name: Voucher }", "{ id: 3, name: Voucher, StartStatus: 9 }"),
                "entity [ShopOrder] relation [Status] init from [Kind] reads [ShopPaymentKind.StartStatus], which seed [kinds] sets to [9],"
                        + " not a seeded row of [ShopOrderStatus]");
    }

    @Test
    void refusesAHalfWrittenMapping() {
        assertIssue(YAML.replace(INIT, "init: { from: Kind }"),
                "entity [ShopOrder] relation [Status] init from a related record names both, and no flag");
        assertIssue(YAML.replace(INIT, "init: { flag: base, from: Kind, valueFrom: StartStatus }"),
                "entity [ShopOrder] relation [Status] init from a related record names both, and no flag");
    }

    @Test
    void refusesAnUnknownKeyInsideInit() {
        assertIssue(YAML.replace(INIT, "init: { from: Kind, valueOf: StartStatus }"), "unknown key [valueOf]");
    }

    private static void assertIssue(String yaml, String expected) {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(issue -> issue.contains(expected)),
                "expected an issue containing [" + expected + "] but got " + ex.getIssues());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> property(String yaml, String entityName, String propertyName) {
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "shop");
        List<Map<String, Object>> entities = (List<Map<String, Object>>) ((Map<String, Object>) model.get("model")).get("entities");
        Map<String, Object> entity = entities.stream()
                                             .filter(candidate -> entityName.equals(candidate.get("name")))
                                             .findFirst()
                                             .orElseThrow(() -> new AssertionError("no entity [" + entityName + "]"));
        return ((List<Map<String, Object>>) entity.get("properties")).stream()
                                                                     .filter(candidate -> propertyName.equals(candidate.get("name")))
                                                                     .findFirst()
                                                                     .orElseThrow(() -> new AssertionError(
                                                                             "no property [" + propertyName + "]"));
    }
}
