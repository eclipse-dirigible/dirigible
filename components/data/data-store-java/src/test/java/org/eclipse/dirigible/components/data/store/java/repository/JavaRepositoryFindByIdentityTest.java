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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.dirigible.components.data.store.java.store.JavaEntityStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * A login resolves to its identity record by an exact match of its canonical form - the form the
 * generated repository stores the identity value in.
 */
class JavaRepositoryFindByIdentityTest {

    private JavaEntityStore store;

    private PersonRepository repository;

    @BeforeEach
    void setUp() {
        store = mock(JavaEntityStore.class);
        repository = new PersonRepository(store);
    }

    @Test
    void theLoginIsMatchedInItsCanonicalForm() {
        Person owner = new Person();
        when(store.findAll(eq(Person.class), any(Criteria.class), eq(-1), eq(-1), isNull())).thenReturn(List.of(owner));

        assertSame(owner, repository.findByIdentity("Email", " Lo-Owner@Example.COM ")
                                    .orElseThrow());

        ArgumentCaptor<Criteria> criteria = ArgumentCaptor.forClass(Criteria.class);
        verify(store).findAll(eq(Person.class), criteria.capture(), eq(-1), eq(-1), isNull());
        assertEquals("from Person where Email = :p0", criteria.getValue()
                                                              .append("from Person"));
        assertEquals("lo-owner@example.com", criteria.getValue()
                                                     .parameters()
                                                     .get("p0"));
    }

    @Test
    void aLoginWithoutARecordMapsToNobody() {
        when(store.findAll(eq(Person.class), any(Criteria.class), eq(-1), eq(-1), isNull())).thenReturn(List.of());

        assertTrue(repository.findByIdentity("Email", "lo-owner")
                             .isEmpty());
    }

    @Test
    void aBlankLoginMapsToNobodyWithoutAQuery() {
        assertTrue(repository.findByIdentity("Email", " ")
                             .isEmpty());
        assertTrue(repository.findByIdentity("Email", null)
                             .isEmpty());
        verify(store, never()).findAll(eq(Person.class), any(Criteria.class), eq(-1), eq(-1), isNull());
    }

    static class Person {
        public Integer Id;

        public String Email;
    }

    static class PersonRepository extends JavaRepository<Person> {

        private final JavaEntityStore store;

        PersonRepository(JavaEntityStore store) {
            super(Person.class);
            this.store = store;
        }

        @Override
        protected JavaEntityStore store() {
            return store;
        }
    }
}
