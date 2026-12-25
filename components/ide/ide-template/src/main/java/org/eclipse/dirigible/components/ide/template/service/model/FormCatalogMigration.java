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

import static org.eclipse.dirigible.components.ide.template.service.model.ModelValues.asMap;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What a Generate of a form does to the form's catalogs in the other languages (#8786).
 *
 * <p>
 * An input control's texts used to be keyed by their text ({@code t.Requester}) and are now keyed
 * by the control's id ({@code t.requesterId}). A translation still under the old key is moved to
 * the new one - the old key is the current label's, so a label changed before that first Generate
 * cannot be matched, and the catalog's unused key reports it. Nothing else is rewritten: a key no
 * element uses any more, and a field whose English text changed since the last Generate, are only
 * reported ({@link CatalogComparison}), so a person decides about their translation.
 */
final class FormCatalogMigration {

    /**
     * One text of an input control.
     *
     * @param textKey the key its text had before #8786
     * @param key its key
     */
    record Field(String textKey, String key) {
    }

    /**
     * Not instantiable.
     */
    private FormCatalogMigration() {}

    /**
     * The texts of a form's input controls - each control's label and error message.
     *
     * @param node the form model, or any node of it
     * @return the texts, in the form's order
     */
    static List<Field> fields(Object node) {
        List<Field> fields = new ArrayList<>();
        collectFields(node, fields);
        return fields;
    }

    private static void collectFields(Object node, List<Field> fields) {
        if (node instanceof List<?> list) {
            for (Object element : list) {
                collectFields(element, fields);
            }
            return;
        }
        Map<String, Object> map = asMap(node);
        if (map == null) {
            return;
        }
        String key = ModelTranslations.inputControlKey(map);
        if (key != null) {
            addField(fields, map, "label", key);
            addField(fields, map, "errorMessage", key + ModelTranslations.ERROR_SUFFIX);
        }
        for (Object value : map.values()) {
            if (value instanceof Map || value instanceof List) {
                collectFields(value, fields);
            }
        }
    }

    private static void addField(List<Field> fields, Map<String, Object> control, String property, String key) {
        Object text = control.get(property);
        if (text != null && !text.toString()
                                 .isEmpty()) {
            fields.add(new Field(ModelTranslations.translationId(text.toString()), key));
        }
    }

    /**
     * Moves the translations of a catalog in another language from their old text keys to the input
     * controls' keys. An old key is removed only when no element of the form uses it any more - a
     * header or a button with the field's text still does.
     *
     * @param fields the texts of the form's input controls
     * @param translations the catalog's {@code t} section, changed in place
     * @param used the keys the form uses now
     * @return whether the catalog changed
     */
    static boolean migrate(List<Field> fields, Map<String, Object> translations, Set<String> used) {
        Set<String> moved = new LinkedHashSet<>();
        for (Field field : fields) {
            if (translations.containsKey(field.textKey()) && !translations.containsKey(field.key())) {
                translations.put(field.key(), translations.get(field.textKey()));
                moved.add(field.textKey());
            }
        }
        for (String textKey : moved) {
            if (!used.contains(textKey)) {
                translations.remove(textKey);
            }
        }
        return !moved.isEmpty();
    }
}
