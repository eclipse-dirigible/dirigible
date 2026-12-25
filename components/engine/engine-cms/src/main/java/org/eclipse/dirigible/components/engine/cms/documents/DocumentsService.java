/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.documents;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.cms.CmisDocument;
import org.eclipse.dirigible.components.engine.cms.CmisFolder;
import org.eclipse.dirigible.components.engine.cms.CmisObject;
import org.eclipse.dirigible.components.engine.cms.CmisObjectNotFoundException;
import org.eclipse.dirigible.components.engine.cms.ObjectType;
import org.eclipse.dirigible.components.engine.cms.access.CmsAccessService;
import org.eclipse.dirigible.components.engine.cms.service.CmsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The Documents browser's operations over the CMS: listing, upload, folder creation, rename and
 * delete.
 * <p>
 * Every path is a CMS path (tenant-resolved downstream by the CMIS session), and every operation is
 * gated by {@link DocumentAccessEvaluator} - on the path it names AND on everything under it that
 * it reads or changes: an archive leaves out what the caller may not list, a delete refuses a tree
 * holding anything the caller may not write, and a rename carries the access grants of the whole
 * subtree to its new path. Three folders are never exposed here: {@code __internal}, which holds
 * the CMS's own bookkeeping, {@code __IMPORTS}, which holds the archives a tenant is imported from,
 * and {@code __EXPORTS}, which holds database export dumps and is readable only by the roles
 * entitled to produce one.
 */
@Component
public class DocumentsService {

    private static final Logger LOGGER = LoggerFactory.getLogger(DocumentsService.class);

    /** The CMS's own bookkeeping folder - never listed, never addressable. */
    static final String INTERNAL_FOLDER = "__internal";

    /** Where the asynchronous database export writes its dumps. */
    static final String EXPORTS_FOLDER = "__EXPORTS";

    /**
     * Where a tenant import keeps the archive it fetched and its work files - never listed, never
     * addressable, and so in no archive of the tenant's documents either.
     */
    public static final String IMPORTS_FOLDER = "__IMPORTS";

    private final CmsService cmsService;
    private final DocumentAccessEvaluator accessEvaluator;
    private final CmsAccessService accessService;
    private final ContentTypeResolver contentTypeResolver;
    private final List<DocumentWriteGuard> writeGuards;

    @Autowired
    DocumentsService(CmsService cmsService, DocumentAccessEvaluator accessEvaluator, CmsAccessService accessService,
            ContentTypeResolver contentTypeResolver, ObjectProvider<DocumentWriteGuard> writeGuards) {
        // An assembly without a guard is fine - a plain List would fail the context start
        this(cmsService, accessEvaluator, accessService, contentTypeResolver, writeGuards.orderedStream()
                                                                                         .toList());
    }

    DocumentsService(CmsService cmsService, DocumentAccessEvaluator accessEvaluator, CmsAccessService accessService,
            ContentTypeResolver contentTypeResolver, List<DocumentWriteGuard> writeGuards) {
        this.cmsService = cmsService;
        this.accessEvaluator = accessEvaluator;
        this.accessService = accessService;
        this.contentTypeResolver = contentTypeResolver;
        this.writeGuards = List.copyOf(writeGuards);
    }

    /**
     * Lists a folder, or the root when no path is given.
     *
     * @param path the folder path, null or blank for the root
     * @param request the current request
     * @return the folder with its visible children
     * @throws IOException when the CMS cannot be read
     */
    public FolderDto list(String path, HttpServletRequest request) throws IOException {
        // Deny on the REQUESTED path before resolving it: a hidden folder must answer the same whether
        // or not it happens to exist, otherwise its existence leaks through the status code.
        requireCleanPath(path);
        assertNotHidden(path);
        CmisFolder folder = folderOrRoot(path);
        String folderPath = folder.getPath();
        if (isHidden(folderPath) || !accessEvaluator.isReadable(folderPath, request)) {
            throw new DocumentAccessDeniedException(folderPath);
        }
        List<ChildDto> children = new ArrayList<>();
        for (CmisObject child : folder.getChildren()) {
            String childPath = childPath(folderPath, child.getName());
            if (!isVisible(childPath, request)) {
                continue;
            }
            DocumentAccessEvaluator.AccessFlags flags = accessEvaluator.flags(childPath, request);
            children.add(new ChildDto(child.getName(), child.getType()
                                                            .getId(),
                    child.getId(), childPath, flags.readOnly(), true));
        }
        children.sort(Comparator.comparing(ChildDto::path));
        return new FolderDto(folder.getName(), folder.getId(), folderPath, parentId(folder), children);
    }

