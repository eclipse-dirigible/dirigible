/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.administration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

/** The switch of a tenant: off until somebody turns it on, then optionally only for some roles. */
class McpTenantAccessServiceTest {

    private final Map<String, McpTenantAccess> rows = new HashMap<>();

    private final McpTenantAccessRepository repository = mock(McpTenantAccessRepository.class);

    private final McpAccessEndParticipant participant = mock(McpAccessEndParticipant.class);

    private McpTenantAccessService access;

    @BeforeEach
    void setUp() {
        when(repository.findById(any())).thenAnswer(invocation -> Optional.ofNullable(rows.get(invocation.<String>getArgument(0))));
        when(repository.save(any())).thenAnswer(invocation -> {
            McpTenantAccess row = invocation.getArgument(0);
            rows.put(row.getTenantId(), row);
            return row;
        });
        doAnswer(invocation -> rows.remove(invocation.<McpTenantAccess>getArgument(0)
                                                     .getTenantId())).when(repository)
                                                                     .delete(any());
        when(repository.existsByEnabledTrue()).thenAnswer(invocation -> rows.values()
                                                                            .stream()
                                                                            .anyMatch(McpTenantAccess::isEnabled));
        access = new McpTenantAccessService(repository, List.of(participant), mock(PlatformTransactionManager.class),
                Clock.fixed(Instant.parse("2026-12-15T10:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void aTenantNobodyHasSetIsOff() {
        assertFalse(access.isOn("acme"));
        assertEquals(McpTenantAccessService.Admission.OFF, access.admission("acme", List.of("Owner")));
        assertFalse(access.answersFor(null));
    }

    @Test
    void turnedOnWithoutRolesItAdmitsEverybodySignedIn() {
        access.set("acme", true, List.of(), "owner");

        assertTrue(access.isOn("acme"));
        assertEquals(McpTenantAccessService.Admission.ADMITTED, access.admission("acme", List.of()));
        assertTrue(access.answersFor(null));
        assertFalse(access.isOn("other"));
    }

    @Test
    void limitedToRolesItAdmitsOnlyAPersonHoldingOne() {
        access.set("acme", true, List.of("Sales", "Accountant"), "owner");

        assertEquals(McpTenantAccessService.Admission.ADMITTED, access.admission("acme", List.of("Accountant")));
        assertEquals(McpTenantAccessService.Admission.ROLE, access.admission("acme", List.of("Warehouse")));
        assertEquals(List.of("Accountant", "Sales"), access.policyOf("acme")
                                                           .roles());
        assertEquals("owner", access.policyOf("acme")
                                    .changedBy());
    }

    @Test
    void aChangeThatNamesNoRolesKeepsTheRolesItIsLimitedTo() {
        access.set("acme", true, List.of("Sales", "Accountant"), "owner");

        access.set("acme", false, null, "operator");
        access.set("acme", true, null, "operator");

        assertEquals(List.of("Accountant", "Sales"), access.policyOf("acme")
                                                           .roles());
        assertEquals(McpTenantAccessService.Admission.ROLE, access.admission("acme", List.of("Warehouse")));
        assertEquals("operator", access.policyOf("acme")
                                       .changedBy());
    }

    @Test
    void anExplicitEmptyListLiftsTheRoles() {
        access.set("acme", true, List.of("Sales"), "owner");

        access.set("acme", true, List.of(), "owner");

        assertEquals(McpTenantAccessService.Admission.ADMITTED, access.admission("acme", List.of("Warehouse")));
    }

    @Test
    void aTenantNobodyHasSetIsTurnedOnWithoutNamingRoles() {
        access.set("acme", true, null, "owner");

        assertEquals(McpTenantAccessService.Admission.ADMITTED, access.admission("acme", List.of()));
    }

    @Test
    void turningItOffEndsTheConnectionsOfTheTenant() {
        access.set("acme", true, List.of(), "owner");
        verify(participant, never()).accessEnded(any(), any());

        access.set("acme", false, List.of(), "owner");

        verify(participant).accessEnded("acme", "owner");
        assertFalse(access.isOn("acme"));
        assertFalse(access.answersFor(null));
    }

    @Test
    void deletingTheTenantsRowTurnsItOff() {
        access.set("acme", true, List.of(), "owner");

        access.delete("acme");

        assertFalse(access.isOn("acme"));
    }
}
