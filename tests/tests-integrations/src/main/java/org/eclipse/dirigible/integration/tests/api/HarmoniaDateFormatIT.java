/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;

/**
 * The shared Harmonia runtime formats every date it PRINTS against the instance Date / Timestamp
 * patterns; this covers the other half - what a date INPUT shows and accepts.
 *
 * <p>
 * A Harmonia date picker left unconfigured displays and parses in the document's language, or
 * absent one the browser's, not in the instance pattern, which is a silent corruption rather than a
 * cosmetic mismatch: on an English page {@code 06/09/2026} is a perfectly valid 9 June, saved
 * without a warning, whatever day the instance pattern reads it as. So the picker is handed
 * {@code HarmoniaFormat.pickerConfig()} - the instance pattern translated into the
 * order/delimiter/width triple the widget takes - everywhere a date is entered. Harmonia refuses a
 * typed date in any other shape itself; the picker is handed the sentence to refuse it with in the
 * user's language. A dotted date and a year-first one name their own order, so
 * {@code HarmoniaFormat.readTypedDate} respells them for the picker first (#9565); that every
 * picker of a page is reached is {@code TypedDateHarmoniaIT}'s to prove, in a browser. A time
 * picker takes its clock from the Timestamp pattern the same way, through
 * {@code HarmoniaFormat.timePickerConfig()}, and a date-time picker through
 * {@code HarmoniaFormat.pickerConfig('dateTime')}.
 *
 * <p>
 * The derivation itself is exercised by evaluating the shipped {@code format.js} in a polyglot
 * context (it is deliberately dependency-free, so it needs only a {@code window} to attach to), and
 * every generated surface that carries a date input is checked to pass the configuration on - a new
 * picker added without it reopens the bug on that one screen only.
 */
class HarmoniaDateFormatIT {

    private static final String FORMAT_JS = "/META-INF/dirigible/application-core/shell/js/services/format.js";

    private static final String DETAIL_PANEL_JS = "/META-INF/dirigible/application-core/shell/js/components/detailPanel.js";

    /** A user's Number pattern with a dot grouping and a comma decimal - "1.234,56". */
    private static final String COMMA_DECIMAL = "#.##0,00";

    /** The translated refusal of a typed date, as every date picker popup names it. */
    private static final String DATE_HINT_LABEL =
            ":data-invalid-label=\"T('application-core:shell.format.dateHint', 'Enter the date as {{pattern}}.', { pattern: HarmoniaFormat.dateHint() })\"";

    /** The generated / shipped surfaces where a date is entered. */
    private static final List<String> PICKER_SURFACES =
            List.of("/META-INF/dirigible/admin/index.html", "/META-INF/dirigible/application/index.html",
                    "/META-INF/dirigible/partner/index.html", "/META-INF/dirigible/personal/index.html",
                    "/META-INF/dirigible/template-application-ui-harmonia-java/ui/perspective/manage/form-view.html.template",
                    "/META-INF/dirigible/template-application-ui-harmonia-java/ui/perspective/manage/list-view.html.template",
                    "/META-INF/dirigible/template-application-ui-harmonia-java/ui/perspective/document/document-view.html.template",
                    "/META-INF/dirigible/template-application-ui-harmonia-java/ui/perspective/report-file/index.html.template",
                    "/META-INF/dirigible/template-application-ui-harmonia-java/ui/shell/index.html.template",
                    "/META-INF/dirigible/template-application-ui-harmonia-java/ui/my/my-form-view.html.template",
                    "/META-INF/dirigible/template-application-ui-harmonia-java/ui/my/my-document-view.html.template",
                    "/META-INF/dirigible/template-application-ui-harmonia-java/ui/partner/partner-form-view.html.template",
                    "/META-INF/dirigible/template-application-ui-harmonia-java/ui/partner/partner-document-view.html.template",
                    "/META-INF/dirigible/template-form-builder-harmonia/ui/index.html.template");

    @Test
    void theDefaultIsoPatternConfiguresThePickerYearFirst() {
        try (Context context = load(null)) {
            Value config = eval(context, "HarmoniaFormat.pickerConfig()");

            assertEquals("YMD", config.getMember("order")
                                      .asString());
            assertEquals("-", config.getMember("delimiter")
                                    .asString());
            assertEquals("numeric", config.getMember("options")
                                          .getMember("year")
                                          .asString());
            assertEquals("2-digit", config.getMember("options")
                                          .getMember("month")
                                          .asString());
        }
    }

