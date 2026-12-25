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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/**
 * A move carries the grants of the moved path and of everything under it, and at no moment leaves
 * the moved content on a path no grant covers.
 */
class CmsAccessServiceRelocateTest {

    private static final Predicate<String> NO_ROLES = role -> false;

    private static final CmsAccessGrant LOCKED_READ = new CmsAccessGrant("/docs/locked", "READ", "auditor");
    private static final CmsAccessGrant LOCKED_WRITE = new CmsAccessGrant("/docs/locked", "WRITE", "auditor");
    private static final CmsAccessGrant FILE_READ = new CmsAccessGrant("/docs/locked/deep/file.txt", "READ", "auditor");
    /** A sibling whose name starts like the moved folder - it must stay where it is. */
    private static final CmsAccessGrant SIBLING_READ = new CmsAccessGrant("/docs-archive", "READ", "auditor");

    private final List<CmsAccessGrant> stored = new ArrayList<>();
    private CmsAccessStore store;
    private CmsAccessService service;

    @BeforeEach
    void setUp() throws SQLException {
        store = mock(CmsAccessStore.class);
        when(store.readAll()).thenAnswer(invocation -> List.copyOf(stored));
        when(store.addAll(anyList(), any())).thenAnswer(invocation -> {
            List<CmsAccessGrant> grants = invocation.getArgument(0);
            List<CmsAccessGrant> added = grants.stream()
                                               .filter(grant -> !stored.contains(grant))
                                               .toList();
            stored.addAll(added);
            return added;
        });
        doAnswer(invocation -> {
            List<CmsAccessGrant> grants = invocation.getArgument(0);
            stored.removeAll(grants);
            return null;
        }).when(store)
          .removeAll(anyList());
        stored.addAll(List.of(LOCKED_READ, LOCKED_WRITE, FILE_READ, SIBLING_READ));
        service = new CmsAccessService(store, mock(TenantContext.class));
    }

    @Test
    void theGrantsOfTheWholeSubtreeMoveWithIt() throws IOException {
        service.relocate("/docs", "/papers", "admin", () -> {
        });

        assertEquals(List.of(SIBLING_READ, new CmsAccessGrant("/papers/locked", "READ", "auditor"),
                new CmsAccessGrant("/papers/locked", "WRITE", "auditor"),
                new CmsAccessGrant("/papers/locked/deep/file.txt", "READ", "auditor")), stored);
        assertFalse(service.isAllowed("/papers/locked/deep/file.txt", "READ", NO_ROLES));
        assertTrue(service.isAllowed("/docs/locked/deep/file.txt", "READ", NO_ROLES));
    }

    @Test
    void aMoveOntoItsOwnPathLeavesEveryGrantWhereItIs() throws Exception {
        AtomicBoolean moved = new AtomicBoolean();

        service.relocate("/docs/locked", "/docs/locked/", "admin", () -> moved.set(true));

        assertTrue(moved.get(), "the store still decides what a rename to the same name does");
        assertEquals(List.of(LOCKED_READ, LOCKED_WRITE, FILE_READ, SIBLING_READ), stored);
        assertFalse(service.isAllowed("/docs/locked/deep/file.txt", "READ", NO_ROLES));
        verify(store, never()).removeAll(anyList());
    }

    @Test
    void aTenantWhoseGrantsSomethingElseWroteIsReadAgain() {
        TenantContext tenantContext = mock(TenantContext.class);
        Tenant acme = mock(Tenant.class);
        when(acme.getId()).thenReturn("acme");
        when(tenantContext.isInitialized()).thenReturn(true);
        when(tenantContext.getCurrentTenant()).thenReturn(acme);
        service = new CmsAccessService(store, tenantContext);
        assertFalse(service.isAllowed("/docs/locked", "READ", NO_ROLES));
        // the table is replaced past the service, as a tenant's import does
        stored.clear();
        stored.add(new CmsAccessGrant("/imported", "READ", "auditor"));
        assertFalse(service.isAllowed("/docs/locked", "READ", NO_ROLES), "the service answers from what it read");

        service.tenantDataReplaced("another-tenant");
        assertFalse(service.isAllowed("/docs/locked", "READ", NO_ROLES), "another tenant's import is not this tenant's");

        service.tenantDataReplaced("acme");

        assertTrue(service.isAllowed("/docs/locked", "READ", NO_ROLES));
        assertFalse(service.isAllowed("/imported", "READ", NO_ROLES));
    }

