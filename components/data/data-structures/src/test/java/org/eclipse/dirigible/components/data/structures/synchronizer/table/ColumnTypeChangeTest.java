/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer.table;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.eclipse.dirigible.database.sql.DataType;
import org.junit.jupiter.api.Test;

/**
 * How a large-text declaration relates to a live character column (#9910).
 */
class ColumnTypeChangeTest {

    @Test
    void aBoundedVarcharDeclaredALargeTextIsALargeTextWidening() {
        ColumnTypeChange change = ColumnTypeChange.of("VARCHAR", 255, 0, DataType.CLOB, null, null, null);

        assertEquals(ColumnTypeChange.Kind.LARGE_TEXT_WIDENING, change.kind());
        assertEquals("VARCHAR(255)", change.live());
        assertEquals("CLOB", change.declared());
        assertEquals("", change.arguments());
        assertEquals(ColumnTypeChange.Kind.LARGE_TEXT_WIDENING,
                ColumnTypeChange.of("CHARACTER VARYING", 255, 0, DataType.TEXT, null, null, null)
                                .kind());
    }

    /**
     * PostgreSQL's TEXT, the large text a CLOB is created as there, reads back as an unbounded VARCHAR;
     * H2 creates a TEXT as its largest VARCHAR, Snowflake reports a CLOB as one - none is widened again
     * on every alter.
     */
    @Test
    void anUnboundedVarcharIsAlreadyALargeText() {
        assertEquals(ColumnTypeChange.Kind.NONE, ColumnTypeChange.of("VARCHAR", Integer.MAX_VALUE, 0, DataType.CLOB, null, null, null)
                                                                 .kind());
        assertEquals(ColumnTypeChange.Kind.NONE, ColumnTypeChange.of("VARCHAR", 1_000_000_000, 0, DataType.TEXT, null, null, null)
                                                                 .kind());
        assertEquals(ColumnTypeChange.Kind.NONE, ColumnTypeChange.of("VARCHAR", 16_777_216, 0, DataType.CLOB, null, null, null)
                                                                 .kind(),
                "Snowflake reports its CLOB so");
    }

    @Test
    void aLargeTextDeclaredAVarcharIsLeftToTheRestOfTheAlterPath() {
        assertEquals(ColumnTypeChange.Kind.NONE, ColumnTypeChange.of("CLOB", 1_000_000_000, 0, DataType.VARCHAR, "255", null, null)
                                                                 .kind());
    }
}
