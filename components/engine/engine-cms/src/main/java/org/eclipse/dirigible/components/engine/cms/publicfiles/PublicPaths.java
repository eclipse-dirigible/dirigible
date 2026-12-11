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

import java.util.Optional;

/**
 * The one reading of a path of the public files: a document store path written plainly, so that
 * comparing it with a declared folder is comparing text. A path that would need resolving - an
 * empty segment, {@code .} or {@code ..}, a backslash, a control character - is not one, and
 * nothing is served for it.
 */
final class PublicPaths {

    private static final String SEPARATOR = "/";

    /** The prefix of the document store's own folders ({@code __internal}, {@code __EXPORTS}). */
    private static final String STORE_FOLDER_PREFIX = "__";

    private PublicPaths() {}

    /**
     * The path as it is compared and read.
     *
     * @param path a path starting with {@code /}
     * @return the path without a trailing slash, or empty when it is not a plain path or is the root
     */
    static Optional<String> canonical(String path) {
        if (path == null || !path.startsWith(SEPARATOR)) {
            return Optional.empty();
        }
        String trimmed = path.endsWith(SEPARATOR) ? path.substring(0, path.length() - 1) : path;
        if (trimmed.isEmpty()) {
            return Optional.empty();
        }
        for (String segment : trimmed.substring(1)
                                     .split(SEPARATOR, -1)) {
            if (!isPlainSegment(segment)) {
                return Optional.empty();
            }
        }
        return Optional.of(trimmed);
    }

    /**
     * Whether a path may be declared a public folder: a plain path, not the root, and not inside one of
     * the document store's own folders.
     *
     * @param path the declared path
     * @return the canonical folder, or empty when it may not be declared
     */
    static Optional<String> folder(String path) {
        return canonical(path).filter(folder -> !folder.substring(1)
                                                       .startsWith(STORE_FOLDER_PREFIX)
                && !folder.contains(SEPARATOR + STORE_FOLDER_PREFIX));
    }

    /**
     * Whether a name is one plain path segment: what a project name has to be.
     *
     * @param segment the name
     * @return true when it is
     */
    static boolean isPlainSegment(String segment) {
        if (segment == null || segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
            return false;
        }
        for (int index = 0; index < segment.length(); index++) {
            char character = segment.charAt(index);
            if (character == '/' || character == '\\' || Character.isISOControl(character)) {
                return false;
            }
        }
        return true;
    }
}
