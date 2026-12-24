/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.internal;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.cms.CmisConstants;
import org.eclipse.dirigible.components.engine.cms.CmisContentStream;
import org.eclipse.dirigible.components.engine.cms.CmisDocument;
import org.eclipse.dirigible.components.engine.cms.CmisFolder;
import org.eclipse.dirigible.components.engine.cms.CmisObject;
import org.eclipse.dirigible.components.engine.cms.CmisObjectNotFoundException;
import org.eclipse.dirigible.components.engine.cms.CmisSession;
import org.eclipse.dirigible.components.engine.cms.internal.repository.CmisInternalSession;
import org.eclipse.dirigible.repository.fs.FileSystemRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * No path, id or name given to the internal CMS reaches outside the current tenant's root: the real
 * store on real folders, one per tenant.
 */
class CmsInternalTenantRootTest {

    private static final String ROOT_FOLDER_KEY = "DIRIGIBLE_CMS_INTERNAL_ROOT_FOLDER";

    /** From a tenant's root up to the folder that holds all the tenants' stores. */
    private static final String UP = "../../../../..";

    private static final String OTHER_STORE = "other/cms/dirigible/repository/root";

    private static final String OTHER_DOCUMENT = OTHER_STORE + "/docs/secret.txt";

    @TempDir
    Path stores;

    private final TenantContext tenantContext = mock(TenantContext.class);
    private final Map<String, CmisSession> sessions = new HashMap<>();
    private CmsProviderInternalFactory factory;
    private String previousRoot;

    @BeforeEach
    void storeADocumentPerTenant() throws IOException {
        previousRoot = Configuration.get(ROOT_FOLDER_KEY);
        Configuration.set(ROOT_FOLDER_KEY, stores.toString());
        factory = new CmsProviderInternalFactory(tenantContext, mock(Tenant.class));
        for (String tenant : List.of("other", "acme")) {
            CmisFolder docs = folder(session(tenant).getRootFolder(), "docs");
            document(docs, "secret.txt", tenant);
        }
    }

    @AfterEach
    void close() {
        sessions.values()
                .forEach(session -> ((FileSystemRepository) ((CmisInternalSession) session).getCmisRepository()
                                                                                           .getInternalObject()).close());
        factory.destroy();
        if (previousRoot == null) {
            Configuration.remove(ROOT_FOLDER_KEY);
        } else {
            Configuration.set(ROOT_FOLDER_KEY, previousRoot);
        }
    }

    static Stream<String> pathsLeavingTheRoot() {
        return Stream.of(UP + "/" + OTHER_DOCUMENT, "/" + UP + "/" + OTHER_DOCUMENT, "/docs/../" + UP + "/" + OTHER_DOCUMENT,
                "//docs//..//" + UP + "/" + OTHER_DOCUMENT, "/./" + UP + "/" + OTHER_DOCUMENT,
                // the store drops backslashes from a path, so this one becomes the first
                "/" + UP.replace("..", ".\\.") + "/" + OTHER_DOCUMENT, "/" + UP + "/" + OTHER_STORE, "/..", "..", "/docs/..",
                "/docs/../docs/secret.txt");
    }

    @ParameterizedTest
    @MethodSource("pathsLeavingTheRoot")
    void aPathWithAParentSegmentIsRefused(String path) throws IOException {
        CmisSession session = session("acme");

        assertThrows(Refusal.class, () -> session.getObjectByPath(path));
        assertThrows(Refusal.class, () -> session.getObject(path));
        assertStoresUntouched();
    }

    @Test
    void aNewNameCannotLeaveTheFolder() throws IOException {
        CmisFolder docs = (CmisFolder) session("acme").getObjectByPath("/docs");
        CmisObject own = session("acme").getObjectByPath("/docs/secret.txt");

        for (String name : List.of("..", "../" + UP + "/" + OTHER_STORE + "/planted", "a/../../b")) {
            assertThrows(Refusal.class, () -> folder(docs, name), name);
            assertThrows(Refusal.class, () -> document(docs, name, "planted"), name);
            assertThrows(Refusal.class, () -> own.rename(name), name);
            assertThrows(Refusal.class, () -> docs.rename(name), name);
        }
        assertStoresUntouched();
    }

