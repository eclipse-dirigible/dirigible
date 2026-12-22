/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.authorization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.eclipse.dirigible.components.base.callable.CallableResultAndException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

/**
 * The roles a call with a connection's token is made with.
 */
class PersonRolesTest {

    private static final Instant NOW = Instant.parse("2026-12-15T10:00:00Z");

    @SuppressWarnings("unchecked")
    private final ObjectProvider<UserDetailsService> users = mock(ObjectProvider.class);

    private final McpTenants tenants = mock(McpTenants.class);

    private final PersonRoles roles = new PersonRoles(users, tenants);

    @BeforeEach
    void runInTheConnectionsTenant() {
        when(tenants.in(eq("acme"), any())).thenAnswer(invocation -> invocation.getArgument(1, CallableResultAndException.class)
                                                                               .call());
    }

    @Test
    void theRolesLastSeenAtASignInAreUsedWhileTheyAreRecent() {
        Optional<Set<String>> held = roles.of(access(List.of("accountant", "reader"), NOW.minus(Duration.ofHours(23))), NOW);

        assertEquals(Optional.of(Set.of("accountant", "reader")), held);
    }

    @Test
    void rolesSeenTooLongAgoSayNothingAboutThePerson() {
        assertTrue(roles.of(access(List.of("accountant"), NOW.minus(Duration.ofHours(25))), NOW)
                        .isEmpty());
    }

    @Test
    void thePlatformsOwnRolesAreNeverPassedOn() {
        Optional<Set<String>> held = roles.of(access(List.of("ADMINISTRATOR", "DEVELOPER", "OPERATOR", "accountant"), NOW), NOW);

        assertEquals(Optional.of(Set.of("accountant")), held);
    }

    @Test
    void whereTheDeploymentKeepsItsUsersTheRolesAreReadAtTheCall() {
        UserDetailsService directory = mock(UserDetailsService.class);
        when(users.getIfUnique()).thenReturn(directory);
        when(directory.loadUserByUsername("ada")).thenReturn(User.withUsername("ada")
                                                                 .password("{noop}x")
                                                                 .roles("reader", "DEVELOPER")
                                                                 .build());

        // what the connection recorded when it was allowed, long ago, is not asked
        Optional<Set<String>> held = roles.of(access(List.of("accountant"), NOW.minus(Duration.ofDays(20))), NOW);

        assertEquals(Optional.of(Set.of("reader")), held);
    }

    @Test
    void aPersonTheDeploymentNoLongerKnowsHoldsNothing() {
        UserDetailsService directory = mock(UserDetailsService.class);
        when(users.getIfUnique()).thenReturn(directory);
        when(directory.loadUserByUsername("ada")).thenThrow(new UsernameNotFoundException("ada"));

        assertTrue(roles.of(access(List.of("accountant"), NOW), NOW)
                        .isEmpty());
    }

    private static McpConnections.Access access(List<String> held, Instant observedAt) {
        return new McpConnections.Access(1, "acme", "ada", "https://acme.example.com/services/mcp/shop", held, observedAt, null, null,
                null);
    }
}
