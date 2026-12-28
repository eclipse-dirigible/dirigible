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

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * A capacity roll-up with a status hands the emitter the column that remembers the status it
 * displaced (#7016), under the same name the EDM generator gives the parent's column - a roll-up
 * without a status hands it nothing, so the emitted compute block stays byte-identical.
 */
class GlueRollupStatusTest {

    private static final String YAML = """
            name: billing
            entities:
              - name: Bill
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: total,   type: decimal, precision: 18, scale: 2 }
                  - { name: paid,    type: decimal, precision: 18, scale: 2 }
                  - { name: balance, type: decimal, precision: 18, scale: 2 }
                  - { name: lines,   type: integer }
                relations:
                  - { name: Status, kind: manyToOne, to: BillStatus }
              - name: BillStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 50 }
              - name: BillPayment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }
            rollups:
              - { name: billPaid, entity: BillPayment, via: Bill, field: paid, op: sum, of: amount,
                  capacity: total, balance: balance, status: Status, statusWhenFull: 2, statusWhenPartial: 1 }
              - { name: billLines, entity: BillPayment, via: Bill, field: lines }
            """;

    @Test
    void aStatusRollupNamesTheDisplacedStatusColumnAndACountRollupDoesNot() {
        IntentModel model = IntentParser.parse(YAML);
        List<Map<String, Object>> rollups = GlueIntentGenerator.buildRollupsForTest(model);

        List<Map<String, Object>> paid = rollups.stream()
                                                .filter(r -> "Paid".equals(r.get("countField")))
                                                .toList();
        List<Map<String, Object>> lines = rollups.stream()
                                                 .filter(r -> "Lines".equals(r.get("countField")))
                                                 .toList();
        assertEquals(4, paid.size());
        assertEquals(4, lines.size());
        assertTrue(paid.stream()
                       .allMatch(r -> "Status".equals(r.get("statusField")) && "DisplacedStatus".equals(r.get("statusDisplacedField"))),
                "every variant of the status roll-up - create, update, delete AND rekey - must relinquish through the same column: "
                        + paid);
        assertTrue(lines.stream()
                        .allMatch(r -> "".equals(r.get("statusField")) && "".equals(r.get("statusDisplacedField"))),
                "a roll-up without a status carries no displaced-status column: " + lines);
    }

    /**
     * A status roll-up that keeps a status also listens on its PARENT's status moves (#9896): an
     * authored move out of a kept status changes no child, so only the "-statusMoved" notice the
     * parent's repository records can hand the parent to the roll-up. The handler is keyed by the
     * parent's id. A roll-up that keeps nothing never leaves money in a status it did not take over, so
     * it has no such handler, and neither has a roll-up without a status.
     */
    @Test
    void aRollupThatKeepsAStatusListensOnItsParentsMovesAndOthersDoNot() {
        List<Map<String, Object>> keeping = GlueIntentGenerator.buildRollupsForTest(
                IntentParser.parse(YAML.replace("statusWhenPartial: 1 }", "statusWhenPartial: 1, statusKeeps: [9] }")));

        List<Map<String, Object>> onParent = keeping.stream()
                                                    .filter(r -> Boolean.TRUE.equals(r.get("onParent")))
                                                    .toList();
        assertEquals(1, onParent.size(), "one parent-side handler, for the status roll-up only: " + onParent);
        assertEquals("Paid", onParent.get(0)
                                     .get("countField"));
        assertEquals("-statusMoved", onParent.get(0)
                                             .get("topicSuffix"));
        assertEquals("Id", onParent.get(0)
                                   .get("parentKey"));
        assertEquals("BillPaymentBillRollupOnParentMove", onParent.get(0)
                                                                  .get("className"));
        assertTrue(GlueIntentGenerator.buildRollupsForTest(IntentParser.parse(YAML))
                                      .stream()
                                      .noneMatch(r -> r.containsKey("onParent")),
                "a roll-up that keeps nothing has no parent-side handler");
    }

    /**
     * A status entity keyed by {@code long} is named to the emitter (#9897), which then writes the
     * seeds as long literals; an integer-keyed one is not, so its descriptor is what it was.
     */
    @Test
    void aLongKeyedStatusIsNamedToTheEmitterAndAnIntegerOneIsNot() {
        List<Map<String, Object>> integerKeyed = GlueIntentGenerator.buildRollupsForTest(IntentParser.parse(YAML));
        List<Map<String, Object>> longKeyed = GlueIntentGenerator.buildRollupsForTest(
                IntentParser.parse(YAML.replace("name: id,   type: integer", "name: id,   type: long")));

        assertTrue(integerKeyed.stream()
                               .noneMatch(r -> r.containsKey("statusKeyType")),
                "an integer-keyed status changes nothing: " + integerKeyed);
        List<Map<String, Object>> paid = longKeyed.stream()
                                                  .filter(r -> "Paid".equals(r.get("countField")))
                                                  .toList();
        assertEquals(4, paid.size());
        assertTrue(paid.stream()
                       .allMatch(r -> "long".equals(r.get("statusKeyType"))),
                "every variant of the status roll-up writes long seeds: " + longKeyed);
        assertTrue(longKeyed.stream()
                            .filter(r -> "Lines".equals(r.get("countField")))
                            .noneMatch(r -> r.containsKey("statusKeyType")),
                "a roll-up without a status has no status key: " + longKeyed);
    }

    /**
     * Naming only one of the two seeds is valid (#7941): the roll-up owns that band alone, and the
     * other key reaches the emitter empty, which the emitter leaves out instead of splicing it in.
     */
    @Test
    void aStatusRollupMayNameOnlyTheFullSeed() {
        IntentModel model = IntentParser.parse(YAML.replace("statusWhenFull: 2, statusWhenPartial: 1", "statusWhenFull: 2"));
        Map<String, Object> paid = GlueIntentGenerator.buildRollupsForTest(model)
                                                      .stream()
                                                      .filter(r -> "Paid".equals(r.get("countField")))
                                                      .findFirst()
                                                      .orElseThrow();
        assertEquals("2", paid.get("statusWhenFull"));
        assertEquals("", paid.get("statusWhenPartial"));
    }

    /** A status with no seed at all has nothing to set, so the parser refuses it by name. */
    @Test
    void aStatusRollupWithNoSeedIsRefused() {
        IntentValidationException ex = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(YAML.replace(", statusWhenFull: 2, statusWhenPartial: 1", "")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains(
                             "rollup [billPaid] declares status [Status] but neither statusWhenFull nor statusWhenPartial")),
                "got: " + ex.getIssues());
    }

    /** Payments and credit notes on the one status relation of a bill, each with its own seeds. */
    private static final String TWO_ON_ONE_STATUS = """
            name: billing
            entities:
              - name: Bill
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: total,    type: decimal, precision: 18, scale: 2 }
                  - { name: paid,     type: decimal, precision: 18, scale: 2 }
                  - { name: credited, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: BillStatus }
              - name: BillStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 50 }
              - name: BillPayment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, required: true }
              - name: Bill_Credit
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, required: true }
            rollups:
              - { name: billPaid, entity: BillPayment, via: Bill, field: paid, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 1 }
              - { name: billCredited, entity: Bill_Credit, via: Bill, field: credited, op: sum, of: amount,
                  capacity: total, status: Status, statusWhenFull: 7, statusWhenPartial: 6 }
            """;

    /**
     * Two status roll-ups on one status relation leave each other's statuses alone (#9978): each lists
     * the other's seeds among the statuses it keeps, so neither takes the other's status over and
     * records it as displaced - and each listens on the parent's moves, since an authored move out of
     * the other's status is a moment to take over.
     */
    @Test
    void twoStatusRollupsOnOneStatusKeepEachOthersStatuses() {
        List<Map<String, Object>> rollups = GlueIntentGenerator.buildRollupsForTest(IntentParser.parse(TWO_ON_ONE_STATUS));

        assertTrue(rollups.stream()
                          .filter(r -> "Paid".equals(r.get("countField")))
                          .allMatch(r -> List.of("7", "6")
                                             .equals(r.get("statusKeeps"))),
                "payments keep the credit notes' statuses: " + rollups);
        assertTrue(rollups.stream()
                          .filter(r -> "Credited".equals(r.get("countField")))
                          .allMatch(r -> List.of("2", "1")
                                             .equals(r.get("statusKeeps"))),
                "credit notes keep the payments' statuses: " + rollups);
        assertEquals(List.of("BillPaymentBillRollupOnParentMove", "Bill_CreditBillRollupOnParentMove"), rollups.stream()
                                                                                                               .filter(r -> Boolean.TRUE.equals(
                                                                                                                       r.get("onParent")))
                                                                                                               .map(r -> r.get("className"))
                                                                                                               .toList());
    }

    /** A seed both roll-ups set could be left alone by neither (#9978), so the parser names both. */
    @Test
    void twoStatusRollupsOnOneStatusMayNotShareASeed() {
        IntentValidationException ex = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(TWO_ON_ONE_STATUS.replace("statusWhenFull: 7", "statusWhenFull: 2")));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.startsWith("rollups [billPaid] and [billCredited] both set status 2 of [Bill.Status]")),
                "got: " + ex.getIssues());
    }
}
