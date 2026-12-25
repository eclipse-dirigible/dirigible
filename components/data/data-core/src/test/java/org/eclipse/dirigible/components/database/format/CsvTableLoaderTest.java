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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The loader against what {@link ResultSetCsvWriter} writes: a table is written, loaded into a
 * second one and written again, and the two files are the same bytes.
 */
class CsvTableLoaderTest {

    private static final String COLUMNS = "ID BIGINT PRIMARY KEY, NAME VARCHAR(100), AMOUNT DECIMAL(18, 4), QUANTITY INTEGER,"
            + " RATIO DOUBLE PRECISION, ACTIVE BOOLEAN, REF UUID, BORN DATE, CREATED_AT TIMESTAMP,"
            + " SEEN_AT TIMESTAMP WITH TIME ZONE, NOTES CLOB, PICTURE VARBINARY(100)";

    private Connection connection;

    @BeforeEach
    void open() throws SQLException {
        connection = DriverManager.getConnection("jdbc:h2:mem:loader-" + UUID.randomUUID() + ";DATABASE_TO_UPPER=TRUE");
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA SRC");
            statement.execute("CREATE SCHEMA DST");
            statement.execute("CREATE TABLE SRC.ITEMS (" + COLUMNS + ")");
            statement.execute("CREATE TABLE DST.ITEMS (" + COLUMNS + ")");
        }
    }

    @AfterEach
    void close() throws SQLException {
        connection.close();
    }

    @Test
    void everyTypeComesBackAsItWasWritten() throws Exception {
        insert(1L, "plain", new BigDecimal("12.3400"), 7, 0.1d, true, UUID.fromString("7e0bb1b6-1c2f-4a52-9a55-0d6a1c0c3f11"),
                LocalDate.of(2026, 2, 28), LocalDateTime.of(2026, 3, 1, 23, 59, 58, 123_000_000),
                OffsetDateTime.parse("2026-03-01T22:15:30.5+02:00"), "a long text\nof two lines, with \"quotes\" and a , comma",
                new byte[] {0, 1, 2, (byte) 0xFF});
        insert(2L, "second", new BigDecimal("-0.0001"), -1, -2.5e-7d, false, UUID.randomUUID(), LocalDate.of(1999, 12, 31),
                LocalDateTime.of(2000, 1, 1, 0, 0), OffsetDateTime.parse("2000-01-01T00:00:00Z"), "x", new byte[0]);

        byte[] written = write("SRC");
        long rows = CsvTableLoader.load(connection, "DST", "ITEMS", new ByteArrayInputStream(written));

        assertEquals(2, rows);
        assertArrayEquals(written, write("DST"), "the loaded table is written again as the same bytes");
    }

    /** A date and a time stamp before the year 1, and after 9999, come back in their own era. */
    @Test
    void aDateAndATimestampOutsideTheCommonEraComeBackAsTheyWere() throws Exception {
        insert(1L, "44 BC", null, null, null, null, null, LocalDate.of(-43, 3, 15), LocalDateTime.of(-43, 3, 15, 12, 0, 0, 1_000), null,
                null, null);
        insert(2L, "1 BC", null, null, null, null, null, LocalDate.of(0, 12, 31), LocalDateTime.of(0, 12, 31, 23, 59, 59, 999_999_000),
                null, null, null);
        insert(3L, "10000", null, null, null, null, null, LocalDate.of(10000, 1, 1), LocalDateTime.of(10000, 1, 1, 0, 0), null, null, null);

        byte[] written = write("SRC");
        CsvTableLoader.load(connection, "DST", "ITEMS", new ByteArrayInputStream(written));

        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT S.ID FROM SRC.ITEMS S JOIN DST.ITEMS D ON S.ID = D.ID"
                        + " WHERE S.BORN = D.BORN AND S.CREATED_AT = D.CREATED_AT ORDER BY S.ID")) {
            for (long id = 1; id <= 3; id++) {
                assertTrue(rows.next(), "row " + id + " the same in both");
                assertEquals(id, rows.getLong(1));
            }
        }
        try (Statement statement = connection.createStatement();
                ResultSet row = statement.executeQuery("SELECT CREATED_AT FROM DST.ITEMS WHERE ID = 1")) {
            assertTrue(row.next());
            assertEquals(LocalDateTime.of(-43, 3, 15, 12, 0, 0, 1_000), row.getObject(1, LocalDateTime.class), "44 BC, not 44 AD");
        }
        assertArrayEquals(written, write("DST"));
    }

    @Test
    void aNullStaysNullInEveryType() throws Exception {
        insert(1L, null, null, null, null, null, null, null, null, null, null, null);

        byte[] written = write("SRC");
        CsvTableLoader.load(connection, "DST", "ITEMS", new ByteArrayInputStream(written));

        try (Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery("SELECT * FROM DST.ITEMS")) {
            assertTrue(row.next());
            for (int column = 2; column <= 12; column++) {
                assertNull(row.getObject(column), "column " + row.getMetaData()
                                                                 .getColumnName(column));
            }
        }
        assertArrayEquals(written, write("DST"));
    }

    @Test
    void anEmptyTextIsNotANullAndATextIsTakenAsItIs() throws Exception {
        insert(1L, "", null, null, null, null, null, null, null, null, "", null);
        insert(2L, "  spaces around  ", null, null, null, null, null, null, null, null, " ", null);
        insert(3L, "\"quoted\"", null, null, null, null, null, null, null, null, null, null);
        insert(4L, "'single'", null, null, null, null, null, null, null, null, null, null);

        byte[] written = write("SRC");
        CsvTableLoader.load(connection, "DST", "ITEMS", new ByteArrayInputStream(written));

        assertEquals("", name(1L));
        assertEquals("  spaces around  ", name(2L));
        assertEquals("\"quoted\"", name(3L));
        assertEquals("'single'", name(4L));
        try (Statement statement = connection.createStatement();
                ResultSet row = statement.executeQuery("SELECT NOTES FROM DST.ITEMS ORDER BY ID")) {
            assertTrue(row.next());
            assertEquals("", row.getString(1), "an empty long text is empty, not NULL");
            assertTrue(row.next());
            assertEquals(" ", row.getString(1));
            assertTrue(row.next());
            assertNull(row.getString(1));
        }
        assertArrayEquals(written, write("DST"));
    }

    @Test
    void aTableWithNoRowsLoadsNothing() throws Exception {
        byte[] written = write("SRC");

        assertEquals(0, CsvTableLoader.load(connection, "DST", "ITEMS", new ByteArrayInputStream(written)));
        assertEquals(12, CsvTableLoader.header(new ByteArrayInputStream(written))
                                       .size());
        assertEquals(0, CsvTableLoader.load(connection, "DST", "ITEMS", new ByteArrayInputStream(new byte[0])), "an empty file");
    }

    @Test
    void theFilesColumnsAreBoundByNameWhateverTheTablesOrder() throws Exception {
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE DST.PAIRS (B VARCHAR(10), A INTEGER)");
        }
        String csv = "\"A\",\"B\"\r\n\"1\",\"one\"\r\n\"2\",\r\n";

        assertEquals(List.of("A", "B"), CsvTableLoader.header(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8))));
        assertEquals(2, CsvTableLoader.load(connection, "DST", "PAIRS", new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8))));

        try (Statement statement = connection.createStatement();
                ResultSet row = statement.executeQuery("SELECT A, B FROM DST.PAIRS ORDER BY A")) {
            assertTrue(row.next());
            assertEquals("one", row.getString(2));
            assertTrue(row.next());
            assertEquals(2, row.getInt(1));
            assertNull(row.getString(2));
            assertFalse(row.next());
        }
    }

    @Test
    void aSingleColumnsNullIsARecord() throws Exception {
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE DST.SINGLE (V VARCHAR(10))");
        }
        String csv = "\"V\"\r\n\"a\"\r\n\r\n\"\"\r\n";

        assertEquals(3, CsvTableLoader.load(connection, "DST", "SINGLE", new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8))));

        try (Statement statement = connection.createStatement();
                ResultSet row = statement.executeQuery("SELECT COUNT(*), COUNT(V) FROM DST.SINGLE")) {
            assertTrue(row.next());
            assertEquals(3, row.getInt(1));
            assertEquals(2, row.getInt(2), "the empty line is the NULL, the quoted empty field the empty text");
        }
    }

    @Test
    void aFileThatDoesNotFitTheTableIsRefusedWithoutItsValues() {
        String unknownColumn = "\"ID\",\"NO_SUCH_COLUMN\"\r\n\"1\",\"secret-value\"\r\n";
        IllegalArgumentException unknown =
                assertThrows(IllegalArgumentException.class, () -> CsvTableLoader.load(connection, "DST", "ITEMS", bytes(unknownColumn)));
        assertTrue(unknown.getMessage()
                          .contains("NO_SUCH_COLUMN"));

        String notANumber = "\"ID\",\"QUANTITY\"\r\n\"1\",\"secret-value\"\r\n";
        IllegalArgumentException wrongType =
                assertThrows(IllegalArgumentException.class, () -> CsvTableLoader.load(connection, "DST", "ITEMS", bytes(notANumber)));
        assertTrue(wrongType.getMessage()
                            .contains("QUANTITY"));
        assertFalse(wrongType.getMessage()
                             .contains("secret-value"),
                "a value is the customer's data");

        String shortRecord = "\"ID\",\"QUANTITY\"\r\n\"1\"\r\n";
        IllegalArgumentException wrongLength =
                assertThrows(IllegalArgumentException.class, () -> CsvTableLoader.load(connection, "DST", "ITEMS", bytes(shortRecord)));
        assertTrue(wrongLength.getMessage()
                              .contains("Record [1]"));

        assertThrows(IllegalArgumentException.class, () -> CsvTableLoader.load(connection, "DST", "NO_SUCH_TABLE", bytes(shortRecord)));
    }

    private static ByteArrayInputStream bytes(String csv) {
        return new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8));
    }

    private String name(long id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT NAME FROM DST.ITEMS WHERE ID = ?")) {
            statement.setLong(1, id);
            try (ResultSet row = statement.executeQuery()) {
                assertTrue(row.next());
                return row.getString(1);
            }
        }
    }

    private void insert(long id, String name, BigDecimal amount, Integer quantity, Double ratio, Boolean active, UUID ref, LocalDate born,
            LocalDateTime createdAt, OffsetDateTime seenAt, String notes, byte[] picture) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("INSERT INTO SRC.ITEMS VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            insert.setLong(1, id);
            insert.setObject(2, name);
            insert.setObject(3, amount);
            insert.setObject(4, quantity);
            insert.setObject(5, ratio);
            insert.setObject(6, active);
            insert.setObject(7, ref);
            insert.setObject(8, born);
            insert.setObject(9, createdAt);
            insert.setObject(10, seenAt);
            insert.setObject(11, notes);
            insert.setObject(12, picture);
            insert.executeUpdate();
        }
    }

    private byte[] write(String schema) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT * FROM " + schema + ".ITEMS ORDER BY ID")) {
            ResultSetCsvWriter writer = new ResultSetCsvWriter();
            writer.setLimited(false);
            writer.setStringified(false);
            writer.write(rows, out);
        }
        return out.toByteArray();
    }

}
