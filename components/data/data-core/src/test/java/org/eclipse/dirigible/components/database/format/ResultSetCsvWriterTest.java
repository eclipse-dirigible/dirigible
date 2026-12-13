/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.database.format;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Types;

import org.junit.jupiter.api.Test;

class ResultSetCsvWriterTest {

    /**
     * Two columns of one physical name under two labels - a report selecting the ID of a table and of
     * the same table joined again - each export their own value. Read by name, both exported the first
     * column's.
     */
    @Test
    void columnsSharingANameAreReadByPosition() throws Exception {
        ResultSetMetaData metaData = mock(ResultSetMetaData.class);
        when(metaData.getColumnCount()).thenReturn(2);
        when(metaData.getColumnName(1)).thenReturn("ACCOUNT_ID");
        when(metaData.getColumnName(2)).thenReturn("ACCOUNT_ID");
        when(metaData.getColumnType(1)).thenReturn(Types.INTEGER);
        when(metaData.getColumnType(2)).thenReturn(Types.INTEGER);

        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.next()).thenReturn(true, false);
        when(resultSet.getMetaData()).thenReturn(metaData);
        when(resultSet.getObject("ACCOUNT_ID")).thenReturn(2);
        when(resultSet.getObject(1)).thenReturn(2);
        when(resultSet.getObject(2)).thenReturn(4);

        ResultSetCsvWriter writer = new ResultSetCsvWriter();
        writer.setStringified(false);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        writer.write(resultSet, output);

        String[] lines = output.toString(StandardCharsets.UTF_8)
                               .split("\r?\n");
        assertEquals("\"2\",\"4\"", lines[lines.length - 1]);
    }
}
