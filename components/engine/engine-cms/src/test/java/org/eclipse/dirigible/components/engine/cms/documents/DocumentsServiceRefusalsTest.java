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
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.util.List;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.cms.CmisDocument;
import org.eclipse.dirigible.components.engine.cms.access.CmsAccessService;
import org.eclipse.dirigible.components.engine.cms.CmisFolder;
import org.eclipse.dirigible.components.engine.cms.ObjectType;
import org.eclipse.dirigible.components.engine.cms.service.CmsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * The refusals the Documents page reads from the service: a name a sibling already has, the root
 * folder, and an upload over an existing document without the overwrite flag (dirigible #8856).
 */
class DocumentsServiceRefusalsTest {

    private final CmsService cmsService = mock(CmsService.class);
    private final CmsAccessService accessService = mock(CmsAccessService.class);
    private final CmisFolder folder = mock(CmisFolder.class);
    private final CmisDocument report = mock(CmisDocument.class);
    private final CmisDocument notes = mock(CmisDocument.class);
    private DocumentsService documentsService;

    /** The tree: /docs/report.pdf, /docs/notes.txt. */
    @BeforeEach
    void setUp() throws Exception {
        DocumentAccessEvaluator accessEvaluator = mock(DocumentAccessEvaluator.class);
        when(accessEvaluator.isWritable(anyString(), any())).thenReturn(true);
        documentsService = new DocumentsService(cmsService, accessEvaluator, accessService, mock(ContentTypeResolver.class), List.of());
        when(folder.getType()).thenReturn(ObjectType.FOLDER);
        when(folder.getPath()).thenReturn("/docs");
        when(report.getType()).thenReturn(ObjectType.DOCUMENT);
        when(report.getName()).thenReturn("report.pdf");
        when(notes.getType()).thenReturn(ObjectType.DOCUMENT);
        when(notes.getName()).thenReturn("notes.txt");
        doReturn(List.of(report, notes)).when(folder)
                                        .getChildren();
        when(cmsService.getObjectByPath("/docs")).thenReturn(folder);
        when(cmsService.getObjectByPath("/docs/report.pdf")).thenReturn(report);
    }

    @Test
    void aFolderIsNotCreatedUnderANameTheFolderAlreadyHolds() throws Exception {
        Refusal refusal = assertThrows(Refusal.class, () -> documentsService.createFolder("/docs", "notes.txt", null));

        assertEquals(HttpStatus.CONFLICT, refusal.getStatus());
        assertEquals("application-core:refusals.cms.nameTaken", refusal.getMessageKey());
        assertEquals("name", refusal.getField());
        assertEquals("An item named notes.txt already exists in this folder.", refusal.getMessage());
        verify(cmsService, never()).createFolder(any(), anyString());
    }

    @Test
    void aDocumentIsNotRenamedOntoASibling() throws Exception {
        Refusal refusal = assertThrows(Refusal.class, () -> documentsService.rename("/docs/report.pdf", "notes.txt", null));

        assertEquals("application-core:refusals.cms.nameTaken", refusal.getMessageKey());
        verify(report, never()).rename(anyString());
    }

    @Test
    void aDocumentKeepsItsOwnName() throws Exception {
        documentsService.rename("/docs/report.pdf", "report.pdf", null);

        verify(accessService).relocate(eq("/docs/report.pdf"), eq("/docs/report.pdf"), isNull(), any(), any());
    }

    @Test
    void theRootIsNeitherDeletedNorRenamed() throws Exception {
        Refusal deleted = assertThrows(Refusal.class, () -> documentsService.delete(List.of("//"), true, null));
        Refusal renamed = assertThrows(Refusal.class, () -> documentsService.rename("/", "other", null));

        assertEquals(HttpStatus.CONFLICT, deleted.getStatus());
        assertEquals("application-core:refusals.cms.rootUnchangeable", deleted.getMessageKey());
        assertEquals("application-core:refusals.cms.rootUnchangeable", renamed.getMessageKey());
        verify(cmsService, never()).getObjectByPath("/");
    }

    @Test
    void anUploadDoesNotReplaceADocumentUnlessAskedTo() throws Exception {
        when(cmsService.getChildDocumentByName(folder, "report.pdf")).thenReturn(report);

        Refusal refusal = assertThrows(Refusal.class,
                () -> documentsService.upload("/docs", "report.pdf", null, 1, new ByteArrayInputStream(new byte[] {1}), false, null));

        assertEquals(HttpStatus.CONFLICT, refusal.getStatus());
        assertEquals("application-core:refusals.cms.documentExists", refusal.getMessageKey());
        assertEquals("A document named report.pdf already exists in this folder.", refusal.getMessage());
        verify(cmsService, never()).createDocument(any(), anyString(), any(), anyInt(), any());
    }
}
