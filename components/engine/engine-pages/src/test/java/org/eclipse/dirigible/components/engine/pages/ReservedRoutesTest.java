/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;

import org.eclipse.dirigible.components.security.domain.Access;
import org.eclipse.dirigible.components.security.verifier.AccessVerifier;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.PathContainer;

class ReservedRoutesTest {

    private static final String PROJECT = "o'neil_shop";

    private final AccessVerifier accessVerifier = mock(AccessVerifier.class);

    private final ReservedRoutes reservedRoutes = new ReservedRoutes(accessVerifier);

    /** The constraints that decide for a path and a method, one per role. */
    private void deciding(String path, String method, String... roles) {
        List<Access> constraints = Arrays.stream(roles)
                                         .map(role -> new Access("/shop/security/site.access", "site", null, "HTTP", path, method, role))
                                         .toList();
        when(accessVerifier.getMatchingSecurityAccesses("HTTP", path, method)).thenReturn(constraints);
    }

    private boolean reserves(String path) {
        return reservedRoutes.reserves(PROJECT, PathContainer.parsePath(path));
    }

    @Test
    void aPathWithoutAConstraintIsNotReserved() {
        assertFalse(reserves("/products"));
        assertFalse(reserves("/"));
    }

    @Test
    void aConstraintNamingARoleReservesThePath() {
        deciding("/o'neil_shop/admin/users", "GET", "ShopAdministrator");

        assertTrue(reserves("/admin/users"));
    }

    @Test
    void aConstraintNamingOnlyThePublicRoleDoesNot() {
        deciding("/o'neil_shop/open", "GET", "Public");
        deciding("/o'neil_shop/lower", "GET", "public");

        assertFalse(reserves("/open"));
        assertFalse(reserves("/lower"));
    }

    @Test
    void aRoleBesideThePublicOneReservesThePath() {
        deciding("/o'neil_shop/mixed", "GET", "Public", "ShopAdministrator");

        assertTrue(reserves("/mixed"));
    }

    @Test
    void aConstraintOnHeadAloneReservesThePathForEveryReading() {
        deciding("/o'neil_shop/admin", "HEAD", "ShopAdministrator");

        assertTrue(reserves("/admin"));
    }

    @Test
    void whatIsSaidForGetDecidesBeforeWhatIsSaidForHead() {
        // A project reserved for every method with one page opened for GET: HEAD still finds the broad
        // constraint.
        deciding("/o'neil_shop/welcome", "GET", "Public");
        deciding("/o'neil_shop/welcome", "HEAD", "ShopAdministrator");
        deciding("/o'neil_shop/staff", "GET", "ShopAdministrator");
        deciding("/o'neil_shop/staff", "HEAD", "Public");

        assertFalse(reserves("/welcome"));
        assertTrue(reserves("/staff"));
    }

    @Test
    void thePathIsReadDecodedAndWithoutSegmentParameters() {
        deciding("/o'neil_shop/admin/sales report", "GET", "ShopAdministrator");

        assertTrue(reserves("/%61dmin/sales%20report"));
        assertTrue(reserves("/admin;v=1/sales%20report"));
    }

    @Test
    void aConstraintOnALiteralPathHoldsForItsTrailingSeparator() {
        deciding("/o'neil_shop/admin", "GET", "ShopAdministrator");
        deciding("/o'neil_shop", "GET", "ShopAdministrator");

        assertTrue(reserves("/admin/"));
        assertTrue(reserves("/"));
    }
}
