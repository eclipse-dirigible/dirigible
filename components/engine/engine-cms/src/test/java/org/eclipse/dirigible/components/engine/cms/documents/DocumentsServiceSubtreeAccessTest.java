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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.util.List;

import org.eclipse.dirigible.components.engine.cms.CmisDocument;
import org.eclipse.dirigible.components.engine.cms.CmisFolder;
import org.eclipse.dirigible.components.engine.cms.ObjectType;
import org.eclipse.dirigible.components.engine.cms.access.CmsAccessService;
import org.eclipse.dirigible.components.engine.cms.service.CmsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import jakarta.servlet.http.HttpServletRequest;

/**
 * An operation on a folder applies the caller's grants to what is under it, not only to the path it
 * names: a delete refuses a tree holding anything the caller may not write, a rename moves the
 * subtree's grants with it, and an upload asks the grant of the document it replaces.
 */
class DocumentsServiceSubtreeAccessTest {

    private final CmsService cmsService = mock(CmsService.class);
    private final DocumentAccessEvaluator accessEvaluator = mock(DocumentAccessEvaluator.class);
    private final CmsAccessService accessService = mock(CmsAccessService.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final CmisFolder parent = mock(CmisFolder.class);
    private final CmisFolder locked = mock(CmisFolder.class);
    private final CmisDocument secret = mock(CmisDocument.class);
    private DocumentsService documentsService;

    @BeforeEach
    void setUp() throws Exception {
        documentsService = new DocumentsService(cmsService, accessEvaluator, accessService, mock(ContentTypeResolver.class), List.of());
        when(accessEvaluator.isWritable(anyString(), any())).thenAnswer(invocation -> !invocation.<String>getArgument(0)
                                                                                                 .startsWith("/parent/locked"));
        when(parent.getType()).thenReturn(ObjectType.FOLDER);
        when(parent.getName()).thenReturn("parent");
        when(parent.getPath()).thenReturn("/parent");
        when(locked.getType()).thenReturn(ObjectType.FOLDER);
        when(locked.getName()).thenReturn("locked");
        when(secret.getType()).thenReturn(ObjectType.DOCUMENT);
        when(secret.getName()).thenReturn("secret.txt");
        doReturn(List.of(locked)).when(parent)
                                 .getChildren();
        doReturn(List.of(secret)).when(locked)
                                 .getChildren();
        when(cmsService.getObjectByPath("/parent")).thenReturn(parent);
        when(cmsService.getObjectByPath("/parent/locked")).thenReturn(locked);
    }

    @Test
    void aFolderHoldingWhatTheCallerMayNotWriteIsNotDeleted() throws Exception {
        assertThrows(DocumentAccessDeniedException.class, () -> documentsService.delete(List.of("/parent"), true, request));

        verify(secret, never()).delete();
        verify(locked, never()).delete();
        verify(parent, never()).delete();
    }

    @Test
    void aRenameMovesTheGrantsOfTheWholeSubtreeWithIt() throws Exception {
        when(request.getRemoteUser()).thenReturn("someone");
        CmisFolder root = mock(CmisFolder.class);
        doReturn(List.of(parent)).when(root)
                                 .getChildren();
        when(cmsService.getRootFolder()).thenReturn(root);

        documentsService.rename("/parent", "renamed", request);

        verify(accessService).relocate(eq("/parent"), eq("/renamed"), eq("someone"), any(), any());
    }

    @Test
    void anUploadDoesNotReplaceADocumentWhoseOwnGrantTheCallerLacks() throws Exception {
        when(locked.getPath()).thenReturn("/parent/locked");
        when(accessEvaluator.isWritable(eq("/parent/locked"), any())).thenReturn(true);

        assertThrows(DocumentAccessDeniedException.class, () -> documentsService.upload("/parent/locked", "secret.txt", "text/plain", 1,
                new ByteArrayInputStream(new byte[] {1}), true, request));

        verify(cmsService, never()).updateDocument(any(), any(), any(), eq(1), any());
    }
}
