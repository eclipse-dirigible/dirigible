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

import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import org.eclipse.dirigible.database.persistence.model.PersistenceTableColumnModel;
import org.eclipse.dirigible.database.persistence.model.PersistenceTableModel;

/**
 * The precision and scale a decimal column of the target is created with. A database may round a
 * value it cannot hold in the scale of its column, which would make the copy inexact without a
 * word; a value that does not fit fails the table instead.
 *
 * @param precision the number of digits
 * @param scale the number of digits after the decimal point
 */
record NumericLimit(int precision, int scale) {

    /**
     * The limits of the decimal columns of a table, by upper-case column name.
     *
     * @param tableModel the table model, its types already standardized
     * @return the limits
     */
    static Map<String, NumericLimit> of(PersistenceTableModel tableModel) {
        Map<String, NumericLimit> limits = new HashMap<>();
        for (PersistenceTableColumnModel column : tableModel.getColumns()) {
            if ("DECIMAL".equals(column.getType()) && column.getLength() > 0) {
                limits.put(column.getName()
                                 .toUpperCase(Locale.ROOT),
                        new NumericLimit(column.getLength(), column.getScale()));
            }
        }
        return limits;
    }

    /**
     * Fails when the value needs more digits than the column holds.
     *
     * @param value the value
     * @param tableName the table
     * @param columnName the column
     * @throws SQLException when the value does not fit
     */
    void require(BigDecimal value, String tableName, String columnName) throws SQLException {
        BigDecimal significant = value.stripTrailingZeros();
        int digitsAfterPoint = Math.max(significant.scale(), 0);
        int digitsBeforePoint = Math.max(significant.precision() - significant.scale(), 0);
        if (digitsAfterPoint > scale || digitsBeforePoint > precision - scale) {
            throw new SQLException(String.format(
                    "A value of column %s of table %s does not fit DECIMAL(%d,%d), the type the column of the target has, and was not copied "
                            + "to avoid rounding it",
                    columnName, tableName, precision, scale));
        }
    }
}
