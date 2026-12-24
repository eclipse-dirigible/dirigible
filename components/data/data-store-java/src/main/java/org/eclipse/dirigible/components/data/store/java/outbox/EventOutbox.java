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

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.api.messaging.MessagingFacade;
import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.store.java.repository.DomainEvent;
import org.hibernate.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import jakarta.annotation.PreDestroy;

/**
 * The transactional outbox for the events a generated repository publishes about its writes.
 *
 * <p>
 * Publishing straight to the broker after the row was committed is not safe: the two are separate
 * operations with nothing tying them together, so a broker outage both loses the event for good and
 * raises to a caller whose write actually succeeded — inviting a retry that duplicates the record.
 * Instead the event is recorded in the tenant's outbox table <em>on the writing transaction's own
 * connection</em>, so row and event commit together, and only then is it handed to the broker.
 *
 * <p>
 * That hand-off runs in-process right after the commit, so a healthy system publishes exactly as
 * promptly as before. When it fails, the entry simply stays in the table and
 * {@code EventOutboxRelayJob} retries it until the broker takes it. Delivery is therefore
 * at-least-once: an entry published just before the node died is republished by the relay, because
 * "sent" is only known once the row is gone.
 *
 * <p>
 * Where the hand-off runs is the deployment's choice (#8923,
 * {@link DirigibleConfig#EVENT_OUTBOX_DISPATCH}). On the writing thread ({@code caller}, the
 * default) the write returns only once the broker has answered for each of its events, so a broker
 * that stalls for some seconds stalls every write for those seconds - although nothing the caller
 * is told depends on the answer. On a thread of the outbox ({@code background}) the write returns
 * after its commit and the {@code BackgroundDispatcher} sends; what it does not send is the
 * relay's, as above.
 *
 * <p>
 * Each entry also records the user whose action raised it, and both deliveries - the in-process one
 * and the relay's - publish it with that user as the message's originating user, so whatever a
 * listener writes in reaction is attributed to that user (#8228) - and with that user's language,
 * which the handler resolves its messages and reads multilingual rows in (#8776).
 */
@Component
public class EventOutbox implements org.eclipse.dirigible.components.api.messaging.DurableMessagePublisher {

    private static final Logger LOGGER = LoggerFactory.getLogger(EventOutbox.class);

    /** Entries handled per relay tick and per tenant. Bounds one tick, never the total. */
    private static final int RELAY_BATCH_SIZE = 100;

    /** Attempts after which an undelivered entry is reported as an error rather than a warning. */
    private static final int ATTEMPTS_BEFORE_ESCALATION = 10;

    /**
     * A hand-off to the broker that takes this long is reported: whoever waited for it, waited that
     * long.
     */
    static final long SLOW_SEND_MILLIS = 1000;

    private static final long NANOS_PER_MILLI = 1_000_000L;

    private static final String DISPATCH_CALLER = "caller";

    private static final String DISPATCH_BACKGROUND = "background";

    private final EventOutboxStore store;

    /** What records more rows with the events, in the same transaction - e.g. webhook deliveries. */
    private final ObjectProvider<OutboxRecordingParticipant> participantProvider;

    /** The participants, resolved on first use: none of them is needed to construct the outbox. */
    private volatile List<OutboxRecordingParticipant> participants;

    /** What sends off the writing thread, or {@code null} where the writing thread sends itself. */
    private final BackgroundDispatcher backgroundDispatcher;

    EventOutbox(EventOutboxStore store, ObjectProvider<OutboxRecordingParticipant> participantProvider, TenantContext tenantContext) {
        this.store = store;
        this.participantProvider = participantProvider;
        boolean background = backgroundDispatch();
        this.backgroundDispatcher = background ? new BackgroundDispatcher(tenantContext, this::deliver) : null;
        LOGGER.info("Event outbox dispatch is [{}] ({})", background ? DISPATCH_BACKGROUND : DISPATCH_CALLER,
                DirigibleConfig.EVENT_OUTBOX_DISPATCH.getKey());
    }

