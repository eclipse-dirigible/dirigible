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
 * {@code follows:} on a to-one relation (dirigible #9326) - the record whose field holds the
 * longest proper prefix of a typed text, the one record whose field equals a typed text or a part
 * of it, or the record another to-one points at. The property carries what the repository and the
 * form read it by; the parser refuses a relation the user cannot pick, operands of the wrong type
 * and a path that does not end where the relation does.
 */
class EdmRelationFollowsTest {

    private static String chart(String parentExtra, String classExtra, String categoryExtra) {
        return """
                name: chart
                entities:
                  - name: Category
                    fields:
                      - { name: id,   type: integer, primaryKey: true }
                      - { name: name, type: string, length: 60 }
                  - name: SettlementClass
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, length: 60 }
                  - name: Account
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, length: 20 }
                      - { name: note,   type: integer }
                    relations:
                      - { name: Parent,          kind: manyToOne, to: Account%s }
                      - { name: SettlementClass, kind: manyToOne, to: SettlementClass%s }
                      - { name: Category,        kind: manyToOne, to: Category%s }
                """.formatted(parentExtra, classExtra, categoryExtra);
    }

    private static final String PREFIX = ", follows: \"longestPrefix(number)\"";

    private static final String PATH = ", follows: \"Parent.SettlementClass\"";

    private static final String LOOKUP = ", follows: \"lookup(id, substring(number, 1, 1))\"";

    @Test
    void aToOneFollowsTheLongestPrefixOfATypedText() {
        Map<String, Object> parent = property(entity(chart(PREFIX, "", ""), "Account"), "Parent");
        assertEquals("longestPrefix", parent.get("followsKind"));
        assertEquals("longestPrefix(Number)", parent.get("follows"));
        assertEquals("Number", parent.get("followsInput"));
        assertEquals("Number", parent.get("followsTargetProperty"));
        assertEquals("String", parent.get("followsTargetJavaClass"));
    }

    @Test
    void aToOneFollowsTheRecordWhoseFieldEqualsAPartOfATypedText() {
        Map<String, Object> category = property(entity(chart("", "", LOOKUP), "Account"), "Category");
        assertEquals("lookup", category.get("followsKind"));
        assertEquals("lookup(Id, substring(Number, 1, 1))", category.get("follows"));
        assertEquals("Number", category.get("followsInput"));
        assertEquals("Id", category.get("followsTargetProperty"));
        assertEquals("Integer", category.get("followsTargetJavaClass"));
        assertEquals("1", category.get("followsFrom"));
        assertEquals("1", category.get("followsLength"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aToOneFollowsTheRecordAnotherToOnePointsAt() {
        Map<String, Object> account = entity(chart("", PATH, ""), "Account");
        Map<String, Object> settlementClass = property(account, "SettlementClass");
        assertEquals("path", settlementClass.get("followsKind"));
        assertEquals("Parent.SettlementClass", settlementClass.get("follows"));
        assertEquals("(hop0 == null ? null : hop0.SettlementClass)", settlementClass.get("followsPathExpression"));
        assertEquals("Parent", settlementClass.get("followsPathRelation"));
        assertEquals("SettlementClass", settlementClass.get("followsPathProperty"));
        List<Map<String, Object>> loads = (List<Map<String, Object>>) account.get("followsLoads");
        assertEquals(1, loads.size());
        assertEquals("entity.Parent", loads.get(0)
                                           .get("sourceExpression"));
    }

    @Test
    void aRelationThatFollowsNothingIsLeftAlone() {
        Map<String, Object> account = entity(chart("", "", ""), "Account");
        assertFalse(property(account, "Parent").containsKey("followsKind"));
        assertFalse(account.containsKey("followsLoads"));
    }

    @Test
    void aRelationTheUserCannotPickIsRefused() {
        assertRefused(chart(", readOnly: true" + PREFIX, "", ""), "a readOnly relation");
        assertRefused(chart(", fixedAfterCreate: true" + PREFIX, "", ""), "a fixed relation");
        assertRefused(chart(", calculatedActionOnCreate: SomeAction" + PREFIX, "", ""), "a calculated relation");
    }

    @Test
    void anExpressionOfAnotherShapeIsRefused() {
        assertRefused(chart(", follows: \"prefix(number)\"", "", ""), "must be `longestPrefix(<text field>)`");
        assertRefused(chart(", follows: \"Parent.SettlementClass.name\"", "", ""), "must be `longestPrefix(<text field>)`");
    }

    @Test
    void operandsOfTheWrongTypeAreRefused() {
        assertRefused(chart(", follows: \"longestPrefix(missing)\"", "", ""), "[missing] is not a field of [Account]");
        assertRefused(chart(", follows: \"longestPrefix(note)\"", "", ""), "must be a string field - got type [integer]");
        assertRefused(chart(", follows: \"longestPrefix(number, note)\"", "", ""), "must be a string field - got type [integer]");
        assertRefused(chart("", "", ", follows: \"lookup(name, substring(number, 0, 1))\""), "counts characters from 1");
        assertRefused(chart("", "", ", follows: \"lookup(missing, number)\""), "is not a field of its target [Category]");
    }

    @Test
    void aPathThatDoesNotEndWhereTheRelationDoesIsRefused() {
        assertRefused(chart("", ", follows: \"Category.SettlementClass\"", ""), "[Category] has no to-one relation [SettlementClass]");
        assertRefused(chart("", ", follows: \"SettlementClass.Parent\"", ""), "is not another to-one relation of [Account]");
        assertRefused(chart("", ", follows: \"Missing.SettlementClass\"", ""), "is not another to-one relation of [Account]");
        assertRefused(chart(", follows: \"SettlementClass.Parent\"", "", ""), "has no to-one relation [Parent]");
        assertRefused(chart(", follows: \"Category.Parent\"", "", ""), "has no to-one relation [Parent]");
    }

    private static void assertRefused(String yaml, String expected) {
        IntentValidationException refused = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(refused.getIssues()
                          .stream()
                          .anyMatch(issue -> issue.contains(expected)),
                "expected an issue containing [" + expected + "]: " + refused.getIssues());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> entity(String yaml, String name) {
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "chart");
        List<Map<String, Object>> entities = (List<Map<String, Object>>) ((Map<String, Object>) model.get("model")).get("entities");
        return entities.stream()
                       .filter(entity -> name.equals(entity.get("name")))
                       .findFirst()
                       .orElseThrow(() -> new AssertionError("no entity [" + name + "]"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> property(Map<String, Object> entity, String name) {
        return ((List<Map<String, Object>>) entity.get("properties")).stream()
                                                                     .filter(property -> name.equals(property.get("name")))
                                                                     .findFirst()
                                                                     .orElseThrow(() -> new AssertionError("no property [" + name + "]"));
    }
}