    @Test
    void aDayFirstPatternConfiguresThePickerDayFirst() {
        try (Context context = load("dd.MM.yyyy")) {
            Value config = eval(context, "HarmoniaFormat.pickerConfig()");

            assertEquals("DMY", config.getMember("order")
                                      .asString());
            assertEquals(".", config.getMember("delimiter")
                                    .asString());
            assertEquals("2-digit", config.getMember("options")
                                          .getMember("day")
                                          .asString());
            assertEquals("dd.mm.yyyy", eval(context, "HarmoniaFormat.dateHint()").asString());
        }
    }

    @Test
    void anUnpaddedMonthFirstPatternKeepsItsWidths() {
        try (Context context = load("M/d/yy")) {
            Value config = eval(context, "HarmoniaFormat.pickerConfig()");

            assertEquals("MDY", config.getMember("order")
                                      .asString());
            assertEquals("/", config.getMember("delimiter")
                                    .asString());
            assertEquals("numeric", config.getMember("options")
                                          .getMember("month")
                                          .asString());
            assertEquals("2-digit", config.getMember("options")
                                          .getMember("year")
                                          .asString());
        }
    }

    /**
     * A pattern the widget cannot be configured from must leave it alone rather than half-applied: a
     * missing field, a repeated one, or two different separators all yield an empty configuration.
     */
    @Test
    void aPatternThatIsNotAPlainDateLeavesThePickerAlone() {
        for (String pattern : List.of("yyyy-MM", "dd/MM-yyyy", "dd.MM.dd", "MMMM d, yyyy")) {
            try (Context context = load(pattern)) {
                assertEquals(0, eval(context, "Object.keys(HarmoniaFormat.pickerConfig()).length").asInt(),
                        "expected no picker configuration from [" + pattern + "]");
            }
        }
    }

    /**
     * The picker refuses a typed date in neither the instance pattern nor ISO, so one that names its
     * own order - dotted, day first (#7591), or opening with the year - is respelled for it (#9565).
     */
    @Test
    void aDottedDateIsReadDayFirstWhateverThePattern() {
        try (Context context = load(null)) {
            assertEquals("2026-09-06", typed(context, "06.09.2026"));
            assertEquals("2026-09-06", typed(context, "6.9.2026"));
            assertEquals("2026-09-06", typed(context, " 06. 09. 26 "));
            assertEquals("2026-09-06", typed(context, "2026.09.06."));
            assertEquals("2026-09-06", typed(context, "2026/9/6"));
        }
        try (Context context = load("MM/dd/yyyy")) {
            assertEquals("09/06/2026", typed(context, "06.09.2026"));
        }
        // No picker configuration: the picker keeps its locale default, and ISO is what it always reads.
        try (Context context = load("MMMM d, yyyy")) {
            assertEquals("2026-09-06", typed(context, "06.09.2026"));
        }
    }

    /**
     * A page generated before the pickers took a configuration has them read the page language's order,
     * where the instance pattern's spelling could name another day, so it gets ISO.
     */
    @Test
    void aPickerNotConfiguredFromThePatternIsHandedIso() {
        for (String pattern : List.of("yyyy-MM-dd", "dd.MM.yyyy", "dd/MM/yyyy")) {
            try (Context context = load(pattern)) {
                assertEquals("2026-09-06", eval(context, "HarmoniaFormat.readTypedDate('06.09.2026', false)").asString(), pattern);
            }
        }
    }

    /**
     * A value in the configured shape is the picker's to read, a dotted pattern of another order
     * included.
     */
    @Test
    void aValueInTheConfiguredShapeIsLeftToThePicker() {
        try (Context context = load(null)) {
            assertLeftToThePicker(context, "2026-09-06", "Sep 6, 2026", "");
        }
        try (Context context = load("dd.MM.yyyy")) {
            assertLeftToThePicker(context, "06.09.2026", "6.9.26");
        }
        try (Context context = load("MM.dd.yyyy")) {
            assertLeftToThePicker(context, "09.06.2026");
        }
        try (Context context = load("MM/dd/yyyy")) {
            assertLeftToThePicker(context, "09/06/2026");
        }
    }

