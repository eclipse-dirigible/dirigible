/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages.template;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

class TruthinessTest {

    @Test
    void whatIsNotThereIsFalse() {
        assertFalse(Truthiness.of(null));
        assertFalse(Truthiness.of(Boolean.FALSE));
        assertFalse(Truthiness.of(""));
        assertFalse(Truthiness.of(new StringBuilder()));
        assertFalse(Truthiness.of(0));
        assertFalse(Truthiness.of(0L));
        assertFalse(Truthiness.of(0.0));
        assertFalse(Truthiness.of(new BigDecimal("0.00")));
        assertFalse(Truthiness.of(List.of()));
        assertFalse(Truthiness.of(Map.of()));
        assertFalse(Truthiness.of(new String[0]));
        assertFalse(Truthiness.of(new int[0]));
        assertFalse(Truthiness.of(Optional.empty()));
    }

    @Test
    void whatIsThereIsTrue() {
        assertTrue(Truthiness.of(Boolean.TRUE));
        assertTrue(Truthiness.of(" "));
        assertTrue(Truthiness.of("false"));
        assertTrue(Truthiness.of(-1));
        assertTrue(Truthiness.of(0.5));
        assertTrue(Truthiness.of(new BigDecimal("0.01")));
        assertTrue(Truthiness.of(List.of(0)));
        assertTrue(Truthiness.of(Map.of("key", "")));
        assertTrue(Truthiness.of(new int[] {0}));
        assertTrue(Truthiness.of(Optional.of("")));
        assertTrue(Truthiness.of(new Object()));
    }
}
