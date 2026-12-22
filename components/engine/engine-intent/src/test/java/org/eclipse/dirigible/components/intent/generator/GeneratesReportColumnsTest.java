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

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.Test;

/**
 * dirigible #9588: a create-from that reads a balance report carries, for every column its cells
 * read, the label and the translation id the report heads the column with, and the report's own
 * catalog - so a refused cell names the column the way the report page does.
 */
class GeneratesReportColumnsTest {

    private static final String INTENT = """
            name: ledger
            entities:
              - name: FiscalYear
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: startDate, type: date, required: true }
                  - { name: endDate,   type: date, required: true }
              - name: Account
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 20 }
              - name: Journal
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date, required: true }
              - name: JournalLine
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Journal, kind: manyToOne, to: Journal, composition: true, required: true }
                  - { name: Account, kind: manyToOne, to: Account, required: true }
              - name: TenthsBalance
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: debit, type: decimal, precision: 18, scale: 1 }
                relations:
                  - { name: Year,    kind: manyToOne, to: FiscalYear }
                  - { name: Account, kind: manyToOne, to: Account, required: true }
            reports:
              - name: YearBalance
                kind: balance
                source: JournalLine
                date: Journal.date
                debit: debit
                credit: credit
                dimensions: [Account.id]
            generates:
              - name: tenthsBalances
                from: FiscalYear
                to: TenthsBalance
                fromReport: YearBalance
                parameters: { fromDate: startDate, toDate: endDate }
                backReference: Year
                map: { Account: Account.id, debit: closingDebit }
            """;

    @Test
    void theGlueCarriesTheLabelAndTranslationIdOfEveryColumnACellReads() {
        Map<String, Object> e = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(INTENT))
                                                   .get(0);

        assertEquals("ledger:YearBalance-report", e.get("reportCatalog"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> columns = (List<Map<String, Object>>) e.get("reportColumns");
        Map<String, Object> closingDebit = columns.stream()
                                                  .filter(column -> "Closing Debit".equals(column.get("alias")))
                                                  .findFirst()
                                                  .orElseThrow(() -> new AssertionError("no Closing Debit column: " + columns));
        assertEquals("Closing Debit", closingDebit.get("label"));
        assertEquals("ClosingDebit", closingDebit.get("tId"));
        assertEquals(columns.size(), columns.stream()
                                            .map(column -> column.get("alias"))
                                            .distinct()
                                            .count(),
                "each column once: " + columns);
    }
}