    /**
     * Whether the hand-off to the broker runs off the writing thread. A value that is neither of the
     * two is refused, which stops the start: a typo must not silently leave every write waiting for the
     * broker, nor silently stop it from doing so.
     *
     * @return true for {@code background}, false for {@code caller}
     * @throws IllegalArgumentException for any other value
     */
    static boolean backgroundDispatch() {
        String configured = DirigibleConfig.EVENT_OUTBOX_DISPATCH.getStringValue();
        String mode = configured == null ? "" : configured.trim();
        if (DISPATCH_CALLER.equalsIgnoreCase(mode)) {
            return false;
        }
        if (DISPATCH_BACKGROUND.equalsIgnoreCase(mode)) {
            return true;
        }
        throw new IllegalArgumentException(DirigibleConfig.EVENT_OUTBOX_DISPATCH.getKey() + " is [" + configured + "] but must be one of "
                + DISPATCH_CALLER + " or " + DISPATCH_BACKGROUND);
    }

    /**
     * Stops the background dispatch, where there is one. What it had not sent yet is in the outbox
     * table, and the relay publishes it.
     */
    @PreDestroy
    void stop() {
        if (backgroundDispatcher != null) {
            backgroundDispatcher.stop();
        }
    }

    private List<OutboxRecordingParticipant> participants() {
        List<OutboxRecordingParticipant> resolved = participants;
        if (resolved == null) {
            resolved = participantProvider.orderedStream()
                                          .toList();
            participants = resolved;
        }
        return resolved;
    }

    private Batch recordCollected(Session session, List<PendingEvent> pending) {
        // The relay leaves the entry alone until the grace period is out: the dispatch that follows this
        // transaction's commit is the fast path and owns the first attempt.
        Instant relayTakesOverAt = nextAttemptAt();
        session.doWork(connection -> {
            store.insert(connection, pending, relayTakesOverAt);
            recordWithParticipants(connection, pending);
        });
        return new Batch(this, pending, relayTakesOverAt);
    }

    /**
     * Lets every {@link OutboxRecordingParticipant} record what it derives from the given entries, on
     * the connection - and so in the transaction - that just recorded them.
     */
    private void recordWithParticipants(Connection connection, List<PendingEvent> pending) throws SQLException {
        List<OutboxRecordingParticipant> recording = participants();
        if (recording.isEmpty()) {
            return;
        }
        List<OutboxEntry> entries = pending.stream()
                                           .map(event -> new OutboxEntry(event.id(), event.topic(), event.payload()))
                                           .toList();
        for (OutboxRecordingParticipant participant : recording) {
            participant.recorded(connection, entries);
        }
    }

    /**
     * The durable publish for an announcement DECOUPLED from the write it is about — deferred past a
     * synchronous chain's commit, or ordered after several transactions — where {@link Collector} has
     * no transaction to join. The entry is recorded in its own short transaction and handed to the
     * broker immediately; whatever the broker refuses stays for the relay, exactly as a write-attached
     * event would. The {@link OutboxRecordingParticipant}s record in that same transaction, as they do
     * for {@link Collector}: a workflow step's {@code -transitioned} announcement takes this path, and
     * its webhook deliveries must not be missing (#8689). "Immediately" is on the calling thread or on
     * the outbox's own, as for a write ({@link DirigibleConfig#EVENT_OUTBOX_DISPATCH}). If even the
     * recording fails (the outbox table unreachable), the message is handed to the broker directly —
     * the caller's work has already committed and an at-most-once attempt beats failing a caller whose
     * announcement machinery is down.
     *
     * @param topic the topic to publish on
     * @param payload the message body
     */
    @Override
    public void publishToTopic(String topic, String payload) {
        PendingEvent event = new PendingEvent(UUID.randomUUID()
                                                  .toString(),
                topic, payload, 0, originatingUser(), originatingLanguage());
        Instant relayTakesOverAt = nextAttemptAt();
        try {
            prepare();
            store.insert(event, relayTakesOverAt, connection -> recordWithParticipants(connection, List.of(event)));
        } catch (RuntimeException | SQLException ex) {
            LOGGER.error("Failed to record a durable publish on topic [{}]; attempting the direct publish instead.", topic, ex);
            MessagingFacade.sendToTopic(topic, payload);
            return;
        }
        handOff(List.of(event), relayTakesOverAt);
    }

