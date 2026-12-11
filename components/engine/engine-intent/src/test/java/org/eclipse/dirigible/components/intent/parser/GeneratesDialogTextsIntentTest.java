/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.dirigible.components.intent.model.GeneratesIntent;
import org.junit.jupiter.api.Test;

/**
 * The texts of a create-from's dialog (issue #9197): {@code description:} and {@code submit:} on
 * the {@code generates} entry and {@code help:} on a prompt input - the keys a {@code call:}
 * action's dialog has had since #8296.
 */
class GeneratesDialogTextsIntentTest {

    static final String MODEL = """
            name: support
            entities:
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Ticket
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
              - name: Callback
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: outcome, type: string }
                  - { name: date, type: date }
                relations:
                  - { name: Ticket, kind: manyToOne, to: Ticket }
            generates:
              - name: record-callback
                from: Ticket
                to: Callback
                label: Record Callback
                map: { Ticket: id }
            """;

    static final String TEXTS = """
                description: "Records that {Customer} was called back about ticket {number}. No e-mail is sent."
                submit: Record
                prompt:
                  - { field: outcome, required: true, help: "What the customer said, in a sentence." }
                  - { field: date }
            """;

    @Test
    void aGeneratesCarriesItsDescriptionSubmitAndHelp() {
        GeneratesIntent g = IntentParser.parse(MODEL + TEXTS)
                                        .getGenerates()
                                        .get(0);
        assertEquals("Records that {Customer} was called back about ticket {number}. No e-mail is sent.", g.getDescription());
        assertEquals("Record", g.getSubmit());
        assertEquals("What the customer said, in a sentence.", g.getPrompt()
                                                                .get(0)
                                                                .getHelp());
        assertNull(g.getPrompt()
                    .get(1)
                    .getHelp());
        assertTrue(g.hasDialogTexts());
    }

    @Test
    void aGeneratesWithoutTheKeysHasNoDialogTexts() {
        assertFalse(IntentParser.parse(MODEL)
                                .getGenerates()
                                .get(0)
                                .hasDialogTexts());
    }

    /** A description alone belongs to the plain confirm dialog of a create-from without a prompt. */
    @Test
    void aDescriptionNeedsNoPrompt() {
        GeneratesIntent g = IntentParser.parse(MODEL + "    description: Records the call.\n")
                                        .getGenerates()
                                        .get(0);
        assertEquals("Records the call.", g.getDescription());
    }

    @Test
    void aDescriptionPlaceholderMustNameAPropertyOfTheRecord() {
        assertRefused(MODEL + "    description: \"Ticket {subject} is closed.\"\n",
                "generates [record-callback] description names [{subject}], which is not a field or to-one relation of [Ticket]");
    }

    @Test
    void aPlaceholderOnAPageScopedGeneratesIsRefused() {
        assertRefused(MODEL + "    scope: page\n    description: \"Ticket {number}.\"\n",
                "generates [record-callback] description names [{number}] but the action has scope [page]");
    }

    @Test
    void aPlaceholderOverACrossModelSourceIsRefused() {
        String yaml = """
                name: support
                uses:
                  - { model: desk }
                entities:
                  - name: Callback
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: ticket, type: integer }
                generates:
                  - name: record-callback
                    from: Ticket
                    fromUses: desk
                    to: Callback
                    forEntity: Ticket
                    map: { ticket: id }
                """;
        assertRefused(yaml + "    description: \"Ticket {number}.\"\n", "generates [record-callback] description names [{number}], but the"
                + " source [Ticket] belongs to model [desk] - a description reads a local record");
        // A text that names no property is the dialog's own, whoever owns the source.
        assertEquals("Records the call.", IntentParser.parse(yaml + "    description: Records the call.\n    submit: Record\n")
                                                      .getGenerates()
                                                      .get(0)
                                                      .getDescription());
    }

    @Test
    void theTextsOfAGeneratesWithoutAButtonAreRefused() {
        assertRefused(MODEL + """
                    button: false
                    event: { onCreate: Ticket }
                    submit: Record
                """, "generates [record-callback] declares description:, submit: or a prompt help: with button: false");
    }

    /** {@code help:} is a generates prompt's; a transition's prompt shares the entry type only. */
    @Test
    void aHelpLineOnATransitionPromptIsRefused() {
        String yaml = """
                name: support
                entities:
                  - name: TicketStatus
                    function: EntityStatus
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                    seed:
                      - { id: 1, name: OPEN }
                      - { id: 2, name: CLOSED }
                  - name: Ticket
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: resolution, type: string }
                    relations:
                      - { name: Status, kind: manyToOne, to: TicketStatus }
                transitions:
                  - name: close
                    forEntity: Ticket
                    from: [1]
                    setStatus: 2
                    prompt:
                      - { field: resolution, help: "How it ended." }
                """;
        assertRefused(yaml, "prompt field [resolution] declares help:");
    }

    private static void assertRefused(String yaml, String message) {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(i -> i.contains(message)),
                "got: " + ex.getIssues());
    }
}
