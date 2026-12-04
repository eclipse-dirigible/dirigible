/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.data.store.java.hbm.JavaEntityToHbmMapper;
import org.eclipse.dirigible.components.data.store.java.manager.JavaEntityManager;
import org.eclipse.dirigible.components.data.store.java.manager.RegisteredEntity;
import org.eclipse.dirigible.components.data.store.java.outbox.EventOutbox;
import org.eclipse.dirigible.sdk.db.CreatedAt;
import org.eclipse.dirigible.sdk.db.CreatedBy;
import org.eclipse.dirigible.sdk.db.Entity;
import org.eclipse.dirigible.sdk.db.GeneratedValue;
import org.eclipse.dirigible.sdk.db.GenerationType;
import org.eclipse.dirigible.sdk.db.Id;
import org.eclipse.dirigible.sdk.db.UpdatedAt;
import org.eclipse.dirigible.sdk.db.UpdatedBy;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.Transaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * A full-row update keeps the stored creation stamp: the store owns the {@code @CreatedAt} /
 * {@code @CreatedBy} columns on an update as it owns the update-audit ones, so neither a body that
 * omits them nor one that sends other values reaches the row.
 */
class JavaEntityStoreKeepCreateAuditTest {

    private static final Timestamp CREATED_AT = Timestamp.from(Instant.parse("2026-01-02T03:04:05Z"));

    private Session session;

    private RegisteredEntity meta;

    private JavaEntityStore store;

    @BeforeEach
    void setUp() {
        session = mock(Session.class);
        when(session.beginTransaction()).thenReturn(mock(Transaction.class));
        SessionFactory sessionFactory = mock(SessionFactory.class);
        when(sessionFactory.openSession()).thenReturn(session);

        JavaEntityManager entityManager = mock(JavaEntityManager.class);
        when(entityManager.getSessionFactory()).thenReturn(sessionFactory);
        meta = JavaEntityToHbmMapper.map("p::Audited", Audited.class)
                                    .registered();
        when(entityManager.findForClass(Audited.class)).thenReturn(Optional.of(meta));

        EventOutbox outbox = mock(EventOutbox.class);
        when(outbox.record(any(), anyList())).thenReturn(mock(EventOutbox.Batch.class));
        store = new JavaEntityStore(entityManager, outbox);
    }

    @Test
    void anUpdateWithoutTheStampKeepsTheStoredOne() {
        storedRow(7);
        Audited edit = new Audited();
        edit.Id = 7;
        edit.Name = "renamed";

        Map<String, Object> written = update(edit);

        assertEquals(CREATED_AT, written.get("CreatedAt"));
        assertEquals("creator", written.get("CreatedBy"));
        assertEquals("renamed", written.get("Name"));
        assertEquals(CREATED_AT, edit.CreatedAt);
        assertEquals("creator", edit.CreatedBy);
    }

    @Test
    void anUpdateSendingAnotherStampKeepsTheStoredOne() {
        storedRow(7);
        Audited edit = new Audited();
        edit.Id = 7;
        edit.Name = "renamed";
        edit.CreatedAt = Timestamp.from(Instant.parse("2000-01-01T00:00:00Z"));
        edit.CreatedBy = "someone-else";
        edit.UpdatedBy = "someone-else";

        Map<String, Object> written = update(edit);

        assertEquals(CREATED_AT, written.get("CreatedAt"));
        assertEquals("creator", written.get("CreatedBy"));
        assertEquals("editor", written.get("UpdatedBy"));
        assertNotNull(written.get("UpdatedAt"));
    }

    @Test
    void anUpdateOfARowThatDoesNotExistIsStampedAsACreate() {
        Audited edit = new Audited();
        edit.Id = 8;
        edit.CreatedAt = Timestamp.from(Instant.parse("2000-01-01T00:00:00Z"));
        edit.CreatedBy = "someone-else";

        Map<String, Object> written = update(edit);

        assertEquals("editor", written.get("CreatedBy"));
        assertFalse(((Timestamp) written.get("CreatedAt")).toInstant()
                                                          .isBefore(Instant.parse("2026-01-01T00:00:00Z")));
    }

    @Test
    void theStampsCarryNoDigitsTheColumnDoesNotKeep() {
        Audited edit = new Audited();
        edit.Id = 9;

        Map<String, Object> written = update(edit);

        assertEquals(0, ((Timestamp) written.get("CreatedAt")).getNanos() % 1000);
        assertEquals(0, ((Timestamp) written.get("UpdatedAt")).getNanos() % 1000);
    }

    private void storedRow(int id) {
        Map<String, Object> stored = new HashMap<>();
        stored.put("Id", id);
        stored.put("Name", "original");
        stored.put("CreatedAt", CREATED_AT);
        stored.put("CreatedBy", "creator");
        when(session.find(meta.entityName(), id)).thenReturn(stored);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> update(Audited edit) {
        try (OriginatingUser.Binding editor = OriginatingUser.bind("editor")) {
            store.update(edit);
        }
        ArgumentCaptor<Object> written = ArgumentCaptor.forClass(Object.class);
        verify(session).merge(eq(meta.entityName()), written.capture());
        return (Map<String, Object>) written.getValue();
    }

    @Entity
    static class Audited {
        @Id
        @GeneratedValue(strategy = GenerationType.IDENTITY)
        public Integer Id;

        public String Name;

        @CreatedAt
        public Timestamp CreatedAt;

        @CreatedBy
        public String CreatedBy;

        @UpdatedAt
        public Timestamp UpdatedAt;

        @UpdatedBy
        public String UpdatedBy;
    }
}
