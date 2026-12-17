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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.i18n.CatalogMessages.CatalogReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonParseException;

/**
 * What a Generate of a model does to the check messages of the model's catalogs in the other
 * languages (#9358).
 *
 * <p>
 * A check message whose text counts something is written in plural forms since #8777 -
 * {@code deleteReference} became {@code deleteReference_one} / {@code deleteReference_other} - and
 * the runtime reads a catalog's plain key before the platform's translation, so a catalog
 * translated before still answered the old text ("3 запис(а)"). A plain key the model now writes
 * only in plural forms is replaced by the platform's plural forms in that language when its text is
 * the platform's own old text, i.e. a copy nobody changed. A text the project wrote itself is never
 * touched: it is reported, so a person translates the plural forms.
 */
final class ModelCatalogMigration {

    private static final Logger LOGGER = LoggerFactory.getLogger(ModelCatalogMigration.class);

    /** The plural categories a catalog key may end in, as i18next names them. */
    private static final List<String> PLURAL_CATEGORIES = List.of("zero", "one", "two", "few", "many", "other");

    /** The platform's shared check messages, in every shipped language. */
    private static final String PLATFORM_CHECKS = "application-core:generated.checks.";

    /**
     * The outcome of a migration.
     *
     * @param changed whether the catalog changed
     * @param kept the plain keys left as they are, because their text is the project's own
     * @param unread the plain keys left as they are because the platform's catalog in the language
     *        cannot be read (#9498), each with what the parser says
     */
    record Result(boolean changed, List<String> kept, Map<String, String> unread) {
    }

    /**
     * Not instantiable.
     */
    private ModelCatalogMigration() {}

    /**
     * Replaces the plain check messages the model now writes only in plural forms.
     *
     * @param checks the {@code checks} section of the catalog in the language, changed in place
     * @param written the {@code checks} section of the en-US catalog this Generate writes
     * @param language the catalog's language, as its folder is named
     * @param platform reads the platform's catalogs
     * @return what changed, and what was left for a person
     */
    static Result migrate(Map<String, Object> checks, Map<String, Object> written, String language, CatalogReader platform) {
        Map<String, Object> migrated = new LinkedHashMap<>();
        List<String> kept = new ArrayList<>();
        Map<String, String> unread = new LinkedHashMap<>();
        boolean changed = false;
        for (Map.Entry<String, Object> entry : checks.entrySet()) {
            String key = entry.getKey();
            if (!isReplacedByPluralForms(key, checks, written)) {
                migrated.put(key, entry.getValue());
                continue;
            }
            Map<String, String> forms;
            String old;
            try {
                forms = platformForms(key, language, platform);
                old = platform.read(language, PLATFORM_CHECKS + key);
            } catch (JsonParseException e) {
                LOGGER.debug("The platform's [{}] catalog cannot be read for [checks.{}]", LogSanitizer.sanitize(language),
                        LogSanitizer.sanitize(key), e);
                migrated.put(key, entry.getValue());
                unread.put(key, ModelJson.parseError(e));
                continue;
            }
            if (old != null && old.equals(entry.getValue()) && forms.containsKey(key + "_other")) {
                migrated.putAll(forms);
                changed = true;
            } else {
                migrated.put(key, entry.getValue());
                kept.add(key);
            }
        }
        if (changed) {
            checks.clear();
            checks.putAll(migrated);
        }
        return new Result(changed, kept, unread);
    }

    /**
     * The plural forms the en-US catalog writes for a key, for a person to translate.
     *
     * @param key the plain key
     * @param written the {@code checks} section of the en-US catalog
     * @return the forms' keys, in catalog order
     */
    static List<String> pluralForms(String key, Map<String, Object> written) {
        return written.keySet()
                      .stream()
                      .filter(candidate -> isPluralFormOf(candidate, key))
                      .toList();
    }

    /**
     * Whether the model writes a key only in plural forms now, and the language's catalog carries none
     * of them yet.
     */
    private static boolean isReplacedByPluralForms(String key, Map<String, Object> checks, Map<String, Object> written) {
        if (written.containsKey(key) || !written.containsKey(key + "_other")) {
            return false;
        }
        return checks.keySet()
                     .stream()
                     .noneMatch(candidate -> isPluralFormOf(candidate, key));
    }

    private static boolean isPluralFormOf(String candidate, String key) {
        return PLURAL_CATEGORIES.stream()
                                .anyMatch(category -> candidate.equals(key + "_" + category));
    }

    /** The plural forms the platform's catalog in the language carries for a key, in CLDR order. */
    private static Map<String, String> platformForms(String key, String language, CatalogReader platform) {
        Map<String, String> forms = new LinkedHashMap<>();
        for (String category : PLURAL_CATEGORIES) {
            String text = platform.read(language, PLATFORM_CHECKS + key + "_" + category);
            if (text != null) {
                forms.put(key + "_" + category, text);
            }
        }
        return forms;
    }
}