    /**
     * Hands committed entries to the broker, in the order they were recorded: on this thread, or
     * through the background dispatch. Never raises: everything that is not delivered stays in the
     * outbox for the relay, because the write these belong to has already succeeded and must not be
     * reported as failed.
     *
     * @param events the entries one committed transaction recorded
     * @param relayTakesOverAt when the relay starts sending these entries itself
     */
    private void handOff(List<PendingEvent> events, Instant relayTakesOverAt) {
        if (backgroundDispatcher != null) {
            backgroundDispatcher.handOff(events, relayTakesOverAt);
            return;
        }
        for (PendingEvent event : events) {
            if (!deliver(event)) {
                return;
            }
        }
    }

    /**
     * Makes sure the current tenant's outbox table exists, and lets every
     * {@link OutboxRecordingParticipant} prepare. Called before the write transaction opens so that no
     * table's DDL ever runs inside it.
     *
     * @throws IllegalStateException if the table is missing and cannot be created
     */
    public void prepare() {
        try {
            store.prepare();
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to prepare the event outbox table [" + EventOutboxStore.TABLE_NAME + "]", ex);
        }
        participants().forEach(OutboxRecordingParticipant::prepare);
    }

    /**
     * Drains the current tenant's outbox of everything due for another attempt. Called by the relay job
     * inside a tenant execution scope.
     */
    void relay() {
        List<PendingEvent> due;
        try {
            if (!store.tableExists()) {
                return;
            }
            due = store.findDue(Instant.now(), RELAY_BATCH_SIZE);
        } catch (SQLException ex) {
            LOGGER.error("Failed to read the event outbox; will retry on the next tick.", ex);
            return;
        }
        Instant nextAttemptAt = nextAttemptAt();
        for (PendingEvent event : due) {
            try {
                if (!store.claim(event, nextAttemptAt)) {
                    // Another relay took it; leave it to that one.
                    continue;
                }
            } catch (SQLException ex) {
                LOGGER.error("Failed to claim outbox entry [{}]; will retry on the next tick.", event.id(), ex);
                return;
            }
            if (!deliver(event)) {
                // The broker is very likely still unavailable — stop the batch instead of failing
                // every remaining entry, and pick it up again on the next tick.
                return;
            }
        }
    }

    /**
     * Publishes one entry and, on success, drops it from the outbox.
     *
     * @param event the entry to deliver
     * @return true if the broker accepted it
     */
    private boolean deliver(PendingEvent event) {
        try {
            // Bound from the entry, not from the delivering thread: the relay runs on a job thread with
            // no user and no language, and the producer stamps whatever is bound here onto the message.
            long started = System.nanoTime();
            try (OriginatingUser.Binding binding = OriginatingUser.bind(event.user(), event.language())) {
                MessagingFacade.sendToTopic(event.topic(), event.payload());
            }
            long tookMillis = (System.nanoTime() - started) / NANOS_PER_MILLI;
            if (tookMillis >= SLOW_SEND_MILLIS) {
                // Nothing else says so: the send succeeded, and on the writing thread a write just took
                // this long for no reason its caller can see.
                LOGGER.warn("The broker took [{}] ms to accept outbox entry [{}] on topic [{}].", tookMillis, event.id(), event.topic());
            }
        } catch (RuntimeException ex) {
            String message = "Failed to publish outbox entry [{}] on topic [{}] ([{}] failed attempts so far); "
                    + "it stays in the outbox and the relay keeps trying.";
            if (event.attempts() >= ATTEMPTS_BEFORE_ESCALATION) {
                LOGGER.error(message, event.id(), event.topic(), event.attempts(), ex);
            } else {
                LOGGER.warn(message, event.id(), event.topic(), event.attempts(), ex);
            }
            recordError(event, ex);
            return false;
        }
        try {
            store.delete(event.id());
        } catch (SQLException ex) {
            // Published but not cleared: the relay will publish it once more. At-least-once is the
            // contract, so this is a duplicate, not a loss.
            LOGGER.warn("Published outbox entry [{}] but failed to clear it; it may be delivered again.", event.id(), ex);
        }
        return true;
    }

    /**
     * The user an event recorded now is attributed to: the request's user, or - for a write a handler
     * makes in reaction to an event - the user whose action raised that one, so a chain of reactions
     * keeps naming the person who started it. {@code null} when no user is known (a job, a boot-time
     * seed); the handlers then run as any other background work does.
     *
     * @return the user, or {@code null}
     */
    private static String originatingUser() {
        return UserFacade.findName()
                         .orElse(null);
    }

