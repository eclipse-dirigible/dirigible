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

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.csv.QuoteMode;

/**
 * Loads a table from a CSV file {@link ResultSetCsvWriter} wrote not stringified, and puts back
 * <b>exactly</b> what was written.
 *
 * <ul>
 * <li>An unquoted empty field is {@code NULL}, for every type. A quoted empty field is an empty
 * text.</li>
 * <li>A text is taken as it is: nothing is trimmed and no quote is stripped.</li>
 * <li>A value is bound by the type of the <b>table's</b> column, never by what the value looks
 * like: a {@code uuid}, a time stamp without a zone as the local date-time, one with a zone as an
 * instant with its offset, a date, a character large object from its Base64 and a binary one from
 * its Base64.</li>
 * <li>A value that does not read as its column's type, a column the table does not have and a
 * record of another length fail the load and name the column or the record's number, never a
 * value.</li>
 * </ul>
 *
 * <p>
 * The loader inserts and nothing else: it does not empty the table, does not commit and does not
 * set a counter. The caller owns the transaction, so that a table is loaded whole or not at all.
 */
public final class CsvTableLoader {

    /** How many rows are sent to the database at once. */
    static final int BATCH_SIZE = 500;

    private static final String POSTGRESQL_TIMESTAMP_WITH_ZONE = "timestamptz";

    private static final String UUID_TYPE = "uuid";

    private CsvTableLoader() {}

    /** A column of the table that is loaded. */
    private record Column(String name, int type, String typeName) {
    }

    /**
     * The names of a CSV file's columns, in the file's order.
     *
     * @param csv the file, read to its first record only
     * @return the header's names; empty for an empty file
     * @throws IOException when the file cannot be read
     */
    public static List<String> header(InputStream csv) throws IOException {
        try (CSVParser parser = parser(csv)) {
            return List.copyOf(parser.getHeaderNames());
        }
    }

    /**
     * Inserts every record of the file into the table, on the caller's connection and in the caller's
     * transaction.
     *
     * @param connection the connection; the caller commits or rolls back
     * @param schema the table's schema
     * @param table the table, which has every column the file names
     * @param csv the file
     * @return how many rows were inserted
     * @throws SQLException when the database refuses a row
     * @throws IOException when the file cannot be read
     * @throws IllegalArgumentException when the file does not fit the table: an unknown column, a
     *         record of another length, a value that is not of its column's type
     */
    public static long load(Connection connection, String schema, String table, InputStream csv) throws SQLException, IOException {
        try (CSVParser parser = parser(csv)) {
            List<String> names = parser.getHeaderNames();
            if (names.isEmpty()) {
                return 0;
            }
            Map<String, Column> tableColumns = columns(connection, schema, table);
            List<Column> columns = new ArrayList<>(names.size());
            for (String name : names) {
                Column column = tableColumns.get(name);
                if (column == null) {
                    throw new IllegalArgumentException(
                            "Table [" + table + "] has no column [" + name + "], which the file to load into it has");
                }
                columns.add(column);
            }
            long rows = 0;
            try (PreparedStatement insert = connection.prepareStatement(insertSql(schema, table, names))) {
                int pending = 0;
                for (CSVRecord record : parser) {
                    if (record.size() != columns.size()) {
                        throw new IllegalArgumentException("Record [" + record.getRecordNumber() + "] of the file for table [" + table
                                + "] has [" + record.size() + "] value(s), and its header names [" + columns.size() + "]");
                    }
                    for (int index = 0; index < columns.size(); index++) {
                        bind(insert, index + 1, columns.get(index), record.get(index), table, record.getRecordNumber());
                    }
                    insert.addBatch();
                    rows++;
                    if (++pending == BATCH_SIZE) {
                        insert.executeBatch();
                        pending = 0;
                    }
                }
                if (pending > 0) {
                    insert.executeBatch();
                }
            }
            return rows;
        }
    }

    /**
     * The parser of what {@link ResultSetCsvWriter} writes: with every value quoted but {@code NULL},
     * an unquoted empty field is {@code NULL} and a quoted one is an empty text. An empty line is a
     * record - the one a single-column table writes for a {@code NULL}.
     */
    private static CSVParser parser(InputStream csv) throws IOException {
        CSVFormat format = CSVFormat.DEFAULT.builder()
                                            .setHeader()
                                            .setSkipHeaderRecord(true)
                                            .setQuoteMode(QuoteMode.ALL_NON_NULL)
                                            .setIgnoreEmptyLines(false)
                                            .get();
        return CSVParser.builder()
                        .setReader(new InputStreamReader(csv, StandardCharsets.UTF_8))
                        .setFormat(format)
                        .get();
    }

