/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.internal.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.eclipse.dirigible.components.engine.cms.CmisObjectNotFoundException;
import org.eclipse.dirigible.repository.api.IRepository;
import org.junit.jupiter.api.Test;

class CmisInternalSessionNotFoundTest {

    @Test
    void aMissingObjectIsReportedWithTheProviderNeutralSignal() {
        IRepository repository = mock(IRepository.class);
        when(repository.hasCollection("/gone")).thenReturn(false);
        when(repository.hasResource("/gone")).thenReturn(false);
        CmisRepository cmisRepository = mock(CmisRepository.class);
        when(cmisRepository.getInternalObject()).thenReturn(repository);

        CmisObjectNotFoundException missing =
                assertThrows(CmisObjectNotFoundException.class, () -> new CmisInternalSession(cmisRepository).getObject("/gone"));

        assertEquals("/gone", missing.getPath());
    }

}