    /**
     * Reads a document for preview or download.
     *
     * @param path the document path
     * @param request the current request
     * @return the document's name, content and resolved content type
     * @throws IOException when the CMS cannot be read
     */
    public DocumentContent read(String path, HttpServletRequest request) throws IOException {
        requireCleanPath(path);
        assertReadable(path, request);
        CmisObject object = cmsService.getObjectByPath(path);
        if (!(object instanceof CmisDocument document)) {
            throw new DocumentNotFoundException(path);
        }
        byte[] content = cmsService.getDocumentContent(document);
        if (content == null) {
            throw new DocumentNotFoundException(path);
        }
        String storedType = document.getContentStream()
                                    .getMimeType();
        return new DocumentContent(document.getName(), content, contentTypeResolver.beforeDownload(document.getName(), storedType));
    }

    /**
     * Uploads a document into a folder.
     *
     * @param folderPath the target folder
     * @param name the document name
     * @param contentType the announced content type
     * @param size the content length
     * @param content the content
     * @param overwrite whether an existing document of that name is replaced
     * @param request the current request
     * @return the stored document's path
     * @throws IOException when the CMS cannot be written
     */
    public String upload(String folderPath, String name, String contentType, int size, InputStream content, boolean overwrite,
            HttpServletRequest request) throws IOException {
        requireCleanPath(folderPath);
        requireCleanName(name);
        CmisFolder folder = folderOrRoot(folderPath);
        assertWritable(folder.getPath(), request);
        // A grant on the document itself decides whether it may be replaced, not only its folder's
        assertWritable(childPath(folder.getPath(), name), request);
        assertChangeable(childPath(folder.getPath(), name));
        String resolvedType = contentTypeResolver.beforeUpload(name, contentType);
        CmisDocument existing = cmsService.getChildDocumentByName(folder, name);
        if (existing != null) {
            if (!overwrite) {
                throw Refusal.conflict("application-core:refusals.cms.documentExists",
                        "A document named {name} already exists in this folder.", "name", name);
            }
            cmsService.updateDocument(folder, existing, resolvedType, size, content);
        } else {
            assertNameFree(folder, name);
            cmsService.createDocument(folder, name, resolvedType, size, content);
        }
        return childPath(folder.getPath(), name);
    }

    /**
     * Creates a folder.
     *
     * @param parentPath the parent folder, null or blank for the root
     * @param name the new folder's name
     * @param request the current request
     * @return the created folder, listed
     * @throws IOException when the CMS cannot be written
     */
    public FolderDto createFolder(String parentPath, String name, HttpServletRequest request) throws IOException {
        requireCleanPath(parentPath);
        requireCleanName(name);
        CmisFolder parent = folderOrRoot(parentPath);
        assertWritable(parent.getPath(), request);
        assertNotHidden(childPath(parent.getPath(), name));
        assertNameFree(parent, name);
        CmisFolder created = cmsService.createFolder(parent, name);
        return new FolderDto(created.getName(), created.getId(), created.getPath(), parent.getId(), List.of());
    }

