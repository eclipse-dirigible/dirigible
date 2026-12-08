/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.form;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.base.helpers.JsonHelper;
import org.eclipse.dirigible.components.intent.model.FormIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.Test;

/**
 * What the object form of a task form's action emits on its button (issue #9196): the authored
 * caption, the {@code help} line, the look {@code primary} decides, and {@code visibleWhen} - the
 * condition's terms, each naming the form-model variable the form reads it from. A form of bare
 * names is emitted as it always was.
 */
class TaskFormActionOptionsTest {

    private static final String OBJECT_ACTIONS =
            """
                        actions:
                          - { name: send, label: Send by e-mail, when: ["sentMethod == EMAIL", "customer.email != null", "state != 'ON HOLD'"], primary: true }
                          - { name: markAsSent, label: Mark as sent, help: "The invoice was handed over another way; no e-mail goes out." }
                    """;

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
                  - { name: email, type: string, length: 50 }
              - name: Invoice
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: state, type: string, length: 20 }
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
                  - { name: send,   kind: userTask, args: { assignee: clerk, form: SendInvoice } }
                  - { name: mailed, kind: decision, args: { if: "action == 'send'", then: mail, else: record } }
                  - { name: mail,   kind: serviceTask, args: { setField: state, value: MAILED, next: done } }
                  - { name: record, kind: serviceTask, args: { setField: state, value: SENT, next: done } }
                  - { name: done,   kind: end }
            forms:
              - name: SendInvoice
                forEntity: Invoice
                fields: [state, customer.email, sentMethod]
                editable: [sentMethod]
            %s
            permissions:
              - { role: Clerk, description: Clerk, can: [Invoice:read] }
            """;

    private static final String BARE_ACTIONS = "    actions: [send, markAsSent]\n";

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> buttons(String actions) {
        Map<String, Object> form = FormIntentGenerator.buildFormsForTest(IntentParser.parse(YAML.formatted(actions)))
                                                      .get("SendInvoice");
        List<Map<String, Object>> controls = (List<Map<String, Object>>) form.get("form");
        return (List<Map<String, Object>>) controls.get(controls.size() - 1)
                                                   .get("children");
    }

    private static Map<String, Object> button(String actions, String callback) {
        return buttons(actions).stream()
                               .filter(b -> callback.equals(b.get("callback")))
                               .findFirst()
                               .orElseThrow();
    }

    @Test
    void theButtonCarriesTheAuthoredCaptionAndItsHelp() {
        assertEquals("Send by e-mail", button(OBJECT_ACTIONS, "onSendClicked()").get("label"));
        Map<String, Object> mark = button(OBJECT_ACTIONS, "onMarkAsSentClicked()");
        assertEquals("Mark as sent", mark.get("label"));
        assertEquals("The invoice was handed over another way; no e-mail goes out.", mark.get("help"));
    }

    /** Each term names the variable of the form's model it reads, and the literal as text. */
    @Test
    void theConditionIsEmittedAsTermsOverTheFormsModel() {
        assertEquals(
                List.of(Map.of("model", "SentMethod", "equal", true, "value", "1"), Map.of("model", "customer_email", "equal", false),
                        Map.of("model", "State", "equal", false, "value", "ON HOLD")),
                button(OBJECT_ACTIONS, "onSendClicked()").get("visibleWhen"));
        assertFalse(button(OBJECT_ACTIONS, "onMarkAsSentClicked()").containsKey("visibleWhen"), "no condition, always offered");
    }

    /** One filled button per case: the declared primary, the other completing action outlined. */
    @Test
    void aDeclaredPrimaryLeavesTheOtherCompletingActionsOutlined() {
        assertEquals("emphasized", button(OBJECT_ACTIONS, "onSendClicked()").get("type"));
        assertEquals("outline", button(OBJECT_ACTIONS, "onMarkAsSentClicked()").get("type"));
        assertEquals("outline", button(OBJECT_ACTIONS, "onCloseClicked()").get("type"));
    }

    @Test
    void anActionMayStepBackOnItsOwn() {
        String actions = "    actions:\n      - send\n      - { name: markAsSent, primary: false }\n";

        assertEquals("emphasized", button(actions, "onSendClicked()").get("type"));
        assertEquals("outline", button(actions, "onMarkAsSentClicked()").get("type"));
    }

    /** The acceptance of the issue: a model with string actions generates what it generated before. */
    @Test
    void bareNamesEmitTheButtonsTheyAlwaysDid() {
        String bare = JsonHelper.toJson(buttons(BARE_ACTIONS));
        String objectsDeclaringNothing = JsonHelper.toJson(buttons("    actions:\n      - { name: send }\n      - { name: markAsSent }\n"));

        assertEquals(bare, objectsDeclaringNothing);
        for (Map<String, Object> button : buttons(BARE_ACTIONS)) {
            assertEquals(List.of("controlId", "groupId", "label", "type", "isSubmit", "isCompact", "callback"),
                    List.copyOf(button.keySet()));
        }
        assertEquals("emphasized", button(BARE_ACTIONS, "onMarkAsSentClicked()").get("type"));
    }

    /**
     * A task's separation refusal names the action by the catalog key of the caption the form shows.
     */
    @Test
    void theCatalogKeyOfAnActionFollowsItsAuthoredCaption() {
        IntentModel model = IntentParser.parse(YAML.formatted(OBJECT_ACTIONS));
        FormIntent form = model.getForms()
                               .get(0);

        assertEquals("billing:SendInvoice-form.t.Sendbye-mail", FormIntentGenerator.actionButtonLabelKey("billing", form, "send"));
        assertEquals("billing:SendInvoice-form.t.Close", FormIntentGenerator.actionButtonLabelKey("billing", form, "close"));
        assertEquals("Mark as sent", FormIntentGenerator.actionButtonLabel(form, "markAsSent"));
    }
}
