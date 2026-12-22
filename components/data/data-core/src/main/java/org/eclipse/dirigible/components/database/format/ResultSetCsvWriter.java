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

import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLXML;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.QuoteMode;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.ClassUtils;
import org.postgresql.util.PGobject;

/**
 * Writes a result set as CSV, in UTF-8.
 *
 * <p>
 * Not stringified - what every export asks for - the file holds each value <b>exactly</b>, in the
 * form the CSV import reads back: binary and character large objects as Base64 (of the bytes, and
 * of the text's UTF-8), a {@code uuid} as its text, a date-time without a zone as the local
 * date-time the column holds and one with a zone as an instant with its offset, so that the file
 * means the same on an instance in another time zone. A value this writer has no exact form for
 * fails the write and names its column; it is never written as an empty field.
 *
 * <p>
 * A row that cannot be read or written fails the write. Nothing is swallowed: a file that ends
 * early would be taken for the whole table.
 */
public class ResultSetCsvWriter extends AbstractResultSetWriter<String> {

    /**
     * The type name PostgreSQL gives a time stamp with a zone, which its driver reports as a plain one.
     */
    private static final String POSTGRESQL_TIMESTAMP_WITH_ZONE = "timestamptz";

    /** The type name of a uuid column, on every database that has the type. */
    private static final String UUID_TYPE = "uuid";

    /** How many bytes a uuid is. */
    private static final int UUID_BYTES = 16;

    /**
     * The date and the time of day of a local date-time; its fraction follows, as short as it is exact.
     * The year is the proleptic one ({@code uuuu}), as {@link java.time.LocalDate#toString()} writes a
     * date: a year before 1 is negative ({@code -0043} for 44 BC) and one after 9999 carries its
     * {@code +}. The year of the era ({@code yyyy}) wrote 44 BC as {@code 0044}, which an import read
     * as 44 AD.
     */
    private static final DateTimeFormatter LOCAL_DATE_TIME_SECONDS = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss");

    /** The limited. */
    private boolean limited = true;

    /** The stringify. */
    private boolean stringify = true;

    /**
     * Checks if is stringified.
     *
     * @return true, if is stringified
     */
    @Override
    public boolean isStringified() {
        return stringify;
    }

    /**
     * Sets the stringified.
     *
     * @param stringify the new stringified
     */
    @Override
    public void setStringified(boolean stringify) {
        this.stringify = stringify;
    }

    /**
     * Write.
     *
     * @param resultSet the result set
     * @param output the output
     * @throws Exception when a row cannot be read or written, or a value has no exact form
     */
    @Override
    public void write(ResultSet resultSet, OutputStream output) throws Exception {
        OutputStreamWriter sw = new OutputStreamWriter(output, StandardCharsets.UTF_8);

        ResultSetMetaData resultSetMetaData = resultSet.getMetaData();
        int columns = resultSetMetaData.getColumnCount();

        List<String> names = new ArrayList<>();
        for (int i = 1; i <= columns; i++) {
            names.add(resultSetMetaData.getColumnName(i));
        }

        if (!resultSet.next()) {
            sw.write(String.join(",", names));
            sw.flush();
            return;
        }

        // export csv format must be aligned with the used import csv format
        CSVFormat csvFormat = CSVFormat.DEFAULT.builder()
                                               .setHeader(names.toArray(String[]::new))
                                               .setQuoteMode(QuoteMode.ALL_NON_NULL)
                                               .get();
        // not closed: closing the printer would close the caller's output
        CSVPrinter printer = new CSVPrinter(sw, csvFormat);
        int count = 0;
        do {
            List<Object> values = new ArrayList<>(columns);
            for (int i = 1; i <= columns; i++) {
                values.add(value(resultSet, resultSetMetaData, i));
            }
            printer.printRecord(values);

            if (this.isLimited() && (++count > getLimit())) {
                break;
            }
        } while (resultSet.next());
        printer.flush();
    }

    private Object value(ResultSet resultSet, ResultSetMetaData metaData, int column) throws Exception {
        int type = metaData.getColumnType(column);
        if (!stringify && UUID_TYPE.equalsIgnoreCase(metaData.getColumnTypeName(column))) {
            return uuid(resultSet, metaData, column);
        }
        switch (type) {
            case Types.BLOB:
            case Types.BINARY:
            case Types.LONGVARBINARY:
            case Types.VARBINARY:
                return binary(resultSet, column);
            case Types.CLOB:
            case Types.LONGVARCHAR:
                return characters(resultSet, column);
            case Types.NCLOB:
            case Types.LONGNVARCHAR:
                // the CSV import binds these as plain text
                return stringify ? plain(resultSet, column) : resultSet.getString(column);
            case Types.OTHER:
                return other(resultSet, metaData, column);
            case Types.TIMESTAMP:
                if (stringify) {
                    return plain(resultSet, column);
                }
                return POSTGRESQL_TIMESTAMP_WITH_ZONE.equalsIgnoreCase(metaData.getColumnTypeName(column)) ? instant(resultSet, column)
                        : localDateTime(resultSet, column);
            case Types.TIMESTAMP_WITH_TIMEZONE:
                return stringify ? plain(resultSet, column) : instant(resultSet, column);
            case Types.DATE:
                return stringify ? plain(resultSet, column) : localDate(resultSet, column);
            default:
                return plain(resultSet, metaData, column);
        }
    }

