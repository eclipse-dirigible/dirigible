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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.dirigible.database.persistence.model.PersistenceTableColumnModel;
import org.eclipse.dirigible.database.persistence.model.PersistenceTableModel;
import org.junit.jupiter.api.Test;

class DataTransferColumnTypesTest {

    @Test
    void postgresNativeTypeNamesBecomeTheStandardOnes() {
        PersistenceTableModel table = table(column("a", "int4", 10), column("b", "int8", 19), column("c", "int2", 5),
                column("d", "bool", 1), column("e", "bpchar", 3), column("f", "bytea", 0), column("g", "float8", 17),
                column("h", "timestamptz", 35), column("i", "text", Integer.MAX_VALUE));

        DataTransferColumnTypes.standardize(table);

        assertEquals(List.of("INTEGER", "BIGINT", "SMALLINT", "BOOLEAN", "CHAR", "VARBINARY", "DOUBLE", "TIMESTAMP WITH TIME ZONE", "CLOB"),
                types(table));
    }

    @Test
    void anUnboundedVarcharBecomesACharacterLargeObject() {
        PersistenceTableModel table = table(column("a", "varchar", Integer.MAX_VALUE), column("b", "varchar", 40));

        DataTransferColumnTypes.standardize(table);

        assertEquals(List.of("CLOB", "varchar"), types(table));
    }

    @Test
    void aNumericKeepsItsDeclaredPrecisionAndAnUnconstrainedOneGetsAUsableOne() {
        PersistenceTableColumnModel declared = column("a", "numeric", 12);
        declared.setScale(2);
        PersistenceTableColumnModel unconstrained = column("b", "numeric", 131089);
        PersistenceTableColumnModel noPrecision = column("c", "numeric", 0);
        PersistenceTableModel table = table(declared, unconstrained, noPrecision);

        DataTransferColumnTypes.standardize(table);

        assertEquals("DECIMAL", declared.getType());
        assertEquals(12, declared.getLength());
        assertEquals(2, declared.getScale());
        assertEquals(38, unconstrained.getLength());
        assertEquals(10, unconstrained.getScale());
        assertEquals(38, noPrecision.getLength());
        assertEquals(10, noPrecision.getScale());
    }

    @Test
    void jsonBecomesTextAndATypeWithNoStandardCounterpartIsLeftAsItIs() {
        PersistenceTableModel table = table(column("a", "jsonb", Integer.MAX_VALUE), column("b", "json", Integer.MAX_VALUE),
                column("c", "interval", 0), column("d", "timetz", 0));

        DataTransferColumnTypes.standardize(table);

        assertEquals(List.of("CLOB", "CLOB", "interval", "timetz"), types(table));
    }

    @Test
    void aUuidAndATimestampWithTimeZoneAreSupported() {
        PersistenceTableModel table = table(column("a", "uuid", 0), column("b", "timestamptz", 35));

        DataTransferColumnTypes.standardize(table);

        assertDoesNotThrow(() -> DataTransferColumnTypes.requireSupported(table));
    }

    @Test
    void anUnsupportedTypeIsRefusedNamingTheTableTheColumnAndTheType() {
        PersistenceTableModel table = table(column("a", "int4", 10), column("DURATION", "interval", 0));
        DataTransferColumnTypes.standardize(table);

        IllegalArgumentException refusal =
                assertThrows(IllegalArgumentException.class, () -> DataTransferColumnTypes.requireSupported(table));

        assertEquals("The type interval of column DURATION of table T is not supported for transfer", refusal.getMessage());
    }

    @Test
    void aTimeWithATimeZoneIsRefusedInsteadOfLosingItsOffset() {
        PersistenceTableModel table = table(column("AT", "timetz", 0));
        DataTransferColumnTypes.standardize(table);

        assertThrows(IllegalArgumentException.class, () -> DataTransferColumnTypes.requireSupported(table));
    }

    private static PersistenceTableModel table(PersistenceTableColumnModel... columns) {
        return new PersistenceTableModel("T", new ArrayList<>(List.of(columns)), new ArrayList<>(), new ArrayList<>());
    }

    private static PersistenceTableColumnModel column(String name, String type, int length) {
        return new PersistenceTableColumnModel(name, type, true, false, length, 0);
    }

    private static List<String> types(PersistenceTableModel table) {
        return table.getColumns()
                    .stream()
                    .map(PersistenceTableColumnModel::getType)
                    .toList();
    }

}
