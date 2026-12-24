/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.csvim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.TimeZone;

import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A date or a timestamp of a seed row reaches the CSV in a form the import reads, quoted or not
 * (dirigible #9559): YAML types an unquoted one as a date, which was written as
 * {@code Nov 2, 2026, 12:00:00 AM}, in the server's time zone, and the import refused it.
 */
class SeedDatesTest {

    private static final String YAML = """
            name: helpdesk
            entities:
              - name: Ticket
                multilingual: true
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string }
                  - { name: openedOn, type: date }
                  - { name: closedAt, type: timestamp }
            seeds:
              - name: tickets
                entity: Ticket
                rows:
                  - { id: 1, %s }
            """;

    private static final String BULGARIAN = """
            #
              - name: tickets-bg
                entity: Ticket
                language: bg
                rows:
                  - { id: 1, subject: 2026-11-02 }
            """;

    @ParameterizedTest
    @ValueSource(strings = {"America/Los_Angeles", "UTC", "Pacific/Kiritimati"})
    void anUnquotedDateIsWrittenAsAuthoredInEveryTimeZone(String zone) {
        TimeZone original = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(zone));
            assertEquals("1,,2026-11-02,2026-11-02 23:30:00", row("openedOn: 2026-11-02, closedAt: 2026-11-02 23:30:00"));
        } finally {
            TimeZone.setDefault(original);
        }
    }

    /** Written byte for byte as before: a changed CSV of a published project is imported again. */
    @ParameterizedTest
    @ValueSource(strings = {"2026-11-02", "2026/11/02", "02.11.2026", "20261102", "11/2/2026", "02 Nov 2026", "2026-11-02T01:00:00+02:00",
            " 2026-11-02 ", "'2026-11-02'", ""})
    void aQuotedDateTheImportReadsIsLeftAlone(String date) {
        assertEquals("1,," + date + ",", row("openedOn: \"" + date + "\""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-11-02 23:30:00", "2026-11-02T23:30:00", "2026-11-02T23:30:00Z", "2026-11-02T23:30:00+02:00",
            "2026-11-02 23:30:00.5", "2026-11-02 23:30:00 +0200", "2026/11/02 23:30:00", ""})
    void aQuotedTimestampTheImportReadsIsLeftAlone(String timestamp) {
        assertEquals("1,,," + timestamp, row("closedAt: \"" + timestamp + "\""));
    }

    @Test
    void aDateWrittenAsANumberIsLeftAlone() {
        assertEquals("1,,20261102,", row("openedOn: 20261102"));
    }

    /** The other forms YAML knows a timestamp in are brought to one the import reads. */
    @ParameterizedTest
    @CsvSource({"2026-11-02 23:30:00 +02:00, 2026-11-02T23:30:00+02:00", "2026-11-02 23:30:00Z, 2026-11-02T23:30:00Z",
            "2026-11-02 23:30:00.10 -05:30, 2026-11-02T23:30:00.1-05:30", "2026-11-02 23:30:00 -5, 2026-11-02T23:30:00-05:00",
            "2026-1-2 3:30:00, 2026-01-02 03:30:00", "2026-11-02T23:30:00.123456, 2026-11-02 23:30:00.123456"})
    void everyYamlFormOfATimestampIsReadable(String authored, String written) {
        assertEquals("1,,," + written, row("closedAt: " + authored));
        assertEquals("1,,," + written, row("closedAt: \"" + authored + "\""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-02-30", "\"2026-02-30\"", "\"30.02.2026\"", "2026-13-01", "\"Nov 2, 2026\"", "\"   \"", "tomorrow",
            "2026-11-02 23:30:00", "true", "12"})
    void aValueThatIsNoDateIsRefusedByName(String value) {
        assertRefused("openedOn", "date", value);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-02-30 10:00:00", "\"2026-02-30 10:00:00\"", "\"2026-02-30T10:00:00Z\"", "2026-11-02 25:00:00",
            "\"'2026-02-30 10:00:00'\"", "0000-01-01 00:00:00", "2026-11-02", "2026-11", "now", "2026-11-02 23:30:00 +99:00"})
    void aValueThatIsNoTimestampIsRefusedByName(String value) {
        assertRefused("closedAt", "timestamp", value);
    }

    /** The same date in a text column, and in a translation, is the text the author wrote. */
    @Test
    void anUnquotedDateInATextIsTheTextWritten() {
        assertEquals("1,2026-11-02,,", row("subject: 2026-11-02"));
        IntentModel model = IntentParser.parse(YAML.formatted("subject: x") + BULGARIAN);
        assertEquals("Id,Subject,Language\n1,2026-11-02,bg\n", CsvimIntentGenerator.renderCsvForTest(model.getEntities()
                                                                                                          .get(0),
                model.getSeeds()
                     .get(1)));
    }

    /**
     * The defect was the reading of the whole document, not of the seeds: a field's default had it too.
     */
    @Test
    void anUnquotedDateElsewhereInTheIntentIsTheTextWritten() {
        IntentModel model = IntentParser.parse(YAML.formatted("subject: x")
                                                   .replace("openedOn, type: date }", "openedOn, type: date, defaultValue: 2026-11-02 }"));
        assertEquals("2026-11-02", model.getEntities()
                                        .get(0)
                                        .getFields()
                                        .get(2)
                                        .getDefaultValue());
    }

    private static void assertRefused(String field, String type, String value) {
        List<String> issues = assertThrows(IntentValidationException.class, () -> row(field + ": " + value)).getIssues();
        String text = value.replace("\"", "");
        assertEquals(1, issues.size(), () -> String.valueOf(issues));
        assertEquals("seed [tickets] row sets [" + field + "] to [" + text + "], which is not a valid " + type, issues.get(0)
                                                                                                                      .split(" - ")[0]);
    }

    private static String row(String values) {
        IntentModel model = IntentParser.parse(YAML.formatted(values));
        return CsvimIntentGenerator.renderCsvForTest(model.getEntities()
                                                          .get(0),
                model.getSeeds()
                     .get(0))
                                   .split("\n")[1];
    }
}
