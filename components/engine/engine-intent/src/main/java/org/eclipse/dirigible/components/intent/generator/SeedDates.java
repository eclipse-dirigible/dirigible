/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoField;
import java.time.temporal.TemporalAccessor;
import java.text.ParsePosition;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.dirigible.commons.api.helpers.DateTimeUtils;
import org.eclipse.dirigible.components.intent.model.FieldIntent;

/**
 * The {@code date} and {@code timestamp} values of a seed row, in the form the CSV import reads
 * (dirigible #9559). The import reads them with {@link DateTimeUtils}, so that is what decides
 * whether a value is one. A value it reads is written exactly as authored: a CSV whose bytes change
 * is imported again.
 */
public final class SeedDates {

    /** A YAML 1.1 timestamp with a time, e.g. {@code 2026-11-02 10:30:00.5 +2}. */
    private static final Pattern YAML_TIMESTAMP =
            Pattern.compile("(\\d{4})-(\\d{1,2})-(\\d{1,2})(?:[Tt]|[ \\t]+)(\\d{1,2}):(\\d{2}):(\\d{2})(?:\\.(\\d*))?"
                    + "(?:[ \\t]*(?:(Z)|([-+]\\d{1,2})(?::(\\d{2}))?))?");

    /** A timestamp that starts with its day, year first. */
    private static final Pattern LEADING_DAY = Pattern.compile("(\\d{4})[-/](\\d{2})[-/](\\d{2}).*");

    private static final Pattern QUOTED = Pattern.compile("^([\"'])(.*)\\1$");

    private static final DateTimeFormatter SECONDS = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss");
    private static final DateTimeFormatter MICROSECONDS = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss.SSSSSS");

    private SeedDates() {}

    /**
     * Whether a seed value of the field is a date or a timestamp.
     *
     * @param field the field
     * @return true for a {@code date} or a {@code timestamp} field
     */
    public static boolean isDated(FieldIntent field) {
        return "date".equals(field.getType()) || "timestamp".equals(field.getType());
    }

    /**
     * The CSV text of a dated field's value.
     *
     * @param field a field {@link #isDated} accepts
     * @param value the authored value, not null
     * @return the text the import reads, or empty when the value is not a valid date or timestamp
     */
    public static Optional<String> csvText(FieldIntent field, Object value) {
        String text = value.toString();
        if (text.isEmpty()) {
            return Optional.of(text); // the import stores null
        }
        if ("date".equals(field.getType())) {
            return isDate(text) ? Optional.of(text) : Optional.empty();
        }
        return isTimestamp(text) ? Optional.of(text) : fromYamlForm(text).filter(SeedDates::isTimestamp);
    }

    private static boolean isDate(String text) {
        try {
            LocalDate date = DateTimeUtils.parseDate(text)
                                          .toLocalDate();
            // the import reads 30 February as the last day of the month
            TemporalAccessor written = DateTimeUtils.dateFormatter.parseUnresolved(unquoted(text), new ParsePosition(0));
            return written == null || written.getLong(ChronoField.DAY_OF_MONTH) == date.getDayOfMonth();
        } catch (DateTimeException | IndexOutOfBoundsException e) {
            return false;
        }
    }

    private static boolean isTimestamp(String text) {
        try {
            DateTimeUtils.parseDateTime(text);
            Matcher day = LEADING_DAY.matcher(unquoted(text));
            if (day.matches()) {
                LocalDate.of(number(day, 1), number(day, 2), number(day, 3));
            }
            return true;
        } catch (DateTimeException | IndexOutOfBoundsException e) {
            return false; // DateTimeUtils cuts some short texts out of bounds
        }
    }

    /** The text without the quotes {@link DateTimeUtils} takes off a value. */
    private static String unquoted(String text) {
        return QUOTED.matcher(text)
                     .replaceFirst("$2")
                     .trim();
    }

    /** The YAML forms the import does not read, e.g. a space before the offset, in one it does. */
    private static Optional<String> fromYamlForm(String text) {
        Matcher yaml = YAML_TIMESTAMP.matcher(text.trim());
        if (!yaml.matches()) {
            return Optional.empty();
        }
        try {
            LocalDateTime written = LocalDateTime.of(number(yaml, 1), number(yaml, 2), number(yaml, 3), number(yaml, 4), number(yaml, 5),
                    number(yaml, 6), nanos(yaml.group(7)));
            Optional<ZoneOffset> offset = offset(yaml);
            if (offset.isPresent()) {
                return Optional.of(OffsetDateTime.of(written, offset.get())
                                                 .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
            }
            return Optional.of(written.format(written.getNano() == 0 ? SECONDS : MICROSECONDS));
        } catch (DateTimeException e) {
            return Optional.empty();
        }
    }

    private static Optional<ZoneOffset> offset(Matcher yaml) {
        if (yaml.group(8) != null) {
            return Optional.of(ZoneOffset.UTC);
        }
        if (yaml.group(9) == null) {
            return Optional.empty();
        }
        int minutes = yaml.group(10) == null ? 0 : number(yaml, 10);
        return Optional.of(ZoneOffset.ofHoursMinutes(number(yaml, 9), yaml.group(9)
                                                                          .startsWith("-") ? -minutes : minutes));
    }

    private static int nanos(String fraction) {
        return fraction == null ? 0 : Integer.parseInt((fraction + "000000000").substring(0, 9));
    }

    private static int number(Matcher matcher, int group) {
        return Integer.parseInt(matcher.group(group));
    }
}
