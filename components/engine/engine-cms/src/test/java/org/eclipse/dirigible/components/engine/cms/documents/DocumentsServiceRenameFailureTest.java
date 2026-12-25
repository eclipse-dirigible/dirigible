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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.function.BooleanSupplier;

import org.eclipse.dirigible.components.engine.cms.CmisFolder;
import org.eclipse.dirigible.components.engine.cms.CmisObjectNotFoundException;
import org.eclipse.dirigible.components.engine.cms.ObjectType;
import org.eclipse.dirigible.components.engine.cms.access.CmsAccessService;
import org.eclipse.dirigible.components.engine.cms.service.CmsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * A rename hands the access service the means to tell whether the content reached the new name, so
 * a store failing part-way after the move never strips the new name of the rules carried to it (the
 * access service's side is {@code CmsAccessServiceRelocateTest}).
 */
class DocumentsServiceRenameFailureTest {

    private final CmsService cmsService = mock(CmsService.class);
    private final CmsAccessService accessService = mock(CmsAccessService.class);
    private final CmisFolder folder = mock(CmisFolder.class);
    private DocumentsService documentsService;

    @BeforeEach
    void setUp() throws Exception {
        DocumentAccessEvaluator accessEvaluator = mock(DocumentAccessEvaluator.class);
        when(accessEvaluator.isWritable(anyString(), any())).thenReturn(true);
        documentsService = new DocumentsService(cmsService, accessEvaluator, accessService, mock(ContentTypeResolver.class), List.of());
        when(folder.getType()).thenReturn(ObjectType.FOLDER);
        when(folder.getName()).thenReturn("locked");
        doReturn(List.of()).when(folder)
                           .getChildren();
        CmisFolder root = mock(CmisFolder.class);
        doReturn(List.of(folder)).when(root)
                                 .getChildren();
        when(cmsService.getRootFolder()).thenReturn(root);
        when(cmsService.getObjectByPath("/locked")).thenReturn(folder);
    }

    @Test
    void theLandedCheckSaysYesWhenTheNewNameHoldsAnObject() throws Exception {
        when(cmsService.getObjectByPath("/renamed")).thenReturn(folder);

        assertTrue(landedCheck().getAsBoolean());
    }

    @Test
    void theLandedCheckSaysNoWhenTheProviderSaysTheNewNameHoldsNothing() throws Exception {
        when(cmsService.getObjectByPath("/renamed")).thenThrow(new CmisObjectNotFoundException("/renamed"));

        assertFalse(landedCheck().getAsBoolean());
    }

    @Test
    void theLandedCheckDoesNotAnswerWhenTheStoreCouldNotBeAsked() throws Exception {
        IOException outage = new IOException("the store does not answer");
        when(cmsService.getObjectByPath("/renamed")).thenThrow(outage);
        BooleanSupplier landed = landedCheck();

        UncheckedIOException unanswered = assertThrows(UncheckedIOException.class, landed::getAsBoolean);

        assertSame(outage, unanswered.getCause());
    }

    private BooleanSupplier landedCheck() throws Exception {
        documentsService.rename("/locked", "renamed", null);
        ArgumentCaptor<BooleanSupplier> landed = ArgumentCaptor.forClass(BooleanSupplier.class);
        verify(accessService).relocate(eq("/locked"), eq("/renamed"), eq(null), any(), landed.capture());
        return landed.getValue();
    }

}
