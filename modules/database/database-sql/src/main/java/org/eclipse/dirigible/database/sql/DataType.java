/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.database.sql;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The Enum DataType.
 */
public enum DataType {

    ENUM("ENUM"),

    /** The varchar. */
    VARCHAR("VARCHAR"),

    /** The text. */
    TEXT("TEXT"),

    /** The char. */
    CHAR("CHAR"),

    /** The date. */
    DATE("DATE"),

    /** The seconddate. */
    SECONDDATE("SECONDDATE"),

    /** The time. */
    TIME("TIME"),

    /** The datetime. */
    DATETIME("DATETIME"),

    /** The timestamp. */
    TIMESTAMP("TIMESTAMP"),

    /** The integer. */
    INTEGER("INTEGER"),

    /** The int. */
    INT("INT"),

    /** The int2. */
    INT2("INT2"),

    /** The int4. */
    INT4("INT4"),

    /** The int8. */
    INT8("INT8"),

    /** The tinyint. */
    TINYINT("TINYINT"),

    /** The bigint. */
    BIGINT("BIGINT"),

    /** The smallint. */
    SMALLINT("SMALLINT"),

    /** The real. */
    REAL("REAL"),

    /** The double. */
    DOUBLE("DOUBLE"),

    /** The double precision. */
    DOUBLE_PRECISION("DOUBLE PRECISION"),

    /** The boolean. */
    BOOLEAN("BOOLEAN"),

    /** The bool. */
    BOOL("BOOL"),

    /** The blob. */
    BLOB("BLOB"),

    /** The decimal. */
    DECIMAL("DECIMAL"),

    /** The bit. */
    BIT("BIT"),

    /** The nvarchar. */
    NVARCHAR("NVARCHAR"),

    /** The bpchar. */
    BPCHAR("BPCHAR"),

    /** The float. */
    FLOAT("FLOAT"),

    /** The byte. */
    BYTE("BYTE"),

    /** The nclob. */
    NCLOB("NCLOB"),

    /** The array. */
    ARRAY("ARRAY"),

    /** The varbinary. */
    VARBINARY("VARBINARY"),

    /** The binary varying. */
    BINARY_VARYING("BINARY VARYING"),

    /** The bytea. */
    BYTEA("BYTEA"),

    /** The shorttext. */
    SHORTTEXT("SHORTTEXT"),

    /** The alphanum. */
    ALPHANUM("ALPHANUM"),

    /** The clob. */
    CLOB("CLOB"),

    /** The smalldecimal. */
    SMALLDECIMAL("SMALLDECIMAL"),

    /** The binary. */
    BINARY("BINARY"),

    /** The st point. */
    ST_POINT("ST_POINT"),

    /** The st geometry. */
    ST_GEOMETRY("ST_GEOMETRY"),

    /** The character varying. */
    CHARACTER_VARYING("CHARACTER VARYING"),

    /** The binary large object. */
    BINARY_LARGE_OBJECT("BINARY LARGE OBJECT"),

    /** The character large object. */
    CHARACTER_LARGE_OBJECT("CHARACTER LARGE OBJECT"),

    /** The character. */
    CHARACTER("CHARACTER"),

    /** The nchar. */
    NCHAR("NCHAR"),

    /** The numeric. */
    NUMERIC("NUMERIC"),

    /**
     * The timestamp with time zone - a transfer-only type, see {@link #isTransferOnly()}.
     */
    TIMESTAMP_WITH_TIME_ZONE("TIMESTAMP WITH TIME ZONE", true),

    /** The uuid - a transfer-only type, see {@link #isTransferOnly()}. */
    UUID("UUID", true);

    private static final Logger LOGGER = LoggerFactory.getLogger(DataType.class);

    /** The name. */
    private final String name;

    /** Whether the type is created only by a data transfer, never by a table definition. */
    private final boolean transferOnly;

    /**
     * Instantiates a new data type.
     *
     * @param name the name
     */
    DataType(String name) {
        this(name, false);
    }

    /**
     * Instantiates a new data type.
     *
     * @param name the name
     * @param transferOnly whether only a data transfer creates columns of this type
     */
    DataType(String name, boolean transferOnly) {
        this.name = name;
        this.transferOnly = transferOnly;
    }

    /**
     * Tells whether only a data transfer creates columns of this type. A table definition
     * ({@code .table}, {@code .schema}) cannot declare it: {@link #valueOfByName(String)} does not find
     * it, because the alter path of a republish reads a live column back from the database's JDBC type
     * code, which cannot tell it from the type it is stored as (a UUID is reported as binary, a time
     * zone column as a plain timestamp), so such a table would be created once and refused on every
     * later publish.
     *
     * @return true, if only a data transfer creates columns of this type
     */
    public boolean isTransferOnly() {
        return transferOnly;
    }

    /**
     * Gets the name.
     *
     * @return the name
     */
    public String getName() {
        return this.name;
    }

    /**
     * Value of by name.
     *
     * @param name the name
     * @return the data type
     */
    public static final DataType valueOfByName(String name) {
        for (DataType type : DataType.class.getEnumConstants()) {
            if (!type.transferOnly && type.toString()
                                          .equalsIgnoreCase(name)) {
                return type;
            }
        }

        if (isEnumDataType(name)) {
            LOGGER.debug("Type [{}] will be mapped to [{}]", name, DataType.ENUM);
            return DataType.ENUM;
        }

        throw new IllegalArgumentException("DataType not found: " + name);
    }

    /**
     * Value of by name, the transfer-only types included: what a data transfer creates a table from.
     *
     * @param name the name
     * @return the data type
     */
    public static final DataType valueOfByTransferName(String name) {
        for (DataType type : DataType.class.getEnumConstants()) {
            if (type.transferOnly && type.toString()
                                         .equalsIgnoreCase(name)) {
                return type;
            }
        }
        return valueOfByName(name);
    }

    /**
     * To string.
     *
     * @return the string
     */
    @Override
    public String toString() {
        return name;
    }

    private static boolean isEnumDataType(String name) {
        if (StringUtils.isBlank(name)) {
            return false;
        }

        // more cases may need to be added for different database types
        return name.toLowerCase()
                   .startsWith("enum");
    }

    /**
     * Checks if is of type.
     *
     * @param dataType the data type
     * @return true, if is of type
     */
    public boolean isOfType(String dataType) {
        return name.equalsIgnoreCase(null != dataType ? dataType.trim() : dataType);
    }

}