    /**
     * A uuid as its text, whatever the driver reports the column as: PostgreSQL says
     * {@code Types.OTHER}, H2 {@code Types.BINARY} - which would write its sixteen bytes.
     */
    private static Object uuid(ResultSet resultSet, ResultSetMetaData metaData, int column) throws SQLException {
        Object value = resultSet.getObject(column);
        if (value == null) {
            return null;
        }
        if (value instanceof UUID || value instanceof String) {
            return value.toString();
        }
        if (value instanceof byte[] bytes && bytes.length == UUID_BYTES) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            return new UUID(buffer.getLong(), buffer.getLong()).toString();
        }
        throw noExactForm(metaData, column, value);
    }

    private Object binary(ResultSet resultSet, int column) throws Exception {
        try (InputStream is = resultSet.getBinaryStream(column)) {
            if (is == null) {
                return stringify ? "[NULL]" : null;
            }
            if (stringify) {
                return "[BLOB]";
            }
            return Base64.getEncoder()
                         .encodeToString(IOUtils.toByteArray(is));
        }
    }

    /** A character large object: Base64 of its text in UTF-8, the form the CSV import decodes. */
    private Object characters(ResultSet resultSet, int column) throws Exception {
        try (Reader reader = resultSet.getCharacterStream(column)) {
            if (reader == null) {
                return stringify ? "[NULL]" : null;
            }
            if (stringify) {
                return "[CLOB]";
            }
            return Base64.getEncoder()
                         .encodeToString(IOUtils.toString(reader)
                                                .getBytes(StandardCharsets.UTF_8));
        }
    }

    private Object other(ResultSet resultSet, ResultSetMetaData metaData, int column) throws SQLException {
        Object value = resultSet.getObject(column);
        if (value == null) {
            return null;
        }
        if (value instanceof PGobject pgObject) {
            return pgObject.getValue();
        }
        if (value instanceof String || value instanceof UUID) {
            return value.toString();
        }
        if (stringify) {
            return null;
        }
        throw noExactForm(metaData, column, value);
    }

    /** A date-time with a zone: the instant, with its offset. */
    private static Object instant(ResultSet resultSet, int column) throws SQLException {
        OffsetDateTime value;
        try {
            value = resultSet.getObject(column, OffsetDateTime.class);
        } catch (SQLFeatureNotSupportedException ex) {
            Timestamp timestamp = resultSet.getTimestamp(column);
            return timestamp == null ? null
                    : timestamp.toInstant()
                               .toString();
        }
        return value == null ? null : DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(value);
    }

    /** A date-time without a zone: what the column holds, converted through no zone. */
    private static Object localDateTime(ResultSet resultSet, int column) throws SQLException {
        LocalDateTime value;
        try {
            value = resultSet.getObject(column, LocalDateTime.class);
        } catch (SQLFeatureNotSupportedException ex) {
            Timestamp timestamp = resultSet.getTimestamp(column);
            value = timestamp == null ? null : timestamp.toLocalDateTime();
        }
        return value == null ? null : LOCAL_DATE_TIME_SECONDS.format(value) + "." + fraction(value.getNano());
    }

    /**
     * The fraction of a second as {@link Timestamp#toString()} writes it: at least one digit, no
     * trailing zeros.
     */
    private static String fraction(int nanos) {
        if (nanos == 0) {
            return "0";
        }
        String digits = String.format("%09d", nanos);
        int end = digits.length();
        while (digits.charAt(end - 1) == '0') {
            end--;
        }
        return digits.substring(0, end);
    }

    private static Object localDate(ResultSet resultSet, int column) throws SQLException {
        LocalDate value;
        try {
            value = resultSet.getObject(column, LocalDate.class);
        } catch (SQLFeatureNotSupportedException ex) {
            java.sql.Date date = resultSet.getDate(column);
            value = date == null ? null : date.toLocalDate();
        }
        return value == null ? null : value.toString();
    }

    /** The value as the driver gives it, for a view of the data: a null and a binary are named. */
    private Object plain(ResultSet resultSet, int column) throws SQLException {
        Object value = resultSet.getObject(column);
        if (value == null) {
            return "[NULL]";
        }
        return isSimple(value) ? value : "[BINARY]";
    }

    private Object plain(ResultSet resultSet, ResultSetMetaData metaData, int column) throws SQLException {
        if (stringify) {
            return plain(resultSet, column);
        }
        Object value = resultSet.getObject(column);
        if (value == null || isSimple(value)) {
            return value;
        }
        if (value instanceof UUID || value instanceof Temporal) {
            // a java.time value is its ISO-8601 text, zone or offset included
            return value.toString();
        }
        if (value instanceof SQLXML xml) {
            return xml.getString();
        }
        throw noExactForm(metaData, column, value);
    }

    private static boolean isSimple(Object value) {
        Class<?> type = value.getClass();
        return ClassUtils.isPrimitiveOrWrapper(type) || type == String.class || java.util.Date.class.isAssignableFrom(type)
                || java.math.BigInteger.class.isAssignableFrom(type) || java.math.BigDecimal.class.isAssignableFrom(type);
    }

    private static IllegalStateException noExactForm(ResultSetMetaData metaData, int column, Object value) throws SQLException {
        return new IllegalStateException("Column ["
                + metaData.getColumnName(column) + "] of type [" + metaData.getColumnTypeName(column) + "] holds a [" + value.getClass()
                                                                                                                             .getName()
                + "], which cannot be written to CSV exactly");
    }

    /**
     * Checks if is limited.
     *
     * @return true, if is limited
     */
    @Override
    public boolean isLimited() {
        return limited;
    }

    /**
     * Sets the limited.
     *
     * @param limited the new limited
     */
    @Override
    public void setLimited(boolean limited) {
        this.limited = limited;
    }

}
