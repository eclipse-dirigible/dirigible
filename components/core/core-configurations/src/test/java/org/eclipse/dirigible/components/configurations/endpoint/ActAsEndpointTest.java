/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.configurations.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.configurations.endpoint.ActAsEndpoint.ArmRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * Arming without a username is a refusal about the username, not the facade's exception text.
 */
class ActAsEndpointTest {

    @Test
    void aBlankUsernameIsRefusedAboutTheUsername() {
        Refusal refusal = assertThrows(Refusal.class, () -> new ActAsEndpoint().arm(new ArmRequest(" ")));
        assertEquals(HttpStatus.BAD_REQUEST, refusal.getStatus());
        assertEquals("application-core:refusals.tenantConfig.actAsUsernameRequired", refusal.getMessageKey());
        assertEquals("username", refusal.getField());
    }
}