    @Test
    void theMovedContentIsCoveredWhileItMoves() throws Exception {
        AtomicBoolean coveredDuringMove = new AtomicBoolean();
        service.relocate("/docs", "/papers", "admin", () -> coveredDuringMove.set(
                !service.isAllowed("/papers/locked", "READ", NO_ROLES) && !service.isAllowed("/docs/locked", "READ", NO_ROLES)));

        assertTrue(coveredDuringMove.get(), "both the old and the new path are covered while the content moves");
        InOrder order = inOrder(store);
        order.verify(store)
             .addAll(anyList(), any());
        order.verify(store)
             .removeAll(List.of(LOCKED_READ, LOCKED_WRITE, FILE_READ));
    }

    @Test
    void aFailedMoveTakesTheCopiesBackAndKeepsTheOriginals() throws SQLException {
        IOException failure = new IOException("the name is taken");

        assertSame(failure, assertThrows(IOException.class, () -> service.relocate("/docs", "/papers", "admin", () -> {
            throw failure;
        })));

        assertEquals(List.of(LOCKED_READ, LOCKED_WRITE, FILE_READ, SIBLING_READ), stored);
    }

    @Test
    void aMoveThatFailsAfterTheContentLandedKeepsTheGrantsOnTheNewPath() {
        IOException failure = new IOException("cleanup failed after the copy");

        assertSame(failure, assertThrows(IOException.class, () -> service.relocate("/docs", "/papers", "admin", () -> {
            throw failure;
        }, () -> true)));

        assertTrue(stored.containsAll(
                List.of(new CmsAccessGrant("/papers/locked", "READ", "auditor"), new CmsAccessGrant("/papers/locked", "WRITE", "auditor"),
                        new CmsAccessGrant("/papers/locked/deep/file.txt", "READ", "auditor"))),
                stored.toString());
    }

    @Test
    void aMoveThatFailsAndCannotBeCheckedKeepsTheGrantsOnTheNewPath() {
        assertThrows(IOException.class, () -> service.relocate("/docs", "/papers", "admin", () -> {
            throw new IOException("failed");
        }, () -> {
            throw new IllegalStateException("store down");
        }));

        assertTrue(stored.contains(new CmsAccessGrant("/papers/locked", "READ", "auditor")), stored.toString());
    }

    @Test
    void aMoveThatFailsWithTheContentNotAtTheNewPathTakesTheCopiesBack() {
        assertThrows(IOException.class, () -> service.relocate("/docs", "/papers", "admin", () -> {
            throw new IOException("failed");
        }, () -> false));

        assertEquals(List.of(LOCKED_READ, LOCKED_WRITE, FILE_READ, SIBLING_READ), stored);
    }

    @Test
    void grantsThatCannotBeCarriedRefuseTheMove() throws SQLException {
        doThrow(new SQLException("down")).when(store)
                                         .addAll(anyList(), any());
        AtomicBoolean moved = new AtomicBoolean();

        assertThrows(IOException.class, () -> service.relocate("/docs", "/papers", "admin", () -> moved.set(true)));

        assertFalse(moved.get(), "the content is not moved without its grants");
        verify(store, never()).removeAll(anyList());
    }

    @Test
    void aMoveWithNoGrantsUnderItTouchesNoGrant() throws Exception {
        AtomicBoolean moved = new AtomicBoolean();

        service.relocate("/elsewhere", "/moved", "admin", () -> moved.set(true));

        assertTrue(moved.get());
        verify(store, never()).addAll(anyList(), anyString());
        verify(store, never()).removeAll(anyList());
    }
}
