/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.users;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;

class TenantUsersAccessTest {

    private TenantContext tenantContext;
    private Tenant tenant;
    private TenantUsersAccess access;

    @BeforeEach
    void setUp() {
        tenantContext = mock(TenantContext.class);
        tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn("acme");
        when(tenantContext.isNotInitialized()).thenReturn(false);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        access = new TenantUsersAccess(tenantContext);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn(String... roles) {
        SecurityContextHolder.getContext()
                             .setAuthentication(new UsernamePasswordAuthenticationToken("someone@example.com", "n/a", Arrays.stream(roles)
                                                                                                                            .map(role -> new SimpleGrantedAuthority(
                                                                                                                                    "ROLE_" + role))
                                                                                                                            .toList()));
    }

    @Test
    void anOwnerManagesAndReads() {
        signIn("Owner");
        assertTrue(access.canManage());
        assertTrue(access.canRead());
        assertEquals("acme", access.requireTenant());
    }

    @Test
    void aUserDoesNeither() {
        signIn("User");
        assertFalse(access.canManage());
        assertFalse(access.canRead());
    }

    @Test
    void aDeveloperOrAnAdministratorManagesLikeAnOwner() {
        signIn("DEVELOPER");
        assertTrue(access.canManage());
        signIn("ADMINISTRATOR");
        assertTrue(access.canManage());
    }

    @Test
    void anOperatorReadsButDoesNotManage() {
        signIn("OPERATOR");
        assertTrue(access.canRead());
        assertFalse(access.canManage());
    }

    @Test
    void theDefaultTenantHasNoUsersToManage() {
        when(tenant.isDefault()).thenReturn(true);
        signIn("ADMINISTRATOR");
        assertFalse(access.canManage());
        TenantUsersException refusal = assertThrows(TenantUsersException.class, access::requireTenant);
        assertEquals("DEFAULT_TENANT", refusal.reason());
    }

    @Test
    void theRequesterIsTheEmailOfAnOAuth2Person() {
        DefaultOAuth2User person = new DefaultOAuth2User(List.of(new SimpleGrantedAuthority("ROLE_USER")),
                Map.of("sub", "f3a1", "email", "Ann@Example.com"), "sub");
        SecurityContextHolder.getContext()
                             .setAuthentication(new UsernamePasswordAuthenticationToken(person, "n/a", person.getAuthorities()));
        assertEquals("ann@example.com", access.requestedBy());
    }

    @Test
    void theRequesterIsAnEmailShapedNameOtherwise() {
        signIn("Owner");
        assertEquals("someone@example.com", access.requestedBy());
    }

    @Test
    void theRequesterIsTheNameAsItIsAsALastResort() {
        SecurityContextHolder.getContext()
                             .setAuthentication(new UsernamePasswordAuthenticationToken("svc-account", "n/a", List.of()));
        assertEquals("svc-account", access.requestedBy());
    }

    @Test
    void aPrincipalWithoutAnEmailIsNeverNamedInTheLog() {
        SecurityContextHolder.getContext()
                             .setAuthentication(new UsernamePasswordAuthenticationToken("O'Neil, Ann", "n/a", List.of()));

        List<String> log = LogCapture.of(TenantUsersAccess.class, () -> assertEquals("O'Neil, Ann", access.requestedBy()));

        assertFalse(log.toString()
                       .contains("Neil"),
                "the line names the principal: " + log);
    }

    @Test
    void thereIsNoRequesterWithoutAnAuthentication() {
        assertNull(access.requestedBy());
    }
}
