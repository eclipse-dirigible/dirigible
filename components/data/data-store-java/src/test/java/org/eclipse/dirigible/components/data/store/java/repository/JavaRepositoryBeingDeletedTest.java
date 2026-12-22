/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.repository;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import org.eclipse.dirigible.components.base.spring.BeanProvider;
import org.eclipse.dirigible.components.data.store.java.store.JavaEntityStore;
import org.eclipse.dirigible.sdk.db.TargetDeleteRule;
import org.eclipse.dirigible.sdk.extensions.Extensions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * dirigible #8965: a guard over a group of rows asks whether the record the group belongs to is
 * being deleted on this thread - then its rows go with it, and their removal one by one is no
 * breach. True while the referencing records' rules release theirs, and while a composition
 * master's own children go first; false before and after.
 */
class JavaRepositoryBeingDeletedTest {

    private static final String DESK = Desk.class.getName();

    private JavaEntityStore store;

    private TargetDeleteRule rule;

    private MockedStatic<BeanProvider> beans;

    private MockedStatic<Extensions> extensions;

    private DeskRepository repository;

    @BeforeEach
    void setUp() {
        store = mock(JavaEntityStore.class);
        rule = mock(TargetDeleteRule.class);
        when(store.inUnitOfWorkRetryingDeadlock(any())).thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get());
        beans = mockStatic(BeanProvider.class);
        beans.when(BeanProvider::isInitialzed)
             .thenReturn(true);
        beans.when(() -> BeanProvider.getBean(JavaEntityStore.class))
             .thenReturn(store);
        extensions = mockStatic(Extensions.class);
        extensions.when(() -> Extensions.find(TargetDeleteRule.class))
                  .thenReturn(List.of(rule));
        repository = new DeskRepository(store);
    }

    @AfterEach
    void tearDown() {
        extensions.close();
        beans.close();
    }

    @Test
    void aRecordIsBeingDeletedWhileItsReferencesAreReleased() {
        AtomicBoolean seen = new AtomicBoolean();
        doAnswer(invocation -> {
            seen.set(JavaRepository.isBeingDeleted(DESK, 7));
            return null;
        }).when(rule)
          .release(DESK, 7);

        assertFalse(JavaRepository.isBeingDeleted(DESK, 7));
        repository.deleteById(7);

        assertTrue(seen.get());
        assertFalse(JavaRepository.isBeingDeleted(DESK, 7));
        assertFalse(JavaRepository.isBeingDeleted(DESK, 8));
    }

    /**
     * The mark the owned children see is gone again before the record's own delete, which still runs.
     */
    @Test
    void aMasterIsBeingDeletedWhileItsOwnedChildrenGoFirst() {
        AtomicBoolean seen = new AtomicBoolean();

        repository.deleteWithChildren(7, () -> seen.set(JavaRepository.isBeingDeleted(DESK, 7)));

        assertTrue(seen.get());
        assertFalse(JavaRepository.isBeingDeleted(DESK, 7));
        verify(store).deleteById(Desk.class, 7);
    }

    static class Desk {
    }

    static class DeskRepository extends JavaRepository<Desk> {

        private final JavaEntityStore store;

        DeskRepository(JavaEntityStore store) {
            super(Desk.class);
            this.store = store;
        }

        void deleteWithChildren(Object id, Runnable children) {
            whileDeleting(id, children);
            deleteById(id);
        }

        @Override
        protected JavaEntityStore store() {
            return store;
        }
    }
}
