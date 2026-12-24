/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.extensions.aggregation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.eclipse.dirigible.commons.config.AppLanguage;
import org.eclipse.dirigible.commons.config.ApplicationLanguages;
import org.eclipse.dirigible.components.base.i18n.CatalogMessages;
import org.eclipse.dirigible.components.extensions.modules.ExtensionModule;
import org.eclipse.dirigible.components.extensions.modules.ExtensionModuleReader;
import org.eclipse.dirigible.repository.api.ICollection;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Aggregates the locales of extension points and the translation catalogs of each.
 *
 * <p>
 * A locale carries {@code id}, {@code label}, an optional {@code order}, and an optional
 * {@code common}: the registry path of its common catalog, served under the {@code common}
 * namespace (empty when the locale declares none). Every other namespace is a top-level registry
 * folder, whose catalogs are the {@code i18n/<locale>/*.json} files in it, deep-merged in the order
 * of {@link CatalogMessages#mergeOrder} (the author's files over the generated
 * {@code *.model.json}, #9476). A catalog that cannot be read - missing, malformed, not a JSON
 * object - is logged and left out, and the rest of the answer stands (#9459).
 *
 * <p>
 * Beside the registered locales, every language the instance offers ({@link ApplicationLanguages})
 * is a locale of its own, so offering a language is enough for its catalogs to load (#8774). Such a
 * language takes the id of the catalog folders that exist for it (exact, else the first by its
 * primary subtag: {@code bg} becomes {@code bg-BG}) and its own name as the label. A registered
 * locale the language resolves to is used as it is - its id, label and common catalog win.
 */
@Component
class LocalesAggregator {

    /** The extension point read when the request names none. */
    static final String DEFAULT_EXTENSION_POINT = "platform-locales";

    private static final List<String> EXPORTS = List.of("getLocale");

    private static final String ID = "id";

    private static final String LABEL = "label";

    private static final String COMMON = "common";

    private static final Logger LOGGER = LoggerFactory.getLogger(LocalesAggregator.class);

    /** An i18next plural form's suffix. */
    private static final Pattern PLURAL_FORM = Pattern.compile("_(?:zero|one|two|few|many|other)$");

    private static final JsonMapper JSON = JsonMapper.builder()
                                                     .build();

    private static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};

    private final ExtensionModuleReader reader;

    private final IRepository repository;

    /**
     * Instantiates a new locales aggregator.
     *
     * @param reader the extension module reader
     * @param repository the repository
     */
    LocalesAggregator(ExtensionModuleReader reader, IRepository repository) {
        this.reader = reader;
        this.repository = repository;
    }

    /**
     * Aggregates the locales of the given extension points and the offered languages with their
     * translations.
     *
     * @param extensionPoints the extension points
     * @param languages the locales to translate, each a locale id or a language code a locale id starts
     *        with, or {@code null} for every locale
     * @param namespaces the namespaces to include besides {@code common}, or {@code null} for every one
     * @return the locales and the translations, keyed by locale id and then by namespace
     * @throws UnknownLocaleException when a requested language resolves to no locale
     */
    Map<String, Object> aggregate(List<String> extensionPoints, List<String> languages, List<String> namespaces) {
        return aggregate(extensionPoints, languages, namespaces, null);
    }

    /**
     * Aggregates as {@link #aggregate(List, List, List)}, each catalog narrowed to the keys another
     * language lacks (#9462): a reader's fallback language is read only for a key the reader's own
     * catalog does not carry, so the rest of it is never needed.
     *
     * @param extensionPoints the extension points
     * @param languages the locales to translate, as for {@link #aggregate(List, List, List)}
     * @param namespaces the namespaces to include besides {@code common}, or {@code null} for every one
     * @param missingIn the language whose catalogs decide which keys are answered - only those its
     *        catalog of the same namespace does not carry in any plural form - or {@code null} for all
     * @return the locales and the translations, keyed by locale id and then by namespace
     * @throws UnknownLocaleException when a requested language, or {@code missingIn}, resolves to no
     *         locale
     */
    Map<String, Object> aggregate(List<String> extensionPoints, List<String> languages, List<String> namespaces, String missingIn) {
        ICollection registry = repository.getCollection(IRepositoryStructure.PATH_REGISTRY_PUBLIC);
        List<Map<String, Object>> registered = reader.read(extensionPoints, EXPORTS)
                                                     .stream()
                                                     .map(ExtensionModule::content)
                                                     .toList();
        List<Map<String, Object>> locales = Stream.concat(registered.stream(), offered(registered, registry).stream())
                                                  .sorted(ExtensionOrdering.byOrderThenExactText(LABEL))
                                                  .toList();
        Map<String, Object> translations = new LinkedHashMap<>();
        if (languages == null) {
            for (Map<String, Object> locale : locales) {
                translations.put(String.valueOf(locale.get(ID)), translations(locale, namespaces, registry));
            }
        } else {
            for (String language : languages) {
                Map<String, Object> locale = resolve(locales, language).orElseThrow(() -> new UnknownLocaleException(language));
                translations.put(String.valueOf(locale.get(ID)), translations(locale, namespaces, registry));
            }
        }
        if (missingIn != null) {
            Map<String, Object> reference = resolve(locales, missingIn).orElseThrow(() -> new UnknownLocaleException(missingIn));
            Map<String, Object> carried = translations(reference, namespaces, registry);
            translations.replaceAll((id, catalogs) -> missingFrom(asMap(catalogs), carried));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("locales", locales);
        result.put("translations", translations);
        return result;
    }

    /**
     * One locale's catalogs, by namespace, narrowed to the keys the same namespace of the carried
     * catalogs lacks; a namespace keeps its entry, empty when nothing is missing.
     */
    private static Map<String, Object> missingFrom(Map<String, Object> catalogs, Map<String, Object> carried) {
        Map<String, Object> missing = new LinkedHashMap<>();
        catalogs.forEach((namespace, catalog) -> {
            Set<String> keys = new HashSet<>();
            Object reference = carried.get(namespace);
            if (reference instanceof Map<?, ?>) {
                collectKeys(asMap(reference), "", keys);
            }
            missing.put(namespace, onlyMissing(asMap(catalog), "", keys));
        });
        return missing;
    }

    /**
     * The keys of a catalog as i18next reads them - the path of each leaf, nested or dotted alike -
     * each without its plural suffix, so a key carried in any plural form counts as carried.
     */
    private static void collectKeys(Map<String, Object> catalog, String prefix, Set<String> keys) {
        catalog.forEach((name, value) -> {
            if (value instanceof Map<?, ?>) {
                collectKeys(asMap(value), prefix + name + ".", keys);
            } else {
                keys.add(withoutPluralForm(prefix + name));
            }
        });
    }

    /**
     * The leaves of a catalog whose key is not carried, in its own shape; emptied objects are dropped.
     */
    private static Map<String, Object> onlyMissing(Map<String, Object> catalog, String prefix, Set<String> carried) {
        Map<String, Object> missing = new LinkedHashMap<>();
        catalog.forEach((name, value) -> {
            if (value instanceof Map<?, ?>) {
                Map<String, Object> nested = onlyMissing(asMap(value), prefix + name + ".", carried);
                if (!nested.isEmpty()) {
                    missing.put(name, nested);
                }
            } else if (!carried.contains(withoutPluralForm(prefix + name))) {
                missing.put(name, value);
            }
        });
        return missing;
    }

    private static String withoutPluralForm(String key) {
        return PLURAL_FORM.matcher(key)
                          .replaceFirst("");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object catalog) {
        return (Map<String, Object>) catalog;
    }

    /** A locale for every offered language that no registered locale stands for. */
    private static List<Map<String, Object>> offered(List<Map<String, Object>> registered, ICollection registry) {
        SortedSet<String> catalogLocales = null;
        List<Map<String, Object>> offered = new ArrayList<>();
        for (String language : ApplicationLanguages.get()) {
            if (resolve(registered, language).isPresent() || resolve(offered, language).isPresent()) {
                continue;
            }
            if (catalogLocales == null) {
                catalogLocales = catalogLocales(registry);
            }
            Map<String, Object> locale = new LinkedHashMap<>();
            locale.put(ID, catalogLocale(catalogLocales, language));
            locale.put(LABEL, ownName(language));
            offered.add(locale);
        }
        return offered;
    }

    /**
     * The locale a language stands for, by the one rule of {@link AppLanguage#pick} (#9162): the one
     * with that id, however spelled, else the first by its primary subtag.
     */
    private static Optional<Map<String, Object>> resolve(List<Map<String, Object>> locales, String language) {
        return AppLanguage.pick(locales.stream()
                                       .map(locale -> String.valueOf(locale.get(ID)))
                                       .toList(),
                language)
                          .flatMap(id -> locales.stream()
                                                .filter(locale -> id.equals(String.valueOf(locale.get(ID))))
                                                .findFirst());
    }

    /** The locale folders the published modules ship catalogs in ({@code <module>/i18n/<locale>}). */
    private static SortedSet<String> catalogLocales(ICollection registry) {
        SortedSet<String> catalogLocales = new TreeSet<>();
        for (String module : registry.getCollectionsNames()) {
            ICollection i18n = registry.getCollection(module + "/i18n");
            if (i18n.exists()) {
                catalogLocales.addAll(i18n.getCollectionsNames());
            }
        }
        return catalogLocales;
    }

    /**
     * The catalog folder of a language, by the one rule of {@link AppLanguage#pick}: its exact code,
     * else the first by its primary subtag, else the code.
     */
    private static String catalogLocale(SortedSet<String> catalogLocales, String language) {
        return AppLanguage.pick(catalogLocales, language)
                          .orElse(language);
    }

    /** The language's name in the language itself, capitalized ({@code bg} is "Български"). */
    private static String ownName(String language) {
        Locale locale = Locale.forLanguageTag(language);
        String name = locale.getDisplayLanguage(locale);
        if (name.isEmpty()) {
            return language;
        }
        int first = name.offsetByCodePoints(0, 1);
        return name.substring(0, first)
                   .toUpperCase(locale)
                + name.substring(first);
    }

    private Map<String, Object> translations(Map<String, Object> locale, List<String> namespaces, ICollection registry) {
        String language = String.valueOf(locale.get(ID));
        Object common = locale.get(COMMON);
        String commonPath = common == null ? null : String.valueOf(common);
        Map<String, Object> translations = new LinkedHashMap<>();
        translations.put(COMMON, commonPath == null ? new LinkedHashMap<>() : readCatalog(commonPath));
        for (String module : registry.getCollectionsNames()) {
            if (namespaces != null && !namespaces.contains(module)) {
                continue;
            }
            Optional<String> folder = catalogFolder(registry.getCollection(module + "/i18n"), language);
            if (folder.isEmpty()) {
                continue;
            }
            ICollection catalogs = registry.getCollection(module + "/i18n/" + folder.get());
            for (String catalog : CatalogMessages.mergeOrder(catalogs.getResourcesNames())) {
                String catalogPath = "/" + module + "/i18n/" + folder.get() + "/" + catalog;
                if (!catalogPath.equals(commonPath)) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> merged = (Map<String, Object>) translations.computeIfAbsent(module, key -> new LinkedHashMap<>());
                    CatalogMessages.deepMerge(merged, readCatalog(catalogPath));
                }
            }
        }
        return translations;
    }

    /**
     * The folder of one module's {@code i18n/} a locale reads, chosen per module (#9162): a module
     * shipping {@code bg} serves the locale {@code bg-BG} as one shipping {@code bg-BG} does, and a
     * module shipping both serves the exact one.
     */
    private static Optional<String> catalogFolder(ICollection i18n, String language) {
        return i18n.exists() ? AppLanguage.pick(i18n.getCollectionsNames(), language) : Optional.empty();
    }

    /**
     * One catalog's texts, or none when it cannot be read (#9459): a file that is missing, malformed or
     * not a JSON object is logged with its registry path and left out, so it costs the reader its own
     * texts only, never the whole answer.
     */
    private Map<String, Object> readCatalog(String registryPath) {
        IResource resource = repository.getResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + registryPath);
        if (!resource.exists()) {
            LOGGER.error("Translation catalog [{}] does not exist in the registry - its texts read their defaults", registryPath);
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> catalog = JSON.readValue(resource.getContent(), OBJECT);
            if (catalog == null) {
                LOGGER.error("Translation catalog [{}] is not a JSON object - its texts read their defaults", registryPath);
                return new LinkedHashMap<>();
            }
            return catalog;
        } catch (JacksonException ex) {
            LOGGER.error("Translation catalog [{}] cannot be read - its texts read their defaults", registryPath, ex);
            return new LinkedHashMap<>();
        }
    }

}
