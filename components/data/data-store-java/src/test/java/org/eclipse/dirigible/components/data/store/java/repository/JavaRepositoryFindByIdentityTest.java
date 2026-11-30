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

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.eclipse.dirigible.components.data.store.java.store.JavaEntityStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A login resolves to its identity record whatever letter case the record stores it in, and never
 * to one of several records it cannot tell apart.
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
    void aRecordStoringTheLoginInAnotherLetterCaseIsTheLoginsRecord() {
        Person owner = person(2, " LO-Owner ");
        found(owner);

        assertSame(owner, repository.findByIdentity("Email", "lo-owner")
                                    .orElseThrow());
    }

    @Test
    void ofSeveralCaseVariantsTheOneStoringTheLoginExactlyIsTaken() {
        Person exact = person(2, "lo-owner");
        found(person(3, "LO-OWNER"), exact);

        assertSame(exact, repository.findByIdentity("Email", "lo-owner")
                                    .orElseThrow());
    }

    @Test
    void severalCaseVariantsNoneOfThemExactMapToNobody() {
        found(person(2, "Lo-Owner"), person(3, "LO-OWNER"));

        assertTrue(repository.findByIdentity("Email", "lo-owner")
                             .isEmpty());
    }

    @Test
    void aRowTheDatabaseFoldedDifferentlyIsNotTaken() {
        found(person(2, "lo-owner-2"));

        assertTrue(repository.findByIdentity("Email", "lo-owner")
                             .isEmpty());
    }

    @Test
    void aBlankLoginMapsToNobodyWithoutAQuery() {
        assertTrue(repository.findByIdentity("Email", " ")
                             .isEmpty());
        assertTrue(repository.findByIdentity("Email", null)
                             .isEmpty());
        verify(store, never()).findAll(eq(Person.class), any(Criteria.class));
    }

    @Test
    void anUnknownIdentityPropertyIsRefused() {
        IllegalArgumentException refused =
                assertThrows(IllegalArgumentException.class, () -> repository.findByIdentity("Login", "lo-owner"));
        assertTrue(refused.getMessage()
                          .contains("[Login]"),
                refused.getMessage());
    }

    private void found(Person... rows) {
        when(store.findAll(eq(Person.class), any(Criteria.class))).thenReturn(List.of(rows));
    }

    private static Person person(int id, String email) {
        Person person = new Person();
        person.Id = id;
        person.Email = email;
        return person;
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
