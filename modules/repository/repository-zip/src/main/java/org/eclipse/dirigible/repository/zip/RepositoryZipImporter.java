/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.repository.zip;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

import org.eclipse.dirigible.commons.api.helpers.ContentTypeHelper;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.RepositoryArchiveRefusedException;
import org.eclipse.dirigible.repository.api.RepositoryImportException;
import org.eclipse.dirigible.repository.api.RepositoryPath;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Utility class which imports all the content from a given zip.
 */
public class RepositoryZipImporter {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(RepositoryZipImporter.class);

    /**
     * Import all the content from a given zip to the target repository instance within the given path.
     *
     * @param repository the target {@link IRepository} instance
     * @param zipInputStream the content input stream
     * @param relativeRoot the relative root
     * @throws RepositoryImportException in case the content cannot be imported
     */
    public static void importZip(IRepository repository, ZipInputStream zipInputStream, String relativeRoot)
            throws RepositoryImportException {
        importZip(repository, zipInputStream, relativeRoot, false);
    }

    /**
     * Import all the content from a given zip to the target repository instance within the given path,
     * overrides files during the pass.
     *
     * @param repository the target {@link IRepository} instance
     * @param zipInputStream the content input stream
     * @param relativeRoot the relative root
     * @param override whether to override existing
     * @throws RepositoryImportException in case the content cannot be imported
     */
    public static void importZip(IRepository repository, ZipInputStream zipInputStream, String relativeRoot, boolean override)
            throws RepositoryImportException {
        importZip(repository, zipInputStream, relativeRoot, override, false);
    }

    /**
     * Import all the content from a given zip to the target repository instance within the given path,
     * overrides files during the pass and removes the root folder name.
     *
     * @param repository the target {@link IRepository} instance
     * @param zipInputStream the content input stream
     * @param relativeRoot the relative root
     * @param override whether to override existing
     * @param excludeRootFolderName the exclude root folder name
     * @throws RepositoryImportException in case the content cannot be imported
     */
    public static void importZip(IRepository repository, ZipInputStream zipInputStream, String relativeRoot, boolean override,
            boolean excludeRootFolderName) throws RepositoryImportException {
        importZip(repository, zipInputStream, relativeRoot, override, excludeRootFolderName, null);
    }

    /**
     * Import all the content from a given zip to the target repository instance within the given path,
     * overrides files during the pass and removes the root folder name.
     *
     * @param repository the target {@link IRepository} instance
     * @param zipInputStream the content input stream
     * @param relativeRoot the relative root
     * @param override whether to override existing
     * @param excludeRootFolderName the exclude root folder name
     * @param filter map of old/new string for replacement in paths
     * @throws RepositoryArchiveRefusedException when the content is not a zip archive, or one of its
     *         entries points outside the relative root; nothing is written then
     * @throws RepositoryImportException in case the content cannot be imported
     */
    public static void importZip(IRepository repository, ZipInputStream zipInputStream, String relativeRoot, boolean override,
            boolean excludeRootFolderName, Map<String, String> filter) throws RepositoryImportException {

        if (logger.isDebugEnabled()) {
            logger.debug("importZip started...");
        }

        List<ArchivedEntry> entries = readArchive(zipInputStream, relativeRoot, excludeRootFolderName, filter);
        for (ArchivedEntry entry : entries) {
            write(repository, entry, override);
        }

        if (logger.isDebugEnabled()) {
            logger.debug("importZip ended.");
        }
    }

    /**
     * Reads the whole archive and resolves every entry's target path before anything is written, so an
     * archive that is refused leaves the repository untouched.
     *
     * @param zipInputStream the archive
     * @param relativeRoot the folder the archive is imported into
     * @param excludeRootFolderName whether the archive's first entry is a root folder to drop
     * @param filter map of old/new string for replacement in paths
     * @return the entries to write, in archive order
     * @throws RepositoryArchiveRefusedException when the stream is not a zip archive, an entry points
     *         outside the target folder, or the archive carries more entries or expands to more bytes
     *         than the configured limits allow
     * @throws RepositoryImportException when the archive cannot be read
     */
    private static List<ArchivedEntry> readArchive(ZipInputStream zipInputStream, String relativeRoot, boolean excludeRootFolderName,
            Map<String, String> filter) throws RepositoryImportException {
        int maxEntries = DirigibleConfig.REPOSITORY_IMPORT_MAX_ENTRIES.getIntValue();
        long maxBytes = DirigibleConfig.REPOSITORY_IMPORT_MAX_UNCOMPRESSED_SIZE.getIntValue();
        long remainingBytes = maxBytes;
        List<ArchivedEntry> entries = new ArrayList<>();
        int entryCount = 0;
        String parentFolder = null;
        try (zipInputStream) {
            ZipEntry entry;
            while ((entry = zipInputStream.getNextEntry()) != null) {
                if (++entryCount > maxEntries) {
                    throw new RepositoryArchiveRefusedException("The archive has more than " + maxEntries + " entries, the most "
                            + DirigibleConfig.REPOSITORY_IMPORT_MAX_ENTRIES.getKey() + " allows");
                }
                String name = entry.getName();
                if (ifEntryIsAddedByMac(name)) {
                    continue;
                }
                name = confine(name);
                if (excludeRootFolderName && (parentFolder == null)) {
                    parentFolder = name;
                    if (logger.isDebugEnabled()) {
                        logger.debug("importZip parentFolder: " + parentFolder);
                    }
                    continue;
                }

                String entryName = confine(getEntryName(entry, parentFolder, excludeRootFolderName));
                if (logger.isDebugEnabled()) {
                    logger.debug("importZip entryName: " + entryName);
                }
                String outpath = relativeRoot + ((relativeRoot.endsWith(IRepository.SEPARATOR)) ? "" : IRepository.SEPARATOR) + entryName;
                if (filter != null) {
                    for (Map.Entry<String, String> forReplacement : filter.entrySet()) {
                        outpath = outpath.replace(forReplacement.getKey(), forReplacement.getValue());
                    }
                }
                if (logger.isDebugEnabled()) {
                    logger.debug("importZip outpath: " + outpath);
                }
                byte[] content = readEntry(zipInputStream, remainingBytes, maxBytes);
                remainingBytes -= content.length;
                entries.add(new ArchivedEntry(name, outpath, content));
            }
        } catch (ZipException e) {
            throw new RepositoryArchiveRefusedException("The file is not a readable zip archive: " + e.getMessage(), e);
        } catch (IOException e) {
            throw new RepositoryImportException(e);
        }
        if (entryCount == 0) {
            throw new RepositoryArchiveRefusedException("The file is not a zip archive, or the archive has no entries");
        }
        return entries;
    }

