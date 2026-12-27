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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.RollupIntent;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * Which statuses a roll-up's {@code status:} may move away from (#9883): the authored
 * {@code statusKeeps}, the parent's lifecycle, and the advisory for a transition the roll-up would
 * undo.
 */
class RollupStatusSupportTest {

    private static final String YAML = """
            name: billing
            entities:
              - name: InvoiceStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Invoice
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal, precision: 18, scale: 2 }
                  - { name: paid,  type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 3 }
              - name: Payment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, required: true }
            rollups:
              - { name: invoicePaid, entity: Payment, via: Invoice, field: paid, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 1 }
            transitions:
              - { name: VoidInvoice, forEntity: Invoice, from: [1, 2, 3], setStatus: 5 }
              - { name: Settle, forEntity: Invoice, from: [1], setStatus: 2 }
              - { name: Issue, forEntity: Invoice, from: [3], setStatus: 4 }
              - { name: Recall, forEntity: Invoice, from: [4], setStatus: 3 }
            seeds:
              - name: invoiceStatuses
                entity: InvoiceStatus
                rows:
                  - { id: 1, name: "Partially paid" }
                  - { id: 2, name: Paid }
                  - { id: 3, name: Draft }
                  - { id: 4, name: Issued }
                  - { id: 5, name: Voided }
            """;

    private static final String LIFECYCLE = """
                lifecycle:
                  edges:
                    - { from: 3, to: [1, 2, 4, 5] }
                    - { from: 4, to: [1, 3] }
                    - { from: 1, to: [2, 5] }
                    - { from: 2, to: [5] }
            """;

    @Test
    void aTransitionIntoAStatusNoTransitionLeavesIsReported() {
        IntentModel model = IntentParser.parse(YAML);

        List<String> advisories = RollupStatusSupport.advisories(model, invoice(model), rollup(model));

        assertEquals(
                List.of("rollup [invoicePaid] moves [Invoice] out of status 5, which transition [VoidInvoice] sets, as soon as a sum"
                        + " it counts changes - list 5 in the roll-up's statusKeeps to leave it alone"),
                advisories, "the void is reported; Issue moves into a status the flow goes on from, Settle into the roll-up's own");
        assertFalse(RollupStatusSupport.followsLifecycle(invoice(model), rollup(model)),
                "without a lifecycle nothing restricts the roll-up");
        assertFalse(RollupStatusSupport.leavesAlone(invoice(model), rollup(model), 5), "an unlisted void is taken over");
    }

    @Test
    void aKeptStatusIsLeftAloneAndNotReported() {
        IntentModel model = IntentParser.parse(YAML.replace("statusWhenPartial: 1 }", "statusWhenPartial: 1, statusKeeps: [5] }"));

        assertTrue(RollupStatusSupport.advisories(model, invoice(model), rollup(model))
                                      .isEmpty());
        assertTrue(RollupStatusSupport.leavesAlone(invoice(model), rollup(model), 5));
        assertFalse(RollupStatusSupport.leavesAlone(invoice(model), rollup(model), 1), "never the roll-up's own status");
    }

    @Test
    void aLifecycleLetsTheRollupMoveOnlyAlongAnEdgeIntoTheStatusItSets() {
        IntentModel model = IntentParser.parse(YAML.replace("""
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 3 }
                """, """
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 3 }
                """ + LIFECYCLE));

        assertTrue(RollupStatusSupport.followsLifecycle(invoice(model), rollup(model)));
        assertEquals(List.of(3), RollupStatusSupport.displaceableInto(invoice(model), rollup(model), 2),
                "only Draft has an edge into Paid");
        assertEquals(List.of(3, 4), RollupStatusSupport.displaceableInto(invoice(model), rollup(model), 1),
                "Draft and Issued have an edge into Partially paid");
        assertTrue(RollupStatusSupport.leavesAlone(invoice(model), rollup(model), 5), "no edge leads from Voided into the roll-up's own");
        assertFalse(RollupStatusSupport.leavesAlone(invoice(model), rollup(model), 4));
        assertEquals(
                List.of("rollup [invoicePaid] follows the lifecycle of [Invoice]: it moves the status into 2 only from [3] and into 1"
                        + " only from [3, 4]; every other status stays while its sum moves"),
                RollupStatusSupport.advisories(model, invoice(model), rollup(model)));
    }

    @Test
    void statusKeepsNamingTheRollupsOwnStatusIsRefused() {
        IntentValidationException refused = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(YAML.replace("statusWhenPartial: 1 }", "statusWhenPartial: 1, statusKeeps: [5, 1] }")));

        assertTrue(refused.getIssues()
                          .stream()
                          .anyMatch(issue -> issue.contains("rollup [invoicePaid] statusKeeps lists 1, which is the roll-up's own")),
                "got " + refused.getIssues());
    }

    @Test
    void statusKeepsWithoutAStatusIsRefused() {
        IntentValidationException refused = assertThrows(IntentValidationException.class, () -> IntentParser.parse(
                YAML.replace(", status: Status, statusWhenFull: 2, statusWhenPartial: 1 }", ", statusKeeps: [5] }")));

        assertTrue(refused.getIssues()
                          .stream()
                          .anyMatch(issue -> issue.contains("rollup [invoicePaid] declares statusKeeps without moving a status")),
                "got " + refused.getIssues());
    }

    private static EntityIntent invoice(IntentModel model) {
        return model.getEntities()
                    .stream()
                    .filter(entity -> "Invoice".equals(entity.getName()))
                    .findFirst()
                    .orElseThrow();
    }

    private static RollupIntent rollup(IntentModel model) {
        return model.getRollups()
                    .get(0);
    }
}
