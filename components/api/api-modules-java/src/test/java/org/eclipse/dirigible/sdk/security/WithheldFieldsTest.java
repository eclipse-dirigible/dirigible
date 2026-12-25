/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

/**
 * A record answered to a caller carries no value its entity's own rule withholds from them.
 */
class WithheldFieldsTest {

    /** An entity withholding its margin, as a generated one with a {@code visibleTo:} field does. */
    public static class Quote {
        public static final String KIND = "quote";
        public Integer Id;
        public String Title;
        public BigDecimal Margin;

        public static boolean isWithheldFromCaller(String property) {
            return switch (property) {
                case "Margin" -> true;
                default -> false;
            };
        }
    }

    /** An entity with no read-scoped property declares no rule. */
    public static class Unit {
        public String Name;
    }

    /** A rule over a property that cannot be emptied. */
    public static class Counter {
        public int Count;

        public static boolean isWithheldFromCaller(String property) {
            return "Count".equals(property);
        }
    }

    @Test
    void empties_the_withheld_properties_and_keeps_the_rest() {
        Quote quote = new Quote();
        quote.Id = 1;
        quote.Title = "Q1";
        quote.Margin = new BigDecimal("31.50");

        assertSame(quote, WithheldFields.redact(quote));

        assertEquals(1, quote.Id);
        assertEquals("Q1", quote.Title);
        assertNull(quote.Margin);
        assertEquals("quote", Quote.KIND);
    }

    @Test
    void an_entity_without_a_rule_withholds_nothing() {
        Unit unit = new Unit();
        unit.Name = "kg";

        WithheldFields.redact(unit);

        assertEquals("kg", unit.Name);
    }

    @Test
    void no_record_is_no_record() {
        assertNull(WithheldFields.redact(null));
    }

    @Test
    void a_withheld_property_that_cannot_be_emptied_is_refused() {
        Counter counter = new Counter();
        counter.Count = 3;

        assertThrows(IllegalStateException.class, () -> WithheldFields.redact(counter));
    }

    @Test
    void the_rule_is_asked_of_one_property_without_a_record() {
        assertTrue(WithheldFields.isWithheld(Quote.class, "Margin"));
        assertFalse(WithheldFields.isWithheld(Quote.class, "Title"));
        assertFalse(WithheldFields.isWithheld(Unit.class, "Name"));
    }
}
