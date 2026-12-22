/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.store.java.repository.DomainEvent;
import org.hibernate.Session;
import org.hibernate.jdbc.Work;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;


/**
 * A recording participant sees the events on the write's own connection, with their outbox ids, and
 * its failure fails the write - the way webhook deliveries ride the entity events (#8689).
 */
class EventOutboxParticipantsTest {

    private final EventOutboxStore store = mock(EventOutboxStore.class);
    private final OutboxRecordingParticipant participant = mock(OutboxRecordingParticipant.class);
    private final Connection connection = mock(Connection.class);
    private final Session session = mock(Session.class);

    private final EventOutbox outbox = new EventOutbox(store,
            new StaticListableBeanFactory(Map.of("participant", participant)).getBeanProvider(OutboxRecordingParticipant.class),
            mock(TenantContext.class));

    EventOutboxParticipantsTest() {
        doAnswer(invocation -> {
            ((Work) invocation.getArgument(0)).execute(connection);
            return null;
        }).when(session)
          .doWork(any());
    }

    @Test
    void theParticipantRecordsOnTheWritesConnectionWithTheOutboxIds() throws SQLException {
        record(List.of(new DomainEvent("hr-Leave-Leave", "{\"Id\":1}"), new DomainEvent("hr-Leave-Leave-rekeyed", "{}")));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PendingEvent>> recorded = ArgumentCaptor.forClass(List.class);
        verify(store).insert(eq(connection), recorded.capture(), any());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<OutboxEntry>> entries = ArgumentCaptor.forClass(List.class);
        verify(participant).recorded(eq(connection), entries.capture());
        assertThat(entries.getValue()).containsExactly(new OutboxEntry(recorded.getValue()
                                                                               .get(0)
                                                                               .id(),
                "hr-Leave-Leave", "{\"Id\":1}"),
                new OutboxEntry(recorded.getValue()
                                        .get(1)
                                        .id(),
                        "hr-Leave-Leave-rekeyed", "{}"));
    }

    /**
     * The events of a unit of work are recorded together (#9525), without those of the writes it took
     * back.
     */
    @Test
    void theEventsOfAUnitAreRecordedTogetherWithoutTheOnesTakenBack() throws SQLException {
        EventOutbox.Collector collector = new EventOutbox.Collector(outbox);
        collector.add(List.of(new DomainEvent("first", "1")));
        int beforeTheRefusedBlock = collector.size();
        collector.add(List.of(new DomainEvent("refused", "2")));
        collector.truncate(beforeTheRefusedBlock);
        collector.add(List.of());
        collector.add(List.of(new DomainEvent("last", "3")));
        verifyNoInteractions(store);

        collector.record(session);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PendingEvent>> recorded = ArgumentCaptor.forClass(List.class);
        verify(store).insert(eq(connection), recorded.capture(), any());
        assertThat(recorded.getValue()).extracting(PendingEvent::topic)
                                       .containsExactly("first", "last");
    }

    @Test
    void nothingToRecordTouchesNoTable() {
        new EventOutbox.Collector(outbox).record(session)
                                         .dispatch();

        verifyNoInteractions(store, participant);
    }

    @Test
    void aFailingParticipantFailsTheWrite() throws SQLException {
        doThrow(new SQLException("no room")).when(participant)
                                            .recorded(any(), any());
        Executable write = () -> record(List.of(new DomainEvent("hr-Leave-Leave", "{}")));
        assertThrows(SQLException.class, write);
    }

    @Test
    void prepareLetsTheParticipantPrepare() {
        outbox.prepare();
        verify(participant).prepare();
    }

    /** Records the events as a transaction that raised them does. */
    private EventOutbox.Batch record(List<DomainEvent> events) {
        EventOutbox.Collector collector = new EventOutbox.Collector(outbox);
        collector.add(events);
        return collector.record(session);
    }
}
