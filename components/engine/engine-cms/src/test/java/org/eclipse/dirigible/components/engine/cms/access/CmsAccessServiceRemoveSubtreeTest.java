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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The rules of a deleted path go with it, and with everything under it - and with nothing else. */
class CmsAccessServiceRemoveSubtreeTest {

    private static final CmsAccessGrant FOLDER = new CmsAccessGrant("/Acl", "READ", "auditor");
    private static final CmsAccessGrant INNER = new CmsAccessGrant("/Acl/Inner", "WRITE", "auditor");
    private static final CmsAccessGrant FILE = new CmsAccessGrant("/Acl/Inner/file.txt", "READ", "auditor");
    private static final CmsAccessGrant SIBLING = new CmsAccessGrant("/Acl-archive", "READ", "auditor");
    private static final CmsAccessGrant PARENT = new CmsAccessGrant("/", "READ", "auditor");

    private final List<CmsAccessGrant> stored = new ArrayList<>(List.of(FOLDER, INNER, FILE, SIBLING, PARENT));
    private CmsAccessStore store;
    private CmsAccessService service;

    @BeforeEach
    void setUp() throws SQLException {
        store = mock(CmsAccessStore.class);
        when(store.readAll()).thenAnswer(invocation -> List.copyOf(stored));
        doAnswer(invocation -> {
            stored.removeAll(invocation.<List<CmsAccessGrant>>getArgument(0));
            return null;
        }).when(store)
          .removeAll(anyList());
        service = new CmsAccessService(store, mock(TenantContext.class));
    }

    @Test
    void aDeletedFolderTakesTheRulesOnItAndUnderItAndNoOthers() {
        service.removeSubtree("/Acl");

        assertEquals(List.of(SIBLING, PARENT), stored);
    }

    @Test
    void aDeletedFileTakesItsOwnRules() {
        service.removeSubtree("/Acl/Inner/file.txt");

        assertEquals(List.of(FOLDER, INNER, SIBLING, PARENT), stored);
    }

    @Test
    void aStoreThatFailsLeavesTheRulesAndDoesNotThrow() throws SQLException {
        doThrow(new SQLException("down")).when(store)
                                         .removeAll(any());

        service.removeSubtree("/Acl");

        assertEquals(List.of(FOLDER, INNER, FILE, SIBLING, PARENT), stored);
    }

}
