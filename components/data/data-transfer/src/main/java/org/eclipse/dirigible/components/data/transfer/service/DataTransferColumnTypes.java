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

import java.util.Locale;
import java.util.Map;

import org.eclipse.dirigible.database.persistence.model.PersistenceTableColumnModel;
import org.eclipse.dirigible.database.persistence.model.PersistenceTableModel;

/**
 * Brings the column types a source database reports (its native type names, as PostgreSQL's
 * {@code int4}, {@code numeric} or {@code text}) to the standard ones the table create processor
 * accepts, so a table read from any source can be created in any target.
 */
final class DataTransferColumnTypes {

    /** PostgreSQL reports an unbounded {@code varchar} and {@code text} with this size. */
    private static final int UNBOUNDED_LENGTH = Integer.MAX_VALUE;

    /**
     * PostgreSQL allows a declared precision of at most 1000 digits and reports an unconstrained
     * numeric far above it.
     */
    private static final int MAX_DECLARED_PRECISION = 1000;

    /** The precision a numeric without a declared one is created with. */
    private static final int UNCONSTRAINED_PRECISION = 38;

    /** The scale a numeric without a declared precision is created with. */
    private static final int UNCONSTRAINED_SCALE = 10;

    private static final String CLOB = "CLOB";

    private static final Map<String, String> STANDARD_TYPES = Map.ofEntries(Map.entry("INT2", "SMALLINT"), Map.entry("INT4", "INTEGER"),
            Map.entry("INT8", "BIGINT"), Map.entry("SERIAL", "INTEGER"), Map.entry("BIGSERIAL", "BIGINT"),
            Map.entry("SMALLSERIAL", "SMALLINT"), Map.entry("NUMERIC", "DECIMAL"), Map.entry("BOOL", "BOOLEAN"),
            Map.entry("BPCHAR", "CHAR"), Map.entry("TEXT", CLOB), Map.entry("BYTEA", "VARBINARY"), Map.entry("FLOAT4", "REAL"),
            Map.entry("FLOAT8", "DOUBLE"), Map.entry("TIMESTAMPTZ", "TIMESTAMP WITH TIME ZONE"), Map.entry("TIMETZ", "TIME"),
            Map.entry("JSON", CLOB), Map.entry("JSONB", CLOB));

    private DataTransferColumnTypes() {}

    /**
     * Rewrites the type of every column of the table to its standard name; a type with no standard
     * counterpart is left as it is, so the creation of the table refuses it by name.
     *
     * @param tableModel the table model read from the source
     * @return the same table model
     */
    static PersistenceTableModel standardize(PersistenceTableModel tableModel) {
        for (PersistenceTableColumnModel column : tableModel.getColumns()) {
            standardize(column);
        }
        return tableModel;
    }

    private static void standardize(PersistenceTableColumnModel column) {
        if (column.getType() == null) {
            return;
        }
        String type = column.getType()
                            .trim()
                            .toUpperCase(Locale.ROOT);
        boolean unboundedText = column.getLength() == UNBOUNDED_LENGTH && ("VARCHAR".equals(type) || "CHARACTER VARYING".equals(type));
        if (unboundedText) {
            column.setType(CLOB);
            return;
        }
        String standard = STANDARD_TYPES.getOrDefault(type, "DECIMAL".equals(type) ? type : null);
        if (standard == null) {
            return;
        }
        column.setType(standard);
        if ("DECIMAL".equals(standard) && (column.getLength() < 1 || column.getLength() > MAX_DECLARED_PRECISION)) {
            column.setLength(UNCONSTRAINED_PRECISION);
            column.setScale(UNCONSTRAINED_SCALE);
        }
    }

}
