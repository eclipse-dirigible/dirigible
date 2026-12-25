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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Compares a catalog in another language with the English catalog a Generate writes, key by key
 * over every section (#9490): what the language does not translate yet, what it translates although
 * the English text changed since the last Generate, and what it keeps although the English catalog
 * has no such key any more. A key is a text's dotted path under the catalog's prefix
 * ({@code t.CUSTOMER}, {@code actionTexts.Invoice.description}); a plural key counts as present
 * when any of its forms is.
 */
final class CatalogComparison {

    /** The plural categories a catalog key may end in, as i18next names them. */
    private static final List<String> PLURAL_CATEGORIES = List.of("zero", "one", "two", "few", "many", "other");

    /**
     * An English text that changed since the last Generate.
     *
     * @param key the text's key
     * @param before its previous English
     * @param after its English now
     */
    record Change(String key, String before, String after) {
    }

    /**
     * What a language's catalog lacks, keeps or has to check.
     *
     * @param untranslated the English keys the language has no translation of, in catalog order
     * @param changed the English texts that changed while the language translates them
     * @param orphaned the language's keys the English catalog no longer has, in catalog order
     */
    record Result(List<String> untranslated, List<Change> changed, List<String> orphaned) {
    }

    /**
     * Not instantiable.
     */
    private CatalogComparison() {}

    /**
     * The texts of a catalog, keyed by their dotted path under its prefix.
     *
     * @param catalog the object under the catalog's prefix, or {@code null}
     * @return the texts, in catalog order
     */
    static Map<String, String> texts(Object catalog) {
        Map<String, String> texts = new LinkedHashMap<>();
        collect("", catalog, texts);
        return texts;
    }

    private static void collect(String path, Object node, Map<String, String> texts) {
        Map<String, Object> map = asMap(node);
        if (map == null) {
            if (node != null && !path.isEmpty()) {
                texts.put(path, node.toString());
            }
            return;
        }
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            collect(path.isEmpty() ? entry.getKey() : path + "." + entry.getKey(), entry.getValue(), texts);
        }
    }

    /**
     * Compares a language's catalog with the English one.
     *
     * @param previous the English texts of the last Generate; empty at the first
     * @param english the English texts this Generate writes
     * @param language the language's texts
     * @return what the language lacks, keeps or has to check
     */
    static Result compare(Map<String, String> previous, Map<String, String> english, Map<String, String> language) {
        Set<String> translated = bases(language.keySet());
        Set<String> written = bases(english.keySet());
        List<String> untranslated = new ArrayList<>();
        List<Change> changed = new ArrayList<>();
        for (Map.Entry<String, String> entry : english.entrySet()) {
            String key = entry.getKey();
            if (!translated.contains(base(key))) {
                untranslated.add(key);
                continue;
            }
            String before = previous.get(key);
            if (before != null && !before.equals(entry.getValue())) {
                changed.add(new Change(key, before, entry.getValue()));
            }
        }
        List<String> orphaned = language.keySet()
                                        .stream()
                                        .filter(key -> !written.contains(base(key)))
                                        .toList();
        return new Result(untranslated, changed, orphaned);
    }

    private static Set<String> bases(Set<String> keys) {
        return keys.stream()
                   .map(CatalogComparison::base)
                   .collect(Collectors.toSet());
    }

    /** A key without its plural category, if it carries one. */
    private static String base(String key) {
        for (String category : PLURAL_CATEGORIES) {
            String suffix = "_" + category;
            if (key.endsWith(suffix)) {
                return key.substring(0, key.length() - suffix.length());
            }
        }
        return key;
    }
}