    /**
     * Renames a document or folder. The access grants on it and on everything under it move with it, in
     * the same operation - otherwise they would stay behind on the old paths and the renamed subtree
     * would be open to everybody.
     *
     * @param path the object's path
     * @param name the new name
     * @param request the current request
     * @throws IOException when the CMS cannot be written
     */
    public void rename(String path, String name, HttpServletRequest request) throws IOException {
        requireCleanPath(path);
        requireCleanName(name);
        assertNotHidden(path);
        assertWritable(path, request);
        String canonical = canonicalPath(path);
        assertNotRoot(canonical);
        CmisObject object = cmsService.getObjectByPath(path);
        assertChangeable(object, canonical);
        String renamed = childPath(parentPath(canonical), name);
        if (!isFolder(object)) {
            assertChangeable(renamed);
        }
        if (!name.equals(object.getName())) {
            assertNameFree(folderOrRoot(parentPath(canonical)), name);
        }
        accessService.relocate(canonical, renamed, request == null ? null : request.getRemoteUser(), () -> object.rename(name),
                () -> exists(renamed));
    }

    /**
     * Deletes documents and folders, and - once each is deleted - the access rules on it and under it.
     *
     * @param paths the absolute paths to delete
     * @param forceDelete whether a non-empty folder is deleted with its content
     * @param request the current request
     * @throws IOException when the CMS cannot be written
     */
    public void delete(List<String> paths, boolean forceDelete, HttpServletRequest request) throws IOException {
        for (String path : paths) {
            requireCleanPath(path);
            assertNotHidden(path);
            assertWritable(path, request);
            String canonical = canonicalPath(path);
            assertNotRoot(canonical);
            CmisObject object = cmsService.getObjectByPath(path);
            assertChangeable(object, canonical);
            if (isFolder(object)) {
                assertTreeWritable((CmisFolder) object, canonical, request);
            }
            if (isFolder(object) && forceDelete) {
                deleteTree((CmisFolder) object);
            } else {
                object.delete();
            }
            accessService.removeSubtree(canonical);
        }
    }

    /**
     * Deletes a folder and everything under it, depth first - the CMIS layer has no recursive delete.
     *
     * @param folder the folder to remove
     * @throws IOException when the CMS cannot be written
     */
    void deleteTree(CmisFolder folder) throws IOException {
        for (CmisObject child : folder.getChildren()) {
            if (isFolder(child)) {
                deleteTree((CmisFolder) child);
            } else {
                child.delete();
            }
        }
        folder.delete();
    }

    /**
     * Whether the object is a folder, compared by type id - {@link ObjectType} does not implement
     * {@code equals}, so an identity check would depend on the provider handing back the constants.
     *
     * @param object the CMIS object
     * @return true when it is a folder
     */
    static boolean isFolder(CmisObject object) {
        return ObjectType.FOLDER.getId()
                                .equals(object.getType()
                                              .getId());
    }

    /**
     * A folder by path, falling back to the root - the JavaScript predecessor's behaviour, which both
     * user interfaces rely on when they open with no path.
     *
     * @param path the folder path
     * @return the folder, or the root
     * @throws IOException when the CMS cannot be read
     */
    CmisFolder folderOrRoot(String path) throws IOException {
        requireCleanPath(path);
        if (path == null || path.isBlank() || "/".equals(path.trim())) {
            return cmsService.getRootFolder();
        }
        CmisObject object = cmsService.getObjectByPath(path);
        if (!(object instanceof CmisFolder folder)) {
            throw new DocumentNotFoundException(path);
        }
        return folder;
    }

    /** The child's absolute path, without doubling the root's separator. */
    static String childPath(String folderPath, String name) {
        return folderPath.endsWith("/") ? folderPath + name : folderPath + "/" + name;
    }

    /**
     * Rejects a path that carries characters a CMS path can never legitimately contain.
     * <p>
     * A caller-supplied path reaches logging, the CMIS query layer and the tenant path resolver, so a
     * control character in it could forge a log record or split a query. No document or folder name can
     * hold one, which makes rejecting them at the boundary both safe and the only place this has to be
     * done.
     *
     * @param path the requested path, may be null
     * @return the same path
     */
    static String requireCleanPath(String path) {
        if (path != null && hasControlCharacter(path)) {
            throw invalidPath();
        }
        return path;
    }

