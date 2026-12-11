/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.publicfiles;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * The folders of the tenant's document store a project serves to anybody, as the project declares
 * them in {@code <project>/public-files.json}:
 *
 * <pre>{@code
 * { "folders": ["/shop/images", "/shop/leaflets"] }
 * }</pre>
 *
 * <p>
 * A folder is a path of the document store, the same in every tenant; what it holds is each
 * tenant's own. A file is public when it lies under a declared folder, and nothing else of the
 * store is. The declaration is read from the published project on every request, so a publish
 * changes it at once and no state is kept here. The root and the store's own folders cannot be
 * declared: an entry naming one is reported once and left out, and so is a declaration that is not
 * JSON.
 */
@Component
class PublicFolders {

    /** The file of a project that declares its public folders. */
    static final String DECLARATION = "public-files.json";

    private static final Logger LOGGER = LoggerFactory.getLogger(PublicFolders.class);

    private static final String FOLDERS = "folders";

    private final IRepository repository;

    /** The unusable declarations already reported, so each is reported once. */
    private final Set<String> reported = ConcurrentHashMap.newKeySet();

    PublicFolders(IRepository repository) {
        this.repository = repository;
    }

    /**
     * Whether a project serves a document of the store to anybody.
     *
     * @param project the project
     * @param path the canonical path of the document
     * @return true when the path lies under one of the project's public folders
     */
    boolean covers(String project, String path) {
        for (String folder : of(project)) {
            if (path.startsWith(folder + "/")) {
                return true;
            }
        }
        return false;
    }

    /**
     * The public folders of a project.
     *
     * @param project the project, a plain path segment
     * @return the canonical folders; none when the project declares none
     */
    List<String> of(String project) {
        IResource declaration = repository.getResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + project + "/" + DECLARATION);
        if (!declaration.exists()) {
            return List.of();
        }
        byte[] content = declaration.getContent();
        JsonElement folders;
        try {
            JsonElement parsed = JsonParser.parseString(content == null ? "" : new String(content, StandardCharsets.UTF_8));
            folders = parsed.isJsonObject() ? parsed.getAsJsonObject()
                                                    .get(FOLDERS)
                    : null;
        } catch (JsonParseException e) {
            reportOnce(project, "", "{} of [{}] is not JSON; the project serves no public file", DECLARATION,
                    LogSanitizer.sanitize(project), e);
            return List.of();
        }
        if (folders == null || !folders.isJsonArray()) {
            reportOnce(project, "", "{} of [{}] declares no [folders] list; the project serves no public file", DECLARATION,
                    LogSanitizer.sanitize(project));
            return List.of();
        }
        return declared(project, folders.getAsJsonArray());
    }

    private List<String> declared(String project, JsonArray entries) {
        List<String> folders = new ArrayList<>();
        for (JsonElement entry : entries) {
            Optional<String> folder = entry.isJsonPrimitive() && entry.getAsJsonPrimitive()
                                                                      .isString() ? PublicPaths.folder(entry.getAsString())
                                                                              : Optional.empty();
            if (folder.isPresent()) {
                folders.add(folder.get());
            } else {
                reportOnce(project, entry.toString(),
                        "{} of [{}] declares [{}] a public folder, which is not a plain folder path below the root and outside the store's own folders; it is left out",
                        DECLARATION, LogSanitizer.sanitize(project), LogSanitizer.sanitize(entry.toString()));
            }
        }
        return folders;
    }

    /** Logs a WARN the first time a project's declaration shows a problem, the cause last if any. */
    private void reportOnce(String project, String entry, String message, Object... arguments) {
        if (reported.add(project + "|" + entry)) {
            LOGGER.warn(message, arguments);
        }
    }
}
