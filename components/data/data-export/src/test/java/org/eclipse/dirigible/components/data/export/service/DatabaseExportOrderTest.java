/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.export.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

/**
 * A table is exported in the order of its primary key, so that the same rows are the same file.
 */
class DatabaseExportOrderTest {

    private static final String SCHEMA = "TENANT_A";
    private static final String TABLE = "ORDER_ITEM";

    /** The driver lists a key's columns by name; the key's own order is KEY_SEQ. */
    @Test
    void everyColumnOfTheKeyInTheKeysOrder() throws SQLException {
        Connection connection = connectionWithKey(new String[] {"ITEM_NO", "ORDER_UUID"}, new Short[] {2, 1});

        assertEquals(" ORDER BY \"ORDER_UUID\", \"ITEM_NO\"", DatabaseExportService.orderByPrimaryKey(connection, SCHEMA, TABLE));
    }

    /** Only an integer key ordered the export; a text or uuid key left the rows in any order. */
    @Test
    void aKeyOrdersWhateverItsType() throws SQLException {
        Connection connection = connectionWithKey(new String[] {"CODE"}, new Short[] {1});

        assertEquals(" ORDER BY \"CODE\"", DatabaseExportService.orderByPrimaryKey(connection, SCHEMA, TABLE));
    }

    @Test
    void aTableWithoutAKeyHasNoOrder() throws SQLException {
        Connection connection = connectionWithKey(new String[0], new Short[0]);

        assertEquals("", DatabaseExportService.orderByPrimaryKey(connection, SCHEMA, TABLE));
    }

    private static Connection connectionWithKey(String[] columns, Short[] positions) throws SQLException {
        ResultSet keys = mock(ResultSet.class);
        if (columns.length == 0) {
            when(keys.next()).thenReturn(false);
        } else {
            Boolean[] furtherRows = new Boolean[columns.length];
            Arrays.fill(furtherRows, true);
            furtherRows[columns.length - 1] = false;
            when(keys.next()).thenReturn(true, furtherRows);
            when(keys.getString("COLUMN_NAME")).thenReturn(columns[0], Arrays.copyOfRange(columns, 1, columns.length));
            when(keys.getShort("KEY_SEQ")).thenReturn(positions[0], Arrays.copyOfRange(positions, 1, positions.length));
        }
        DatabaseMetaData metaData = mock(DatabaseMetaData.class);
        when(metaData.getPrimaryKeys(null, SCHEMA, TABLE)).thenReturn(keys);
        Connection connection = mock(Connection.class);
        when(connection.getMetaData()).thenReturn(metaData);
        return connection;
    }
}
