/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.imp;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.eclipse.dirigible.components.data.processes.tenant.export.TenantExportArchives;
import org.eclipse.dirigible.components.engine.cms.CmisConstants;
import org.eclipse.dirigible.components.engine.cms.CmisContentStream;
import org.eclipse.dirigible.components.engine.cms.CmisDocument;
import org.eclipse.dirigible.components.engine.cms.CmisFolder;
import org.eclipse.dirigible.components.engine.cms.CmisObject;
import org.eclipse.dirigible.components.engine.cms.CmisSession;
import org.eclipse.dirigible.components.engine.cms.CmisSessionFactory;
import org.eclipse.dirigible.components.engine.cms.documents.DocumentsService;
import org.springframework.stereotype.Component;

/**
 * An import's files in the tenant's documents: the archive it fetched, the archive's tables
 * unpacked once for the steps that load them, and its report.
 * <p>
 * Everything is under {@code /__IMPORTS/tenant-imports/<id>/}, a folder of the document store that
 * is never listed and never in an archive of the tenant's documents. It is in the documents and not
 * on this instance's disk, so that a step that runs again on another instance finds it.
 */
@Component
class TenantImportFiles {

    /** Where every import keeps its files. */
    static final String ROOT = "/" + DocumentsService.IMPORTS_FOLDER + "/tenant-imports";

    private static final String ARCHIVE = "archive.zip";

    private static final String WORK = "work";

    private static final String REPORT = "report.json";

    private static final String CSV_EXTENSION = ".csv";
    /**
     * A folder no file is ever written to: entry names are resolved against it to tell a plain name
     * from a path.
     */
    private static final Path UNPACK_ROOT = Path.of("tenant-import-work")
                                                .toAbsolutePath()
                                                .normalize();

    private static final String ZIP_MEDIA_TYPE = "application/zip";

    private static final String CSV_MEDIA_TYPE = "text/csv";

    private static final String JSON_MEDIA_TYPE = "application/json";

    /**
     * The folder of an import.
     *
     * @param importId the import
     * @return its path in the tenant's documents
     */
    static String folder(long importId) {
        return ROOT + "/" + importId;
    }

    /**
     * Where an import keeps the archive it fetched.
     *
     * @param importId the import
     * @return the archive's path in the tenant's documents
     */
    static String archivePath(long importId) {
        return folder(importId) + "/" + ARCHIVE;
    }

    private static String workFolder(long importId) {
        return folder(importId) + "/" + WORK;
    }

    /**
     * Opens a document.
     *
     * @param path its path in the tenant's documents
     * @return its content, empty when there is none at that path
     * @throws IOException when the documents cannot be read
     */
    Optional<InputStream> open(String path) throws IOException {
        int nameStart = path.lastIndexOf('/') + 1;
        CmisFolder folder = find(CmisSessionFactory.getSession(), path.substring(0, nameStart));
        if (folder == null) {
            return Optional.empty();
        }
        String name = path.substring(nameStart);
        for (CmisObject child : folder.getChildren()) {
            if (child instanceof CmisDocument document && name.equals(child.getName())) {
                return Optional.of(document.getContentStream()
                                           .getInputStream());
            }
        }
        return Optional.empty();
    }

