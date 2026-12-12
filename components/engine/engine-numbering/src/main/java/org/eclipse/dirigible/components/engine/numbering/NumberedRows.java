/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.numbering;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Where the numbers of a series already live: the table of the numbered entity, its number column
 * and the columns of the relations that partition the series, in the order of the partition value's
 * components (#9322).
 *
 * <p>
 * A partition row is born at the partition's first allocation. When the rows of that partition
 * exist already - the series was partitioned differently before, say {@code per: CashDesk} became
 * {@code per: [CashDesk, Kind]} - the new row continues from the highest number stored in them
 * rather than from the series' base counter, so no number is issued twice and no hand-written
 * migration of the numbering table is needed.
 *
 * <p>
 * The coordinates are written into the SQL, so each must be a plain identifier; the generated
 * repository is the only caller and passes physical names it derived from the model.
 *
 * @param table the numbered entity's table
 * @param numberColumn the column holding the rendered number
 * @param partitionColumns one column per component of the partition value, in order
 */
public record NumberedRows(String table, String numberColumn, List<String> partitionColumns) {

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    /**
     * Validates the coordinates.
     *
     * @throws IllegalArgumentException if a coordinate is not a plain SQL identifier or no partition
     *         column is given
     */
    public NumberedRows {
        requireIdentifier("table", table);
        requireIdentifier("number column", numberColumn);
        if (partitionColumns == null || partitionColumns.isEmpty()) {
            throw new IllegalArgumentException("A partitioned series needs at least one partition column");
        }
        partitionColumns = List.copyOf(partitionColumns);
        partitionColumns.forEach(column -> requireIdentifier("partition column", column));
    }

    private static void requireIdentifier(String what, String value) {
        if (value == null || !IDENTIFIER.matcher(value)
                                        .matches()) {
            throw new IllegalArgumentException("The " + what + " must be a plain SQL identifier, got [" + value + "]");
        }
    }
}
