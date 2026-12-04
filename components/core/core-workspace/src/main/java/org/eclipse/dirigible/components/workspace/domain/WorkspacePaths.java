/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.workspace.domain;

import org.eclipse.dirigible.repository.api.RepositoryPath;

/**
 * The one rule for turning the names and paths a caller gives into locations of the repository: a
 * workspace or a project is named by a single folder name, and a path inside a project or a folder
 * stays inside it. Workspaces live under the calling user's own folder ({@code /users/<user>/}), so
 * a value that obeys this rule can only reach that user's content. The domain objects
 * ({@link Workspace}, {@link Folder}) and the services that build workspace locations apply it to
 * every value they are handed; a value that breaks it is refused with an
 * {@link InvalidWorkspacePathException}, never resolved.
 */
public final class WorkspacePaths {

    private WorkspacePaths() {}

    /**
     * Checks that a workspace or project name is a single folder name.
     *
     * @param kind what the name names, for the message ({@code Workspace}, {@code Project})
     * @param name the name
     * @return the name, unchanged
     * @throws InvalidWorkspacePathException when the name is blank, is {@code .} or {@code ..}, or
     *         contains a path separator or a NUL character
     */
    public static String name(String kind, String name) {
        if (name == null || name.isBlank() || ".".equals(name) || "..".equals(name) || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0
                || name.indexOf('\0') >= 0) {
            throw new InvalidWorkspacePathException(
                    kind + " name [" + printable(name) + "] must be a single folder name, without path separators");
        }
        return name;
    }

    /**
     * Normalizes a path that must stay inside the project or folder it is resolved against.
     *
     * @param path the path; {@code null}, empty and {@code /} name the project or folder itself
     * @return the normalized path, without a leading separator
     * @throws InvalidWorkspacePathException when the path climbs out of its project or folder
     */
    public static String relative(String path) {
        if (path == null) {
            return "";
        }
        return RepositoryPath.normalizeRelative(path)
                             .orElseThrow(() -> new InvalidWorkspacePathException(
                                     "Path [" + printable(path) + "] points outside its project or folder"));
    }

    /**
     * A name or path as a caller gave it, fit to be repeated in a message, a log line or a response:
     * every control character (a line break, a tab, a NUL) is replaced with {@code _}, so the value can
     * neither forge a log line nor break the text it is quoted in.
     *
     * @param value the value as given
     * @return the value with its control characters replaced, {@code null} as {@code null}
     */
    public static String printable(String value) {
        if (value == null) {
            return null;
        }
        StringBuilder printable = new StringBuilder(value.length());
        value.codePoints()
             .forEach(codePoint -> printable.appendCodePoint(Character.isISOControl(codePoint) ? '_' : codePoint));
        return printable.toString();
    }
}
