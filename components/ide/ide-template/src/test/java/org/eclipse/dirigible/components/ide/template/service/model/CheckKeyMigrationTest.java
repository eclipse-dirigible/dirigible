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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * dirigible #9492: a language catalog translated under the positional keys a check had follows the
 * check to the key naming what it is about, when the old key's English text is the one the model
 * now writes under exactly one new key; anything else stays and is reported.
 */
class CheckKeyMigrationTest {

    /** The en-US checks the previous Generate wrote, under positional keys. */
    private static final Map<String, Object> PREVIOUS = linked( //
            "Order_compare_0", "Quantity must be positive", //
            "Order_compare_1", "Discount is at most 100", //
            "Order_itemsCompare_2_one", "{count} line at price zero", //
            "Order_itemsCompare_2_other", "{count} lines at price zero");

    /** The en-US checks this Generate writes: a check inserted first, the others keyed by subject. */
    private static final Map<String, Object> WRITTEN = linked( //
            "Order_compare_price_gt", "Price must be positive", //
            "Order_compare_quantity_gt", "Quantity must be positive", //
            "Order_compare_discount_le", "Discount is at most 100", //
            "Order_itemsCompare_price_gt_one", "{count} line at price zero", //
            "Order_itemsCompare_price_gt_other", "{count} lines at price zero");

    @Test
    void eachTranslationFollowsItsCheckToTheKeyNamingWhatItIsAbout() {
        Map<String, Object> bg = linked( //
                "Order_compare_0", "Количеството трябва да е положително", //
                "Order_compare_1", "Отстъпката е най-много 100", //
                "Order_itemsCompare_2_one", "{count} ред с нулева цена", //
                "Order_itemsCompare_2_other", "{count} реда с нулева цена");

        CheckKeyMigration.Result result = CheckKeyMigration.migrate(bg, PREVIOUS, WRITTEN);

        assertTrue(result.changed());
        assertEquals(List.of(), result.kept());
        assertEquals(linked( //
                "Order_compare_quantity_gt", "Количеството трябва да е положително", //
                "Order_compare_discount_le", "Отстъпката е най-много 100", //
                "Order_itemsCompare_price_gt_one", "{count} ред с нулева цена", //
                "Order_itemsCompare_price_gt_other", "{count} реда с нулева цена"), bg);
        assertFalse(bg.containsKey("Order_compare_price_gt"), "the new check is the translator's to write");
    }

    @Test
    void aTranslationWhoseEnglishChangedIsKeptAndReported() {
        Map<String, Object> previous = new LinkedHashMap<>(PREVIOUS);
        previous.put("Order_compare_1", "Discount is at most 50");
        Map<String, Object> bg = linked("Order_compare_1", "Отстъпката е най-много 50");

        CheckKeyMigration.Result result = CheckKeyMigration.migrate(bg, previous, WRITTEN);

        assertFalse(result.changed());
        assertEquals(List.of("Order_compare_1"), result.kept());
        assertEquals(linked("Order_compare_1", "Отстъпката е най-много 50"), bg);
    }

    @Test
    void aKeyTheModelStillWritesAndAnAuthoredKeyAreLeftAlone() {
        Map<String, Object> written = new LinkedHashMap<>(WRITTEN);
        written.put("Order_duplicate_0", "Same order");
        Map<String, Object> bg = linked("Order_duplicate_0", "Същата поръчка", "Order_highDiscount", "Голяма отстъпка");

        CheckKeyMigration.Result result = CheckKeyMigration.migrate(bg, PREVIOUS, written);

        assertFalse(result.changed());
        assertEquals(List.of(), result.kept(), "a positional key still written, and a key of an id, are no orphans");
    }

    private static Map<String, Object> linked(Object... keysAndValues) {
        if (keysAndValues.length % 2 != 0) {
            throw new IllegalArgumentException("keys and values come in pairs");
        }
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }
}
