/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.template.service.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.dirigible.components.ide.template.service.model.FormCatalogMigration.Field;
import org.junit.jupiter.api.Test;

/**
 * A form's input controls are keyed by their id, not by their text (#8786): renaming a label keeps
 * its translation, two fields with one label are translated apart, and a catalog in another
 * language moves to the new keys at the first Generate, reporting what it cannot decide.
 */
class FormTranslationKeysTest {

    @Test
    void an_input_control_is_keyed_by_its_id_and_everything_else_by_its_text() {
        Map<String, Object> form = form();

        Map<String, Object> translations = ModelTranslations.formTranslations(form);

        assertEquals("Requester", translations.get("requesterId"));
        assertEquals("Incorrect input", translations.get("requesterId_error"));
        assertEquals("Requester", translations.get("approverId"), "two fields with one label have a key each");
        // a header, a button and an option of a select keep their text keys, as before
        assertEquals("Process leave request", translations.get("Processleaverequest"));
        assertEquals("Approve", translations.get("Approve"));
        assertEquals("Annual leave", translations.get("Annualleave"));
        assertFalse(translations.containsKey("Requester"), "no field is keyed by its text any more");

        Map<String, Object> requester = element(form, 1);
        assertEquals("requesterId", requester.get("translation"), "the rendered form asks for the id key");
        assertEquals("requesterId_error", requester.get("errorTranslation"));
    }

    @Test
    void renaming_a_label_keeps_its_key() {
        Map<String, Object> form = form();
        element(form, 1).put("label", "Applicant");

        Map<String, Object> translations = ModelTranslations.formTranslations(form);

        assertEquals("Applicant", translations.get("requesterId"));
    }

    @Test
    void an_input_control_without_an_id_keeps_its_text_key() {
        Map<String, Object> control = new LinkedHashMap<>(Map.of("controlId", "input-textfield", "id", " ", "label", "Notes"));

        assertEquals("Notes", ModelTranslations.formTranslations(List.of(control))
                                               .get("Notes"));
    }

    /** The line explaining a button (a task-form action's help, #9196) is keyed beside its caption. */
    @Test
    void a_help_line_is_keyed_beside_the_label_it_explains() {
        Map<String, Object> button = new LinkedHashMap<>(
                Map.of("controlId", "button", "label", "Mark as sent", "help", "No e-mail goes out.", "callback", "onMarkAsSentClicked()"));

        Map<String, Object> translations = ModelTranslations.formTranslations(List.of(button));

        assertEquals("Mark as sent", translations.get("Markassent"));
        assertEquals("No e-mail goes out.", translations.get("Markassent_help"));
        assertEquals("Markassent_help", button.get("helpTranslation"), "the rendered form asks for the help key");
    }

    @Test
    void a_translation_moves_from_the_old_text_key_to_the_field_key() {
        List<Field> fields = FormCatalogMigration.fields(form());
        Map<String, Object> bulgarian =
                new LinkedHashMap<>(Map.of("Requester", "Заявител", "Incorrectinput", "Грешна стойност", "Approve", "Одобри"));
        Set<String> used = ModelTranslations.formTranslations(form())
                                            .keySet();

        assertTrue(FormCatalogMigration.migrate(fields, bulgarian, used));

        assertEquals("Заявител", bulgarian.get("requesterId"));
        assertEquals("Заявител", bulgarian.get("approverId"), "both fields that read the old label get its translation");
        assertEquals("Грешна стойност", bulgarian.get("requesterId_error"));
        assertEquals("Одобри", bulgarian.get("Approve"), "a button keeps its text key");
        assertFalse(bulgarian.containsKey("Requester"), "the old text key goes once nothing uses it");
        assertFalse(bulgarian.containsKey("Incorrectinput"));
    }

    @Test
    void an_old_text_key_another_element_still_uses_stays() {
        Map<String, Object> form = form();
        // a header with the field's text still asks for t.Requester
        elements(form).add(new LinkedHashMap<>(Map.of("controlId", "header", "label", "Requester")));
        Map<String, Object> bulgarian = new LinkedHashMap<>(Map.of("Requester", "Заявител"));

        FormCatalogMigration.migrate(FormCatalogMigration.fields(form), bulgarian, ModelTranslations.formTranslations(form)
                                                                                                    .keySet());

        assertEquals("Заявител", bulgarian.get("requesterId"));
        assertEquals("Заявител", bulgarian.get("Requester"));
    }

    @Test
    void a_translation_already_under_the_field_key_is_not_overwritten() {
        Map<String, Object> bulgarian = new LinkedHashMap<>(Map.of("Requester", "стар", "requesterId", "Заявител"));

        FormCatalogMigration.migrate(FormCatalogMigration.fields(form()), bulgarian, ModelTranslations.formTranslations(form())
                                                                                                      .keySet());

        assertEquals("Заявител", bulgarian.get("requesterId"));
    }

    @Test
    void a_key_no_element_uses_is_reported() {
        Map<String, Object> bulgarian = new LinkedHashMap<>(Map.of("requesterId", "Заявител", "Confirm", "Потвърди"));

        assertEquals(Set.of("Confirm"), FormCatalogMigration.unusedKeys(bulgarian, ModelTranslations.formTranslations(form())
                                                                                                    .keySet()));
    }

    @Test
    void a_field_whose_english_text_changed_is_reported_with_its_previous_text() {
        Map<String, Object> form = form();
        element(form, 1).put("label", "Applicant");

        List<Map.Entry<Field, String>> changed = FormCatalogMigration.changedTexts(FormCatalogMigration.fields(form),
                Map.of("requesterId", "Requester", "approverId", "Requester"));

        assertEquals(1, changed.size());
        assertEquals("requesterId", changed.get(0)
                                           .getKey()
                                           .controlId());
        assertEquals("Applicant", changed.get(0)
                                         .getKey()
                                         .text());
        assertEquals("Requester", changed.get(0)
                                         .getValue());
    }

    /** A header, two fields with one label (the first with an error message), a select and a button. */
    private static Map<String, Object> form() {
        Map<String, Object> select = new LinkedHashMap<>(Map.of("controlId", "input-select", "id", "kindId", "label", "Kind", "options",
                List.of(new LinkedHashMap<>(Map.of("label", "Annual leave", "value", "annual")))));
        Map<String, Object> form = new LinkedHashMap<>();
        form.put("form",
                new ArrayList<>(List.of(new LinkedHashMap<>(Map.of("controlId", "header", "label", "Process leave request")),
                        new LinkedHashMap<>(Map.of("controlId", "input-textfield", "id", "requesterId", "label", "Requester",
                                "errorMessage", "Incorrect input")),
                        new LinkedHashMap<>(Map.of("controlId", "input-textfield", "id", "approverId", "label", "Requester")), select,
                        new LinkedHashMap<>(Map.of("controlId", "button", "label", "Approve")))));
        return form;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> elements(Map<String, Object> form) {
        return (List<Object>) form.get("form");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> element(Map<String, Object> form, int index) {
        return (Map<String, Object>) elements(form).get(index);
    }
}
