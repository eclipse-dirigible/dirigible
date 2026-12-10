/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.i18n.CatalogMessages;
import org.eclipse.dirigible.components.base.i18n.PluralCategories;
import org.eclipse.dirigible.components.engine.pages.template.RenderContext;
import org.eclipse.dirigible.components.registry.accessor.RegistryAccessor;
import org.eclipse.dirigible.repository.api.ICollection;
import org.eclipse.dirigible.repository.api.IEntityInformation;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * The texts of the pages: the message catalogs the applications' screens are translated with -
 * every JSON file of {@code <project>/i18n/<locale>/} - read for the server, with the rules of
 * {@link CatalogMessages} for fallback, placeholders and plural forms.
 *
 * <p>
 * A page reads many texts, and {@link CatalogMessages#readRegistryCatalog} reads and parses every
 * file for each of them. Here a locale's files are parsed once and kept; whether they changed is
 * checked once per render, by their names, sizes and modification times, so a published translation
 * is live with the next request.
 */
@Component
class PageCatalogs {

    private static final Logger LOGGER = LoggerFactory.getLogger(PageCatalogs.class);

    private static final String JSON = ".json";

    /**
     * The catalogs of one locale of one project.
     *
     * @param stamp what tells this state of the locale's files from the next
     * @param files the parsed files, in the order they are merged - a later one wins
     */
    private record Catalog(String stamp, List<JsonElement> files) {

        private static final Catalog NONE = new Catalog("", List.of());
    }

    private final Map<String, Catalog> catalogs = new ConcurrentHashMap<>();

    private final IRepository repository;

    PageCatalogs(RegistryAccessor registry) {
        this.repository = registry.getRepository();
    }

    /**
     * The texts of one render.
     *
     * @param language the language of the page
     * @return the texts; not for use by more than one render
     */
    RenderContext.Messages messages(String language) {
        return new RenderMessages(language);
    }

    /** Forgets every parsed catalog. */
    void clear() {
        catalogs.clear();
    }

    private Catalog load(String project, String language) {
        ICollection i18n = repository.getCollection(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + project + "/i18n");
        if (!i18n.exists()) {
            return Catalog.NONE;
        }
        String folder = CatalogMessages.localeFolder(i18n.getCollectionsNames(), language);
        if (folder == null) {
            return Catalog.NONE;
        }
        ICollection locale = i18n.getCollection(folder);
        List<IResource> files = locale.getResourcesNames()
                                      .stream()
                                      .filter(name -> name.endsWith(JSON))
                                      .sorted()
                                      .map(locale::getResource)
                                      .toList();
        String stamp = stampOf(files);
        String key = project + "/" + folder;
        Catalog known = catalogs.get(key);
        if (known != null && known.stamp()
                                  .equals(stamp)) {
            return known;
        }
        Catalog fresh = new Catalog(stamp, parse(project, files));
        catalogs.put(key, fresh);
        return fresh;
    }

    private static String stampOf(List<IResource> files) {
        StringBuilder stamp = new StringBuilder();
        for (IResource file : files) {
            IEntityInformation information = file.getInformation();
            Date modified = information.getModifiedAt();
            stamp.append(file.getName())
                 .append(':')
                 .append(modified == null ? 0 : modified.getTime())
                 .append(':')
                 .append(information.getSize())
                 .append(';');
        }
        return stamp.toString();
    }

    /** Parses the files; one that is not JSON is skipped, so it costs its own texts and no page. */
    private static List<JsonElement> parse(String project, List<IResource> files) {
        List<JsonElement> parsed = new ArrayList<>(files.size());
        for (IResource file : files) {
            byte[] content = file.getContent();
            if (content == null) {
                continue;
            }
            try {
                parsed.add(JsonParser.parseString(new String(content, StandardCharsets.UTF_8)));
            } catch (JsonParseException e) {
                LOGGER.warn("The message catalog [{}] of project [{}] is not valid JSON and is skipped", file.getPath(),
                        LogSanitizer.sanitize(project), e);
            }
        }
        return parsed;
    }

    /** The texts of one render: each locale's catalogs are checked for a change once, then reused. */
    private final class RenderMessages implements RenderContext.Messages {

        private final String language;

        private final Map<String, Catalog> checked = new HashMap<>();

        private RenderMessages(String language) {
            this.language = language;
        }

        @Override
        public String text(String key, String fallback, Map<String, Object> parameters) {
            return CatalogMessages.resolve(language, this::read, List.of(key), Map.of(PluralCategories.OTHER, fallback), parameters);
        }

        private String read(String catalogLanguage, String catalogKey) {
            int colon = catalogKey.indexOf(':');
            String project = catalogKey.substring(0, colon);
            String[] path = catalogKey.substring(colon + 1)
                                      .split("\\.");
            Catalog catalog = checked.computeIfAbsent(project + "/" + catalogLanguage, key -> load(project, catalogLanguage));
            String found = null;
            for (JsonElement file : catalog.files()) {
                String value = CatalogMessages.lookup(file, path);
                if (value != null) {
                    found = value;
                }
            }
            return found;
        }
    }
}
