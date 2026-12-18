/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.imp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.util.List;
import java.util.Optional;

import org.eclipse.dirigible.components.base.callable.CallableResultAndException;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.tenants.domain.Tenant;
import org.eclipse.dirigible.components.tenants.domain.TenantStatus;
import org.eclipse.dirigible.components.tenants.service.TenantService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * What the import's routes accept: a named, suspended tenant, a mode, and an archive that is either
 * fetched through an http(s) link or lies under the tenant's exports.
 */
class TenantImportProvisioningServiceTest {

    private static final String ACME = "acme";
    private static final String DEFAULT = "default-tenant";
    private static final String LINK = "https://source.example.com/public/tenant-export/secret-token";
    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");

    private TenantImportService imports;
    private TenantService tenants;
    private TenantContext tenantContext;
    private TenantImportProvisioningService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Throwable {
        imports = mock(TenantImportService.class);
        tenants = mock(TenantService.class);
        tenantContext = mock(TenantContext.class);
        when(tenantContext.execute(anyString(), any(CallableResultAndException.class))).thenAnswer(
                invocation -> invocation.<CallableResultAndException<Object, Throwable>>getArgument(1)
                                        .call());
        when(tenants.findById(anyString())).thenReturn(Optional.empty());
        when(imports.report(any())).thenReturn(Optional.empty());
        when(imports.request(anyString(), anyString(), any())).thenAnswer(invocation -> {
            TenantImportService.Source source = invocation.getArgument(2);
            TenantImport asked = new TenantImport(invocation.getArgument(0), invocation.getArgument(1), NOW, source.tenantId(),
                    source.hash(), source.link(), source.path());
            asked.setId(7L);
            return asked;
        });
        service = new TenantImportProvisioningService(imports, tenants, tenantContext, DEFAULT);
    }

    @Test
    @SuppressWarnings("unchecked")
    void anImportIsAskedForInTheNamedTenantsContextAndItsAnswerHasNoLink() throws Throwable {
        tenantIs(ACME, TenantStatus.SUSPENDED);

        TenantImportState state = service.start(ACME, "REPLACE", "source", LINK, null, "provisioner");

        assertEquals(7, state.id());
        assertEquals(ACME, state.tenantId());
        assertEquals("source", state.sourceTenantId());
        assertEquals(TenantImportStatus.REQUESTED, state.status());
        assertFalse(state.tenantChanged());
        assertNull(state.report(), "an import that has not verified has no report");
        assertFalse(state.toString()
                         .contains("secret-token"));
        InOrder order = inOrder(tenantContext, imports);
        order.verify(tenantContext)
             .execute(eq(ACME), any(CallableResultAndException.class));
        ArgumentCaptor<TenantImportService.Source> source = ArgumentCaptor.forClass(TenantImportService.Source.class);
        order.verify(imports)
             .request(eq(ACME), eq("provisioner"), source.capture());
        assertEquals(new TenantImportService.Source("source", LINK, null), source.getValue());
    }

    @Test
    void anArchiveOfTheTenantsOwnExportsIsNamedByItsPath() {
        tenantIs(ACME, TenantStatus.SUSPENDED);

        service.start(ACME, "REPLACE", "source", null, "/__EXPORTS/tenant-exports/3/archive.zip", "provisioner");

        ArgumentCaptor<TenantImportService.Source> source = ArgumentCaptor.forClass(TenantImportService.Source.class);
        verify(imports).request(eq(ACME), eq("provisioner"), source.capture());
        assertEquals(new TenantImportService.Source("source", null, "/__EXPORTS/tenant-exports/3/archive.zip"), source.getValue());
    }

