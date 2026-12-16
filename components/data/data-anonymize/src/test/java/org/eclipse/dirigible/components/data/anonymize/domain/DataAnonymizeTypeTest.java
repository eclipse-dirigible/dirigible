/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.anonymize.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DataAnonymizeTypeTest {

    @Test
    void everyTypeCarriesItsOwnName() {
        for (DataAnonymizeType type : DataAnonymizeType.values()) {
            assertEquals(type.name(), type.getValue(), "value of " + type);
        }
    }

    @Test
    void everyValueIsDistinctAndResolvesBackToItsConstant() {
        Set<String> values = new HashSet<>();
        for (DataAnonymizeType type : DataAnonymizeType.values()) {
            assertTrue(values.add(type.getValue()), "duplicate value " + type.getValue());
            assertEquals(type, DataAnonymizeType.valueOf(type.getValue()));
        }
        assertEquals(DataAnonymizeType.values().length, values.size());
    }

    @Test
    void lastNameIsNotFirstName() {
        assertEquals("LAST_NAME", DataAnonymizeType.LAST_NAME.getValue());
        assertEquals(DataAnonymizeType.LAST_NAME, DataAnonymizeType.valueOf("LAST_NAME"));
        assertTrue(Arrays.asList(DataAnonymizeType.values())
                         .contains(DataAnonymizeType.LAST_NAME));
    }
}
