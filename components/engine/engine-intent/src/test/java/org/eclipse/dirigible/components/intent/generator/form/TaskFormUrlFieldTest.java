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

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.Test;

/**
 * A {@code format: url} field on a review task form (issue #9249) is a textfield of type
 * {@code url}, which the form renders as a link when the field is read-only - on the record's own
 * field and on a {@code relation.field} path onto one alike. A plain string stays a text field.
 */
class TaskFormUrlFieldTest {

    private static final String YAML = """
            name: review
            entities:
              - name: Request
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string }
                  - { name: requestUrl, type: string, length: 2000, format: url }
              - name: Decision
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string }
                relations:
                  - { name: request, kind: manyToOne, to: Request }
            processes:
              - name: Review
                trigger: { onCreate: Request }
                steps:
                  - { name: review, kind: userTask, args: { assignee: manager, form: ReviewRequest } }
                  - { name: done, kind: end }
              - name: Decide
                trigger: { onCreate: Decision }
                steps:
                  - { name: decide, kind: userTask, args: { assignee: manager, form: ReviewDecision } }
                  - { name: done, kind: end }
            forms:
              - name: ReviewRequest
                forEntity: Request
                fields: [title, requestUrl]
                actions: [done]
              - name: ReviewDecision
                forEntity: Decision
                fields: [request.requestUrl, note]
                actions: [done]
            """;

    @Test
    void theOwnUrlFieldIsAUrlTextfield() {
        Map<String, Object> url = control("ReviewRequest", "RequestUrlId");
        assertEquals("input-textfield", url.get("controlId"));
        assertEquals("url", url.get("type"));
        assertEquals("text", control("ReviewRequest", "TitleId").get("type"), "a plain string stays a text field");
    }

    @Test
    void aRelationPathOntoAUrlFieldIsAUrlTextfield() {
        assertEquals("url", control("ReviewDecision", "RequestRequestUrlId").get("type"));
        assertEquals("text", control("ReviewDecision", "NoteId").get("type"));
    }

    private static Map<String, Object> control(String formName, String id) {
        Map<String, Object> form = FormIntentGenerator.buildFormsForTest(IntentParser.parse(YAML))
                                                      .get(formName);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> controls = (List<Map<String, Object>>) form.get("form");
        return controls.stream()
                       .filter(c -> id.equals(c.get("id")))
                       .findFirst()
                       .orElseThrow(() -> new AssertionError("no control [" + id + "] in " + controls));
    }
}