    /** Replacing the data of a tenant people work in is refused: it is suspended first. */
    @Test
    void onlyASuspendedTenantIsImportedInto() {
        for (TenantStatus status : List.of(TenantStatus.PROVISIONED, TenantStatus.INITIAL, TenantStatus.DEPROVISIONING)) {
            tenantIs(ACME, status);
            assertEquals(HttpStatus.CONFLICT, status(() -> service.start(ACME, "REPLACE", "source", LINK, null, "provisioner")),
                    status.name());
        }
        assertEquals(HttpStatus.NOT_FOUND, status(() -> service.start("nobody", "REPLACE", "source", LINK, null, "provisioner")));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.start(DEFAULT, "REPLACE", "source", LINK, null, "provisioner")));
        verify(imports, never()).request(anyString(), anyString(), any());
    }

    @Test
    void aRequestThatDoesNotSayWhatToImportIsRefusedBeforeTheTenantIsLookedAt() {
        tenantIs(ACME, TenantStatus.SUSPENDED);
        String path = "/__EXPORTS/tenant-exports/3/archive.zip";

        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.start(ACME, "MERGE", "source", LINK, null, "provisioner")));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.start(ACME, null, "source", LINK, null, "provisioner")));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.start(ACME, "REPLACE", " ", LINK, null, "provisioner")));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.start(ACME, "REPLACE", null, LINK, null, "provisioner")));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.start(ACME, "REPLACE", "source", null, null, "provisioner")));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.start(ACME, "REPLACE", "source", LINK, path, "provisioner")));
        verify(imports, never()).request(anyString(), anyString(), any());
    }

    /** The server fetches the link: only a plain http(s) address, and a refusal never repeats it. */
    @Test
    void aLinkIsAnHttpAddressWithoutCredentials() {
        tenantIs(ACME, TenantStatus.SUSPENDED);

        for (String link : List.of("file:///etc/passwd", "ftp://source.example.com/archive.zip", "/public/tenant-export/secret-token",
                "https://user:secret-token@source.example.com/archive.zip", "https:///no-host", "http://source.example.com/a b",
                "https://source.example.com/" + "a".repeat(2000))) {
            ResponseStatusException refused = assertThrows(ResponseStatusException.class,
                    () -> service.start(ACME, "REPLACE", "source", link, null, "provisioner"), link);
            assertEquals(HttpStatus.BAD_REQUEST, refused.getStatusCode(), link);
            assertFalse(refused.getReason()
                               .contains("secret-token"),
                    refused.getReason());
            assertNull(refused.getCause(), "a cause's message would quote the link");
        }
        verify(imports, never()).request(anyString(), anyString(), any());
    }

    @Test
    void aPathIsAnArchiveUnderTheTenantsExports() {
        tenantIs(ACME, TenantStatus.SUSPENDED);

        for (String path : List.of("/documents/archive.zip", "/__EXPORTS/../__internal/roles-access.json", "/__EXPORTS/./archive.zip",
                "/__EXPORTS/tenant-exports/", "/__EXPORTSarchive.zip", "/__IMPORTS/tenant-imports/1/archive.zip")) {
            assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.start(ACME, "REPLACE", "source", null, path, "provisioner")), path);
        }
        verify(imports, never()).request(anyString(), anyString(), any());
    }

    @Test
    void anImportIsReadAndRemovedOfATenantThatRunsToo() {
        tenantIs(ACME, TenantStatus.PROVISIONED);
        TenantImport done = new TenantImport(ACME, "provisioner", NOW, "source", "hash", null, null);
        done.setId(7L);
        when(imports.find(ACME, 7)).thenReturn(done);
        when(imports.report(done)).thenReturn(Optional.of("{\"matches\": true}"));

        TenantImportState state = service.get(ACME, 7);
        service.delete(ACME, 7);

        assertEquals("{\"matches\": true}", state.report());
        verify(imports).delete(ACME, 7);
        assertEquals(HttpStatus.NOT_FOUND, status(() -> service.get("nobody", 7)));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.delete(DEFAULT, 7)));
        verify(imports, never()).delete(eq(DEFAULT), anyLong());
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
