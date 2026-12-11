/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.nativeapps.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Optional;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.nativeapps.domain.NativeApp;
import org.eclipse.dirigible.components.engine.nativeapps.domain.NativeAppKind;
import org.eclipse.dirigible.components.engine.nativeapps.process.NativeAppProcessManager;
import org.eclipse.dirigible.components.engine.nativeapps.registry.NativeAppRegistry;
import org.eclipse.dirigible.components.engine.nativeapps.service.NativeAppService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * Starting a native app that runs outside the instance is a refusal the Monitoring shell shows, in
 * the user's language (dirigible #9060).
 */
class NativeAppManagementEndpointTest {

    private final NativeAppService service = mock(NativeAppService.class);
    private final NativeAppProcessManager processManager = mock(NativeAppProcessManager.class);
    private final NativeAppManagementEndpoint endpoint =
            new NativeAppManagementEndpoint(service, mock(NativeAppRegistry.class), processManager);

    @Test
    void aRemoteAppIsNotStartedButRefusedWithItsName() {
        NativeApp app = new NativeApp();
        app.setName("billing");
        app.setKind(NativeAppKind.REMOTE);
        when(service.findOptionalById(7L)).thenReturn(Optional.of(app));

        Refusal refusal = assertThrows(Refusal.class, () -> endpoint.start(7L));

        assertEquals(HttpStatus.CONFLICT, refusal.getStatus());
        assertEquals("application-core:refusals.nativeApps.notStartable", refusal.getMessageKey());
        assertEquals(Map.of("name", "billing"), refusal.getMessageParams());
        verifyNoInteractions(processManager);
    }
}
