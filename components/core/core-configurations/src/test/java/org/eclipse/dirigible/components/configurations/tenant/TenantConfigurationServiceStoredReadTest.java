/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.configurations.tenant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.Map;

import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.base.tenant.TenantDataReplacedListener;
import org.junit.jupiter.api.Test;

/**
 * {@link TenantConfigurationService#readStoredForCurrentTenant(String)} reads past this node's
 * cache, which another node's write does not invalidate, and refreshes it.
 */
class TenantConfigurationServiceStoredReadTest {

    @Test
    void aStoredReadSeesAnotherNodesWriteAndRefreshesTheCache() throws Exception {
        TenantConfigurationStore store = mock(TenantConfigurationStore.class);
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn("t1");
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        TenantConfigurationService service = new TenantConfigurationService(store, new TenantConfigurationCache(),
                mock(TenantConfigurationKeyPolicy.class), tenantContext);
        when(store.readAll()).thenReturn(Map.of("KEY", "old"));
        assertEquals("old", service.listForCurrentTenant()
                                   .get(0)
                                   .value());

        // Another node writes: this node's cache still holds the old value.
        when(store.readAll()).thenReturn(Map.of("KEY", "new"));
        assertEquals("old", service.listForCurrentTenant()
                                   .get(0)
                                   .value());

        assertEquals("new", service.readStoredForCurrentTenant("KEY"));
        assertNull(service.readStoredForCurrentTenant("OTHER"));
        assertEquals("new", service.listForCurrentTenant()
                                   .get(0)
                                   .value(),
                "the stored read refreshes this node's cache");
    }

    @Test
    void entriesReadBeforeTheTableWasWrittenAreNotPutBackAfterIt() throws Exception {
        TenantConfigurationCache cache = new TenantConfigurationCache();
        Thread writer = new Thread(() -> cache.tenantDataReplaced("t1"));

        // the table is written, and its writer announces it, while a reader is still loading the old rows
        Map<String, String> read = cache.get("t1", () -> {
            writer.start();
            try {
                writer.join(300);
            } catch (InterruptedException e) {
                Thread.currentThread()
                      .interrupt();
            }
            return Map.of("KEY", "read before the write");
        });
        writer.join();

        assertEquals("read before the write", read.get("KEY"));
        assertEquals("written", cache.get("t1", () -> Map.of("KEY", "written"))
                                     .get("KEY"),
                "the announcement waits for the load in flight and drops what it put");
    }

    @Test
    void aLoadThatFailsIsThrownAsItIsAndKeepsNothing() throws Exception {
        TenantConfigurationCache cache = new TenantConfigurationCache();
        SQLException unreachable = new SQLException("the database does not answer");

        assertSame(unreachable, assertThrows(SQLException.class, () -> cache.get("t1", () -> {
            throw unreachable;
        })));
        assertEquals("loaded", cache.get("t1", () -> Map.of("KEY", "loaded"))
                                    .get("KEY"));
    }

    @Test
    void aTenantWhoseSettingsSomethingElseWroteIsReadAgain() throws Exception {
        TenantConfigurationStore store = mock(TenantConfigurationStore.class);
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn("t1");
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        TenantConfigurationCache cache = new TenantConfigurationCache();
        TenantConfigurationService service =
                new TenantConfigurationService(store, cache, mock(TenantConfigurationKeyPolicy.class), tenantContext);
        when(store.readAll()).thenReturn(Map.of("KEY", "the tenant's own"));
        assertEquals("the tenant's own", service.listForCurrentTenant()
                                                .get(0)
                                                .value());

        // The table is replaced past the service, as a tenant's import does.
        when(store.readAll()).thenReturn(Map.of("KEY", "carried with the copy"));
        TenantDataReplacedListener listener = cache;
        listener.tenantDataReplaced("another-tenant");
        assertEquals("the tenant's own", service.listForCurrentTenant()
                                                .get(0)
                                                .value(),
                "another tenant's import is not this tenant's");

        listener.tenantDataReplaced("t1");

        assertEquals("carried with the copy", service.listForCurrentTenant()
                                                     .get(0)
                                                     .value());
    }
}
