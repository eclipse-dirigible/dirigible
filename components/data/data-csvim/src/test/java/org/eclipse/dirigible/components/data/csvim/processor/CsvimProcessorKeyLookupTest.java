/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import org.junit.jupiter.api.Test;

/**
 * A seed row is looked up by its key before it is written, which is how an optional pack skips the
 * rows a tenant already has (#9282). The key is bound as text first; PostgreSQL refuses text for a
 * numeric key column ({@code bigint = character varying}), and the numeric retry used to parse it
 * as an {@code int}, so every key above 2^31 - the {@code long} keys of large reference data - made
 * the lookup, and with it the pack's import, fail there (#9303).
 */
class CsvimProcessorKeyLookupTest {

    private static final String LONG_KEY = "100000068134";

    @Test
    void aKeyBoundAsTextIsQueriedAsItIs() throws SQLException {
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet rows = mock(ResultSet.class);
        when(statement.executeQuery()).thenReturn(rows);

        assertThat(CsvimProcessor.queryByKey(statement, "BG")).isSameAs(rows);
        verify(statement).setString(1, "BG");
    }

    @Test
    void aNumericKeyTheDatabaseRefusesAsTextIsRetriedAsALong() throws SQLException {
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet rows = mock(ResultSet.class);
        when(statement.executeQuery()).thenThrow(new SQLException("operator does not exist: bigint = character varying"))
                                      .thenReturn(rows);

        assertThat(CsvimProcessor.queryByKey(statement, LONG_KEY)).isSameAs(rows);
        verify(statement).setLong(1, Long.parseLong(LONG_KEY));
    }
}