    /**
     * The language an event recorded now is resolved in by its handlers: the language bound to the
     * thread - for a write a handler makes in reaction to an event, the language of the user who raised
     * that one - else the request's. {@code null} when none is known (a job, a boot-time seed), and for
     * a tag longer than any real one: the header is the client's, and must never fail the write.
     *
     * @return the language, or {@code null}
     */
    private static String originatingLanguage() {
        return UserFacade.findLanguage()
                         .filter(language -> language.length() <= EventOutboxStore.LANGUAGE_MAX_LENGTH)
                         .orElse(null);
    }

    /**
     * @return when an entry attempted (or written) now becomes the relay's to take over
     */
    private static Instant nextAttemptAt() {
        return Instant.now()
                      .plus(Duration.ofSeconds(DirigibleConfig.EVENT_OUTBOX_RELAY_GRACE_SECONDS.getIntValue()));
    }

    private void recordError(PendingEvent event, RuntimeException failure) {
        try {
            store.recordError(event.id(), failure.getMessage());
        } catch (SQLException ex) {
            LOGGER.debug("Failed to record the delivery error of outbox entry [{}].", event.id(), ex);
        }
    }

    /**
     * The events the writes of one open transaction raise. They are recorded together, as the
     * transaction's last act: the rows and their events still commit in one transaction or not at all,
     * a unit of work that writes thousands of rows sends their events in batches instead of a statement
     * each (dirigible #9525), and the relay's grace period starts when the transaction ends, not when a
     * long one began - an entry was due, and sent twice, the moment a unit longer than the grace period
     * committed.
     */
    public static final class Collector {

        private final EventOutbox outbox;

        private final List<PendingEvent> pending = new ArrayList<>();

        /**
         * Creates an empty collector.
         *
         * @param outbox the outbox to record in
         */
        public Collector(EventOutbox outbox) {
            this.outbox = outbox;
        }

        /**
         * Adds the events of one write, attributed to the user and the language of this moment: a unit may
         * run writes on behalf of different ones.
         *
         * @param events the events; {@code null} or empty adds nothing
         */
        public void add(List<DomainEvent> events) {
            if (events == null || events.isEmpty()) {
                return;
            }
            String user = originatingUser();
            String language = originatingLanguage();
            for (DomainEvent event : events) {
                pending.add(new PendingEvent(UUID.randomUUID()
                                                 .toString(),
                        event.topic(), event.payload(), 0, user, language));
            }
        }

        /**
         * @return how many events were added
         */
        public int size() {
            return pending.size();
        }

        /**
         * Drops the events added after the first {@code size}: the writes they are about were taken back.
         *
         * @param size how many events to keep
         */
        public void truncate(int size) {
            pending.subList(size, pending.size())
                   .clear();
        }

        /**
         * Records the collected events on the session's connection, inside its open transaction. Failing
         * here fails that transaction: a write whose event cannot be recorded must not happen.
         *
         * @param session the Hibernate session whose transaction wrote the rows
         * @return the batch to {@link Batch#dispatch()} once the transaction has committed
         */
        public Batch record(Session session) {
            return pending.isEmpty() ? Batch.EMPTY : outbox.recordCollected(session, List.copyOf(pending));
        }
    }

    /**
     * The events one committed transaction recorded, ready to be handed to the broker.
     */
    public static final class Batch {

        private static final Batch EMPTY = new Batch(null, Collections.emptyList(), null);

        private final EventOutbox outbox;

        private final List<PendingEvent> events;

        /** When the relay starts sending these entries itself. */
        private final Instant relayTakesOverAt;

        private Batch(EventOutbox outbox, List<PendingEvent> events, Instant relayTakesOverAt) {
            this.outbox = outbox;
            this.events = events;
            this.relayTakesOverAt = relayTakesOverAt;
        }

        /**
         * Publishes the recorded events, in the order they were recorded - on this thread, or through the
         * background dispatch ({@link DirigibleConfig#EVENT_OUTBOX_DISPATCH}). Never raises: everything
         * that is not delivered stays in the outbox for the relay, because the write this batch belongs to
         * has already succeeded and must not be reported as failed.
         */
        public void dispatch() {
            if (events.isEmpty()) {
                return;
            }
            outbox.handOff(events, relayTakesOverAt);
        }
    }

}
