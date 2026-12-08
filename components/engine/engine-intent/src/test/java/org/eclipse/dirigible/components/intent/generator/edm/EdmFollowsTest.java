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
 * {@code follows:} (dirigible #9210) - a date that follows another date plus a number of days until
 * the user edits it. The property carries the date it follows and where the days are read; the
 * entity carries the records to load for them, shared by every date reading the same one. The
 * parser refuses a field that is not a date, one the user cannot set, an expression that is not
 * {@code addDays(<date>, <days>)} and operands that are not a date and an integer.
 */
class EdmFollowsTest {

    private static String invoicing(String dueExtra, String noteExtra) {
        return """
                name: invoicing
                entities:
                  - name: Customer
                    fields:
                      - { name: id,      type: integer, primaryKey: true, generated: true }
                      - { name: name,    type: string, length: 60 }
                      - { name: dueDays, type: integer }
                  - name: Invoice
                    fields:
                      - { name: id,       type: integer, primaryKey: true, generated: true }
                      - { name: date,     type: date }
                      - { name: graceDays, type: integer }
                      - { name: due,      type: date%s }
                      - { name: reminder, type: date, follows: "addDays(date, Customer.dueDays)" }
                      - { name: note,     type: string, length: 60%s }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                """.formatted(dueExtra, noteExtra);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aDateReadsItsDaysOffTheRecordARelationPointsAt() {
        Map<String, Object> invoice = entity(invoicing(", follows: \"addDays(date, Customer.dueDays)\"", ""), "Invoice");
        Map<String, Object> due = property(invoice, "Due");
        assertEquals("addDays(Date, Customer.DueDays)", due.get("follows"));
        assertEquals("Date", due.get("followsDate"));
        assertEquals("(hop0 == null ? null : hop0.DueDays)", due.get("followsDaysExpression"));
        assertEquals("DueDays", due.get("followsDaysProperty"));
        assertEquals("Customer", due.get("followsDaysRelation"));
        List<Map<String, Object>> loads = (List<Map<String, Object>>) invoice.get("followsLoads");
        assertEquals(1, loads.size(), "two dates reading one customer load it once: " + loads);
        assertEquals("entity.Customer", loads.get(0)
                                             .get("sourceExpression"));
        assertEquals("Customer", loads.get(0)
                                      .get("entity"));
    }

    @Test
    void aDateReadsItsDaysOffTheRecordItself() {
        Map<String, Object> invoice = entity(invoicing(", follows: \"addDays( date , graceDays )\"", ""), "Invoice");
        Map<String, Object> due = property(invoice, "Due");
        assertEquals("addDays(Date, GraceDays)", due.get("follows"));
        assertEquals("entity.GraceDays", due.get("followsDaysExpression"));
        assertEquals("GraceDays", due.get("followsDaysProperty"));
        assertFalse(due.containsKey("followsDaysRelation"));
    }

    @Test
    void noFollowsLeavesTheModelUnchanged() {
        Map<String, Object> customer = entity(invoicing("", ""), "Customer");
        assertFalse(customer.containsKey("followsLoads"));
        assertFalse(property(entity(invoicing("", ""), "Invoice"), "Due").containsKey("follows"));
    }

    @Test
    void aFieldThatIsNotADateIsRefused() {
        assertRefused(invoicing("", ", follows: \"addDays(date, graceDays)\""), "follows applies to a date field");
    }

    @Test
    void aFieldTheUserCannotSetIsRefused() {
        assertRefused(invoicing(", readOnly: true, follows: \"addDays(date, graceDays)\"", ""), "a readOnly field");
        assertRefused(invoicing(", defaultValue: now, follows: \"addDays(date, graceDays)\"", ""), "its defaultValue fills it first");
        assertRefused(invoicing(", fixedAfterCreate: true, follows: \"addDays(date, graceDays)\"", ""),
                "a follows field is rewritten by the form");
    }

    @Test
    void anExpressionOfAnotherShapeIsRefused() {
        assertRefused(invoicing(", follows: \"date + 14\"", ""), "must be `addDays(<date field>, <days>)`");
        assertRefused(invoicing(", follows: \"addDays(date, Customer.Country.days)\"", ""), "must be `addDays(<date field>, <days>)`");
    }

    @Test
    void operandsThatAreNotADateAndAnIntegerAreRefused() {
        assertRefused(invoicing(", follows: \"addDays(issued, graceDays)\"", ""), "follows date [issued] is not a field of [Invoice]");
        assertRefused(invoicing(", follows: \"addDays(note, graceDays)\"", ""), "follows date [note] must be a date field");
        assertRefused(invoicing(", follows: \"addDays(due, graceDays)\"", ""), "cannot add days to itself");
        assertRefused(invoicing(", follows: \"addDays(date, Customer.name)\"", ""), "must be an integer field - got type [string]");
        assertRefused(invoicing(", follows: \"addDays(date, Customer)\"", ""), "got a to-one relation");
        assertRefused(invoicing(", follows: \"addDays(date, Supplier.dueDays)\"", ""), "follows days [Supplier.dueDays]");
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
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "invoicing");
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
