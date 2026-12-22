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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.cms.CmisDocument;
import org.eclipse.dirigible.components.engine.cms.CmisFolder;
import org.eclipse.dirigible.components.engine.cms.CmisObject;
import org.eclipse.dirigible.components.engine.cms.ObjectType;
import org.eclipse.dirigible.components.engine.cms.service.CmsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The walk that packs a CMS tree: for a request it packs the folder the caller may list, and for a
 * caller that packs on its own account it takes a prefix and a rule for what to leave out.
 */
class DocumentZipServiceTest {

    private CmsService cmsService;
    private DocumentsService documentsService;
    private DocumentZipService zipService;

    /**
     * The tree: /contracts/acme.pdf, /contracts/2026/q1.pdf, /logo.png, /__internal/state.json,
     * /__EXPORTS/dump.csv.
     */
    @BeforeEach
    void setUp() throws IOException {
        cmsService = mock(CmsService.class);
        documentsService = mock(DocumentsService.class);
        CmisFolder year = folder("/contracts/2026", "2026", document("q1.pdf", "q1"));
        CmisFolder contracts = folder("/contracts", "contracts", document("acme.pdf", "acme"), year);
        CmisFolder internal = folder("/__internal", "__internal", document("state.json", "{}"));
        CmisFolder exports = folder("/__EXPORTS", "__EXPORTS", document("dump.csv", "A,B"));
        CmisFolder root = folder("/", "", contracts, document("logo.png", "png"), internal, exports);
        when(documentsService.folderOrRoot("/")).thenReturn(root);
        when(documentsService.folderOrRoot(null)).thenReturn(root);
        when(documentsService.folderOrRoot("/contracts")).thenReturn(contracts);
        zipService = new DocumentZipService(cmsService, documentsService);
    }

    @Test
    void aTreeIsPackedUnderThePrefixWithoutWhatTheRuleLeavesOut() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int documents;
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            documents = zipService.packTree("/", "files/", path -> path.equals("/__EXPORTS") || path.startsWith("/__EXPORTS/"), zip);
            // the archive is the caller's: it can still add entries of its own
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write("{}".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }

