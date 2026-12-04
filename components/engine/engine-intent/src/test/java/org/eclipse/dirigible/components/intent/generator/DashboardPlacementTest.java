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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.generator.edm.EdmIntentGenerator;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.repository.api.IRepository;
import org.junit.jupiter.api.Test;

class DashboardPlacementTest {

    private static final String HEAD = """
            name: sales
            entities:
              - name: Invoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal }
            """;

    @Test
    void putWritesOnlyTheKeysTheWidgetDeclares() {
        Map<String, Object> target = new LinkedHashMap<>();
        DashboardPlacement.put(target, null, " ", null);
        assertTrue(target.isEmpty(), String.valueOf(target));

        DashboardPlacement.put(target, 4, "full", " Sales ");
        assertEquals(Map.of("order", 4, "size", "full", "section", "Sales"), target);
    }

    @Test
    void aWidgetWithoutASectionIsAdvisedAsNotShown() {
        IntentModel model = IntentParser.parse(HEAD + """
                reports:
                  - name: OpenInvoices
                    source: Invoice
                    dimensions: [total]
                    widget: { kind: count }
                  - name: Shown
                    source: Invoice
                    dimensions: [total]
                    widget: { kind: count, section: Sales }
                  - name: NoWidget
                    source: Invoice
                    dimensions: [total]
                widgets:
                  - { name: Health, url: /services/js/sales/custom/health.js }
                """);

        List<String> advisories = DashboardPlacement.advisories(model);

        assertEquals(2, advisories.size(), String.valueOf(advisories));
        assertTrue(advisories.get(0)
                             .contains("widget [Health] is not shown on the dashboard because it has no section"),
                String.valueOf(advisories));
        assertTrue(advisories.get(1)
                             .contains("report [OpenInvoices] widget is not shown on the dashboard because it has no section"),
                String.valueOf(advisories));
    }

    @Test
    void anIntentOfOnlyCustomWidgetsStillGetsItsAdvisories() {
        IntentModel model = IntentParser.parse("""
                name: sales
                widgets:
                  - { name: Health, url: /services/js/sales/custom/health.js }
                """);
        IntentGenerationContext context =
                new IntentGenerationContext(model, "/sales", "sales", "workspace", "app", mock(IRepository.class));

        new EdmIntentGenerator().generate(context);

        assertEquals(1, context.getAdvisories()
                               .size(),
                String.valueOf(context.getAdvisories()));
        assertTrue(context.getAdvisories()
                          .get(0)
                          .contains("widget [Health] is not shown on the dashboard"));
    }

    @Test
    void aSectionHoldingTooManyTilesIsAdvised() {
        StringBuilder reports = new StringBuilder("reports:\n");
        for (int i = 0; i < 9; i++) {
            reports.append("  - { name: Count" + i + ", source: Invoice, dimensions: [total], widget: { kind: count, section: Sales } }\n");
        }
        for (int i = 0; i < 7; i++) {
            reports.append("  - { name: List" + i + ", source: Invoice, dimensions: [total], widget: { kind: list, section: Sales } }\n");
        }

        List<String> advisories = DashboardPlacement.advisories(IntentParser.parse(HEAD + reports));

        assertEquals(2, advisories.size(), String.valueOf(advisories));
        assertTrue(advisories.get(0)
                             .contains("section [Sales] holds 9 number tiles"),
                String.valueOf(advisories));
        assertTrue(advisories.get(1)
                             .contains("section [Sales] holds 7 large tiles"),
                String.valueOf(advisories));
    }

    @Test
    void aWellFilledSectionIsNotAdvised() {
        IntentModel model = IntentParser.parse(HEAD + """
                reports:
                  - { name: A, source: Invoice, dimensions: [total], widget: { kind: count, section: Sales } }
                  - { name: B, source: Invoice, dimensions: [total], widget: { kind: list, section: Sales } }
                """);

        assertTrue(DashboardPlacement.advisories(model)
                                     .isEmpty());
    }
}
