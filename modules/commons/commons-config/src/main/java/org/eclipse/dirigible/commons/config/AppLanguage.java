/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.commons.config;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * A language the platform speaks, in the one form every layer reads it in (#9162). The same
 * language arrives as {@code bg} (the {@code _LANG} tables, the seeds), {@code bg-BG} (a locale, a
 * catalog folder), and whatever a configuration or an {@code Accept-Language} header spells -
 * {@code BG}, {@code bg-bg}, {@code bg_BG}; this reads all of them, and {@link #matches(String)} /
 * {@link #pick(Collection, String)} are the one rule by which a language finds a locale, a catalog
 * folder or a translation row.
 */
public final class AppLanguage {

    /** The wildcard a request sends when it names no language. */
    private static final String ANY = "*";

    private final String code;

    private final String locale;

    private AppLanguage(String code, String locale) {
        this.code = code;
        this.locale = locale;
    }

    /**
     * Reads a language however it is spelled: {@code bg}, {@code BG}, {@code bg-BG}, {@code bg_BG},
     * {@code bg-bg}.
     *
     * @param language the language, may be {@code null}
     * @return the language, or empty for a blank, a wildcard or an unreadable value - never an
     *         exception
     */
    public static Optional<AppLanguage> of(String language) {
        if (language == null) {
            return Optional.empty();
        }
        String tag = language.trim()
                             .replace('_', '-');
        if (tag.isEmpty() || ANY.equals(tag)) {
            return Optional.empty();
        }
        Locale parsed = Locale.forLanguageTag(tag);
        if (parsed.getLanguage()
                  .isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new AppLanguage(parsed.getLanguage(), parsed.toLanguageTag()));
    }

    /**
     * The primary language subtag, lower case: {@code bg} of {@code bg-BG} - the code the {@code _LANG}
     * rows and the seeds carry.
     *
     * @return the code
     */
    public String code() {
        return code;
    }

    /**
     * The normalized tag: {@code bg-BG} of {@code bg_bg}, {@code bg} when only that was given - the
     * form a locale and a catalog folder are named in.
     *
     * @return the tag
     */
    public String locale() {
        return locale;
    }

    /**
     * Whether a language, however spelled, is this one: the same tag ignoring case, else the same
     * primary subtag - {@code bg-BG} matches {@code bg} and {@code bg} matches {@code bg-BG}.
     *
     * @param other the other language
     * @return true when it is this language
     */
    public boolean matches(String other) {
        return of(other).map(that -> that.code.equals(code))
                        .orElse(false);
    }

    /**
     * The candidate a language finds among locale ids or catalog folders - the one rule (#9162): the
     * candidate naming it exactly, ignoring case and {@code _} / {@code -}, else the first one sharing
     * its primary subtag in alphabetical order.
     *
     * @param candidates the locale ids or folder names
     * @param language the language looked for
     * @return the matching candidate as written, or empty
     */
    public static Optional<String> pick(Collection<String> candidates, String language) {
        Optional<AppLanguage> wanted = of(language);
        if (wanted.isEmpty() || candidates == null) {
            return Optional.empty();
        }
        Optional<String> exact = exact(candidates, wanted.get());
        if (exact.isPresent()) {
            return exact;
        }
        return candidates.stream()
                         .filter(Objects::nonNull)
                         .sorted()
                         .filter(candidate -> wanted.get()
                                                    .matches(candidate))
                         .findFirst();
    }

    /**
     * The same rule over candidates whose order means something - the offered languages, the default
     * one first: the candidate naming the language exactly, else the first one sharing its primary
     * subtag in the order given, not in alphabetical order (#9376). {@link #pick(Collection, String)}
     * sorts because a folder listing has no order of its own.
     *
     * @param candidates the candidates, in their order
     * @param language the language looked for
     * @return the matching candidate as written, or empty
     */
    public static Optional<String> pickInOrder(List<String> candidates, String language) {
        Optional<AppLanguage> wanted = of(language);
        if (wanted.isEmpty() || candidates == null) {
            return Optional.empty();
        }
        Optional<String> exact = exact(candidates, wanted.get());
        if (exact.isPresent()) {
            return exact;
        }
        return candidates.stream()
                         .filter(Objects::nonNull)
                         .filter(candidate -> wanted.get()
                                                    .matches(candidate))
                         .findFirst();
    }

    /** The candidate naming a language exactly, ignoring case and {@code _} / {@code -}. */
    private static Optional<String> exact(Collection<String> candidates, AppLanguage wanted) {
        return candidates.stream()
                         .filter(Objects::nonNull)
                         .filter(candidate -> of(candidate).map(that -> that.locale.equalsIgnoreCase(wanted.locale))
                                                           .orElse(false))
                         .findFirst();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof AppLanguage that && locale.equals(that.locale);
    }

    @Override
    public int hashCode() {
        return locale.hashCode();
    }

    @Override
    public String toString() {
        return locale;
    }
}
