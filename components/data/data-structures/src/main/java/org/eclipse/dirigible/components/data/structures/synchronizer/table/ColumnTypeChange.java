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

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.eclipse.dirigible.database.sql.DataType;
import org.eclipse.dirigible.database.sql.DataTypeUtils;
import org.eclipse.dirigible.database.sql.ISqlKeywords;

/**
 * How the type a model declares for an existing column relates to the type the database holds
 * (#9274), within the three families whose members differ only in capacity: the integers
 * ({@code SMALLINT} &lt; {@code INTEGER} &lt; {@code BIGINT}), {@code VARCHAR} by length and
 * {@code DECIMAL} by precision and scale. A declared type that holds every value the live one can
 * hold, and more, is a {@link Kind#WIDENING}; a large-text type declared for a bounded
 * {@code VARCHAR} is a {@link Kind#LARGE_TEXT_WIDENING} (#9910); one that cannot hold every live
 * value is a {@link Kind#NARROWING} (or a {@link Kind#FRACTION_NARROWING} when it drops only
 * fraction digits). Anything else - the same capacity, a capacity the model does not declare, types
 * of different families - is {@link Kind#NONE}, left to the rest of the alter path.
 *
 * @param kind the relation
 * @param live the live type, as a person reads it ({@code VARCHAR(20)})
 * @param declared the declared type, as a person reads it
 * @param arguments the declared length, or precision and scale, in brackets - empty for an integer
 */
record ColumnTypeChange(Kind kind, String live, String declared, String arguments) {

    /** How the declared type relates to the live one. */
    enum Kind {
        /** Nothing for the type families this record knows. */
        NONE,
        /** The declared type holds every live value and more. */
        WIDENING,
        /** The declared type cannot hold every value the live one can. */
        NARROWING,
        /**
         * The declared decimal keeps every digit left of the decimal point and drops only fraction digits:
         * it holds every live value that has no fraction beyond the declared scale.
         */
        FRACTION_NARROWING,
        /**
         * The declared type is a large-text one ({@code CLOB}, {@code TEXT}) and the live column a bounded
         * {@code VARCHAR} (#9910): applied where the database can widen in place, and otherwise kept as it
         * is, as every character column was before.
         */
        LARGE_TEXT_WIDENING
    }

    /** The integer types by capacity, as {@link DataTypeUtils#getUnifiedDatabaseType} names them. */
    private static final List<String> INTEGERS =
            List.of(DataType.SMALLINT.toString(), DataType.INTEGER.toString(), DataType.BIGINT.toString());

    /** The model types created with a length the database keeps as a {@code VARCHAR}. */
    private static final Set<DataType> VARYING_CHARACTERS = Set.of(DataType.VARCHAR, DataType.NVARCHAR, DataType.CHARACTER_VARYING);

    /** The model types created with a precision and scale the database keeps as a {@code DECIMAL}. */
    private static final Set<DataType> DECIMALS = Set.of(DataType.DECIMAL, DataType.NUMERIC);

    /**
     * The model types the database keeps as a large text: {@code CLOB}, or {@code TEXT} on PostgreSQL.
     */
    private static final Set<DataType> LARGE_TEXTS = Set.of(DataType.CLOB, DataType.NCLOB, DataType.CHARACTER_LARGE_OBJECT, DataType.TEXT);

    /**
     * The smallest size a database reports for a character column without a bound, which its driver
     * reports as a {@code VARCHAR}: Snowflake reports its {@code CLOB} as {@code VARCHAR(16777216)}, H2
     * creates a {@code TEXT} as a {@code VARCHAR} of 1 000 000 000, and PostgreSQL reports its
     * {@code TEXT} as {@link Integer#MAX_VALUE}. Below it, a column is one a widening would grow.
     */
    private static final int UNBOUNDED = 16_777_216;

    /** A length, precision or scale the create path renders into the DDL as it is. */
    private static final Pattern DIGITS = Pattern.compile("\\d{1,9}");

    private static final ColumnTypeChange UNCHANGED = new ColumnTypeChange(Kind.NONE, "", "", "");

