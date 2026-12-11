/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages.template;

/**
 * The one rule for the path of a page file: relative to its project, inside it, and named
 * {@code *.ssr.html} - the suffix the web engine refuses to serve, so a page's source is never
 * downloadable.
 */
public final class TemplatePaths {

    /** The suffix every page file carries. */
    public static final String SUFFIX = ".ssr.html";

    private TemplatePaths() {}

    /**
     * Checks the path of a page file and brings it to its one form, without a leading slash.
     *
     * @param path the path as written by the application
     * @return the path relative to the project
     * @throws IllegalArgumentException when the path leaves the project or does not name a page file
     */
    public static String normalize(String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("A page file needs a path");
        }
        String relative = path.startsWith("/") ? path.substring(1) : path;
        if (!relative.endsWith(SUFFIX)) {
            throw new IllegalArgumentException("The page file [" + path + "] must be named *" + SUFFIX);
        }
        if (relative.indexOf('\\') >= 0) {
            throw new IllegalArgumentException("The page file [" + path + "] must use [/] between folders");
        }
        for (String segment : relative.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw new IllegalArgumentException("The page file [" + path + "] must be a plain path inside its project");
            }
        }
        return relative;
    }
}