    @ParameterizedTest
    @ValueSource(strings = {"report..pdf", "..hidden", ".env", "a..b", "%2e%2e", "Q1 .. Q2.txt"})
    void aNameThatHoldsDotsIsANameLikeAnyOther(String name) throws IOException {
        assertStoredReadAndDeleted(name);
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "Windows drops the trailing dots of a file name")
    void aNameOfThreeDotsIsANameLikeAnyOther() throws IOException {
        assertStoredReadAndDeleted("...");
    }

    private void assertStoredReadAndDeleted(String name) throws IOException {
        CmisSession session = session("acme");
        document((CmisFolder) session.getObjectByPath("/docs"), name, "content");

        CmisObject stored = session.getObjectByPath("/docs/" + name);

        assertInstanceOf(CmisDocument.class, stored);
        assertEquals("content", content(stored));
        assertEquals("content", content(session.getObject(stored.getId())));
        stored.delete();
        assertThrows(CmisObjectNotFoundException.class, () -> session.getObjectByPath("/docs/" + name));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/docs/secret.txt", "docs/secret.txt", "//docs///secret.txt", "/./docs/./secret.txt"})
    void aPathInsideTheRootIsReadAsBefore(String path) throws IOException {
        assertEquals("acme", content(session("acme").getObjectByPath(path)));
        assertEquals("other", content(session("other").getObjectByPath(path)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/", "//", "/."})
    void theRootIsAFolderThatCannotBeDeleted(String path) throws IOException {
        CmisObject root = session("acme").getObjectByPath(path);

        assertInstanceOf(CmisFolder.class, root);
        assertThrows(Refusal.class, root::delete);
        assertThrows(Refusal.class, () -> root.delete(true));
        assertStoresUntouched();
    }

    @Test
    void aMissingObjectIsStillReportedAsMissing() {
        assertThrows(CmisObjectNotFoundException.class, () -> session("acme").getObjectByPath("/docs/gone.txt"));
    }

    @Test
    void aFolderAndItsContentAreStillDeleted() throws IOException {
        session("acme").getObjectByPath("/docs")
                       .delete();

        assertThrows(CmisObjectNotFoundException.class, () -> session("acme").getObjectByPath("/docs/secret.txt"));
        assertTrue(Files.exists(stores.resolve(OTHER_DOCUMENT)));
    }

    private void assertStoresUntouched() throws IOException {
        for (String tenant : List.of("other", "acme")) {
            Path root = stores.resolve(tenant)
                              .resolve("cms/dirigible/repository/root");
            try (Stream<Path> files = Files.walk(stores.resolve(tenant))) {
                assertEquals(List.of(root.resolve("docs/secret.txt")), files.filter(Files::isRegularFile)
                                                                            .toList());
            }
            assertArrayEquals(tenant.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(root.resolve("docs/secret.txt")));
        }
    }

    private CmisSession session(String tenantId) {
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(tenantId);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        CmisSession session = (CmisSession) factory.create()
                                                   .getSession();
        sessions.put(tenantId, session);
        return session;
    }

    private static CmisFolder folder(CmisFolder parent, String name) throws IOException {
        return parent.createFolder(Map.of(CmisConstants.OBJECT_TYPE_ID, CmisConstants.OBJECT_TYPE_FOLDER, CmisConstants.NAME, name));
    }

    private void document(CmisFolder parent, String name, String content) throws IOException {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        try (InputStream input = new ByteArrayInputStream(bytes)) {
            CmisContentStream stream = sessions.values()
                                               .iterator()
                                               .next()
                                               .getObjectFactory()
                                               .createContentStream(name, bytes.length, "text/plain", input);
            parent.createDocument(Map.of(CmisConstants.OBJECT_TYPE_ID, CmisConstants.OBJECT_TYPE_DOCUMENT, CmisConstants.NAME, name),
                    stream);
        }
    }

    private static String content(CmisObject document) throws IOException {
        try (InputStream input = ((CmisDocument) document).getContentStream()
                                                          .getStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
