/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.sdk.db.GenerateRefusals.Label;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/**
 * dirigible #8775: a refusal about a record as a whole - an action from the wrong status, a status
 * move its lifecycle does not allow - is answered in the language of the request, the action, the
 * entity and the statuses named by their translated labels, with the key and the parameters a
 * client renders it again by; a sentence the project's catalog does not translate comes from the
 * platform's.
 */
class RecordRefusalsTest {

    private static final String CATALOG = "invoices:invoices-model";
    private static final Label INVOICE = new Label("Invoice", CATALOG + ".t.INVOICES_INVOICE");
    private static final Label APPROVE = new Label("Approve", CATALOG + ".actions.Approve");

    private static final Map<String, String> PROJECT_BG = Map.of( //
            CATALOG + ".t.INVOICES_INVOICE", "фактура", //
            CATALOG + ".actions.Approve", "Одобри", //
            CATALOG + ".checks.lifecycleMove", "Фактурата не може от {from} в {to}");

    private static final Map<String, String> PLATFORM_BG = Map.of( //
            "application-core:generated.checks.actionStatusNotAllowed",
            "„{action}“ е разрешено само от статус {allowed} - този запис „{entity}“ е в статус {status}", //
            "application-core:generated.checks.lifecycleMove", "Записът „{entity}“ не може да премине от {from} към {to}");

    private static final CheckMessages.CatalogReader CATALOGS = (language, key) -> {
        if (!"bg".equals(language)) {
            return null;
        }
        return key.startsWith(CheckMessages.PLATFORM_CATALOG) ? PLATFORM_BG.get(key) : PROJECT_BG.get(key);
    };

    @Test
    void anActionFromAWrongStatusIsRefusedInTheReadersLanguageFromThePlatformCatalog() {
        ValidationException refusal = RecordRefusals.refusal("bg", CATALOGS, CATALOG, RecordRefusals.STATUS_NOT_ALLOWED_KEY,
                RecordRefusals.STATUS_NOT_ALLOWED_TEXT, null, "action", APPROVE, "allowed", "Чернова, Подадена", "entity", INVOICE,
                "status", "Платена");

        assertEquals("„Одобри“ е разрешено само от статус Чернова, Подадена - този запис „фактура“ е в статус Платена",
                refusal.getMessage());
        assertEquals(CATALOG + ".checks.actionStatusNotAllowed", refusal.getMessageKey());
        assertEquals(Map.of("action", "Одобри", "allowed", "Чернова, Подадена", "entity", "фактура", "status", "Платена"),
                refusal.getMessageParams());
        assertNull(refusal.getField());
    }

    @Test
    void anActionFromAWrongStatusReadsTheDefaultTextWithoutATranslation() {
        ValidationException refusal = RecordRefusals.refusal(null, CATALOGS, CATALOG, RecordRefusals.STATUS_NOT_ALLOWED_KEY,
                RecordRefusals.STATUS_NOT_ALLOWED_TEXT, null, "action", APPROVE, "allowed", "Draft, Submitted", "entity", INVOICE, "status",
                "Paid");

        assertEquals("Approve is allowed only from Draft, Submitted - this Invoice is Paid", refusal.getMessage());
    }

    @Test
    void theProjectsOwnTranslationWinsOverThePlatforms() {
        ValidationException refusal = RecordRefusals.refusal("bg", CATALOGS, CATALOG, RecordRefusals.LIFECYCLE_MOVE_KEY,
                RecordRefusals.LIFECYCLE_MOVE_TEXT, "Status", "entity", INVOICE, "from", "Чернова", "to", "Платена");

        assertEquals("Фактурата не може от Чернова в Платена", refusal.getMessage());
        assertEquals("Status", refusal.getField());
    }

    @Test
    void anOverlappingPeriodNamesTheRegisterTheOtherRowAndBothWindows() {
        ValidationException refusal = RecordRefusals.refusal(null, CATALOGS, CATALOG, RecordRefusals.PERIOD_OVERLAP_KEY,
                RecordRefusals.PERIOD_OVERLAP_TEXT, "StartDate", "period", new Label("Fiscal Period", null), "start",
                LocalDate.of(2026, 3, 15), "end", LocalDate.of(2026, 4, 15), "other", "March 2026", "otherStart", LocalDate.of(2026, 3, 1),
                "otherEnd", LocalDate.of(2026, 3, 31));

        assertEquals("The Fiscal Period 2026-03-15 - 2026-04-15 overlaps Fiscal Period March 2026 (2026-03-01 - 2026-03-31)"
                + " - a date can fall in only one Fiscal Period", refusal.getMessage());
        assertEquals(CATALOG + ".checks.periodOverlap", refusal.getMessageKey());
        assertEquals("StartDate", refusal.getField());
    }

