/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.i18n;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A text missing in the requested language is looked up in the installation's default language
 * before the authored text (#9373).
 */
class CatalogMessagesDefaultLanguageTest {

    private static final String KEY = "app:messages.saved";

    private static final Map<String, String> AUTHORED = Map.of(PluralCategories.OTHER, "Saved");

    /** The catalogs: {@code language -> key -> text}. */
    private static final Map<String, Map<String, String>> CATALOGS = Map.of( //
            "bg", Map.of(KEY, "Записано", "app:messages.rows_one", "{{count}} ред", "app:messages.rows_other", "{{count}} реда"), //
            "ro", Map.of("app:messages.deleted", "Șters"));

    private final List<String> asked = new ArrayList<>();

    @AfterEach
    void restoreLanguages() {
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
    }

    @Test
    void a_text_missing_in_the_requested_language_reads_the_default_language() {
        offer("bg,en,ro");

        assertThat(resolve("ro", "app:messages.deleted", Map.of())).isEqualTo("Șters");
        assertThat(resolve("ro", KEY, Map.of())).isEqualTo("Записано");
        assertThat(resolve("ro", "app:messages.unknown", Map.of())).isEqualTo("Saved");
    }

    @Test
    void the_plural_category_is_the_one_of_the_language_the_text_is_found_in() {
        offer("bg,en,ru");

        // Russian reads 5 as "many", which the Bulgarian catalog has no entry for: Bulgarian reads it as
        // "other".
        assertThat(resolve("ru", "app:messages.rows", Map.of("count", 5))).isEqualTo("5 реда");
        assertThat(resolve("ru", "app:messages.rows", Map.of("count", 1))).isEqualTo("1 ред");
    }

    @Test
    void the_default_language_is_not_read_again_when_it_is_the_requested_one() {
        offer("bg,en");

        assertThat(resolve("bg-BG", "app:messages.unknown", Map.of())).isEqualTo("Saved");
        assertThat(asked).containsOnly("bg-BG");
    }

    @Test
    void an_english_default_language_leaves_the_authored_text() {
        offer("en,bg,ro");

        assertThat(resolve("ro", KEY, Map.of())).isEqualTo("Saved");
        assertThat(asked).containsOnly("ro");
    }

    @Test
    void an_english_request_reads_the_authored_text_not_the_default_language() {
        offer("bg,en");

        assertThat(resolve("en", KEY, Map.of())).isEqualTo("Saved");
        assertThat(resolve("en-US", KEY, Map.of())).isEqualTo("Saved");
        assertThat(asked).containsOnly("en", "en-US");
    }

    @Test
    void no_requested_language_reads_the_authored_text() {
        offer("bg,en");

        assertThat(resolve(null, KEY, Map.of())).isEqualTo("Saved");
        assertThat(asked).isEmpty();
    }

    private String resolve(String language, String key, Map<String, Object> params) {
        return CatalogMessages.resolve(language, this::read, List.of(key), AUTHORED, params);
    }

    private String read(String language, String key) {
        asked.add(language);
        String code = language.substring(0, 2);
        return CATALOGS.getOrDefault(code, Map.of())
                       .get(key);
    }

    private static void offer(String languages) {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), languages);
    }
}
