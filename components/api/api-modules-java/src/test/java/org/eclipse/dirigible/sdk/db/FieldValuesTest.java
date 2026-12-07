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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * dirigible #9009: a prompt's answer is read as its field's type, and one that is not of it is the
 * field's 400 - the platform's sentence for a mistyped body value, naming the field - never the
 * parser's exception.
 */
class FieldValuesTest {

    @Test
    void aValueOfItsTypeIsReadAsTextOrAsItself() {
        assertEquals(new BigDecimal("12.50"), FieldValues.read("12.50", BigDecimal.class, "Amount"));
        assertEquals(new BigDecimal("12.5"), FieldValues.read(12.5d, BigDecimal.class, "Amount"));
        assertEquals(Integer.valueOf(7), FieldValues.read(" 7 ", Integer.class, "ReplacedBy"));
        assertEquals(Integer.valueOf(7), FieldValues.read(7.0d, Integer.class, "ReplacedBy"));
        assertEquals(Long.valueOf(9_000_000_000L), FieldValues.read(9_000_000_000L, Long.class, "Count"));
        assertEquals(Double.valueOf(0.25), FieldValues.read("0.25", Double.class, "Rate"));
        assertEquals(Boolean.TRUE, FieldValues.read(true, Boolean.class, "Paid"));
        assertEquals(Boolean.FALSE, FieldValues.read("False", Boolean.class, "Paid"));
        assertEquals(LocalDate.of(2026, 12, 31), FieldValues.read("2026-12-31", LocalDate.class, "DueDate"));
        assertEquals("12", FieldValues.read(12, String.class, "Reference"));
        assertNull(FieldValues.read(null, BigDecimal.class, "Amount"));
    }

    /** The values of #9009: a string, a boolean, an object, an array for a decimal; no date; no key. */
    @Test
    void aValueOfAnotherTypeIsTheFieldsInvalidValue() {
        assertInvalid("abc", BigDecimal.class);
        assertInvalid(true, BigDecimal.class);
        assertInvalid(Map.of("x", 1), BigDecimal.class);
        assertInvalid(List.of(1), BigDecimal.class);
        assertInvalid("not-a-date", LocalDate.class);
        assertInvalid(20261231, LocalDate.class);
        assertInvalid("abc", Integer.class);
        assertInvalid("99999999999", Integer.class);
        assertInvalid("yes", Boolean.class);
        assertInvalid(1, Boolean.class);
        assertInvalid("1e400", Double.class);
        assertInvalid(Map.of("x", 1), String.class);
    }

    /** A fraction where a whole number goes is refused, not truncated into another record's key. */
    @Test
    void aFractionForAWholeNumberIsRefusedAsSuch() {
        ValidationException refused = assertThrows(ValidationException.class, () -> FieldValues.read(1.5d, Integer.class, "ReplacedBy"));
        assertEquals(FieldValues.WHOLE_NUMBER_KEY, refused.getMessageKey());
        assertEquals("ReplacedBy", refused.getField());
        assertEquals(FieldValues.WHOLE_NUMBER_TEXT, refused.getMessage());
    }

    private static void assertInvalid(Object raw, Class<?> type) {
        ValidationException refused =
                assertThrows(ValidationException.class, () -> FieldValues.read(raw, type, "Field"), String.valueOf(raw));
        assertEquals(FieldValues.INVALID_VALUE_KEY, refused.getMessageKey());
        assertEquals("Field", refused.getField());
        assertEquals(FieldValues.INVALID_VALUE_TEXT, refused.getMessage());
    }
}
