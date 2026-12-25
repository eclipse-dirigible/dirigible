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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class ResultSetCsvWriterTest {

    private static final String CYRILLIC = "Договор \u2116 7";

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

        assertEquals("\"2\",\"4\"", lastLine(export(resultSet)));
    }

    /** The file is UTF-8 whatever the JVM's default charset is: the reader reads UTF-8. */
    @Test
    void theFileIsUtf8() throws Exception {
        ResultSet resultSet = oneValue(Types.VARCHAR, "varchar");
        when(resultSet.getObject(1)).thenReturn(CYRILLIC);

        byte[] written = exportBytes(resultSet);

        assertArrayEquals(("\"VALUE\"\r\n\"" + CYRILLIC + "\"\r\n").getBytes(StandardCharsets.UTF_8), written);
    }

    /**
     * PostgreSQL hands a native uuid over as a java.util.UUID under Types.OTHER; it was written empty.
     */
    @Test
    void aUuidIsWrittenAsItsText() throws Exception {
        UUID uuid = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
        ResultSet resultSet = oneValue(Types.OTHER, "uuid");
        when(resultSet.getObject(1)).thenReturn(uuid);

        assertEquals("\"0f8fad5b-d9cb-469f-a165-70867728950e\"", lastLine(export(resultSet)));
    }

    /** H2 reports a uuid column as binary: its sixteen bytes in Base64 are not what the column says. */
    @Test
    void aUuidIsItsTextWhateverTheDriverReportsTheColumnAs() throws Exception {
        UUID uuid = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
        ResultSet asObject = oneValue(Types.BINARY, "UUID");
        when(asObject.getObject(1)).thenReturn(uuid);
        assertEquals("\"0f8fad5b-d9cb-469f-a165-70867728950e\"", lastLine(export(asObject)));

        ResultSet asBytes = oneValue(Types.BINARY, "UUID");
        when(asBytes.getObject(1)).thenReturn(ByteBuffer.allocate(16)
                                                        .putLong(uuid.getMostSignificantBits())
                                                        .putLong(uuid.getLeastSignificantBits())
                                                        .array());
        assertEquals("\"0f8fad5b-d9cb-469f-a165-70867728950e\"", lastLine(export(asBytes)));
    }

    /** What the column holds, converted through no time zone, in the form the CSV import reads. */
    @Test
    void aTimestampWithoutAZoneIsTheLocalDateTimeTheColumnHolds() throws Exception {
        ResultSet whole = oneValue(Types.TIMESTAMP, "timestamp");
        when(whole.getObject(1, LocalDateTime.class)).thenReturn(LocalDateTime.of(2026, 3, 29, 3, 30, 0));
        assertEquals("\"2026-03-29 03:30:00.0\"", lastLine(export(whole)));

        ResultSet micros = oneValue(Types.TIMESTAMP, "timestamp");
        when(micros.getObject(1, LocalDateTime.class)).thenReturn(LocalDateTime.of(2026, 12, 18, 9, 5, 7, 123_456_000));
        assertEquals("\"2026-12-18 09:05:07.123456\"", lastLine(export(micros)));
    }

    /**
     * A year before 1 keeps its era: 44 BC is the proleptic year -43, as a date writes it. Written as
     * the year of the era it was 0044, and came back as 44 AD.
     */
    @Test
    void aTimestampBeforeTheYearOneKeepsItsEra() throws Exception {
        ResultSet bc = oneValue(Types.TIMESTAMP, "timestamp");
        when(bc.getObject(1, LocalDateTime.class)).thenReturn(LocalDateTime.of(-43, 3, 15, 12, 0, 0));
        assertEquals("\"-0043-03-15 12:00:00.0\"", lastLine(export(bc)));

        ResultSet yearZero = oneValue(Types.TIMESTAMP, "timestamp");
        when(yearZero.getObject(1, LocalDateTime.class)).thenReturn(LocalDateTime.of(0, 12, 31, 23, 59, 59, 500_000_000));
        assertEquals("\"0000-12-31 23:59:59.5\"", lastLine(export(yearZero)), "1 BC");

        ResultSet far = oneValue(Types.TIMESTAMP, "timestamp");
        when(far.getObject(1, LocalDateTime.class)).thenReturn(LocalDateTime.of(10000, 1, 1, 0, 0, 0));
        assertEquals("\"+10000-01-01 00:00:00.0\"", lastLine(export(far)));
    }

    /**
     * PostgreSQL's driver reports timestamptz as a plain time stamp; its type name tells them apart.
     */
    @Test
    void aTimestampWithAZoneIsAnInstantWithItsOffset() throws Exception {
        ResultSet postgres = oneValue(Types.TIMESTAMP, "timestamptz");
        when(postgres.getObject(1, OffsetDateTime.class)).thenReturn(OffsetDateTime.of(2026, 12, 18, 7, 5, 7, 123_456_000, ZoneOffset.UTC));
        assertEquals("\"2026-12-18T07:05:07.123456Z\"", lastLine(export(postgres)));

        ResultSet standard = oneValue(Types.TIMESTAMP_WITH_TIMEZONE, "TIMESTAMP WITH TIME ZONE");
        when(standard.getObject(1, OffsetDateTime.class)).thenReturn(OffsetDateTime.of(2026, 12, 18, 9, 5, 7, 0, ZoneOffset.ofHours(2)));
        assertEquals("\"2026-12-18T09:05:07+02:00\"", lastLine(export(standard)));
    }

    @Test
    void aDateIsIso() throws Exception {
        ResultSet resultSet = oneValue(Types.DATE, "date");
        when(resultSet.getObject(1, LocalDate.class)).thenReturn(LocalDate.of(2026, 2, 28));

        assertEquals("\"2026-02-28\"", lastLine(export(resultSet)));
    }

    /**
     * Read as characters, never through an ASCII stream; Base64 of the UTF-8 is what the import
     * decodes.
     */
    @Test
    void aClobKeepsTextOutsideAscii() throws Exception {
        ResultSet resultSet = oneValue(Types.CLOB, "clob");
        when(resultSet.getCharacterStream(1)).thenReturn(new StringReader(CYRILLIC));

        String cell = lastLine(export(resultSet));

        assertEquals(CYRILLIC, new String(Base64.getDecoder()
                                                .decode(cell.substring(1, cell.length() - 1)),
                StandardCharsets.UTF_8));
    }

    /** A driver that answers a java.time value for a type this writer has no case for: its ISO text. */
    @Test
    void aJavaTimeValueIsItsIsoText() throws Exception {
        ResultSet resultSet = oneValue(Types.TIME_WITH_TIMEZONE, "TIME WITH TIME ZONE");
        when(resultSet.getObject(1)).thenReturn(OffsetTime.of(9, 5, 7, 0, ZoneOffset.ofHours(2)));

        assertEquals("\"09:05:07+02:00\"", lastLine(export(resultSet)));
    }

    /** A null stays apart from an empty text: no quotes. */
    @Test
    void aNullIsAnUnquotedEmptyField() throws Exception {
        ResultSetMetaData metaData = mock(ResultSetMetaData.class);
        when(metaData.getColumnCount()).thenReturn(2);
        when(metaData.getColumnName(1)).thenReturn("EMPTY");
        when(metaData.getColumnName(2)).thenReturn("MISSING");
        when(metaData.getColumnType(1)).thenReturn(Types.VARCHAR);
        when(metaData.getColumnType(2)).thenReturn(Types.OTHER);
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.next()).thenReturn(true, false);
        when(resultSet.getMetaData()).thenReturn(metaData);
        when(resultSet.getObject(1)).thenReturn("");
        when(resultSet.getObject(2)).thenReturn(null);

        assertEquals("\"\",", lastLine(export(resultSet)));
    }

    /** It was written as an empty field - a value lost without a word. */
    @Test
    void aValueWithNoExactFormFailsTheWriteAndNamesItsColumn() throws Exception {
        ResultSet resultSet = oneValue(Types.OTHER, "geometry");
        when(resultSet.getObject(1)).thenReturn(new Object());

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> export(resultSet));

        assertTrue(failure.getMessage()
                          .contains("[VALUE]"),
                failure.getMessage());
        assertTrue(failure.getMessage()
                          .contains("[geometry]"),
                failure.getMessage());
    }

    /** The file ended there and the export succeeded with the rows that happened to be in it. */
    @Test
    void aRowThatCannotBeReadFailsTheWrite() throws Exception {
        ResultSet resultSet = oneValue(Types.INTEGER, "integer");
        when(resultSet.next()).thenReturn(true, true, false);
        when(resultSet.getObject(1)).thenReturn(1)
                                    .thenThrow(new SQLException("connection lost"));

        SQLException failure = assertThrows(SQLException.class, () -> export(resultSet));

        assertEquals("connection lost", failure.getMessage());
    }

    @Test
    void aTableWithoutRowsIsItsHeader() throws Exception {
        ResultSet resultSet = oneValue(Types.INTEGER, "integer");
        when(resultSet.next()).thenReturn(false);

        assertEquals("VALUE", export(resultSet));
    }

    private static ResultSet oneValue(int type, String typeName) throws SQLException {
        ResultSetMetaData metaData = mock(ResultSetMetaData.class);
        when(metaData.getColumnCount()).thenReturn(1);
        when(metaData.getColumnName(1)).thenReturn("VALUE");
        when(metaData.getColumnType(1)).thenReturn(type);
        when(metaData.getColumnTypeName(1)).thenReturn(typeName);
        ResultSet resultSet = mock(ResultSet.class);
        when(resultSet.next()).thenReturn(true, false);
        when(resultSet.getMetaData()).thenReturn(metaData);
        return resultSet;
    }

    private static String export(ResultSet resultSet) throws Exception {
        return new String(exportBytes(resultSet), StandardCharsets.UTF_8);
    }

    private static byte[] exportBytes(ResultSet resultSet) throws Exception {
        ResultSetCsvWriter writer = new ResultSetCsvWriter();
        writer.setStringified(false);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        writer.write(resultSet, output);
        return output.toByteArray();
    }

    private static String lastLine(String csv) {
        String[] lines = csv.split("\r?\n");
        return lines[lines.length - 1];
    }
}
