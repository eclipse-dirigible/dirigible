/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.transfer.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.SQLException;

import org.junit.jupiter.api.Test;

class NumericLimitTest {

    private final NumericLimit limit = new NumericLimit(38, 10);

    @Test
    void aValueThatFitsIsAccepted() {
        assertDoesNotThrow(() -> limit.require(new BigDecimal("12345678901234567890.123456789"), "T", "A"));
        assertDoesNotThrow(() -> limit.require(new BigDecimal("1.5000000000000000000000"), "T", "A"),
                "trailing zeros are not digits the column has to hold");
        assertDoesNotThrow(() -> limit.require(BigDecimal.ZERO, "T", "A"));
        assertDoesNotThrow(() -> limit.require(new BigDecimal("1E+20"), "T", "A"));
    }

    @Test
    void twentyDecimalsDoNotFitAColumnOfTen() {
        SQLException refusal =
                assertThrows(SQLException.class, () -> limit.require(new BigDecimal("1.12345678901234567890"), "T", "AMOUNT"));

        assertTrue(refusal.getMessage()
                          .contains("column AMOUNT of table T"),
                refusal.getMessage());
        assertTrue(refusal.getMessage()
                          .contains("DECIMAL(38,10)"));
    }

    @Test
    void tooManyIntegerDigitsDoNotFit() {
        assertThrows(SQLException.class, () -> limit.require(new BigDecimal("12345678901234567890123456789.5"), "T", "A"));
    }
}