    /**
     * Whether a declared type is one the database keeps as a large text.
     *
     * @param type the declared type
     * @return whether it is {@code CLOB}, {@code TEXT} or one of their synonyms
     */
    static boolean isLargeText(DataType type) {
        return LARGE_TEXTS.contains(type);
    }

    /**
     * Compares a live column with its declaration.
     *
     * @param liveType the live type, as {@link DataTypeUtils#getDatabaseTypeName} names the JDBC type
     * @param liveSize the live length, or precision ({@code COLUMN_SIZE})
     * @param liveScale the live scale ({@code DECIMAL_DIGITS})
     * @param type the declared type
     * @param length the declared length, {@code null} when none
     * @param precision the declared precision, {@code null} when none
     * @param scale the declared scale, {@code null} when none
     * @return the relation
     */
    static ColumnTypeChange of(String liveType, int liveSize, int liveScale, DataType type, String length, String precision, String scale) {
        String unifiedLive = DataTypeUtils.getUnifiedDatabaseType(liveType);
        String unifiedDeclared = DataTypeUtils.getUnifiedDatabaseType(type.toString());
        if (INTEGERS.contains(unifiedLive) && INTEGERS.contains(unifiedDeclared)) {
            int order = Integer.compare(INTEGERS.indexOf(unifiedDeclared), INTEGERS.indexOf(unifiedLive));
            return order == 0 ? UNCHANGED
                    : new ColumnTypeChange(order > 0 ? Kind.WIDENING : Kind.NARROWING, unifiedLive, unifiedDeclared, "");
        }
        if (DataType.VARCHAR.toString()
                            .equals(unifiedLive)
                && VARYING_CHARACTERS.contains(type)) {
            int declaredLength = declaredSize(length);
            if (declaredLength <= 0 || declaredLength == liveSize) {
                return UNCHANGED;
            }
            String arguments = ISqlKeywords.OPEN + declaredLength + ISqlKeywords.CLOSE;
            return new ColumnTypeChange(declaredLength > liveSize ? Kind.WIDENING : Kind.NARROWING,
                    unifiedLive + ISqlKeywords.OPEN + liveSize + ISqlKeywords.CLOSE, unifiedLive + arguments, arguments);
        }
        if (DataType.DECIMAL.toString()
                            .equals(unifiedLive)
                && DECIMALS.contains(type)) {
            int declaredPrecision = declaredSize(precision);
            int declaredScale = declaredSize(scale);
            if (declaredPrecision <= 0 || declaredScale < 0 || (declaredPrecision == liveSize && declaredScale == liveScale)) {
                return UNCHANGED;
            }
            // every live value fits when neither the fraction nor the whole part loses a digit
            boolean wholePartHolds = declaredPrecision - declaredScale >= liveSize - liveScale;
            boolean holdsEveryValue = declaredScale >= liveScale && wholePartHolds;
            Kind kind = holdsEveryValue ? Kind.WIDENING : wholePartHolds ? Kind.FRACTION_NARROWING : Kind.NARROWING;
            String arguments = ISqlKeywords.OPEN + declaredPrecision + "," + declaredScale + ISqlKeywords.CLOSE;
            return new ColumnTypeChange(kind, DataType.DECIMAL + ISqlKeywords.OPEN + liveSize + "," + liveScale + ISqlKeywords.CLOSE,
                    DataType.DECIMAL + arguments, arguments);
        }
        if (DataType.VARCHAR.toString()
                            .equals(unifiedLive)
                && LARGE_TEXTS.contains(type) && liveSize > 0 && liveSize < UNBOUNDED) {
            return new ColumnTypeChange(Kind.LARGE_TEXT_WIDENING, unifiedLive + ISqlKeywords.OPEN + liveSize + ISqlKeywords.CLOSE,
                    type.toString(), "");
        }
        return UNCHANGED;
    }

    /**
     * A declared length, precision or scale.
     *
     * @param value the value as the model carries it
     * @return the number, or -1 when the model declares none - or something no table was created with
     */
    private static int declaredSize(String value) {
        if (value == null || !DIGITS.matcher(value.trim())
                                    .matches()) {
            return -1;
        }
        return Integer.parseInt(value.trim());
    }
}
