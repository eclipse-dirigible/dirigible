/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.eclipse.dirigible.components.security.domain.Role;
import org.eclipse.dirigible.components.security.service.RoleService;
import org.eclipse.dirigible.components.tenants.domain.Tenant;
import org.eclipse.dirigible.components.tenants.domain.User;
import org.eclipse.dirigible.components.tenants.domain.UserRoleAssignment;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;

class UserServiceTest {

    private final TenantService tenantService = mock(TenantService.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    private final UserRoleAssignmentRepository assignmentRepository = mock(UserRoleAssignmentRepository.class);
    private final RoleService roleService = mock(RoleService.class);
    private final UserService service = new UserService(tenantService, roleService, userRepository, passwordEncoder, assignmentRepository,
            mock(PlatformTransactionManager.class));

    private User stored;

    @BeforeEach
    void setUp() {
        Tenant tenant = new Tenant();
        tenant.setId("default-tenant");
        stored = new User(tenant, "jane", passwordEncoder.encode("old-secret"));
        stored.setId("u1");
        when(tenantService.findById("default-tenant")).thenReturn(Optional.of(tenant));
        when(userRepository.findById("u1")).thenReturn(Optional.of(stored));
        when(userRepository.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    /** The defect: the new password was stored raw, so the user could no longer log in with it. */
    @Test
    void aNewPasswordIsStoredEncoded() {
        User updated = service.updateUser("u1", "jane", "new-secret", "default-tenant");

        assertNotEquals("new-secret", updated.getPassword());
        assertTrue(passwordEncoder.matches("new-secret", updated.getPassword()));
    }

    /** The Security view's edit dialog sends the stored hash back when the password is not changed. */
    @Test
    void theStoredHashSentBackKeepsThePassword() {
        String hash = stored.getPassword();

        User updated = service.updateUser("u1", "jane", hash, "default-tenant");

        assertEquals(hash, updated.getPassword());
        assertTrue(passwordEncoder.matches("old-secret", updated.getPassword()));
    }

    @Test
    void aBlankPasswordKeepsThePassword() {
        String hash = stored.getPassword();

        assertEquals(hash, service.updateUser("u1", "jane", null, "default-tenant")
                                  .getPassword());
        assertEquals(hash, service.updateUser("u1", "jane", "  ", "default-tenant")
                                  .getPassword());
    }

    /**
     * Forgetting a person: every matching user goes, each after its role assignments (no FK cascade).
     */
    @Test
    void deletingByUsernameRemovesEachMatchAfterItsAssignments() {
        User upper = new User(stored.getTenant(), "Ann@Example.com", "hash");
        List<UserRoleAssignment> assignments = List.of(new UserRoleAssignment());
        when(userRepository.findUsersByTenantIdAndUsernameIgnoreCase("default-tenant", "ann@example.com")).thenReturn(List.of(upper));
        when(assignmentRepository.findByUser(upper)).thenReturn(assignments);

        assertEquals(1, service.deleteUsersByTenantIdAndUsernameIgnoreCase("default-tenant", "ann@example.com"));

        InOrder order = inOrder(assignmentRepository, userRepository);
        order.verify(assignmentRepository)
             .deleteAll(assignments);
        order.verify(userRepository)
             .delete(upper);
    }

    @Test
    void deletingAnUnknownUsernameDeletesNothing() {
        when(userRepository.findUsersByTenantIdAndUsernameIgnoreCase("default-tenant", "ghost@example.com")).thenReturn(List.of());

        assertEquals(0, service.deleteUsersByTenantIdAndUsernameIgnoreCase("default-tenant", "ghost@example.com"));
    }

    /** An unknown role refuses the whole call: no user is written, not even without roles. */
    @Test
    void anUnknownRoleCreatesNoUser() {
        when(roleService.findOptionalById(999L)).thenReturn(Optional.empty());

        ResponseStatusException refusal =
                assertThrows(ResponseStatusException.class, () -> service.createUser("bob", "secret", "default-tenant", new Long[] {999L}));

        assertEquals(HttpStatus.BAD_REQUEST, refusal.getStatusCode());
        assertEquals("There is no role with id [999]", refusal.getReason());
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    void anUnknownTenantCreatesNoUser() {
        when(tenantService.findById("nowhere")).thenReturn(Optional.empty());

        ResponseStatusException refusal =
                assertThrows(ResponseStatusException.class, () -> service.createUser("bob", "secret", "nowhere", new Long[0]));

        assertEquals(HttpStatus.BAD_REQUEST, refusal.getStatusCode());
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    void aTakenUsernameIsAConflict() {
        when(userRepository.findUserByUsernameAndTenantId("jane", "default-tenant")).thenReturn(Optional.of(stored));

        ResponseStatusException refusal =
                assertThrows(ResponseStatusException.class, () -> service.createUser("jane", "secret", "default-tenant", null));

        assertEquals(HttpStatus.CONFLICT, refusal.getStatusCode());
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    void aUserIsCreatedWithItsRoles() {
        Role role = new Role();
        when(roleService.findOptionalById(2L)).thenReturn(Optional.of(role));
        when(userRepository.findUserByUsernameAndTenantId("bob", "default-tenant")).thenReturn(Optional.empty());

        User created = service.createUser("bob", "secret", "default-tenant", new Long[] {2L});

        assertTrue(passwordEncoder.matches("secret", created.getPassword()));
        verify(assignmentRepository).save(any(UserRoleAssignment.class));
    }
}