    /**
     * A numeric date whose separator implies no order is not guessed at, and a day that does not exist
     * is not rolled over into the next month: both reach the picker as typed, which refuses them.
     */
    @Test
    void anAmbiguousOrImpossibleDateIsLeftForThePickerToRefuse() {
        for (String pattern : List.of("yyyy-MM-dd", "dd.MM.yyyy", "MM/dd/yyyy", "MMMM d, yyyy")) {
            try (Context context = load(pattern)) {
                assertLeftToThePicker(context, "31.02.2026", "2026.02.31", "06-09-2026", "6/9/2026");
            }
        }
    }

    /**
     * The Inbox prints a task's timestamp - a {@code java.util.Date} on the wire, a {@code Date} object
     * for its own "updated" stamp - and used to hand both to {@code toLocaleString()}.
     */
    @Test
    void aTimestampPrintsThroughTheInstancePatternWhateverShapeItArrivesIn() {
        try (Context context = load("dd.MM.yyyy", "dd.MM.yyyy HH:mm")) {
            assertEquals("06.09.2026 17:02", eval(context, "HarmoniaFormat.value(new Date(2026, 8, 6, 17, 2, 31), true)").asString());
            assertEquals("06.09.2026 17:02", eval(context, "HarmoniaFormat.value('2026-09-06T17:02:31', true)").asString());
            assertEquals("06.09.2026", eval(context, "HarmoniaFormat.value('2026-09-06', true)").asString());
            assertEquals("06.09.2026 17:02", eval(context, "HarmoniaFormat.value(new Date(2026, 8, 6, 17, 2).getTime(), true)").asString());
        }
    }

    /**
     * A time of day alone - the Logs, a poll's "updated at", a chart's time axis - reads the time part
     * of the user's Timestamp pattern, not the browser's locale (#9155).
     */
    @Test
    void aTimeOfDayReadsTheTimePartOfTheTimestampPattern() {
        try (Context context = load(null, "dd.MM.yyyy HH:mm")) {
            assertEquals("17:02", eval(context, "HarmoniaFormat.time(new Date(2026, 8, 6, 17, 2, 31))").asString());
            assertEquals("17:02", eval(context, "HarmoniaFormat.time('2026-09-06T17:02:31')").asString());
            assertEquals("—", eval(context, "HarmoniaFormat.time(null)").asString());
        }
        try (Context context = load(null)) {
            assertEquals("17:02:31", eval(context, "HarmoniaFormat.time(new Date(2026, 8, 6, 17, 2, 31).getTime())").asString());
            assertEquals("2026-09-06", eval(context, "HarmoniaFormat.time('2026-09-06')").asString(), "a date names no time");
        }
    }

    /**
     * A size, a count and a share read the separators of the user's Number pattern, never a fixed dot
     * or the browser's locale (#9155).
     */
    @Test
    void aSizeAndACountReadTheUsersNumberSeparators() {
        try (Context context = load(null, null, COMMA_DECIMAL)) {
            assertEquals("1,5 MB", eval(context, "HarmoniaFormat.bytes(1572864)").asString());
            assertEquals("512 B", eval(context, "HarmoniaFormat.bytes(512)").asString());
            assertEquals("1,0 KB", eval(context, "HarmoniaFormat.bytes(1024)").asString());
            assertEquals("1.000,0 GB", eval(context, "HarmoniaFormat.bytes(1000 * 1024 * 1024 * 1024)").asString());
            assertEquals("", eval(context, "HarmoniaFormat.bytes(null)").asString());
            assertEquals("1.234", eval(context, "HarmoniaFormat.number(1234, '#,##0')").asString());
            assertEquals("4,2", eval(context, "HarmoniaFormat.number(4.2, '0.0')").asString());
        }
        try (Context context = load(null)) {
            assertEquals("1.5 MB", eval(context, "HarmoniaFormat.bytes(1572864)").asString(), "the default pattern's decimal is a dot");
        }
    }

    /** An attachment's size in a generated detail panel is that same size (#9155). */
    @Test
    void anAttachmentsSizeReadsTheUsersNumberSeparators() throws Exception {
        try (Context context = load(null, null, COMMA_DECIMAL)) {
            // the panel extends the shared page base; nothing here reads it
            context.eval("js", "var basePage = () => ({});");
            context.eval("js", read(DETAIL_PANEL_JS));
            assertEquals("1,5 MB", eval(context, "detailPanel({}, null, null).fileSizeText({ FileSize: 1572864 })").asString());
            assertEquals("", eval(context, "detailPanel({}, null, null).fileSizeText({ FileSize: 0 })").asString());
        }
    }

