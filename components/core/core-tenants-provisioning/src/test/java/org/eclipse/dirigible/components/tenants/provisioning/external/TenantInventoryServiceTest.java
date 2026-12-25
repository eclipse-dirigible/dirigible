/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.provisioning.external;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.eclipse.dirigible.components.base.tenant.TenantProcessCount;
import org.eclipse.dirigible.components.base.tenant.TenantProcessInventory;
import org.eclipse.dirigible.components.tenants.domain.Tenant;
import org.eclipse.dirigible.components.tenants.domain.TenantStatus;
import org.eclipse.dirigible.components.tenants.service.TenantService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * The inventory route's answer: the engines' counts summed and ordered, and the tenants that have
 * an inventory at all (#9510).
 */
class TenantInventoryServiceTest {

    private final TenantService tenantService = mock(TenantService.class);
    private final TenantProcessInventory processes = mock(TenantProcessInventory.class);
    private final TenantProcessInventory more = mock(TenantProcessInventory.class);

    @Test
    void theCountsAreSummedAndTheProcessesAreInTheOrderOfTheirKeys() {
        known("acme", TenantStatus.PROVISIONED);
        when(processes.count("acme")).thenReturn(List.of(new TenantProcessCount("leave-request", "Leave request", 4, 3, 1, 0)));
        when(more.count("acme")).thenReturn(List.of(new TenantProcessCount("invoice", "Invoice", 2, 1, 0, 5)));

        TenantInventory inventory = service(processes, more).inventory("acme");

        assertEquals(6, inventory.processInstances());
        assertEquals(4, inventory.openTasks());
        assertEquals(1, inventory.timers());
        assertEquals(5, inventory.waitingMessages());
        assertEquals(List.of(new TenantProcessCount("invoice", "Invoice", 2, 1, 0, 5),
                new TenantProcessCount("leave-request", "Leave request", 4, 3, 1, 0)), inventory.byProcess());
    }

    @Test
    void aSuspendedTenantHasItsInventory() {
        known("acme", TenantStatus.SUSPENDED);
        when(processes.count("acme")).thenReturn(List.of(new TenantProcessCount("leave-request", "Leave request", 4, 3, 1, 0)));

        assertEquals(4, service(processes).inventory("acme")
                                          .processInstances());
    }

    @Test
    void nothingRunningAndNoEngineAtAllAreAnEmptyInventory() {
        known("acme", TenantStatus.PROVISIONED);
        when(processes.count("acme")).thenReturn(List.of());

        assertEquals(new TenantInventory(0, 0, 0, 0, List.of()), service(processes).inventory("acme"));
        assertEquals(new TenantInventory(0, 0, 0, 0, List.of()), service().inventory("acme"));
    }

    @ParameterizedTest
    @EnumSource(value = TenantStatus.class, names = {"PROVISIONED", "SUSPENDED"}, mode = EnumSource.Mode.EXCLUDE)
    void aTenantThatIsNotRunningOrSuspendedHasNone(TenantStatus status) {
        known("acme", status);

        ResponseStatusException refused = assertThrows(ResponseStatusException.class, () -> service(processes).inventory("acme"));

        assertEquals(HttpStatus.CONFLICT, refused.getStatusCode());
        verify(processes, never()).count(any());
    }

    @Test
    void anUnknownTenantIsNotFound() {
        when(tenantService.findById("ghost")).thenReturn(Optional.empty());

        ResponseStatusException refused = assertThrows(ResponseStatusException.class, () -> service(processes).inventory("ghost"));

        assertEquals(HttpStatus.NOT_FOUND, refused.getStatusCode());
        verify(processes, never()).count(any());
    }

    private TenantInventoryService service(TenantProcessInventory... inventories) {
        TenantRegistrationService registrationService = new TenantRegistrationService(tenantService,
                mock(TenantInitializationStatusCalculator.class), new DefaultTenantGuard("default-tenant"));
        return new TenantInventoryService(registrationService, List.of(inventories));
    }

    private void known(String id, TenantStatus status) {
        Tenant tenant = new Tenant("-", id, "", id, status);
        tenant.setId(id);
        when(tenantService.findById(id)).thenReturn(Optional.of(tenant));
    }
}
