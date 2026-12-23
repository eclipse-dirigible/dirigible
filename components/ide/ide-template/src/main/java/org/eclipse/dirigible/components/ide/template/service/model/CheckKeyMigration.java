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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a Generate does to the check messages a language catalog translates under the positional
 * keys a check had before it was keyed by what it is about (#9492): {@code Order_compare_1} becomes
 * {@code Order_compare_quantity_gt}.
 *
 * <p>
 * A translation moves to the new key when the old key's text in the previous en-US catalog is the
 * text the model now writes under exactly one new key of the same entity and kind, and the language
 * catalog does not translate that key yet - the old key named that check, so its translation does
 * too. Anything else - a text that changed, two checks with one text, a key nothing replaces - is
 * kept where it is and reported, for a person to decide.
 */
final class CheckKeyMigration {

    /**
     * A positional check key - {@code <Entity>_<kind>_<index>} - with the plural suffix a message with
     * a count carries.
     */
    private static final Pattern POSITIONAL = Pattern.compile("(.+_[A-Za-z]+_)\\d+((?:_(?:zero|one|two|few|many|other))?)");

    /** The plural suffix of a key whose message carries a count. */
    private static final Pattern PLURAL_SUFFIX = Pattern.compile("_(?:zero|one|two|few|many|other)$");

    /**
     * The outcome of a migration.
     *
     * @param changed whether the catalog changed
     * @param kept the positional keys no check uses any more and no translation could follow
     */
    record Result(boolean changed, List<String> kept) {
    }

    /**
     * Not instantiable.
     */
    private CheckKeyMigration() {}

    /**
     * Moves the translations under positional keys the model no longer writes.
     *
     * @param translated the {@code checks} section of the catalog in the language, changed in place
     * @param previous the {@code checks} section of the en-US catalog the previous Generate wrote, or
     *        {@code null} when there is none
     * @param written the {@code checks} section of the en-US catalog this Generate writes
     * @return what changed, and what was left for a person
     */
    static Result migrate(Map<String, Object> translated, Map<String, Object> previous, Map<String, Object> written) {
        Map<String, Object> migrated = new LinkedHashMap<>();
        List<String> kept = new ArrayList<>();
        boolean changed = false;
        for (Map.Entry<String, Object> entry : translated.entrySet()) {
            String key = entry.getKey();
            Matcher positional = POSITIONAL.matcher(key);
            if (written.containsKey(key) || !positional.matches()) {
                migrated.put(key, entry.getValue());
                continue;
            }
            String target = successor(key, positional.group(1), positional.group(2), translated, previous, written);
            if (target == null) {
                migrated.put(key, entry.getValue());
                kept.add(key);
            } else {
                migrated.put(target, entry.getValue());
                changed = true;
            }
        }
        if (changed) {
            translated.clear();
            translated.putAll(migrated);
        }
        return new Result(changed, kept);
    }

    /**
     * The one key the model now writes the old key's text under, for the same entity and kind and
     * plural form, which the language does not translate yet; {@code null} when there is not exactly
     * one.
     */
    private static String successor(String key, String entityAndKind, String pluralSuffix, Map<String, Object> translated,
            Map<String, Object> previous, Map<String, Object> written) {
        Object text = previous == null ? null : previous.get(key);
        if (text == null) {
            return null;
        }
        String found = null;
        for (Map.Entry<String, Object> candidate : written.entrySet()) {
            String name = candidate.getKey();
            if (name.startsWith(entityAndKind) && pluralSuffix.equals(pluralSuffixOf(name)) && !translated.containsKey(name)
                    && text.equals(candidate.getValue())) {
                if (found != null) {
                    return null;
                }
                found = name;
            }
        }
        return found;
    }

    /** The plural suffix a key ends with, or the empty one. */
    private static String pluralSuffixOf(String key) {
        Matcher plural = PLURAL_SUFFIX.matcher(key);
        return plural.find() ? plural.group() : "";
    }
}
