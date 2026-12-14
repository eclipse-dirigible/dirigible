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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * A schedule's {@code batch:} (issue #9327) bounds one tick: it is a positive row count, only for a
 * schedule whose generated job does the per-row work, and it reaches the glue the job is rendered
 * from.
 */
class ScheduleBatchIntentTest {

    private static final String ENTITIES = """
            name: dunning
            entities:
              - name: Invoice
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: status, type: string }
              - name: Reminder
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice }
            """;

    private static String schedule(String extra) {
        return ENTITIES + """
                schedules:
                  - name: sweep
                    cron: "0 0 2 1 * ?"
                    entity: Invoice
                """ + extra + """
                    generate:
                      to: Reminder
                      unique: [Invoice]
                      map: { Invoice: id }
                """;
    }

    @Test
    void theBatchParsesAndReachesTheGlueWithAContinuation() {
        IntentModel model = IntentParser.parse(schedule("    batch: 50\n"));

        assertEquals(50, model.getSchedules()
                              .get(0)
                              .getBatch());
        List<Map<String, Object>> schedules = GlueIntentGenerator.buildSchedulesForTest(model);
        assertEquals(50, schedules.get(0)
                                  .get("batch"));
    }

    @Test
    void anUnboundedScheduleCarriesNoBatch() {
        IntentModel model = IntentParser.parse(schedule(""));

        assertNull(model.getSchedules()
                        .get(0)
                        .getBatch());
        assertTrue(!GlueIntentGenerator.buildSchedulesForTest(model)
                                       .get(0)
                                       .containsKey("batch"));
    }

    @Test
    void aBatchBelowOneIsRefused() {
        IntentValidationException failure =
                assertThrows(IntentValidationException.class, () -> IntentParser.parse(schedule("    batch: 0\n")));

        assertTrue(failure.getMessage()
                          .contains("batch [0] must be a positive number of rows"),
                failure.getMessage());
    }

    @Test
    void aDelegateScheduleCannotBeBatched() {
        IntentValidationException failure = assertThrows(IntentValidationException.class, () -> IntentParser.parse(ENTITIES + """
                schedules:
                  - name: sweep
                    cron: "0 0 2 1 * ?"
                    entity: Invoice
                    batch: 10
                    delegate: custom.Sweep
                """));

        assertTrue(failure.getMessage()
                          .contains("batch cannot be combined with delegate"),
                failure.getMessage());
    }
}