    private static boolean hasControlCharacter(String value) {
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (character == '\n' || character == '\r' || character == '\0' || Character.isISOControl(character)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The refusal of a path no document or folder can have; it deliberately does not echo the value.
     */
    private static Refusal invalidPath() {
        return Refusal.badRequest("application-core:refusals.cms.pathInvalid", "The path is not valid.");
    }

    /**
     * Rejects a document or folder name that is not a single path segment: a separator in it would
     * address another path than the one the checks saw, and a dot segment is not a name.
     *
     * @param name the requested name
     * @return the same name
     */
    static String requireCleanName(String name) {
        if (name == null || name.isBlank()) {
            throw Refusal.badRequest("application-core:refusals.cms.nameRequired", "Enter a name.")
                         .about("name");
        }
        if (name.indexOf('/') >= 0 || name.indexOf('\\') >= 0) {
            throw Refusal.badRequest("application-core:refusals.cms.nameHasSeparator", "A name cannot contain / or \\.")
                         .about("name");
        }
        if (".".equals(name) || "..".equals(name) || hasControlCharacter(name)) {
            throw Refusal.badRequest("application-core:refusals.cms.nameNotAllowed", "This name cannot be used. Choose another one.")
                         .about("name");
        }
        return name;
    }

    /**
     * The path in the one form the write guards see: forward slashes, no empty or {@code .} segments,
     * never a {@code ..} segment. The CMS backends collapse {@code //} and resolve dot segments
     * themselves, so a guard matching the raw request path could be bypassed by one spelt differently.
     *
     * @param path the requested path
     * @return the canonical absolute path
     */
    static String canonicalPath(String path) {
        StringBuilder canonical = new StringBuilder();
        for (String segment : path.replace('\\', '/')
                                  .split("/")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                throw invalidPath();
            }
            canonical.append('/')
                     .append(segment);
        }
        return canonical.isEmpty() ? "/" : canonical.toString();
    }

    /**
     * Whether the caller may see the path at all - the one rule both the listing of a folder and its
     * archive apply to each child, so an archive never holds what browsing the folder does not show.
     *
     * @param path the CMS path
     * @param request the current request, null outside one
     * @return true when the path is listed to the caller
     */
    boolean isVisible(String path, HttpServletRequest request) {
        return !isHidden(path) && isExportsAccessible(path, request) && accessEvaluator.isReadable(path, request);
    }

    /** Whether the path is one the Documents surface never exposes. */
    static boolean isHidden(String path) {
        String first = firstSegment(path);
        return first.equals(INTERNAL_FOLDER) || first.equals(IMPORTS_FOLDER);
    }

    /**
     * Writes a document as an archive of the tenant's documents holds it, replacing one of that name.
     * It is the tenant import's write: no caller's access decides it, and no access entry is touched -
     * the entries come with the tenant's data.
     *
     * @param folder the folder to write into
     * @param name the document's name
     * @param content the document's bytes
     * @throws IOException when the CMS cannot be written
     */
    void restore(CmisFolder folder, String name, byte[] content) throws IOException {
        requireCleanName(name);
        String type = contentTypeResolver.beforeUpload(name, null);
        CmisDocument existing = cmsService.getChildDocumentByName(folder, name);
        if (existing != null) {
            cmsService.updateDocument(folder, existing, type, content.length, new ByteArrayInputStream(content));
        } else {
            cmsService.createDocument(folder, name, type, content.length, new ByteArrayInputStream(content));
        }
    }

    private boolean isExportsAccessible(String path, HttpServletRequest request) {
        if (!firstSegment(path).equals(EXPORTS_FOLDER)) {
            return true;
        }
        return request == null || request.isUserInRole("ADMINISTRATOR") || request.isUserInRole("OPERATOR");
    }

    /** The first path segment, or an empty string for the root. */
    private static String firstSegment(String path) {
        if (path == null) {
            return "";
        }
        String normalized = path.trim();
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        int separator = normalized.indexOf('/');
        return separator < 0 ? normalized : normalized.substring(0, separator);
    }

    private void assertReadable(String path, HttpServletRequest request) {
        assertNotHidden(path);
        if (!isExportsAccessible(path, request) || !accessEvaluator.isReadable(path, request)) {
            throw new DocumentAccessDeniedException(path);
        }
    }

    private void assertWritable(String path, HttpServletRequest request) {
        if (!isExportsAccessible(path, request) || !accessEvaluator.isWritable(path, request)) {
            throw new DocumentAccessDeniedException(path);
        }
    }

    /**
     * Refuses a delete of a folder holding anything, at any depth, the caller may not write: deleting
     * the folder deletes all of it, and a grant on a descendant must not be bypassed through its
     * ancestor.
     */
    private void assertTreeWritable(CmisFolder folder, String path, HttpServletRequest request) throws IOException {
        for (CmisObject child : folder.getChildren()) {
            String childPath = childPath(path, child.getName());
            assertWritable(childPath, request);
            if (isFolder(child)) {
                assertTreeWritable((CmisFolder) child, childPath, request);
            }
        }
    }

    /** Refuses a change a {@link DocumentWriteGuard} protects the document at the path from. */
    private void assertChangeable(String path) {
        for (DocumentWriteGuard guard : writeGuards) {
            Optional<Refusal> refusal = guard.refuse(path);
            if (refusal.isPresent()) {
                throw refusal.get();
            }
        }
    }

    /** Refuses to rename or delete the root folder, which holds everything else. */
    private static void assertNotRoot(String canonicalPath) {
        if ("/".equals(canonicalPath)) {
            throw Refusal.conflict("application-core:refusals.cms.rootUnchangeable", "The root folder cannot be renamed or deleted.");
        }
    }

    /**
     * Whether the CMS holds an object at the path. Only a provider saying that the path holds nothing
     * is a no; a store that could not be asked is not an answer, and is thrown.
     *
     * @throws UncheckedIOException when the CMS could not be asked
     */
    private boolean exists(String path) {
        try {
            return cmsService.getObjectByPath(path) != null;
        } catch (CmisObjectNotFoundException e) {
            LOGGER.debug("No object at [{}]", LogSanitizer.sanitize(path), e);
            return false;
        } catch (IOException e) {
            throw new UncheckedIOException("The CMS could not say whether [" + path + "] exists", e);
        }
    }

    /** Refuses a name a document or folder in the folder already has. */
    private void assertNameFree(CmisFolder folder, String name) throws IOException {
        boolean taken = folder.getChildren()
                              .stream()
                              .anyMatch(child -> name.equals(child.getName()));
        if (taken) {
            throw Refusal.conflict("application-core:refusals.cms.nameTaken", "An item named {name} already exists in this folder.", "name",
                    name)
                         .about("name");
        }
    }

    /**
     * Refuses a change to a document a {@link DocumentWriteGuard} protects - or to a folder holding one
     * at any depth, since renaming or deleting the folder changes every document under it.
     */
    private void assertChangeable(CmisObject object, String path) throws IOException {
        if (writeGuards.isEmpty()) {
            return;
        }
        if (!isFolder(object)) {
            assertChangeable(path);
            return;
        }
        for (CmisObject child : ((CmisFolder) object).getChildren()) {
            assertChangeable(child, childPath(path, child.getName()));
        }
    }

    /** The parent folder of a path, {@code /} for a top-level object. */
    static String parentPath(String path) {
        String trimmed = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        int separator = trimmed.lastIndexOf('/');
        return separator <= 0 ? "/" : trimmed.substring(0, separator);
    }

    private static void assertNotHidden(String path) {
        if (isHidden(path)) {
            throw new DocumentAccessDeniedException(path);
        }
    }

    private String parentId(CmisFolder folder) {
        if (folder.isRootFolder()) {
            return null;
        }
        try {
            CmisFolder parent = folder.getFolderParent();
            return parent == null ? null : parent.getId();
        } catch (IOException e) {
            LOGGER.debug("Failed to resolve the parent of [{}]", folder.getPath(), e);
            return null;
        }
    }

    /**
     * A document's content as served to the client.
     *
     * @param name the document's name
     * @param content the bytes
     * @param contentType the resolved content type
     */
    public record DocumentContent(String name, byte[] content, String contentType) {
    }
}