    @Test
    void everyDatePickerIsConfiguredFromTheInstancePattern() throws Exception {
        for (String surface : PICKER_SURFACES) {
            String content = read(surface);

            assertTrue(
                    content.contains("x-h-date-picker-popup=\"HarmoniaFormat.pickerConfig()\"")
                            || content.contains("x-h-datetime-picker-popup=\"HarmoniaFormat.pickerConfig('dateTime')\""),
                    surface + " declares no configured picker at all - has the markup moved?");
            assertTrue(!content.contains("x-h-date-picker-popup ") && !content.contains("x-h-datetime-picker-popup "),
                    surface + " carries a picker with no configuration, which parses in the browser's locale");
        }
    }

    /**
     * Harmonia refuses a typed date in any other shape than the configured one or ISO, with an English
     * sentence unless the popup names its own; every date picker names the translated one, which also
     * tells the user the shape it takes.
     */
    @Test
    void everyDatePickerRefusesInTheUsersLanguage() throws Exception {
        for (String surface : PICKER_SURFACES) {
            String content = read(surface);

            assertEquals(occurrences(content, "x-h-date-picker-popup="), occurrences(content, DATE_HINT_LABEL),
                    surface + " has a date picker that refuses a typed date in English");
        }
    }

    /**
     * The clock of a time picker follows the instance Timestamp pattern, as the date pickers follow the
     * Date pattern; left to Harmonia it is the page language's, a 12-hour clock in English.
     */
    @Test
    void theTimePickerClockFollowsTheTimestampPattern() {
        try (Context context = load(null)) {
            assertFalse(eval(context, "HarmoniaFormat.timePickerConfig().is12Hour").asBoolean(), "the default pattern is HH:mm:ss");
        }
        try (Context context = load(null, "MM/dd/yyyy hh:mm a")) {
            assertTrue(eval(context, "HarmoniaFormat.timePickerConfig().is12Hour").asBoolean());
        }
        try (Context context = load(null, "dd.MM.yyyy H:mm")) {
            assertFalse(eval(context, "HarmoniaFormat.timePickerConfig().is12Hour").asBoolean());
        }
        // Quoted text is a literal: the h of 'Uhr' names no hour.
        try (Context context = load(null, "dd.MM.yyyy HH:mm 'Uhr'")) {
            assertFalse(eval(context, "HarmoniaFormat.timePickerConfig().is12Hour").asBoolean(), "a quoted literal is not an hour field");
        }
    }

    /**
     * A date-time picker's time editor takes the same clock; it stayed on a 24-hour clock under an
     * {@code h} / {@code K} Timestamp pattern while the time pickers beside it showed AM / PM.
     */
    @Test
    void theDateTimePickerClockFollowsTheTimestampPattern() {
        try (Context context = load(null)) {
            assertFalse(eval(context, "HarmoniaFormat.pickerConfig('dateTime').is12Hour").asBoolean(), "the default pattern is HH:mm:ss");
            assertTrue(eval(context, "HarmoniaFormat.pickerConfig().is12Hour === undefined").asBoolean(), "a date picker has no clock");
        }
        try (Context context = load(null, "MM/dd/yyyy hh:mm a")) {
            assertTrue(eval(context, "HarmoniaFormat.pickerConfig('dateTime').is12Hour").asBoolean());
            assertEquals("MDY", eval(context, "HarmoniaFormat.pickerConfig('dateTime').order").asString(),
                    "the date half is still described");
        }
        try (Context context = load(null, "dd.MM.yyyy H:mm")) {
            assertFalse(eval(context, "HarmoniaFormat.pickerConfig('dateTime').is12Hour").asBoolean());
        }
        try (Context context = load(null, "dd.MM.yyyy HH:mm 'Uhr'")) {
            assertFalse(eval(context, "HarmoniaFormat.pickerConfig('dateTime').is12Hour").asBoolean(),
                    "a quoted literal is not an hour field");
        }
    }

