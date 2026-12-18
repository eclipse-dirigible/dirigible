/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.i18n;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class CatalogMergeTest {

    @Test
    void the_authors_files_come_after_the_generated_catalog_whatever_their_names_sort_like() {
        assertEquals(List.of("acc.model.json", "acc-chrome.json", "z.json"),
                CatalogMessages.mergeOrder(List.of("z.json", "acc.model.json", "readme.txt", "acc-chrome.json")));
    }

    @Test
    void objects_merge_per_key_and_a_leaf_is_won_by_the_later_file() {
        Map<String, Object> defaults = new LinkedHashMap<>(Map.of("k", "old"));
        Map<String, Object> model = new LinkedHashMap<>(Map.of("t", Map.of("a", "A"), "d", defaults));
        Map<String, Object> target = new LinkedHashMap<>(Map.of("m", model));
        CatalogMessages.deepMerge(target, Map.of("m", Map.of("d", Map.of("k", "new"))));

        assertEquals(Map.of("m", Map.of("t", Map.of("a", "A"), "d", Map.of("k", "new"))), target);
    }
}
