/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.form;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.Test;

class FormLabelInheritanceTest {

    private static final String YAML = """
            name: labels
            entities:
              - name: DeliveryMethod
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, label: Legal name }
              - name: Invoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: net, type: decimal, scale: 2, label: Net amount (before tax) }
                relations:
                  - { name: sentMethod, kind: manyToOne, to: DeliveryMethod, label: Delivery method, required: true }
                  - { name: customer, kind: manyToOne, to: Customer, label: Client }
              - name: InvoiceItem
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: price, type: decimal, scale: 2, label: Unit price }
                  - { name: quantity, type: decimal, scale: 3 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true }
            processes:
              - name: ReviewFlow
                trigger: { onCreate: Invoice }
                steps:
                  - { name: review, kind: userTask, args: { assignee: reviewer, form: Review } }
                  - { name: done, kind: end }
            forms:
              - name: Review
                forEntity: Invoice
                fields: [net, sentMethod, customer, customer.name]
                editable: [sentMethod]
                items: { entity: InvoiceItem, fields: [price, quantity] }
                actions: [approve]
              - { name: Plain, forEntity: Invoice, fields: [net, sentMethod] }
            """;

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> controls(String yaml, String form) {
        return (List<Map<String, Object>>) FormIntentGenerator.buildFormsForTest(IntentParser.parse(yaml))
                                                              .get(form)
                                                              .get("form");
    }

    private static Map<String, Object> control(String yaml, String form, String id) {
        return controls(yaml, form).stream()
                                   .filter(c -> id.equals(c.get("id")))
                                   .findFirst()
                                   .orElseThrow();
    }

    @Test
    void scalarLabelsPreserveTheValueBindingAndFormat() {
        Map<String, Object> control = control(YAML, "Review", "NetId");
        assertEquals("Net amount (before tax)", control.get("label"));
        assertEquals("Net", control.get("model"));
        assertEquals("input-number", control.get("controlId"));
        assertEquals("#,##0.00", control.get("pattern"));
        assertEquals(Boolean.TRUE, control.get("readonly"));
    }

    @Test
    void editableRelationsKeepTheirPickerContractWithTheAuthoredLabel() {
        Map<String, Object> control = control(YAML, "Review", "SentMethodId");
        assertEquals("Delivery method", control.get("label"));
        assertEquals("SentMethod", control.get("model"));
        assertEquals("input-select", control.get("controlId"));
        assertEquals("__SentMethodEntityUrl", control.get("options"));
        assertEquals("__SentMethodEntityLabel", control.get("optionLabel"));
        assertEquals(Boolean.FALSE, control.get("readonly"));
        assertEquals(Boolean.TRUE, control.get("required"));
    }

    @Test
    void readonlyAndNonTaskRelationsAlsoUseTheirLabelsWithoutBecomingPickers() {
        Map<String, Object> readonly = control(YAML, "Review", "CustomerId");
        assertEquals("Client", readonly.get("label"));
        assertEquals("input-textfield", readonly.get("controlId"));
        assertEquals(Boolean.TRUE, readonly.get("readonly"));
        Map<String, Object> plain = control(YAML, "Plain", "SentMethodId");
        assertEquals("Delivery method", plain.get("label"));
        assertEquals("input-textfield", plain.get("controlId"));
        assertEquals(Boolean.FALSE, plain.get("readonly"));
    }

    @Test
    void oneHopLabelsRetainTheirContextAndOriginalVariable() {
        Map<String, Object> control = control(YAML, "Review", "CustomerNameId");
        assertEquals("Client Legal name", control.get("label"));
        assertEquals("customer_name", control.get("model"));
        assertEquals(Boolean.TRUE, control.get("readonly"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void lineHeadersKeepTheirValueNamesAndPatterns() {
        Map<String, Object> table = control(YAML, "Review", "InvoiceItemRows");
        List<Map<String, Object>> headers = (List<Map<String, Object>>) table.get("headers");
        assertEquals("Unit price", headers.get(0)
                                          .get("label"));
        assertEquals("Price", headers.get(0)
                                     .get("value"));
        assertEquals("#,##0.00", headers.get(0)
                                        .get("pattern"));
        assertEquals("Quantity", headers.get(1)
                                        .get("label"));
        assertEquals("#,##0.000", headers.get(1)
                                         .get("pattern"));
    }

    @Test
    void unlabeledControlsKeepTheExistingHumanizedCaptions() {
        String unlabeled = YAML.replace(", label: Legal name", "")
                               .replace(", label: Net amount (before tax)", "")
                               .replace(", label: Delivery method", "")
                               .replace(", label: Client", "")
                               .replace(", label: Unit price", "");
        assertEquals("Net", control(unlabeled, "Review", "NetId").get("label"));
        assertEquals("Sent Method", control(unlabeled, "Review", "SentMethodId").get("label"));
        assertEquals("Customer Name", control(unlabeled, "Review", "CustomerNameId").get("label"));
    }
}
