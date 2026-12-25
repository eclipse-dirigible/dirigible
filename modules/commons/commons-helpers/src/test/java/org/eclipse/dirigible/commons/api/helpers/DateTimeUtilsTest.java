/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.commons.api.helpers;

import static org.assertj.core.api.Assertions.assertThat;
import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Calendar;
import java.util.Optional;
import java.util.TimeZone;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DateTimeUtilsTest {

    /**
     * A "Z"-suffixed value names a real instant, independent of the JVM's default time zone -
     * datetimeFormatter's {@code ['Z']} used to be a literal character to strip, leaving a zone-less
     * LocalDateTime that {@code Timestamp.valueOf} then anchored to the JVM's default zone, silently
     * shifting the value by that zone's UTC offset.
     */
    @Test
    void parseDateTimeWithUtcMarkerPreservesTheInstant() {
        Timestamp timestamp = DateTimeUtils.parseDateTime("2024-11-21T13:15:10Z");

        assertThat(timestamp.toInstant()).isEqualTo(Instant.parse("2024-11-21T13:15:10Z"));
    }

    /**
     * An explicit numeric offset must resolve the same way as "Z" - to the real instant, not the JVM's
     * default zone.
     */
    @Test
    void parseDateTimeWithExplicitOffsetPreservesTheInstant() {
        Timestamp timestamp = DateTimeUtils.parseDateTime("2024-11-21T13:15:10+02:00");

        assertThat(timestamp.toInstant()).isEqualTo(Instant.parse("2024-11-21T11:15:10Z"));
    }

    /** An offset after a space names the moment too, whatever zone the server runs in (#9791). */
    @ParameterizedTest
    @ValueSource(strings = {"UTC", "Europe/Sofia", "America/Los_Angeles"})
    void parseDateTimeWithAnOffsetAfterASpacePreservesTheInstant(String zone) {
        inTimeZone(zone, () -> {
            assertInstant("2026-11-02 10:30:00 +0200", "2026-11-02T08:30:00Z");
            assertInstant("2026/11/02 10:30:00 +0200", "2026-11-02T08:30:00Z");
            assertInstant("\"2026-11-02 10:30:00 +0200\"", "2026-11-02T08:30:00Z");
            assertInstant("2026/11/02 10:30:00.123 -0530", "2026-11-02T16:00:00.123Z");
            assertInstant("2026-11-02 23:30:00 -0800", "2026-11-03T07:30:00Z");
            assertInstant("2026-11-02 10:30:00 +0000", "2026-11-02T10:30:00Z");
            assertInstant("02 Nov 2026:10:30:00.000 +0200", "2026-11-02T08:30:00Z");
        });
    }

    /**
     * A value without an offset is the server's local time. The last one has a seven-digit fraction,
     * whose last four digits are read as if they were an offset: it must not move the value.
     */
    @ParameterizedTest
    @ValueSource(strings = {"UTC", "Europe/Sofia", "America/Los_Angeles"})
    void parseDateTimeWithoutAnOffsetStaysLocal(String zone) {
        inTimeZone(zone, () -> {
            assertLocal("2026-11-02 10:30:00", "2026-11-02T10:30:00");
            assertLocal("2026/11/02 10:30:00", "2026-11-02T10:30:00");
            assertLocal("2026-11-02T10:30:00", "2026-11-02T10:30:00");
            assertLocal("2026-11-02 10:30:00.5", "2026-11-02T10:30:00.5");
            assertLocal("2026-11-02 10:30:00.123456", "2026-11-02T10:30:00.123456");
            assertLocal("02 Nov 2026:10:30:00.000", "2026-11-02T10:30:00");
            assertLocal("2026/11/02 10:30:00.1230200", "2026-11-02T10:30:00.123");
        });
    }

    @Test
    void anImpossibleOffsetIsRefused() {
        assertThat(DateTimeUtils.optionallyParseDateTime("2026-11-02 10:30:00 +2300")).isEmpty();
    }

    private static void assertInstant(String value, String expected) {
        assertThat(DateTimeUtils.parseDateTime(value)
                                .toInstant()).as(value)
                                             .isEqualTo(Instant.parse(expected));
    }

    private static void assertLocal(String value, String expected) {
        assertThat(DateTimeUtils.parseDateTime(value)
                                .toLocalDateTime()).as(value)
                                                   .isEqualTo(LocalDateTime.parse(expected));
    }

    private static void inTimeZone(String zone, Runnable assertions) {
        TimeZone original = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(zone));
            assertions.run();
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void testOptionallyParseDateTime() {
        Optional<Timestamp> timestamp = DateTimeUtils.optionallyParseDateTime("2025/10/20 23:11:22.000000");
        assertThat(timestamp).isNotEmpty();

        Optional<Timestamp> timestamp2 = DateTimeUtils.optionallyParseDateTime("2025-10-20T23:11:22.000Z");
        assertThat(timestamp2).isNotEmpty();

        Optional<Timestamp> timestamp3 = DateTimeUtils.optionallyParseDateTime("invalid timestamp");
        assertThat(timestamp3).isEmpty();
    }

    @Test
    void testOptionallyParseDate() {
        Optional<Date> date = DateTimeUtils.optionallyParseDate("20250114");
        assertThat(date).isNotEmpty();

        Optional<Date> date2 = DateTimeUtils.optionallyParseDate("invalid date");
        assertThat(date2).isEmpty();

        Optional<Date> date3 = DateTimeUtils.optionallyParseDate("2025-07-02T00:00:00.000Z");
        assertThat(date3).isNotEmpty();
    }

    @Test
    void testOptionallyParseTime() {
        Optional<Time> time = DateTimeUtils.optionallyParseTime("23:11:22.000000");
        assertThat(time).isNotEmpty();

        Optional<Time> time2 = DateTimeUtils.optionallyParseTime("2025-07-02T23:11:22.000Z");
        assertThat(time2).isNotEmpty();

        Optional<Time> time3 = DateTimeUtils.optionallyParseTime("invalid time");
        assertThat(time3).isEmpty();
    }

    @Test
    void testParseDate() {
        testParseDate("1/14/2025");
        testParseDate("14.01.2025");
        testParseDate("20250114");
        testParseDate("2025-01-14T00:00:00.000Z");
    }

    private void testParseDate(String dateString) {
        Date date = DateTimeUtils.parseDate(dateString);

        Calendar calendar = Calendar.getInstance();
        calendar.setTime(date);

        assertThat(date).isNotNull();
        assertThat(calendar.get(Calendar.YEAR)).isEqualTo(2025);
        assertThat(calendar.get(Calendar.MONTH)).isEqualTo(Calendar.JANUARY);
        assertThat(calendar.get(Calendar.DAY_OF_MONTH)).isEqualTo(14);
    }
}
