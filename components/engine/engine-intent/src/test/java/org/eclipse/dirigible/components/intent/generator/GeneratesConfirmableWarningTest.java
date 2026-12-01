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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * A warning a create-from button asks (issue #9050): a {@code severity: warn} check gated on the
 * status the {@code generates:} action writes is accepted, and the action's glue says the click
 * asks it - while a gated warning no button writes the status of stays refused.
 */
class GeneratesConfirmableWarningTest {

    private static final String CHECK =
            "{ kind: compare, field: periodEnd, op: lt, value: CURRENT_DATE, status: INVOICED, severity: warn, message: \"Not ended yet\" }";

    private static final String MODEL = """
            name: timesheets
            entities:
              - name: MonthStatus
                function: Setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: ProjectMonth
                checks:
                  - %s
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: periodEnd, type: date }
                relations:
                  - { name: Status, kind: manyToOne, to: MonthStatus, function: EntityStatus, init: 1 }
              - name: Invoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Month, kind: manyToOne, to: ProjectMonth }
            seeds:
              - name: month-statuses
                entity: MonthStatus
                rows:
                  - { id: 1, name: OPEN }
                  - { id: 2, name: INVOICED }
                  - { id: 3, name: CLOSED }
            generates:
              - name: generate-invoice
                from: ProjectMonth
                to: Invoice
                forEntity: ProjectMonth
                map: { Month: id }
            """;

    @Test
    void aWarningGatedOnTheStatusTheButtonWritesIsAskedOnTheClick() {
        Map<String, Object> e = GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(MODEL.formatted(CHECK) + """
                    sourceStatus: INVOICED
                """))
                                                   .get(0);

        assertEquals(true, e.get("hasSourceWarnings"));
        assertEquals("2", e.get("sourceStatusValue"));
    }

    @Test
    void aRefusingGatedCheckIsNotAsked() {
        Map<String, Object> e =
                GlueIntentGenerator.buildGeneratesForTest(IntentParser.parse(MODEL.formatted(CHECK.replace(" severity: warn,", "")) + """
                            sourceStatus: INVOICED
                        """))
                                   .get(0);

        assertEquals(false, e.get("hasSourceWarnings"));
    }

    @Test
    void rejectsAGatedWarningNoButtonWritesTheStatusOf() {
        // No completion hook at all, a hook writing another status, and an event-driven run with no button.
        assertIssue(MODEL.formatted(CHECK), "a `status` gate no create-from button writes");
        assertIssue(MODEL.formatted(CHECK) + """
                    sourceStatus: CLOSED
                """, "a `status` gate no create-from button writes");
        assertIssue(MODEL.formatted(CHECK) + """
                    sourceStatus: INVOICED
                    button: false
                """, "there is nobody to confirm a warning");
    }

    @Test
    void rejectsAGatedWarningOfAKindTheClickCannotAsk() {
        assertIssue(MODEL.formatted("{ kind: itemsMin, count: 1, status: INVOICED, severity: warn, message: \"No lines\" }") + """
                    sourceStatus: INVOICED
                """, "cannot carry `severity: warn`");
    }

    private static void assertIssue(String yaml, String fragment) {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains(fragment)),
                "got: " + ex.getIssues());
    }
}
