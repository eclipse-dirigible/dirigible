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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.eclipse.dirigible.components.intent.model.FormActionIntent;
import org.eclipse.dirigible.components.intent.model.FormIntent;
import org.junit.jupiter.api.Test;

/**
 * The object form of a {@code forms[].actions} entry (issue #9196): {@code name} plus a
 * {@code label}, a {@code help} line, a {@code when} over the form's record and {@code primary}.
 * The form's {@code actions} stay the list of names; what the object said is kept beside them. A
 * key the object form does not take, a condition the form could not evaluate and an action written
 * twice are each refused by name.
 */
class FormActionOptionsIntentTest {

    private static final String SEND = "{ name: send, label: Send by e-mail, when: \"sentMethod == EMAIL\", primary: true }";

    private static final String MARK = "{ name: markAsSent, label: Mark as sent, help: \"No e-mail goes out.\" }";

    private static final String YAML = """
            name: billing
            entities:
              - name: SentMethod
                fields:
                  - { name: id,   type: integer, primaryKey: true }
                  - { name: name, type: string, length: 20 }
              - name: Customer
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: name,  type: string, length: 50 }
                  - { name: email, type: string, length: 50 }
              - name: Invoice
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20 }
                  - { name: total,  type: decimal, precision: 16, scale: 2 }
                  - { name: state,  type: string, length: 20 }
                relations:
                  - { name: sentMethod, kind: manyToOne, to: SentMethod }
                  - { name: customer,   kind: manyToOne, to: Customer }
            seeds:
              - name: sent-methods
                entity: SentMethod
                rows:
                  - { id: 1, name: EMAIL }
                  - { id: 2, name: DELIVERY }
            processes:
              - name: SendInvoice
                trigger: { onCreate: Invoice }
                steps:
                  - { name: send,     kind: userTask, args: { assignee: clerk, form: SendInvoice } }
                  - { name: mailed,   kind: decision, args: { if: "action == 'send'", then: mail, else: record } }
                  - { name: mail,     kind: serviceTask, args: { setField: state, value: MAILED, next: done } }
                  - { name: record,   kind: serviceTask, args: { setField: state, value: SENT, next: done } }
                  - { name: done,     kind: end }
            forms:
              - name: SendInvoice
                forEntity: Invoice
                fields: [number, customer.email, sentMethod]
                editable: [sentMethod]
                actions:
                  - %s
                  - %s
            permissions:
              - { role: Clerk, description: Clerk, can: [Invoice:read] }
            """;

    private static FormIntent form(String first, String second) {
        return IntentParser.parse(YAML.formatted(first, second))
                           .getForms()
                           .get(0);
    }

    private static String refusal(String first, String second) {
        return assertThrows(IntentValidationException.class, () -> IntentParser.parse(YAML.formatted(first, second))).getMessage();
    }

    @Test
    void theObjectFormKeepsTheActionsTheListOfNames() {
        FormIntent form = form(SEND, MARK);

        assertEquals(List.of("send", "markAsSent"), form.getActions(), "every reader of actions keeps reading names");
        FormActionIntent send = form.actionOption("send");
        assertEquals("Send by e-mail", send.getLabel());
        assertEquals(Boolean.TRUE, send.getPrimary());
        assertEquals("No e-mail goes out.", form.actionOption("markAsSent")
                                                .getHelp());
    }

    /** A to-one compared by a seeded NAME is its seed id by the time anything reads it. */
    @Test
    void aSeedNameInTheConditionResolvesToItsId() {
        assertEquals("sentMethod == 1", form(SEND, MARK).actionOption("send")
                                                        .getWhen());
    }

    @Test
    void aBareNameCarriesNoOptions() {
        FormIntent form = form("send", MARK);

        assertEquals(List.of("send", "markAsSent"), form.getActions());
        assertNull(form.actionOption("send"), "a bare name declares nothing about its button");
    }

    @Test
    void anUnknownKeyIsRefusedByName() {
        String message = refusal("{ name: send, lable: Send }", MARK);

        assertTrue(message.contains("form [SendInvoice] action [send] has unknown key [lable]"), message);
        assertTrue(message.contains("label"), "the nearest declared key is suggested: " + message);
    }

    @Test
    void anObjectWithoutANameIsRefused() {
        assertTrue(refusal("{ label: Send }", MARK).contains("needs name:"));
    }

    @Test
    void aConditionOnAnUnknownFieldIsRefusedByName() {
        String message = refusal("{ name: send, when: \"channel == 1\" }", MARK);

        assertTrue(message.contains("form [SendInvoice] action [send] when"), message);
        assertTrue(message.contains("channel"), message);
    }

    @Test
    void aMalformedConditionIsRefused() {
        String message = refusal("{ name: send, when: \"sentMethod is 1\" }", MARK);

        assertTrue(message.contains("form [SendInvoice] action [send] when [sentMethod is 1] must be"), message);
    }

    /** An amount has no exact equality, so a condition on it would never hold. */
    @Test
    void aConditionOnATypeWithoutAnExactEqualityIsRefused() {
        String message = refusal("{ name: send, when: \"total == 10\" }", MARK);

        assertTrue(message.contains("action [send] when [total == 10] compares [total], a [decimal]"), message);
    }

    /** The form evaluates the condition against what it holds: a hop it does not list is not there. */
    @Test
    void aOneHopTermMustBeOneOfTheFormsFields() {
        assertEquals("customer.email != null", form("{ name: send, when: \"customer.email != null\" }", MARK).actionOption("send")
                                                                                                             .getWhen());

        String message = refusal("{ name: send, when: \"customer.name != null\" }", MARK);
        assertTrue(message.contains("when [customer.name != null] reads [customer.name], which the form does not hold"), message);
    }

    @Test
    void aListOfTermsIsAccepted() {
        Object when = form("{ name: send, when: [\"sentMethod == EMAIL\", \"customer.email != null\"] }", MARK).actionOption("send")
                                                                                                               .getWhen();

        assertEquals(List.of("sentMethod == 1", "customer.email != null"), when);
    }

    @Test
    void anActionWrittenTwiceIsRefused() {
        assertTrue(refusal(SEND, "{ name: send, label: Record as sent }").contains("action [send] is declared twice"));
    }

    @Test
    void aValueOfTheWrongShapeIsRefused() {
        assertTrue(refusal("{ name: send, primary: maybe }", MARK).contains("action [send] primary must be true or false"));
        assertTrue(refusal("{ name: send, help: 3 }", MARK).contains("action [send] help must be a non-blank text"));
        assertTrue(refusal("{ name: send, when: 3 }", MARK).contains("action [send] when must be a condition string"));
    }

    /** Close only leaves the form, so there is no case in which it is not offered. */
    @Test
    void closeTakesNoCondition() {
        String yaml = YAML.formatted(SEND, MARK)
                          .replace("      - " + MARK, "      - " + MARK + "\n      - { name: close, when: \"sentMethod == 1\" }");

        String message = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml)).getMessage();
        assertTrue(message.contains("action [close] carries a `when`"), message);
    }
}
