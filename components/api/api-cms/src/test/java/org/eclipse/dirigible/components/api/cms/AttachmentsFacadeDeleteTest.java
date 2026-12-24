/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.api.cms;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;

import org.eclipse.dirigible.components.engine.cms.CmisDocument;
import org.eclipse.dirigible.components.engine.cms.CmisFolder;
import org.eclipse.dirigible.components.engine.cms.CmisSession;
import org.eclipse.dirigible.components.engine.cms.CmisSessionFactory;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class AttachmentsFacadeDeleteTest {

    @Test
    void folderIsNotDeletedAsAnAttachment() throws Exception {
        CmisSession session = mock(CmisSession.class);
        CmisFolder folder = mock(CmisFolder.class);
        try (MockedStatic<CmisSessionFactory> factory = mockStatic(CmisSessionFactory.class)) {
            factory.when(CmisSessionFactory::getSession)
                   .thenReturn(session);
            when(session.getObjectByPath("/Attachments/Company")).thenReturn(folder);

            assertThrows(IOException.class, () -> AttachmentsFacade.delete("/Attachments/Company"));

            verify(folder, never()).delete();
        }
    }

    @Test
    void storedDocumentCanStillBeDeleted() throws Exception {
        CmisSession session = mock(CmisSession.class);
        CmisDocument document = mock(CmisDocument.class);
        try (MockedStatic<CmisSessionFactory> factory = mockStatic(CmisSessionFactory.class)) {
            factory.when(CmisSessionFactory::getSession)
                   .thenReturn(session);
            when(session.getObjectByPath("/Attachments/Company/2026/07/id/file.txt")).thenReturn(document);

            AttachmentsFacade.delete("/Attachments/Company/2026/07/id/file.txt");

            verify(document).delete();
        }
    }
}
