/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.generator.TestContexts;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.Test;

/**
 * The {@code .report} carries the tools the report is offered to assistants as ({@code tools:},
 * dirigible #9351) - and no key when the intent offers it as none.
 */
class ReportToolsTest {

    private static final String MODEL = """
            name: crm
            entities:
              - name: Order
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: city, type: string, length: 100 }
                  - { name: total, type: decimal }
            reports:
              - name: RevenueByCity
                source: Order
                dimensions: [city]
                measures: ["sum(total)"]
            """;

    private static Map<String, Object> report(String yaml) {
        IntentModel model = IntentParser.parse(yaml);
        return ReportIntentGenerator.buildForTest(TestContexts.context(model), model.getReports()
                                                                                    .get(0));
    }

    @Test
    void theReportAToolIsOverCarriesIt() {
        Map<String, Object> report = report(MODEL + """
                tools:
                  - { name: revenue_by_city, description: The revenue of each city., report: RevenueByCity }
                """);

        assertEquals(List.of(Map.of("name", "revenue_by_city", "description", "The revenue of each city.")), report.get("tools"));
    }

    @Test
    void aReportNoToolIsOverCarriesNoKey() {
        assertFalse(report(MODEL).containsKey("tools"));
    }
}
