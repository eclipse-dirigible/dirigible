/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.sharepoint.repository;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;

import org.eclipse.dirigible.components.api.sharepoint.SharepointFacade;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

/** Deleting the tenant's root would delete every document of the tenant. */
class CmisSharepointRootTest {

    @ParameterizedTest
    @ValueSource(strings = {"", "/"})
    void theRootCannotBeDeleted(String id) {
        try (MockedStatic<SharepointFacade> facade = mockStatic(SharepointFacade.class)) {
            assertThrows(Refusal.class, () -> new CmisSharepointFolder(id, id, true).delete());

            facade.verify(() -> SharepointFacade.delete(anyString()), never());
            facade.verify(() -> SharepointFacade.deleteFolder(anyString()), never());
        }
    }
}