    /**
     * Reads the current entry, counting the bytes as they are inflated - the size an archive declares
     * for an entry is not trusted.
     *
     * @param zipInputStream the archive, positioned at the entry
     * @param budget how many bytes the archive may still expand to
     * @param maxBytes the configured limit, for the message
     * @return the entry's bytes
     * @throws RepositoryArchiveRefusedException when the entry exceeds the budget
     * @throws IOException when the archive cannot be read
     */
    private static byte[] readEntry(ZipInputStream zipInputStream, long budget, long maxBytes) throws IOException {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = zipInputStream.read(buffer)) != -1) {
            if (content.size() + (long) read > budget) {
                throw new RepositoryArchiveRefusedException("The archive expands to more than " + maxBytes + " bytes, the most "
                        + DirigibleConfig.REPOSITORY_IMPORT_MAX_UNCOMPRESSED_SIZE.getKey() + " allows");
            }
            content.write(buffer, 0, read);
        }
        return content.toByteArray();
    }

    /**
     * Normalizes an entry name, refusing one that climbs out of the folder the archive is imported
     * into.
     *
     * @param name the entry name as the archive carries it
     * @return the normalized name
     * @throws RepositoryArchiveRefusedException when the name points outside the target folder
     */
    private static String confine(String name) throws RepositoryArchiveRefusedException {
        return RepositoryPath.normalizeRelative(name)
                             .orElseThrow(() -> new RepositoryArchiveRefusedException(
                                     "The archive entry [" + name + "] points outside the folder it is imported into"));
    }

    /**
     * Writes one entry of a read archive.
     *
     * @param repository the target repository
     * @param entry the entry
     * @param override whether to override an existing resource
     */
    private static void write(IRepository repository, ArchivedEntry entry, boolean override) {
        String outpath = entry.outpath();
        byte[] content = entry.content();
        try {
            if (content.length > 0) {
                // TODO filter for binary extensions

                String extension = ContentTypeHelper.getExtension(entry.name());
                String mimeType = ContentTypeHelper.getContentType(extension);
                boolean isBinary = ContentTypeHelper.isBinary(mimeType);
                if (logger.isDebugEnabled()) {
                    logger.debug("importZip creating resource: " + outpath);
                }
                if (mimeType != null) {
                    if (logger.isDebugEnabled()) {
                        logger.debug("importZip creating resource is binary?: " + isBinary);
                    }
                    repository.createResource(outpath, content, isBinary, mimeType, override);

                } else {
                    repository.createResource(outpath, content, true, ContentTypeHelper.APPLICATION_OCTET_STREAM, override);
                }
            } else {
                if (outpath.endsWith(IRepository.SEPARATOR)) {
                    if (logger.isDebugEnabled()) {
                        logger.debug("importZip creating collection: " + outpath);
                    }
                    repository.createCollection(outpath);
                }
            }
        } catch (Exception e) {
            if (logger.isErrorEnabled()) {
                logger.error(String.format("Error importing %s", outpath), e);
            }
        }
    }

    /**
     * Gets the entry name.
     *
     * @param entry the entry
     * @param parentFolder the parent folder
     * @param excludeParentFolder the exclude parent folder
     * @return the entry name
     */
    private static String getEntryName(ZipEntry entry, String parentFolder, boolean excludeParentFolder) {
        return excludeParentFolder ? entry.getName()
                                          .substring(parentFolder.length())
                : entry.getName();
    }

    /**
     * Checks is zip contains files added by MAC OS when creating zip.
     *
     * @param path the path
     * @return boolean
     */
    private static boolean ifEntryIsAddedByMac(String path) {
        return path.contains("__MACOSX/") || path.contains("DS_Store");
    }

    /**
     * An archive entry read into memory, with the repository path it is written to.
     *
     * @param name the normalized entry name
     * @param outpath the repository path
     * @param content the entry's bytes
     */
    private record ArchivedEntry(String name, String outpath, byte[] content) {
    }
}
