/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.access;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The refusals of the "Manage access" dialog: each names the input it is about, and none reaches
 * the store (dirigible #8856).
 */
class CmsAccessEndpointTest {

    private final CmsAccessService accessService = mock(CmsAccessService.class);
    private final CmsAccessEndpoint endpoint = new CmsAccessEndpoint(accessService);
    private final HttpServletRequest request = mock(HttpServletRequest.class);

    @Test
    void aGrantWithoutARoleIsRefusedAboutTheRole() {
        assertRefused(new CmsAccessGrant("/docs", "READ", " "), "accessRoleRequired", "role");
    }

    @Test
    void aGrantWithoutAPathIsRefusedAboutThePath() {
        assertRefused(new CmsAccessGrant(null, "READ", "Manager"), "accessPathRequired", "path");
    }

    @Test
    void aGrantOfAnUnknownMethodIsRefusedAboutTheMethod() {
        assertRefused(new CmsAccessGrant("/docs", "DELETE", "Manager"), "accessMethodInvalid", "method");
    }

    @Test
    void aGrantOnAReservedFolderIsRefusedAboutThePath() {
        assertRefused(new CmsAccessGrant("/__EXPORTS", "READ", "Manager"), "accessPathReserved", "path");
    }

    private void assertRefused(CmsAccessGrant grant, String name, String field) {
        Refusal granted = assertThrows(Refusal.class, () -> endpoint.grant(grant, request));
        Refusal revoked = assertThrows(Refusal.class, () -> endpoint.revoke(grant, request));

        assertEquals(HttpStatus.BAD_REQUEST, granted.getStatus());
        assertEquals("application-core:refusals.cms." + name, granted.getMessageKey());
        assertEquals(field, granted.getField());
        assertEquals(granted.getMessageKey(), revoked.getMessageKey());
        verifyNoInteractions(accessService);
    }
}
