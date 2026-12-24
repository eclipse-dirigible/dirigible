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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;

import org.eclipse.dirigible.components.api.s3.S3Facade;
import org.eclipse.dirigible.components.engine.cms.CmisObjectNotFoundException;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class CmisS3SessionNotFoundTest {

    @Test
    void aMissingObjectIsReportedWithTheProviderNeutralSignal() {
        try (MockedStatic<S3Facade> facade = mockStatic(S3Facade.class)) {
            facade.when(() -> S3Facade.exists(anyString()))
                  .thenReturn(false);

            CmisObjectNotFoundException missing =
                    assertThrows(CmisObjectNotFoundException.class, () -> new CmisS3Session().getObject("/gone.txt"));

            assertEquals("/gone.txt", missing.getPath());
        }
    }

}
