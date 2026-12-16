/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.ui.tests;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.dirigible.repository.api.ICollection;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A pseudo-locale for tests only (#9158): every translation is its en-US text visibly transformed -
 * each letter accented, the text bracketed and lengthened by about a third - so English that did
 * not go through a catalog stands out on a screen rendered in it. {@code "Save"} reads
 * {@code "[Šåṽé ··]"}; placeholders ({@code {{name}}}, {@code {name}}, {@code $t(key)}) and keys,
 * plural forms included, are kept as they are.
 *
 * <p>
 * It is written into the registry of the instance under test only, next to every
 * {@code i18n/en-US/} folder there - the platform's shells and every published application, whose
 * catalogs Generate writes - so the locales service and the server's own catalog reads
 * ({@code CatalogMessages}) answer in it alike. No shipped jar carries it.
 */
final class PseudoLocale {

    /**
     * The code, in its canonical form - the one {@code AppLanguage} offers it in and i18next looks its
     * catalogs up by, so the catalog folder carries it too: a language of its own ({@code qps}), where
     * {@code en-XA} would read as English and render the baked literals.
     */
    static final String CODE = "qps-Ploc";

    private static final String PLAIN = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";

    private static final String ACCENTED = "åƀçðéƒĝĥîĵķļɱñöþǫŕšţûṽŵẋýžÅƁÇÐÉƑĜĤÎĴĶĻṀÑÖÞǪŔŠŢÛṼŴẊÝŽ";

    /** What a translation keeps as written: i18next's and the server's placeholders, a nested key. */
    private static final Pattern KEPT = Pattern.compile("\\{\\{[^}]*}}|\\{\\w+(?:\\s*,\\s*\\w+)?}|\\$t\\([^)]*\\)");

    private static final String SOURCE_LOCALE = "en-US";

    private static final ObjectMapper JSON = new ObjectMapper();

    private PseudoLocale() {}

    /**
     * The pseudo translation of an en-US text.
     *
     * @param english the text
     * @return the text accented, bracketed and lengthened, its placeholders kept
     */
    static String of(String english) {
        if (english.isBlank()) {
            return english;
        }
        StringBuilder pseudo = new StringBuilder("[");
        Matcher kept = KEPT.matcher(english);
        int at = 0;
        while (kept.find()) {
            accent(english.substring(at, kept.start()), pseudo);
            pseudo.append(kept.group());
            at = kept.end();
        }
        accent(english.substring(at), pseudo);
        return pseudo.append(' ')
                     .append("·".repeat(Math.max(1, english.length() / 3)))
                     .append(']')
                     .toString();
    }

    private static void accent(String text, StringBuilder pseudo) {
        for (char letter : text.toCharArray()) {
            int index = PLAIN.indexOf(letter);
            pseudo.append(index < 0 ? letter : ACCENTED.charAt(index));
        }
    }

    /**
     * Writes the pseudo catalogs beside every {@code i18n/en-US/} folder of the registry, replacing
     * earlier ones - call it again after a publish, for the catalogs the publish brought.
     *
     * @param repository the repository of the instance under test
     */
    static void writeCatalogs(IRepository repository) {
        ICollection registry = repository.getCollection(IRepositoryStructure.PATH_REGISTRY_PUBLIC);
        for (String module : registry.getCollectionsNames()) {
            ICollection english = registry.getCollection(module + "/i18n/" + SOURCE_LOCALE);
            if (!english.exists()) {
                continue;
            }
            for (String catalog : english.getResourcesNames()) {
                if (!catalog.endsWith(".json")) {
                    continue;
                }
                String target = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + module + "/i18n/" + CODE + "/" + catalog;
                byte[] content = JSON.writeValueAsBytes(pseudo(JSON.readTree(english.getResource(catalog)
                                                                                    .getContent())));
                IResource existing = repository.getResource(target);
                if (existing.exists()) {
                    existing.setContent(content);
                } else {
                    repository.createResource(target, content);
                }
            }
        }
    }

    private static ObjectNode pseudo(JsonNode catalog) {
        ObjectNode pseudo = JSON.createObjectNode();
        for (Map.Entry<String, JsonNode> property : catalog.properties()) {
            JsonNode value = property.getValue();
            if (value.isString()) {
                pseudo.put(property.getKey(), of(value.asString()));
            } else if (value.isObject()) {
                pseudo.set(property.getKey(), pseudo(value));
            } else {
                pseudo.set(property.getKey(), value);
            }
        }
        return pseudo;
    }
}
