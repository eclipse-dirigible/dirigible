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
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.List;

import org.eclipse.dirigible.components.engine.cms.CmisDocument;
import org.eclipse.dirigible.components.engine.cms.CmisFolder;
import org.eclipse.dirigible.components.engine.cms.ObjectType;
import org.eclipse.dirigible.components.engine.cms.access.CmsAccessService;
import org.eclipse.dirigible.components.engine.cms.service.CmsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/**
 * A delete takes the access rules of what it deleted - after the content is gone, never before, and
 * never when the delete failed.
 */
class DocumentsServiceDeleteAccessTest {

    private final CmsService cmsService = mock(CmsService.class);
    private final CmsAccessService accessService = mock(CmsAccessService.class);
    private final CmisFolder folder = mock(CmisFolder.class);
    private final CmisDocument inner = mock(CmisDocument.class);
    private DocumentsService documentsService;

    @BeforeEach
    void setUp() throws Exception {
        DocumentAccessEvaluator accessEvaluator = mock(DocumentAccessEvaluator.class);
        when(accessEvaluator.isWritable(anyString(), any())).thenReturn(true);
        documentsService = new DocumentsService(cmsService, accessEvaluator, accessService, mock(ContentTypeResolver.class), List.of());
        when(folder.getType()).thenReturn(ObjectType.FOLDER);
        when(folder.getName()).thenReturn("Acl");
        when(inner.getType()).thenReturn(ObjectType.DOCUMENT);
        when(inner.getName()).thenReturn("file.txt");
        doReturn(List.of(inner)).when(folder)
                                .getChildren();
        when(cmsService.getObjectByPath("/Acl")).thenReturn(folder);
    }

    @Test
    void theRulesAreRemovedAfterTheContentIsDeleted() throws Exception {
        documentsService.delete(List.of("/Acl"), true, null);

        InOrder order = inOrder(folder, accessService);
        order.verify(folder)
             .delete();
        order.verify(accessService)
             .removeSubtree("/Acl");
    }

    @Test
    void aDeleteThatFailsPartWayKeepsEveryRule() throws Exception {
        doThrow(new IOException("store down")).when(folder)
                                              .delete();

        assertThrows(IOException.class, () -> documentsService.delete(List.of("/Acl"), true, null));

        verify(accessService, never()).removeSubtree(anyString());
    }

}