    @Test
    void everyTimePickerIsConfiguredFromTheInstancePattern() throws Exception {
        String configured = "x-h-time-picker=\"HarmoniaFormat.timePickerConfig()\"";
        int pickers = 0;
        for (String surface : PICKER_SURFACES) {
            String content = read(surface);

            // Every x-h-time-picker that is not one of its parts (-trigger, -input) is the configured wrapper.
            assertEquals(occurrences(content, "x-h-time-picker"),
                    occurrences(content, "x-h-time-picker-") + occurrences(content, configured),
                    surface + " has a time picker whose clock is the page language's");
            pickers += occurrences(content, configured);
        }
        assertTrue(pickers > 0, "no surface declares a configured time picker - has the markup moved?");
    }

    /** A date column filters through the same picker, not a native input in the browser's locale. */
    @Test
    void theListColumnFilterIsThePickerToo() throws Exception {
        String content = read("/META-INF/dirigible/template-application-ui-harmonia-java/ui/perspective/manage/list-view.html.template");

        // The filter moved out of the table into the Filter menu (#7491), so the picker now edits that
        // menu's draft - applyFilterDraft writes it into columnFilters. Same picker, same instance
        // pattern; only the model it binds moved. The draft is a range since #8131: one picker per end.
        assertTrue(
                content.contains("x-h-date-picker-popup=\"HarmoniaFormat.pickerConfig()\" x-model=\"filterDraft.from\"")
                        && content.contains("x-h-date-picker-popup=\"HarmoniaFormat.pickerConfig()\" x-model=\"filterDraft.to\""),
                "the date column filter must bind a picker to each end of the filter draft's range");
        assertTrue(!content.contains("'date' : 'text'"), "the native date input must be gone: " + content);
    }

    private static Value eval(Context context, String expression) {
        return context.eval("js", expression);
    }

    /** What readTypedDate respells a typed value to, null when it leaves the value as typed. */
    private static String typed(Context context, String text) {
        Value respelled = eval(context, "HarmoniaFormat.readTypedDate(" + jsString(text) + ")");
        return respelled.isNull() ? null : respelled.asString();
    }

    private static void assertLeftToThePicker(Context context, String... texts) {
        for (String text : texts) {
            assertNull(typed(context, text), "[" + text + "] must reach the picker as typed");
        }
    }

    private static int occurrences(String content, String token) {
        int count = 0;
        for (int at = content.indexOf(token); at >= 0; at = content.indexOf(token, at + token.length())) {
            count++;
        }
        return count;
    }

    private static Context load(String datePattern) {
        return load(datePattern, null);
    }

    /**
     * Evaluate the shipped format.js over the two stubs it touches - a {@code window} to publish itself
     * on and a {@code localStorage} holding the instance patterns (absent ones fall back to the file's
     * own defaults, exactly as in a browser with nothing stored).
     */
    private static Context load(String datePattern, String dateTimePattern) {
        return load(datePattern, dateTimePattern, null);
    }

    /** As {@link #load(String, String)}, with the user's Number pattern too. */
    private static Context load(String datePattern, String dateTimePattern, String numberPattern) {
        Context context = Context.newBuilder("js")
                                 .allowAllAccess(true)
                                 // Nothing here is performance sensitive, and the interpreter-only notice
                                 // is written straight to the native stream, which the forked test JVM reports
                                 // as a corrupted channel.
                                 .option("engine.WarnInterpreterOnly", "false")
                                 .build();
        StringBuilder stored = new StringBuilder("var __stored = {};");
        if (datePattern != null) {
            stored.append("__stored['codbex.harmonia.format.date'] = ")
                  .append(jsString(datePattern))
                  .append(";");
        }
        if (dateTimePattern != null) {
            stored.append("__stored['codbex.harmonia.format.datetime'] = ")
                  .append(jsString(dateTimePattern))
                  .append(";");
        }
        if (numberPattern != null) {
            stored.append("__stored['codbex.harmonia.format.number'] = ")
                  .append(jsString(numberPattern))
                  .append(";");
        }
        context.eval("js",
                "var window = this; " + stored + " var localStorage = { getItem: function (k) { return __stored[k] || null; } };");
        try {
            context.eval("js", read(FORMAT_JS));
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to evaluate " + FORMAT_JS, ex);
        }
        return context;
    }

    /**
     * A JavaScript string literal of the value, so a pattern with a quoted literal stays one string.
     */
    private static String jsString(String value) {
        return "'" + value.replace("\\", "\\\\")
                          .replace("'", "\\'")
                + "'";
    }

    private static String read(String resource) throws Exception {
        try (InputStream in = HarmoniaDateFormatIT.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing classpath resource: " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
