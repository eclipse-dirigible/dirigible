/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.s3.repository;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;

import java.io.IOException;

import org.eclipse.dirigible.components.api.s3.S3Facade;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

/**
 * Every spelling of the tenant's root is its root folder, never a document, and is not deleted:
 * deleting it would delete every key of the tenant.
 */
class CmisS3RootTest {

    @ParameterizedTest
    @ValueSource(strings = {"", "/"})
    void theRootIsAFolderThatCannotBeDeleted(String path) throws IOException {
        try (MockedStatic<S3Facade> facade = mockStatic(S3Facade.class)) {
            // the key of the tenant's folder itself may be stored, as a zero-byte marker
            facade.when(() -> S3Facade.exists(anyString()))
                  .thenReturn(true);

            CmisS3Object root = new CmisS3Session().getObjectByPath(path);

            assertTrue(assertInstanceOf(CmisS3Folder.class, root).isCollection());
            assertThrows(Refusal.class, root::delete);
            facade.verify(() -> S3Facade.delete(anyString()), never());
            facade.verify(() -> S3Facade.deleteFolder(anyString()), never());
        }
    }
}
