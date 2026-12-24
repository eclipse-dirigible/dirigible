/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.template.service.model;


import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * The fit guards of a child that sum the same rows are answered by one aggregate statement
 * (dirigible #9630).
 */
class RollupFitSetsTest {

    @Test
    void guardsOverOneRelationAndOneFilterAreOneSet() {
        Map<String, Object> debit = fit("Voucher", "DebitTotal", "Debit", null);
        Map<String, Object> credit = fit("Voucher", "CreditTotal", "Credit", null);
        Map<String, Object> held = fit("Voucher", "HeldTotal", "Debit", ".eq(\"Kind\", \"HELD\")");
        Map<String, Object> batch = fit("Batch", "BatchTotal", "Debit", null);

        List<Map<String, Object>> sets = ModelGenerator.rollupFitSets(List.of(debit, held, credit, batch));

        assertEquals(3, sets.size(), sets.toString());
        assertEquals(List.of(debit, credit), sets.get(0)
                                                 .get("fits"));
        assertEquals("\"Debit\", \"Credit\"", sets.get(0)
                                                  .get("sumFieldsJava"));
        assertEquals(".eq(\"Kind\", \"HELD\")", sets.get(1)
                                                    .get("filterChain"));
        assertEquals("matches", sets.get(1)
                                    .get("incomingMatch"));
        assertEquals("Batch", sets.get(2)
                                  .get("fkProperty"));
    }

    /** Two totals of one field ask for its sum once: the store names each sum by its property. */
    @Test
    void aFieldTwoGuardsSumIsAskedForOnce() {
        List<Map<String, Object>> sets =
                ModelGenerator.rollupFitSets(List.of(fit("Voucher", "Total", "Debit", null), fit("Voucher", "Shown", "Debit", null)));

        assertEquals(1, sets.size());
        assertEquals("\"Debit\"", sets.get(0)
                                      .get("sumFieldsJava"));
    }

    /** A capacity guard, or a fit guard whose parent column has no bound, belongs to no set. */
    @Test
    void aGuardWithoutAFitFieldIsLeftOut() {
        Map<String, Object> capacity = fit("Voucher", "Total", "Debit", null);
        capacity.remove("fitField");

        assertTrue(ModelGenerator.rollupFitSets(List.of(capacity))
                                 .isEmpty());
    }

    /**
     * A capacity guard over the rows a fit guard sums reads both guards' fields, once for the two of
     * them (#9525) - unless a status gates it, or its filter is another one.
     */
    @Test
    void aCapacityGuardSharesTheSumsOfTheSameRows() {
        Map<String, Object> capacity = fit("Voucher", null, "Quantity", null);
        capacity.put("capacityField", "MaxQuantity");
        Map<String, Object> gated = fit("Voucher", null, "Weight", null);
        gated.put("capacityField", "MaxWeight");
        gated.put("guardStatusProperty", "Status");
        Map<String, Object> filtered = fit("Voucher", null, "Debit", ".eq(\"Kind\", \"HELD\")");
        filtered.put("capacityField", "MaxHeld");

        List<Map<String, Object>> sets =
                ModelGenerator.rollupFitSets(List.of(capacity, gated, filtered, fit("Voucher", "DebitTotal", "Debit", null)));

        assertEquals(1, sets.size(), sets.toString());
        assertEquals("siblingTotals1", sets.get(0)
                                           .get("sharedTotals"));
        assertEquals("siblingTotals1", capacity.get("sharedTotals"));
        assertEquals("\"Debit\", \"Quantity\"", capacity.get("sumFieldsJava"));
        assertNull(gated.get("sharedTotals"));
        assertNull(filtered.get("sharedTotals"));
    }

    private static Map<String, Object> fit(String relation, String fitField, String ofField, String filterChain) {
        Map<String, Object> fit = new LinkedHashMap<>();
        fit.put("parentEntity", relation);
        fit.put("fkProperty", relation);
        fit.put("fitField", fitField);
        fit.put("ofField", ofField);
        fit.put("childIdField", "Id");
        if (filterChain != null) {
            fit.put("filterChain", filterChain);
            fit.put("incomingMatch", "matches");
        }
        return fit;
    }
}
