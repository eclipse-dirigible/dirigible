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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.dirigible.commons.config.AppLanguage;
import org.eclipse.dirigible.commons.config.ApplicationLanguages;
import org.eclipse.dirigible.repository.api.ICollection;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Resolves a server-side message from the catalogs the screens are translated with - the one
 * mechanism behind the check messages of a generated application (the SDK's {@code CheckMessages})
 * and the refusals of the platform's own endpoints (dirigible #8856).
 *
 * <p>
 * A message is a fully qualified key ({@code <project>:<path>}) and its default-language text. In
 * the requested language the first of the given keys a catalog of that language carries wins, else
 * the same in the installation's default language ({@link ApplicationLanguages#defaultLanguage()},
 * the language the administrator put first) when it is another language than the requested one and
 * not English, else the default text (#9373). Placeholders - {@code {name}}, its i18next spelling
 * {@code {{name}}}, either with an optional {@code , lowercase} format - are interpolated AFTER
 * translation, so a translation may move them. When the parameters carry a whole-number
 * {@code count}, the catalog's {@code <key>_one} / {@code _few} / {@code _many} / {@code _other}
 * entry the language's CLDR rule picks wins over the plain {@code <key>}, as i18next does in the
 * browser.
 *
 * <p>
 * Resolution never fails the message it serves: a catalog that cannot be read is skipped and the
 * next source used.
 */
public final class CatalogMessages {

    private static final Logger LOGGER = LoggerFactory.getLogger(CatalogMessages.class);

    /**
     * {@code {{name}}} (i18next) or {@code {name}} (the authored DSL form), each with an optional
     * {@code , format}; a name may be a one-hop path, {@code {Category.code}} (#8665).
     */
    private static final Pattern PLACEHOLDER =
            Pattern.compile("\\{\\{\\s*([\\w.]+)\\s*(?:,\\s*(\\w+)\\s*)?\\}\\}|\\{([\\w.]+)(?:\\s*,\\s*(\\w+))?\\}");

    /** The format of a label inside a sentence (#8777), as the browser's formatter names it. */
    private static final String LOWERCASE = "lowercase";

    /** The parameter whose value picks a plural form, as in i18next. */
    private static final String COUNT = "count";

    /**
     * The language of the default texts: the platform and the generated code author them in English.
     */
    public static final String DEFAULT_LANGUAGE = "en";

    /** Reads one language's catalog entry for a key. */
    @FunctionalInterface
    public interface CatalogReader {

        /**
         * The catalog text of a key in one language.
         *
         * @param language the language (e.g. {@code bg}, {@code bg-BG})
         * @param catalogKey the fully qualified key ({@code <project>:<path>})
         * @return the translated text, or {@code null} when the language's catalogs do not carry it
         */
        String read(String language, String catalogKey);
    }

    private CatalogMessages() {}

    /**
     * Resolves a message whose default text may have plural forms: the first key the language's
     * catalogs carry - the entry of the plural category {@code count} falls into, else the plain one -
     * else the default text of that category, and interpolates the placeholders into the winner.
     *
     * @param language the language, may be blank
     * @param catalogs the catalog reader
     * @param catalogKeys the fully qualified keys to try, in order; a {@code null} entry is skipped
     * @param texts the default-language text by CLDR plural category; {@code other} is required
     * @param params the placeholder values
     * @return the resolved text
     */
    public static String resolve(String language, CatalogReader catalogs, List<String> catalogKeys, Map<String, String> texts,
            Map<String, Object> params) {
        Long count = wholeCount(params);
        String normalized = normalize(language);
        if (normalized != null) {
            String resolved = resolveIn(normalized, catalogs, catalogKeys, count, params);
            if (resolved != null) {
                return resolved;
            }
            String fallback = fallbackLanguage(normalized);
            resolved = fallback == null ? null : resolveIn(fallback, catalogs, catalogKeys, count, params);
            if (resolved != null) {
                return resolved;
            }
        }
        String category = count == null ? null : PluralCategories.of(DEFAULT_LANGUAGE, count);
        String text = category == null ? null : texts.get(category);
        return interpolate(text == null ? texts.get(PluralCategories.OTHER) : text, params, DEFAULT_LANGUAGE);
    }

    /**
     * The first of the keys one language's catalogs carry, interpolated in that language - the plural
     * category picked by that language's rule - or {@code null} when none carries one.
     */
    private static String resolveIn(String language, CatalogReader catalogs, List<String> catalogKeys, Long count,
            Map<String, Object> params) {
        String category = count == null ? null : PluralCategories.of(language, count);
        for (String catalogKey : catalogKeys) {
            if (catalogKey == null || catalogKey.indexOf(':') <= 0) {
                continue;
            }
            String resolved = readEntry(catalogs, language, catalogKey, category);
            if (!isBlank(resolved)) {
                return interpolate(resolved, params, language);
            }
        }
        return null;
    }

    /**
     * The installation's default language, when a text missing in the requested language is looked up
     * in it: not when it is the requested language, and not when it is English, whose text is the
     * default text itself. Not for an English request either: the default text is English, so an
     * English reader whose catalog lacks a key reads it - as the browser does, which loads no second
     * catalog for English - never the default language's (#9373).
     */
    private static String fallbackLanguage(String requested) {
        if (AppLanguage.of(requested)
                       .filter(language -> language.matches(DEFAULT_LANGUAGE))
                       .isPresent()) {
            return null;
        }
        return AppLanguage.of(ApplicationLanguages.defaultLanguage())
                          .filter(fallback -> !fallback.matches(requested) && !fallback.matches(DEFAULT_LANGUAGE))
                          .map(AppLanguage::locale)
                          .orElse(null);
    }

    /** A key's entry of a plural category, else its plain entry. */
    private static String readEntry(CatalogReader catalogs, String language, String catalogKey, String category) {
        String resolved = category == null ? null : read(catalogs, language, catalogKey + "_" + category);
        return isBlank(resolved) ? read(catalogs, language, catalogKey) : resolved;
    }

    /** One catalog entry; a catalog that cannot be read is no entry. */
    private static String read(CatalogReader catalogs, String language, String catalogKey) {
        try {
            return catalogs.read(language, catalogKey);
        } catch (RuntimeException e) {
            LOGGER.debug("Could not read the [{}] catalogs for [{}]", language, catalogKey, e);
            return null;
        }
    }

    /**
     * The {@code count} parameter when it is a whole number - the only kind a plural form is picked by.
     */
    private static Long wholeCount(Map<String, Object> params) {
        Object count = params == null ? null : params.get(COUNT);
        if (count instanceof Integer || count instanceof Long || count instanceof Short || count instanceof Byte) {
            return ((Number) count).longValue();
        }
        if (count instanceof Number number) {
            double value = number.doubleValue();
            return value == Math.rint(value) && !Double.isInfinite(value) ? (long) value : null;
        }
        return null;
    }

    /**
     * Interpolates {@code {name}} and {@code {{name}}} placeholders, each optionally formatted
     * ({@code {name, lowercase}}); an unknown name is left as it is, a name present with a {@code null}
     * value (an empty field of the record) becomes the empty string, and an unknown format leaves the
     * value as it is - as i18next does.
     *
     * @param text the text
     * @param params the values
     * @param language the language of the text, which lower-cases by its own rules
     * @return the interpolated text
     */
    public static String interpolate(String text, Map<String, Object> params, String language) {
        if (text == null || params == null || params.isEmpty()) {
            return text;
        }
        Matcher matcher = PLACEHOLDER.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            boolean doubled = matcher.group(1) != null;
            String name = doubled ? matcher.group(1) : matcher.group(3);
            String format = doubled ? matcher.group(2) : matcher.group(4);
            Object value = params.get(name);
            String replacement;
            if (value != null) {
                replacement = LOWERCASE.equals(format) ? lowercase(String.valueOf(value), language) : String.valueOf(value);
            } else {
                // A parameter present with no value - the record's field is empty (#8747) - reads as
                // nothing, never the text "null"; the error body's messageParams keep the JSON null.
                replacement = params.containsKey(name) ? "" : matcher.group();
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    /**
     * A label lower-cased for the inside of a sentence, word by word, keeping a word in capitals - the
     * browser's {@code lowercase} formatter (#8133), so "Валута" reads "валута" and "ДДС" stays.
     *
     * @param value the label
     * @param language the language whose case rules apply
     * @return the lower-cased label
     */
    public static String lowercase(String value, String language) {
        Locale locale = Locale.forLanguageTag(language);
        String[] words = value.split(" ", -1);
        for (int i = 0; i < words.length; i++) {
            String word = words[i];
            words[i] = word.length() > 1 && word.equals(word.toUpperCase(locale)) ? word : word.toLowerCase(locale);
        }
        return String.join(" ", words);
    }

    /**
     * The alternating name/value arguments as a map.
     *
     * @param params name, value, name, value...
     * @return the map, in argument order
     */
    public static Map<String, Object> params(Object... params) {
        if (params == null || params.length == 0) {
            return Collections.emptyMap();
        }
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i + 1 < params.length; i += 2) {
            values.put(String.valueOf(params[i]), params[i + 1]);
        }
        return values;
    }

    /** A usable language tag, or {@code null} for none / any. */
    private static String normalize(String language) {
        return AppLanguage.of(language)
                          .map(AppLanguage::locale)
                          .orElse(null);
    }

    /**
     * Reads a key from the registry catalogs of its project in one language, the way the platform's
     * locales service serves them to the UI: every JSON file of {@code /<project>/i18n/<locale>/},
     * merged in listing order. The locale folder is the one named exactly like the language, else the
     * first whose primary subtag matches ({@code bg} reads {@code bg-BG}).
     *
     * @param registry the registry's collection at a repository path
     *        ({@code IRepository::getCollection})
     * @param language the language tag
     * @param catalogKey the fully qualified key ({@code <project>:<path>})
     * @return the catalog text, or {@code null} when no catalog of the language carries the key
     */
    public static String readRegistryCatalog(Function<String, ICollection> registry, String language, String catalogKey) {
        int colon = catalogKey.indexOf(':');
        String project = catalogKey.substring(0, colon);
        String[] path = catalogKey.substring(colon + 1)
                                  .split("\\.");
        ICollection i18n = registry.apply(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + project + "/i18n");
        if (i18n == null || !i18n.exists()) {
            return null;
        }
        String folder = localeFolder(i18n.getCollectionsNames(), language);
        if (folder == null) {
            return null;
        }
        ICollection locale = i18n.getCollection(folder);
        String found = null;
        for (String name : sorted(locale.getResourcesNames())) {
            if (!name.endsWith(".json")) {
                continue;
            }
            IResource resource = locale.getResource(name);
            byte[] content = resource.getContent();
            if (content == null) {
                continue;
            }
            String value = lookup(JsonParser.parseString(new String(content, StandardCharsets.UTF_8)), path);
            if (value != null) {
                found = value;
            }
        }
        return found;
    }

    /**
     * The locale folder for a language, by the one rule of {@link AppLanguage#pick} (#9162).
     *
     * @param folders the folder names under {@code i18n/}
     * @param language the language tag
     * @return the folder, or {@code null} when none matches
     */
    public static String localeFolder(List<String> folders, String language) {
        return AppLanguage.pick(folders, language)
                          .orElse(null);
    }

    /**
     * Walks a dotted path through a parsed catalog.
     *
     * @param root the catalog
     * @param path the path segments
     * @return the string at the path, or {@code null}
     */
    public static String lookup(JsonElement root, String[] path) {
        JsonElement node = root;
        for (String segment : path) {
            if (node == null || !node.isJsonObject()) {
                return null;
            }
            node = ((JsonObject) node).get(segment);
        }
        return node != null && node.isJsonPrimitive() && node.getAsJsonPrimitive()
                                                             .isString() ? node.getAsString() : null;
    }

    private static List<String> sorted(List<String> names) {
        List<String> copy = names == null ? new ArrayList<>() : new ArrayList<>(names);
        Collections.sort(copy);
        return copy;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
