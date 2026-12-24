/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.internal.repository;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.fs.FileSystemRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Whether a path of the internal store is written the way the file system holds its names.
 *
 * <p>
 * The access rules of a document are matched against its path as it is written. A file system that
 * takes {@code Staff} for {@code staff} - the default on macOS and Windows - would answer a second
 * spelling of a restricted folder that no rule names, so the store answers a path in one spelling
 * only: the one the file system gives back, in every segment. On a file system that tells the two
 * apart nothing is refused that was answered before.
 *
 * <p>
 * The spelling is taken from the canonical path, as the repository already does for the last
 * segment of a path: one call for the whole path, where reading the listing of every folder on the
 * way would cost a read of each folder per request. Only a path that crosses a symbolic link -
 * whose target has a name of its own - is compared segment by segment.
 *
 * <p>
 * That relies on the canonical path carrying the stored names, which it does on macOS and Windows.
 * Where a file system takes two spellings for one name and the canonical path keeps the spelling it
 * was asked with - a case-insensitive mount under Linux - the listings are read after all. Which of
 * the two a store is on is found out once, from its root folder.
 */
final class StoredSpelling {

    private static final Logger LOGGER = LoggerFactory.getLogger(StoredSpelling.class);

    /** What is known of a store's root folder, by the root's path: it is asked for with every path. */
    private static final Map<String, Root> ROOTS = new ConcurrentHashMap<>();

    private StoredSpelling() {}

    /**
     * Whether the path names what it reaches in the file system's own spelling.
     *
     * @param repository the store's repository
     * @param path the path inside the store, to something that exists
     * @return false when a segment of the path is held under another spelling
     * @throws IOException when the file system could not be asked
     */
    static boolean matches(IRepository repository, String path) throws IOException {
        if (!(repository instanceof FileSystemRepository)) {
            return true;
        }
        try {
            return matches(repository, path, file(repository, path));
        } catch (InvalidPathException e) {
            LOGGER.debug("The CMS path [{}] is not a path of the file system", LogSanitizer.sanitize(path), e);
            return false;
        }
    }

    /**
     * Refuses a name for a child of a folder when the file system takes it for the name of one the
     * folder holds in another spelling: written or moved there, the content would be at that one's
     * path, which no access rule on the new name covers.
     *
     * @param repository the store's repository
     * @param folderPath the folder's path inside the store
     * @param name the name asked for
     * @throws Refusal (409) when the name is taken in another spelling, (400) when the file system has
     *         no such name
     * @throws IOException when the file system could not be asked
     */
    static void requireFree(IRepository repository, String folderPath, String name) throws IOException {
        if (!(repository instanceof FileSystemRepository)) {
            return;
        }
        String path = folderPath + IRepository.SEPARATOR + name;
        try {
            Path file = file(repository, path);
            if (!Files.exists(file) || matches(repository, path, file)) {
                return;
            }
        } catch (InvalidPathException e) {
            throw Refusal.badRequest("application-core:refusals.cms.pathInvalid", "The path is not valid.")
                         .causedBy(e);
        }
        throw nameTaken(name);
    }

    /**
     * Refuses what was just created when the store does not answer it under the name asked for: a
     * second create of the name in another spelling came first, or the file system changed the name on
     * its way in.
     *
     * @param created the object as the store answers it under the name asked for
     * @param name the name asked for
     * @param <T> the kind of object
     * @return the same object
     * @throws Refusal (409) when the store holds nothing under that name
     */
    static <T extends CmisInternalObject> T requireStoredAsAsked(T created, String name) {
        if (created.getInternalEntity() == null) {
            throw nameTaken(name);
        }
        return created;
    }

    private static Refusal nameTaken(String name) {
        return Refusal.conflict("application-core:refusals.cms.nameTaken", "An item named {name} already exists in this folder.", "name",
                name)
                      .about("name");
    }

    private static Path file(IRepository repository, String path) {
        return Path.of(repository.getInternalResourcePath(path))
                   .toAbsolutePath()
                   .normalize();
    }

