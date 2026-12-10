/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.web.service;

import java.util.Locale;
import java.util.Set;

/**
 * Decides which registry files are web content. The web endpoint serves what a browser loads -
 * pages, scripts, styles, images, fonts, JSON - and never the files the server runs or generates
 * from: client Java and TypeScript sources, compiled classes and libraries, the intent and its
 * model files, the sources of the server-rendered pages, and the runtime artefact descriptors the
 * synchronizers own. Those are refused for every project, whatever its {@code exposes} list says,
 * because a project cannot be expected to opt out of publishing its own server code to its end
 * users.
 *
 * <p>
 * Browser JavaScript ({@code .js}, {@code .mjs}) stays web content: the endpoint cannot tell it
 * from a server-side script, and the generated and platform UIs depend on it.
 */
final class WebContentPolicy {

    /** The extensions of server-side sources, compiled code, authoring models and runtime artefacts. */
    private static final Set<String> SERVER_SIDE_EXTENSIONS = Set.of(
            // server-side sources and compiled code
            "java", "class", "jar", "ts", "command", "sh",
            // authoring artefacts and generation records
            "intent", "model", "edm", "form", "report", "gen", "glue", "settings",
            // runtime artefacts owned by the synchronizers
            "job", "listener", "websocket", "camel", "bpmn", "roles", "access", "table", "view", "schema", "csvim", "datasource",
            "extension", "extensionpoint", "migration", "print", "odata");

    /**
     * The suffix of a server-rendered page's source. Such a file is HTML with the server's tags and
     * expressions still in it - the pages engine renders it per request - and its own extension is
     * {@code html}, so it is told apart by the whole suffix.
     */
    private static final String PAGE_SOURCE_SUFFIX = ".ssr.html";

    private WebContentPolicy() {}

    /**
     * Whether the path names a file that is not web content.
     *
     * @param path the registry path requested through the web endpoint
     * @return true when the file is a server-side source, a model or a runtime artefact
     */
    static boolean isServerSide(String path) {
        String fileName = path.substring(path.lastIndexOf('/') + 1);
        // a Windows stream suffix (name.java::$DATA) and trailing dots or blanks address the same file
        // there, so they must not hide the extension
        int streamSeparator = fileName.indexOf(':');
        if (streamSeparator >= 0) {
            fileName = fileName.substring(0, streamSeparator);
        }
        int end = fileName.length();
        while (end > 0 && (fileName.charAt(end - 1) == '.' || Character.isWhitespace(fileName.charAt(end - 1)))) {
            end--;
        }
        fileName = fileName.substring(0, end)
                           .toLowerCase(Locale.ROOT);
        if (fileName.endsWith(PAGE_SOURCE_SUFFIX)) {
            return true;
        }
        int dot = fileName.lastIndexOf('.');
        return dot >= 0 && SERVER_SIDE_EXTENSIONS.contains(fileName.substring(dot + 1));
    }
}
