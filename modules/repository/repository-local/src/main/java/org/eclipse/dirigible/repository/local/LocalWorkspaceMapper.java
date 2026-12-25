/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.repository.local;

import java.io.File;
import java.util.Arrays;

import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.RepositoryPath;
import org.eclipse.dirigible.repository.api.RepositoryPathRefusedException;
import org.eclipse.dirigible.repository.fs.FileSystemRepository;

/**
 * Maps a repository path to the file it names under the repository's root folder. Every file access
 * of a file based repository goes through here, so this is where a path is kept inside the root.
 */
public class LocalWorkspaceMapper {

    private static final String PARENT_SEGMENT = "..";

    /**
     * Gets the absolute file name of a repository path. A name which is already the root or a file
     * under it, as the repository's own objects carry it, is taken as it is.
     *
     * <p>
     * The check is on the path as written, not on the file it resolves to: a linked project is a
     * symbolic link under the root to a folder outside it, and has to stay reachable. That is also why
     * a parent segment is resolved here rather than left to the file system, which would resolve it
     * against the link's target.
     *
     * @param repository the repository
     * @param repositoryName the repository path, or an absolute file name under the repository's root
     * @return the absolute file name, {@code null} for {@code null}
     * @throws RepositoryPathRefusedException when the path leads outside the repository's root
     */
    public static String getMappedName(FileSystemRepository repository, String repositoryName) throws RepositoryPathRefusedException {
        if (repositoryName == null) {
            return null;
        }
        String root = repository.getRepositoryPath();
        String name = toFileSeparators(repositoryName);
        return root + confine(isUnder(root, name) ? name.substring(root.length()) : withLeadingSeparator(name));
    }

    private static boolean isUnder(String root, String name) {
        return name.startsWith(root) && (name.length() == root.length() || name.startsWith(File.separator, root.length()));
    }

    private static String withLeadingSeparator(String name) {
        return name.isEmpty() || name.startsWith(File.separator) ? name : File.separator + name;
    }

    private static String confine(String path) {
        if (!path.contains(PARENT_SEGMENT) && path.indexOf('\0') < 0) {
            return path;
        }
        String normalized = RepositoryPath.normalizeRelative(path)
                                          .orElseThrow(() -> new RepositoryPathRefusedException(
                                                  "Path [" + path.replaceAll("\\p{Cntrl}", "_") + "] leads outside the repository"));
        // Two dots are also part of ordinary names (report..pdf), which are left exactly as they are.
        return hasParentSegment(path) ? File.separator + toFileSeparators(normalized) : path;
    }

    private static boolean hasParentSegment(String path) {
        return Arrays.asList(path.split("[/\\\\]"))
                     .contains(PARENT_SEGMENT);
    }

    private static String toFileSeparators(String path) {
        return IRepository.SEPARATOR.equals(File.separator) ? path : path.replace(IRepository.SEPARATOR, File.separator);
    }

}
