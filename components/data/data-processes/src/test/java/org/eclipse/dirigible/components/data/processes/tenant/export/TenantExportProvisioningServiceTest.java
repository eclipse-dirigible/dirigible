/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;

import org.eclipse.dirigible.components.base.callable.CallableResultAndException;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.tenants.domain.Tenant;
import org.eclipse.dirigible.components.tenants.domain.TenantStatus;
import org.eclipse.dirigible.components.tenants.service.TenantService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * The provisioning system names the tenant: every operation finds it, refuses the ones that are not
 * the provisioner's to export, and runs in the tenant's context - also for a suspended tenant.
 */
class TenantExportProvisioningServiceTest {

    private static final String ACME = "acme";
    private static final String DEFAULT = "default-tenant";
    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");

    private TenantExportService exports;
    private TenantService tenants;
    private TenantContext tenantContext;
    private TenantExportProvisioningService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Throwable {
        exports = mock(TenantExportService.class);
        tenants = mock(TenantService.class);
        tenantContext = mock(TenantContext.class);
        when(tenantContext.execute(anyString(), any(CallableResultAndException.class))).thenAnswer(
                invocation -> invocation.<CallableResultAndException<Object, Throwable>>getArgument(1)
                                        .call());
        when(tenants.findById(anyString())).thenReturn(Optional.empty());
        service = new TenantExportProvisioningService(exports, tenants, tenantContext, DEFAULT);
    }

    @Test
    @SuppressWarnings("unchecked")
    void anExportIsStartedInTheNamedTenantsContext() throws Throwable {
        tenantIs(ACME, TenantStatus.PROVISIONED);
        TenantExport export = new TenantExport(ACME, "provisioner", NOW, TenantExportProfile.COMPLETE);
        export.setId(7L);
        when(exports.requestComplete(ACME, "provisioner")).thenReturn(export);
        when(exports.manifest(export)).thenReturn(Optional.empty());

        TenantExportState state = service.start(ACME, "provisioner");

        assertEquals(7, state.id());
        assertEquals(ACME, state.tenantId());
        assertEquals(TenantExportProfile.COMPLETE, state.profile());
        assertEquals(TenantExportStatus.REQUESTED, state.status());
        assertNull(state.manifest(), "an export without an archive has no manifest");
        InOrder order = inOrder(tenantContext, exports);
        order.verify(tenantContext)
             .execute(eq(ACME), any(CallableResultAndException.class));
        order.verify(exports)
             .requestComplete(ACME, "provisioner");
    }

    /** A copy is taken of a tenant nobody can change. */
    @Test
    void aSuspendedTenantIsExported() {
        tenantIs(ACME, TenantStatus.SUSPENDED);
        TenantExport export = new TenantExport(ACME, "provisioner", NOW, TenantExportProfile.COMPLETE);
        export.setId(7L);
        when(exports.requestComplete(ACME, "provisioner")).thenReturn(export);
        when(exports.manifest(export)).thenReturn(Optional.empty());

        assertEquals(TenantExportStatus.REQUESTED, service.start(ACME, "provisioner")
                                                          .status());
    }

    @Test
    void aCompletedExportAnswersItsManifest() {
        tenantIs(ACME, TenantStatus.SUSPENDED);
        TenantExport export = new TenantExport(ACME, "provisioner", NOW, TenantExportProfile.COMPLETE);
        export.setId(7L);
        export.setStatus(TenantExportStatus.COMPLETED);
        when(exports.find(ACME, 7)).thenReturn(export);
        when(exports.manifest(export)).thenReturn(Optional.of("{\"format\": 2}"));

        assertEquals("{\"format\": 2}", service.get(ACME, 7)
                                               .manifest());
    }

    @Test
    void anUnknownTenantIsNotFound() {
        assertEquals(HttpStatus.NOT_FOUND, status(() -> service.start("nobody", "provisioner")));
        assertEquals(HttpStatus.NOT_FOUND, status(() -> service.get("nobody", 7)));
        assertEquals(HttpStatus.NOT_FOUND, status(() -> service.link("nobody", 7)));
        assertEquals(HttpStatus.NOT_FOUND, status(() -> service.delete("nobody", 7)));
        verify(exports, never()).requestComplete(anyString(), anyString());
        verify(exports, never()).delete(anyString(), anyLong());
    }

    @Test
    void theDefaultTenantIsNotTheProvisionersToExport() {
        tenantIs(DEFAULT, TenantStatus.PROVISIONED);

        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.start(DEFAULT, "provisioner")));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.link(DEFAULT, 7)));
        verify(exports, never()).requestComplete(anyString(), anyString());
    }

    /** Its export rows and its files are being deleted: an export started now would be left behind. */
    @Test
    void aTenantThatIsBeingDeprovisionedIsRefused() {
        tenantIs(ACME, TenantStatus.DEPROVISIONING);

        assertEquals(HttpStatus.CONFLICT, status(() -> service.start(ACME, "provisioner")));
        verify(exports, never()).requestComplete(anyString(), anyString());
    }

    @Test
    void aLinkAndADeleteReachTheNamedTenantsExport() {
        tenantIs(ACME, TenantStatus.SUSPENDED);
        TenantExportService.Link link = new TenantExportService.Link("token", NOW);
        when(exports.link(ACME, 7)).thenReturn(link);

        assertEquals(link, service.link(ACME, 7));
        service.delete(ACME, 7);

        verify(exports).delete(ACME, 7);
    }

    private void tenantIs(String tenantId, TenantStatus status) {
        Tenant tenant = mock(Tenant.class);
        when(tenant.getStatus()).thenReturn(status);
        when(tenants.findById(tenantId)).thenReturn(Optional.of(tenant));
    }

    private static HttpStatus status(Runnable action) {
        ResponseStatusException refused = assertThrows(ResponseStatusException.class, action::run);
        return HttpStatus.valueOf(refused.getStatusCode()
                                         .value());
    }
}
