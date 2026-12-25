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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.eclipse.dirigible.components.data.store.java.store.JavaEntityStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A uniqueness or duplicate check compares the base value being written with the other rows' base
 * values (#9596). A translated read - the one every find and count of a multilingual entity is in
 * the language of the work - compared it with their translations, so the writer's language decided
 * whether a duplicate was refused. The base reads go to the store without a language whatever the
 * language of the work.
 */
class JavaRepositoryBaseValuesTest {

    private JavaEntityStore store;

    private UnitRepository repository;

    @BeforeEach
    void setUp() {
        store = mock(JavaEntityStore.class);
        repository = new UnitRepository(store);
    }

    @Test
    void aBaseCountIsAskedWithoutTheLanguageOfTheWork() {
        Criteria criteria = Criteria.create()
                                    .eqNormalized("Name", "liter");
        when(store.count(eq(Unit.class), any(Criteria.class), isNull())).thenReturn(1L);

        try (ThreadLanguage.Scope bulgarian = ThreadLanguage.bind("bg")) {
            assertEquals(1L, repository.countBase(criteria));
            repository.count(criteria);
        }

        verify(store).count(Unit.class, criteria, null);
        verify(store).count(Unit.class, criteria, "bg");
    }

    @Test
    void aBaseLookupIsAskedWithoutTheLanguageOfTheWork() {
        Criteria criteria = Criteria.create()
                                    .eqNormalized("Name", "liter");
        Unit liter = new Unit();
        when(store.findAll(eq(Unit.class), any(Criteria.class), eq(1), eq(0), isNull())).thenReturn(List.of(liter));

        try (ThreadLanguage.Scope bulgarian = ThreadLanguage.bind("bg")) {
            assertSame(liter, repository.findAllBase(criteria, 1, 0)
                                        .get(0));
            repository.findAll(criteria, 1, 0);
        }

        verify(store).findAll(Unit.class, criteria, 1, 0, null);
        verify(store).findAll(Unit.class, criteria, 1, 0, "bg");
    }

    static class Unit {

        public Integer Id;

        public String Name;
    }

    static class UnitRepository extends JavaRepository<Unit> {

        private final JavaEntityStore store;

        UnitRepository(JavaEntityStore store) {
            super(Unit.class);
            this.store = store;
        }

        @Override
        protected JavaEntityStore store() {
            return store;
        }
    }
}