    private static boolean matches(IRepository repository, String path, Path file) throws IOException {
        Root root = root(repository);
        Path relative = root.path()
                            .relativize(file);
        if (relative.toString()
                    .isEmpty()) {
            return true;
        }
        boolean matches = root.comparedByListing() ? matchesByListing(root.stored(), relative)
                : matchesCanonicalPath(root.stored(), relative, file) || matchesSegmentBySegment(root.stored(), relative);
        if (!matches) {
            LOGGER.debug("The CMS path [{}] is not in the spelling the file system holds it in", LogSanitizer.sanitize(path));
        }
        return matches;
    }

    private static Root root(IRepository repository) throws IOException {
        String rootPath = repository.getRepositoryPath();
        Root known = ROOTS.get(rootPath);
        if (known != null) {
            return known;
        }
        Path path = Path.of(rootPath)
                        .toAbsolutePath()
                        .normalize();
        File stored = path.toFile()
                          .getCanonicalFile();
        Root root = new Root(path, stored, keepsTheSpellingItIsAskedWith(stored));
        ROOTS.put(rootPath, root);
        return root;
    }

    /**
     * Whether the folder is reached under a second spelling of its name while the canonical path of
     * that one does not give the stored name back - so that a canonical path proves nothing here. A
     * name without letters cannot be asked this way and is taken for such a folder.
     */
    private static boolean keepsTheSpellingItIsAskedWith(File folder) throws IOException {
        String name = folder.getName();
        String other = name.equals(name.toUpperCase(Locale.ROOT)) ? name.toLowerCase(Locale.ROOT) : name.toUpperCase(Locale.ROOT);
        File parent = folder.getParentFile();
        if (other.equals(name) || parent == null) {
            return true;
        }
        File twin = new File(parent, other);
        return twin.exists() && Files.isSameFile(twin.toPath(), folder.toPath()) && other.equals(twin.getCanonicalFile()
                                                                                                     .getName());
    }

    private static boolean matchesCanonicalPath(File storedRoot, Path relative, Path file) throws IOException {
        return new File(storedRoot, relative.toString()).getPath()
                                                        .equals(file.toFile()
                                                                    .getCanonicalPath());
    }

    /**
     * The comparison for a path that crosses a symbolic link: the canonical path of such a path carries
     * the names of the link's target, so each segment is compared in the folder it is reached in, and a
     * link by the name its folder lists it under.
     */
    private static boolean matchesSegmentBySegment(File storedRoot, Path relative) throws IOException {
        File folder = storedRoot;
        for (Path segment : relative) {
            File child = new File(folder, segment.toString());
            File stored = child.getCanonicalFile();
            if (!stored.getPath()
                       .equals(child.getPath())
                    && !isLinkListedAs(folder, child)) {
                return false;
            }
            folder = stored;
        }
        return true;
    }

    private static boolean isLinkListedAs(File folder, File link) {
        return Files.isSymbolicLink(link.toPath()) && lists(folder, link.getName());
    }

    /**
     * The comparison by what each folder on the way lists: exact where the canonical path is not, at
     * the cost of reading every one of them.
     *
     * @param storedRoot the store's root folder
     * @param relative the path under it
     * @return whether every segment is a name its folder lists
     */
    static boolean matchesByListing(File storedRoot, Path relative) {
        File folder = storedRoot;
        for (Path segment : relative) {
            if (!lists(folder, segment.toString())) {
                return false;
            }
            folder = new File(folder, segment.toString());
        }
        return true;
    }

    private static boolean lists(File folder, String name) {
        String[] names = folder.list();
        return names != null && Arrays.asList(names)
                                      .contains(name);
    }

    /**
     * A store's root folder.
     *
     * @param path the root as the repository names it
     * @param stored the root as the file system holds it
     * @param comparedByListing whether a canonical path under it proves nothing about a spelling
     */
    private record Root(Path path, File stored, boolean comparedByListing) {
    }
}