        Map<String, String> entries = entries(out);
        assertEquals(List.of("files/contracts/acme.pdf", "files/contracts/2026/q1.pdf", "files/logo.png", "manifest.json"),
                List.copyOf(entries.keySet()));
        assertEquals("q1", entries.get("files/contracts/2026/q1.pdf"));
        assertEquals(3, documents);
    }

    @Test
    void theBookkeepingFolderIsNeverPackedWhateverTheRule() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zipService.packTree("/", "", path -> false, zip);
        }

        assertEquals(List.of("contracts/acme.pdf", "contracts/2026/q1.pdf", "logo.png", "__EXPORTS/dump.csv"),
                List.copyOf(entries(out).keySet()));
    }

    @Test
    void aRuleCanLeaveOutASingleDocument() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int documents;
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            documents = zipService.packTree("/contracts", "", path -> path.equals("/contracts/acme.pdf"), zip);
        }

        assertEquals(List.of("2026/q1.pdf"), List.copyOf(entries(out).keySet()));
        assertEquals(1, documents);
    }

    @Test
    void aRequestStillPacksTheFolderItMayList() throws IOException {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(documentsService.isVisible(any(), any())).thenReturn(true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        zipService.pack("/contracts", out, request);

        // the listing gate is asked for the folder, with the caller's request
        verify(documentsService).list("/contracts", request);
        assertEquals(List.of("acme.pdf", "2026/q1.pdf"), List.copyOf(entries(out).keySet()));
    }

    @Test
    void aRequestPacksOnlyWhatTheListingShowsTheCallerAtEveryDepth() throws IOException {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(documentsService.isVisible(any(), eq(request))).thenAnswer(invocation -> !"/contracts/2026".equals(invocation.getArgument(0)));
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        zipService.pack("/contracts", out, request);

        // the restricted subfolder is left out with everything under it, as its parent's listing hides it
        assertEquals(List.of("acme.pdf"), List.copyOf(entries(out).keySet()));
    }

    @Test
    void packingForARequestAsksTheListingGateAndPackingATreeDoesNot() throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(new ByteArrayOutputStream())) {
            zipService.packTree("/contracts", "files/", path -> false, zip);
        }

        verify(documentsService).folderOrRoot("/contracts");
        verifyNoMoreInteractions(documentsService);
    }

    @Test
    void aTruncatedArchiveIsRefusedAsAnInvalidOne() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("notes.txt"));
            zip.write("some notes that are long enough to be deflated".repeat(20)
                                                                      .getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        byte[] truncated = Arrays.copyOf(out.toByteArray(), 60);

        Refusal refusal = assertThrows(Refusal.class, () -> zipService.unpack("/", new ByteArrayInputStream(truncated), false, null));

        assertEquals("application-core:refusals.cms.archiveInvalid", refusal.getMessageKey());
    }

    @Test
    void anArchiveHoldingANameThatIsTakenIsRefusedBeforeAnythingIsWritten() throws IOException {
        CmisFolder contracts = documentsService.folderOrRoot("/contracts");
        when(cmsService.getChildDocumentByName(contracts, "acme.pdf")).thenReturn(mock(CmisDocument.class));
        byte[] archive = archive("fresh.txt", "acme.pdf");

        Refusal refusal =
                assertThrows(Refusal.class, () -> zipService.unpack("/contracts", new ByteArrayInputStream(archive), false, null));

        assertEquals("application-core:refusals.cms.documentExists", refusal.getMessageKey());
        assertEquals("acme.pdf", refusal.getMessageParams()
                                        .get("name"));
        verify(documentsService, never()).upload(any(), any(), any(), anyInt(), any(), anyBoolean(), any());
    }

    @Test
    void anArchiveReplacesTakenNamesWhenAskedTo() throws IOException {
        CmisFolder contracts = documentsService.folderOrRoot("/contracts");
        when(cmsService.getChildDocumentByName(contracts, "acme.pdf")).thenReturn(mock(CmisDocument.class));
        when(contracts.getPath()).thenReturn("/contracts");
        byte[] archive = archive("fresh.txt", "acme.pdf");

        zipService.unpack("/contracts", new ByteArrayInputStream(archive), true, null);

        verify(documentsService).upload(eq("/contracts"), eq("fresh.txt"), any(), anyInt(), any(), eq(true), any());
        verify(documentsService).upload(eq("/contracts"), eq("acme.pdf"), any(), anyInt(), any(), eq(true), any());
    }

    private static byte[] archive(String... names) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(name.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    /**
     * The tenant import's write: what the tenant held is gone, the archive's documents are written as
     * they are, and what is kept is neither deleted nor written into.
     */
    @Test
    void aTreeIsReplacedByAnArchivesDocumentsExceptWhatIsKept() throws IOException {
        CmisDocument logo = document("logo.png", "png");
        CmisFolder contracts = folder("/contracts", "contracts", document("acme.pdf", "acme"));
        CmisFolder internal = folder("/__internal", "__internal", document("state.json", "{}"));
        CmisFolder imports = folder("/__IMPORTS", "__IMPORTS", document("archive.zip", "zip"));
        CmisFolder exports = folder("/__EXPORTS", "__EXPORTS", document("dump.csv", "A,B"));
        CmisFolder root = folder("/", "", contracts, logo, internal, imports, exports);
        when(cmsService.getRootFolder()).thenReturn(root);
        CmisFolder invoices = folder("/invoices", "invoices");
        CmisFolder year = folder("/invoices/2026", "2026");
        when(cmsService.createFolder(root, "invoices")).thenReturn(invoices);
        when(cmsService.createFolder(invoices, "2026")).thenReturn(year);
        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(archive)) {
            entry(zip, "manifest.json", "{}");
            entry(zip, "database/INVOICE.csv", "ID");
            entry(zip, "files/readme.txt", "read me");
            entry(zip, "files/invoices/2026/first.pdf", "first");
            entry(zip, "files/__internal/roles-access.json", "never written by an archive");
            entry(zip, "files/__IMPORTS/planted.zip", "never written by an archive");
            entry(zip, "files/__EXPORTS/old-export.zip", "kept means kept whole");
        }

        DocumentZipService.Restored restored = zipService.replaceTree("files/",
                path -> path.equals("/__EXPORTS") || path.startsWith("/__EXPORTS/"), new ByteArrayInputStream(archive.toByteArray()));

        assertEquals(2, restored.documents());
        assertEquals("read me".length() + "first".length(), restored.bytes());
        verify(documentsService).deleteTree(contracts);
        verify(logo).delete();
        verify(documentsService, never()).deleteTree(internal);
        verify(documentsService, never()).deleteTree(imports);
        verify(documentsService, never()).deleteTree(exports);
        verify(documentsService).restore(root, "readme.txt", "read me".getBytes(StandardCharsets.UTF_8));
        verify(documentsService).restore(year, "first.pdf", "first".getBytes(StandardCharsets.UTF_8));
        verify(documentsService, never()).restore(any(), eq("roles-access.json"), any());
        verify(documentsService, never()).restore(any(), eq("planted.zip"), any());
        verify(documentsService, never()).restore(any(), eq("old-export.zip"), any());
        verify(documentsService, never()).restore(any(), eq("INVOICE.csv"), any());
    }

    private static void entry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static Map<String, String> entries(ByteArrayOutputStream out) throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return entries;
    }

    private static CmisFolder folder(String path, String name, CmisObject... children) throws IOException {
        CmisFolder folder = mock(CmisFolder.class);
        when(folder.getPath()).thenReturn(path);
        when(folder.getName()).thenReturn(name);
        when(folder.getType()).thenReturn(ObjectType.FOLDER);
        doReturn(List.of(children)).when(folder)
                                   .getChildren();
        return folder;
    }

    private CmisDocument document(String name, String content) throws IOException {
        CmisDocument document = mock(CmisDocument.class);
        when(document.getName()).thenReturn(name);
        when(document.getType()).thenReturn(ObjectType.DOCUMENT);
        when(cmsService.getDocumentStream(document)).thenAnswer(
                invocation -> new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
        return document;
    }
}
