/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The intent field's {@code normalize:} step (issue #7726). */
class NormalizeTest {

    @Test
    void a_pasted_phone_is_stored_without_its_separators() {
        assertEquals("+359898123456", Normalize.apply("+359 898 123 456", false, " -()", null));
        assertEquals("+359898123456", Normalize.apply("+359-898-123-456", false, " -()", null));
        assertEquals("+35929876543", Normalize.apply("+359 (2) 987-6543", false, " -()", null));
    }

    @Test
    void trim_strip_and_case_run_in_that_order() {
        assertEquals("BG80BNBG96611020345678", Normalize.apply("  bg80 bnbg 9661 1020 3456 78 ", true, " ", "upper"));
        assertEquals("ab-c", Normalize.apply("  AB-C  ", true, null, "lower"));
        assertEquals("x y", Normalize.apply("  x y  ", true, "", null));
    }

    @Test
    void nothing_declared_leaves_the_value_alone_and_null_stays_null() {
        assertEquals(" a b ", Normalize.apply(" a b ", false, null, null));
        assertNull(Normalize.apply(null, true, " ", "upper"));
    }

    /**
     * A blank result is stored as null under {@code emptyToNull}, after the other transforms (#8492).
     */
    @Test
    void empty_to_null_stores_a_blank_result_as_null() {
        assertNull(Normalize.apply("", false, null, null, true));
        assertNull(Normalize.apply("   ", true, null, null, true));
        assertNull(Normalize.apply("\u00a0\u200b", false, null, null, true));
        assertNull(Normalize.apply(" - ", false, "-", "upper", true));
        assertEquals("AB", Normalize.apply(" ab ", true, null, "upper", true));
        assertEquals("", Normalize.apply("", false, null, null, false));
    }

    /**
     * A national or {@code 00}-prefixed number gets its international form after the strip (#8920);
     * what matches no rule is left for the pattern.
     */
    @Test
    void a_dial_prefix_rewrites_a_national_number_to_its_international_form() {
        for (String typed : new String[] {"0898123456", "00359898123456", "+359898123456", "0898 123 456", "0898 123-456"}) {
            assertEquals("+359898123456", Normalize.apply(typed, false, " -.()", null, false, "+359"), typed);
        }
        assertEquals("+49301234567", Normalize.apply("+49 30 1234567", false, " -.()", null, false, "+359"));
        assertEquals("12345", Normalize.apply("12345", false, " -.()", null, false, "+359"));
        assertEquals("", Normalize.apply("", false, null, null, false, "+359"));
        assertEquals("   ", Normalize.apply("   ", false, null, null, false, "+359"));
        assertNull(Normalize.apply("   ", true, null, null, true, "+359"));
        assertNull(Normalize.apply(null, false, " ", null, false, "+359"));
        assertEquals("0898123456", Normalize.apply("0898123456", false, null, null, false, null), "no prefix, no rewrite");
    }

    @Test
    void stripping_works_on_code_points_outside_the_basic_plane() {
        assertEquals("ab", Normalize.apply("a😀b", false, "😀", null));
    }

    /** A value that only looks empty is no value (issue #8110). */
    @Test
    void unicode_spaces_and_zero_width_characters_are_blank() {
        for (String blank : new String[] {"", " \t\n", " ", "   ", "​", "‌‍", "﻿", "  　"}) {
            assertTrue(Normalize.isBlank(blank), "blank: " + blank.codePoints()
                                                                  .boxed()
                                                                  .toList());
            assertEquals("", Normalize.trim(blank));
        }
        assertTrue(Normalize.isBlank(null));
        assertNull(Normalize.trim(null));
        assertFalse(Normalize.isBlank(" x​"));
        assertEquals("a b", Normalize.trim("​  a b\t﻿"));
    }
}