    /**
     * dirigible #9544: a refusal built without a catalog - by hand-written code - reads the platform's
     * shared sentence and carries its key.
     */
    @Test
    void withoutACatalogTheRefusalReadsTheSharedSentenceAndCarriesItsKey() {
        CheckMessages.CatalogReader shared =
                (language, key) -> "bg".equals(language) && "application-core:generated.checks.shareSwitchedOff".equals(key)
                        ? "Споделянето на документи чрез връзка е изключено"
                        : null;
        ValidationException refusal =
                RecordRefusals.refusal("bg", shared, null, RecordRefusals.SHARING_OFF_KEY, RecordRefusals.SHARING_OFF_TEXT, null);

        assertEquals("Споделянето на документи чрез връзка е изключено", refusal.getMessage());
        assertEquals("application-core:generated.checks.shareSwitchedOff", refusal.getMessageKey());
        assertEquals("Sharing documents through a link is switched off",
                RecordRefusals.refusal(null, shared, null, RecordRefusals.SHARING_OFF_KEY, RecordRefusals.SHARING_OFF_TEXT, null)
                              .getMessage());
    }

    /**
     * dirigible #9547: a hand-written generated endpoint answers the platform's one refusal body - the
     * status, the HTTP phrase in {@code error}, and the request id when one is bound.
     */
    @Test
    void theBodyIsThePlatformsOneRefusalBody() {
        ValidationException refusal =
                new ValidationException("Записът не може да премине", CATALOG + ".checks.lifecycleMove", Map.of("to", "Платена"), "Status");

        MDC.put("requestId", "req-9547");
        try {
            Map<String, Object> body = RecordRefusals.body(409, refusal);
            assertEquals(List.of("status", "error", "message", "messageKey", "messageParams", "field", "requestId"),
                    List.copyOf(body.keySet()));
            assertEquals(409, body.get("status"));
            assertEquals("Conflict", body.get("error"));
            assertEquals("Записът не може да премине", body.get("message"));
            assertEquals(CATALOG + ".checks.lifecycleMove", body.get("messageKey"));
            assertEquals(Map.of("to", "Платена"), body.get("messageParams"));
            assertEquals("Status", body.get("field"));
            assertEquals("req-9547", body.get("requestId"));
        } finally {
            MDC.remove("requestId");
        }
        assertEquals("Bad Request", RecordRefusals.body(400, refusal)
                                                  .get("error"));
        assertNull(RecordRefusals.body(400, refusal)
                                 .get("requestId"),
                "no request id where none is bound");
    }

    /** An application generated before #9547 still compiles and answers its older body. */
    @SuppressWarnings("deprecation")
    @Test
    void theBodyCarriesTheMessageItsKeyAndFieldAndKeepsTheOlderErrorKey() {
        ValidationException refusal =
                new ValidationException("Записът не може да премине", CATALOG + ".checks.lifecycleMove", Map.of("to", "Платена"), "Status");

        assertEquals(
                Map.of("error", "Записът не може да премине", "message", "Записът не може да премине", "messageKey",
                        CATALOG + ".checks.lifecycleMove", "messageParams", Map.of("to", "Платена"), "field", "Status"),
                RecordRefusals.body(refusal));
    }

    @Test
    void aCheckKeyHasAPlatformTwinAndALabelKeyHasNone() {
        assertEquals("application-core:generated.checks.lifecycleMove", CheckMessages.platformKey(CATALOG + ".checks.lifecycleMove"));
        assertNull(CheckMessages.platformKey(CATALOG + ".t.INVOICES_INVOICE"));
    }

    /**
     * dirigible #9491: a slot another record holds for the same resource is refused by the shared
     * sentence, the entity and the resource named by their translated labels - never by the resource's
     * property name.
     */
    @Test
    void aBookedSlotNamesTheEntityAndTheResourceByTheirTranslatedLabels() {
        String clinic = "clinic:clinic-model";
        Label appointment = new Label("Appointment", clinic + ".t.CLINIC_APPOINTMENT");
        Label physician = new Label("Physician", clinic + ".t.APPOINTMENT_EMPLOYEE");
        Map<String, String> bg = Map.of( //
                clinic + ".t.CLINIC_APPOINTMENT", "Преглед", //
                clinic + ".t.APPOINTMENT_EMPLOYEE", "Лекар", //
                "application-core:generated.checks.slotsBookedFor", "Този час за „{entity}“ вече е запазен за този запис „{resource}“");
        CheckMessages.CatalogReader catalogs = (language, key) -> "bg".equals(language) ? bg.get(key) : null;

        ValidationException refusal = RecordRefusals.refusal("bg", catalogs, clinic, RecordRefusals.SLOTS_BOOKED_FOR_KEY,
                RecordRefusals.SLOTS_BOOKED_FOR_TEXT, "At", "entity", appointment, "resource", physician);

        assertEquals("Този час за „Преглед“ вече е запазен за този запис „Лекар“", refusal.getMessage());
        assertEquals(clinic + ".checks.slotsBookedFor", refusal.getMessageKey());
        assertEquals(Map.of("entity", "Преглед", "resource", "Лекар"), refusal.getMessageParams());
        assertEquals("At", refusal.getField());

        ValidationException english = RecordRefusals.refusal(null, catalogs, clinic, RecordRefusals.SLOTS_BOOKED_FOR_KEY,
                RecordRefusals.SLOTS_BOOKED_FOR_TEXT, "At", "entity", appointment, "resource", physician);
        assertEquals("This Appointment slot is already booked for this Physician", english.getMessage());
    }
}