    /**
     * Copies a document to a local file.
     *
     * @param path the document's path
     * @param target the file to write
     * @return false when there is no document at that path
     * @throws IOException when it cannot be copied
     */
    boolean copyTo(String path, File target) throws IOException {
        Optional<InputStream> content = open(path);
        if (content.isEmpty()) {
            return false;
        }
        try (InputStream in = content.get()) {
            Files.copy(in, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return true;
    }

    /**
     * Keeps a fetched archive in the import's folder, in place of one that is there.
     *
     * @param importId the import
     * @param archive the archive, a local file
     * @return its path in the tenant's documents
     * @throws IOException when it cannot be written
     */
    String storeArchive(long importId, File archive) throws IOException {
        CmisSession session = CmisSessionFactory.getSession();
        CmisFolder folder = ensure(session, folder(importId));
        deleteDocument(folder, ARCHIVE);
        try (InputStream in = new BufferedInputStream(new FileInputStream(archive))) {
            create(session, folder, ARCHIVE, ZIP_MEDIA_TYPE, in, archive.length());
        }
        return archivePath(importId);
    }

    /**
     * Unpacks an archive's manifest and its tables' files into the import's work folder, in place of
     * what is there. The tables are read from there afterwards, one by one: the archive is never read
     * through again for a table.
     *
     * @param importId the import
     * @param archive the archive, a local file
     * @return the manifest's text, empty when the archive has none
     * @throws IOException when the archive cannot be read or the documents cannot be written
     */
    Optional<String> unpack(long importId, File archive) throws IOException {
        CmisSession session = CmisSessionFactory.getSession();
        CmisFolder existing = find(session, workFolder(importId));
        if (existing != null) {
            deleteRecursively(existing);
        }
        CmisFolder work = ensure(session, workFolder(importId));
        String manifest = null;
        try (ZipFile zip = new ZipFile(archive)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (entry.isDirectory()) {
                    continue;
                }
                if (name.equals(TenantExportArchives.MANIFEST)) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        manifest = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    }
                    byte[] bytes = manifest.getBytes(StandardCharsets.UTF_8);
                    create(session, work, TenantExportArchives.MANIFEST, JSON_MEDIA_TYPE, new ByteArrayInputStream(bytes), bytes.length);
                    continue;
                }
                if (!name.startsWith(TenantExportArchives.DATABASE_PREFIX) || !name.endsWith(CSV_EXTENSION)) {
                    continue;
                }
                Optional<String> file = plainName(name.substring(TenantExportArchives.DATABASE_PREFIX.length()));
                if (file.isEmpty()) {
                    // a table's file is directly in database/: nothing else is taken for one
                    continue;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    create(session, work, file.get(), CSV_MEDIA_TYPE, in, entry.getSize());
                }
            }
        }
        return Optional.ofNullable(manifest);
    }

    /**
     * An archive entry's name as the name of one document of the work folder: an archive is somebody
     * else's file, and a name with a separator, {@code .} or {@code ..} in it would be a path.
     *
     * @param name the entry's name below {@code database/}
     * @return the name, empty when it is not a plain file name
     */
    static Optional<String> plainName(String name) {
        if (name.isBlank() || name.contains("/") || name.contains("\\")) {
            return Optional.empty();
        }
        try {
            Path resolved = UNPACK_ROOT.resolve(name)
                                       .normalize();
            if (!resolved.startsWith(UNPACK_ROOT) || !UNPACK_ROOT.equals(resolved.getParent())) {
                return Optional.empty();
            }
            return Optional.of(resolved.getFileName()
                                       .toString());
        } catch (InvalidPathException ex) {
            return Optional.empty();
        }
    }

    /**
     * The manifest an import unpacked.
     *
     * @param importId the import
     * @return its text, empty when nothing is unpacked
     * @throws IOException when the documents cannot be read
     */
    Optional<String> manifest(long importId) throws IOException {
        return text(workFolder(importId) + "/" + TenantExportArchives.MANIFEST);
    }

    /**
     * The tables whose files an import unpacked.
     *
     * @param importId the import
     * @return their names
     * @throws IOException when the documents cannot be read
     */
    List<String> tables(long importId) throws IOException {
        List<String> tables = new ArrayList<>();
        CmisFolder work = find(CmisSessionFactory.getSession(), workFolder(importId));
        if (work == null) {
            return tables;
        }
        for (CmisObject child : work.getChildren()) {
            String name = child.getName();
            if (child instanceof CmisDocument && name.endsWith(CSV_EXTENSION)) {
                tables.add(name.substring(0, name.length() - CSV_EXTENSION.length()));
            }
        }
        return tables;
    }

    /**
     * A table's unpacked file.
     *
     * @param importId the import
     * @param table the table
     * @return its content
     * @throws IOException when the documents cannot be read, or the file is not there
     */
    InputStream table(long importId, String table) throws IOException {
        return open(workFolder(importId) + "/" + table + CSV_EXTENSION).orElseThrow(
                () -> new IOException("The file of table [" + table + "] of import [" + importId + "] is not in its work folder"));
    }

    /**
     * Keeps an import's report, in place of an earlier one.
     *
     * @param importId the import
     * @param report the report, JSON
     * @throws IOException when it cannot be written
     */
    void writeReport(long importId, String report) throws IOException {
        CmisSession session = CmisSessionFactory.getSession();
        CmisFolder folder = ensure(session, folder(importId));
        deleteDocument(folder, REPORT);
        byte[] bytes = report.getBytes(StandardCharsets.UTF_8);
        create(session, folder, REPORT, JSON_MEDIA_TYPE, new ByteArrayInputStream(bytes), bytes.length);
    }

    /**
     * An import's report.
     *
     * @param importId the import
     * @return the report, empty when the import has not written one
     * @throws IOException when the documents cannot be read
     */
    Optional<String> report(long importId) throws IOException {
        return text(folder(importId) + "/" + REPORT);
    }

    /**
     * Removes the unpacked tables of an import. Its archive and its report stay.
     *
     * @param importId the import
     * @throws IOException when the documents cannot be written
     */
    void deleteWork(long importId) throws IOException {
        CmisFolder work = find(CmisSessionFactory.getSession(), workFolder(importId));
        if (work != null) {
            deleteRecursively(work);
        }
    }

    /**
     * Removes everything an import keeps: the fetched archive, the unpacked tables, the report.
     *
     * @param importId the import
     * @throws IOException when the documents cannot be written
     */
    void delete(long importId) throws IOException {
        CmisFolder folder = find(CmisSessionFactory.getSession(), folder(importId));
        if (folder != null) {
            deleteRecursively(folder);
        }
    }

    private Optional<String> text(String path) throws IOException {
        Optional<InputStream> content = open(path);
        if (content.isEmpty()) {
            return Optional.empty();
        }
        try (InputStream in = content.get()) {
            return Optional.of(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static void create(CmisSession session, CmisFolder folder, String name, String mediaType, InputStream in, long length)
            throws IOException {
        CmisContentStream content = session.getObjectFactory()
                                           .createContentStream(name, length, mediaType, in);
        folder.createDocument(Map.of(CmisConstants.OBJECT_TYPE_ID, CmisConstants.OBJECT_TYPE_DOCUMENT, CmisConstants.NAME, name), content);
    }

    private static CmisFolder find(CmisSession session, String path) throws IOException {
        CmisFolder folder = session.getRootFolder();
        for (String segment : segments(path)) {
            folder = childFolder(folder, segment);
            if (folder == null) {
                return null;
            }
        }
        return folder;
    }

    private static CmisFolder ensure(CmisSession session, String path) throws IOException {
        CmisFolder folder = session.getRootFolder();
        for (String segment : segments(path)) {
            CmisFolder existing = childFolder(folder, segment);
            folder = existing != null ? existing
                    : folder.createFolder(
                            Map.of(CmisConstants.OBJECT_TYPE_ID, CmisConstants.OBJECT_TYPE_FOLDER, CmisConstants.NAME, segment));
        }
        return folder;
    }

    private static List<String> segments(String path) {
        List<String> segments = new ArrayList<>();
        for (String segment : path.split("/")) {
            if (!segment.isBlank()) {
                segments.add(segment);
            }
        }
        return segments;
    }

    private static CmisFolder childFolder(CmisFolder parent, String name) throws IOException {
        for (CmisObject child : parent.getChildren()) {
            if (child instanceof CmisFolder folder && name.equals(child.getName())) {
                return folder;
            }
        }
        return null;
    }

    private static void deleteDocument(CmisFolder parent, String name) throws IOException {
        for (CmisObject child : parent.getChildren()) {
            if (!(child instanceof CmisFolder) && name.equals(child.getName())) {
                child.delete();
            }
        }
    }

    private static void deleteRecursively(CmisFolder folder) throws IOException {
        for (CmisObject child : folder.getChildren()) {
            if (child instanceof CmisFolder childFolder) {
                deleteRecursively(childFolder);
            } else {
                child.delete();
            }
        }
        folder.delete();
    }

}