    private static Map<String, Column> columns(Connection connection, String schema, String table) throws SQLException {
        Map<String, Column> columns = new LinkedHashMap<>();
        try (ResultSet rows = connection.getMetaData()
                                        .getColumns(connection.getCatalog(), escaped(connection, schema), escaped(connection, table),
                                                "%")) {
            while (rows.next()) {
                // the pattern's wildcards are escaped, and a driver that ignores the escape is still filtered
                if (!table.equals(rows.getString("TABLE_NAME")) || (schema != null && !schema.equals(rows.getString("TABLE_SCHEM")))) {
                    continue;
                }
                String name = rows.getString("COLUMN_NAME");
                columns.put(name, new Column(name, rows.getInt("DATA_TYPE"), rows.getString("TYPE_NAME")));
            }
        }
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("There is no table [" + table + "] in schema [" + schema + "] to load");
        }
        return columns;
    }

    private static String escaped(Connection connection, String name) throws SQLException {
        if (name == null) {
            return null;
        }
        String escape = connection.getMetaData()
                                  .getSearchStringEscape();
        if (escape == null || escape.isEmpty()) {
            return name;
        }
        return name.replace(escape, escape + escape)
                   .replace("_", escape + "_")
                   .replace("%", escape + "%");
    }

    private static String insertSql(String schema, String table, List<String> names) {
        String target = schema == null ? quoted(table) : quoted(schema) + "." + quoted(table);
        return "INSERT INTO " + target + names.stream()
                                              .map(CsvTableLoader::quoted)
                                              .collect(Collectors.joining(", ", " (", ")"))
                + names.stream()
                       .map(name -> "?")
                       .collect(Collectors.joining(", ", " VALUES (", ")"));
    }

    /**
     * An identifier as it is, quoted.
     *
     * @param identifier a schema, table or column name
     * @return the name in double quotes, with a quote in it doubled
     */
    public static String quoted(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    private static void bind(PreparedStatement insert, int index, Column column, String value, String table, long record)
            throws SQLException {
        if (value == null) {
            insert.setNull(index, UUID_TYPE.equalsIgnoreCase(column.typeName()) ? Types.OTHER : column.type());
            return;
        }
        try {
            bindValue(insert, index, column, value);
        } catch (IllegalArgumentException | java.time.DateTimeException ex) {
            // the value is the customer's data: it is named by its place, never printed
            throw new IllegalArgumentException("Record [" + record + "] of the file for table [" + table + "] has a value in column ["
                    + column.name() + "] that is not a [" + column.typeName() + "]");
        }
    }

    private static void bindValue(PreparedStatement insert, int index, Column column, String value) throws SQLException {
        if (UUID_TYPE.equalsIgnoreCase(column.typeName())) {
            insert.setObject(index, UUID.fromString(value));
            return;
        }
        switch (column.type()) {
            case Types.CHAR, Types.VARCHAR, Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR, Types.NCLOB -> insert.setString(index, value);
            case Types.CLOB, Types.LONGVARCHAR -> insert.setString(index, new String(Base64.getDecoder()
                                                                                           .decode(value),
                    StandardCharsets.UTF_8));
            case Types.BLOB, Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY -> insert.setBytes(index, Base64.getDecoder()
                                                                                                                .decode(value));
            case Types.BOOLEAN, Types.BIT -> insert.setBoolean(index, bool(value));
            case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT -> insert.setLong(index, Long.parseLong(value));
            case Types.DECIMAL, Types.NUMERIC -> insert.setBigDecimal(index, new BigDecimal(value));
            case Types.REAL -> insert.setFloat(index, Float.parseFloat(value));
            case Types.FLOAT, Types.DOUBLE -> insert.setDouble(index, Double.parseDouble(value));
            case Types.DATE -> insert.setObject(index, LocalDate.parse(value));
            case Types.TIME -> insert.setObject(index, LocalTime.parse(value));
            case Types.TIME_WITH_TIMEZONE -> insert.setObject(index, OffsetTime.parse(value));
            case Types.TIMESTAMP -> {
                if (POSTGRESQL_TIMESTAMP_WITH_ZONE.equalsIgnoreCase(column.typeName())) {
                    insert.setObject(index, OffsetDateTime.parse(value));
                } else {
                    // written as "uuuu-MM-dd HH:mm:ss.f": the local date-time the column holds, its year proleptic
                    // (negative before 1, with a "+" after 9999), which ISO reads
                    insert.setObject(index, LocalDateTime.parse(value.replace(' ', 'T')));
                }
            }
            case Types.TIMESTAMP_WITH_TIMEZONE -> insert.setObject(index, OffsetDateTime.parse(value));
            // json, xml, an enumeration: the text the database reads as the column's own type
            case Types.OTHER, Types.SQLXML -> insert.setObject(index, value, Types.OTHER);
            default -> throw new IllegalArgumentException("no exact form");
        }
    }

    private static boolean bool(String value) {
        return switch (value.toLowerCase(Locale.ROOT)) {
            case "true", "t", "1" -> true;
            case "false", "f", "0" -> false;
            default -> throw new IllegalArgumentException("not a boolean");
        };
    }

}
