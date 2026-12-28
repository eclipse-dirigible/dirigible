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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.api.messaging.MessagingFacade;
import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.store.java.repository.DomainEvent;
import org.eclipse.dirigible.components.data.store.java.store.JavaEntityStore;
import org.eclipse.dirigible.components.jobs.handler.JobThread;
import org.hibernate.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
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
 * <b>No thread waits for the broker while it holds a pooled connection</b> (#9829). The embedded
 * broker stores every message on a connection of the SystemDB pool, so the threads that held that
 * pool's connections until the broker answered waited for a broker that was waiting for them. A
 * write's own connection is back in its pool once it has committed; a thread that is inside a
 * transaction of somebody else - a process step runs in the engine's - hands its events to the
 * {@code BackgroundDispatcher} in either mode.
 *
 * <p>
 * The events of a scheduled job never wait for that (#9525): a job writes a whole month's documents
 * and its events are tens of thousands, so it is done once its rows are saved, whatever the
 * deployment chose for the other writes. Its entries are due the moment they commit and the
 * {@code BacklogSender} sends them from the table in pages - the same way it sends what a hand-off
 * after a write left behind. Pages are claimed, so several instances on one database share the work
 * without sending an entry twice, and cleared {@value #CLEAR_BATCH_SIZE} entries at a time: an
 * instance that dies sends at most that many again after its restart.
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

    /**
     * Entries of one tenant claimed and sent before the next tenant has its turn. Also what is read
     * into memory at once.
     */
    static final int PAGE_SIZE = 500;

    /**
     * How long a claimed page is this instance's. What it has not sent by then is due again, for any
     * instance; so is the whole page when the instance dies.
     */
    private static final Duration CLAIM = Duration.ofSeconds(60);

    /**
     * Sent entries cleared from the table in one transaction, and so the most that an instance which
     * dies in between sends again.
     */
    static final int CLEAR_BATCH_SIZE = 100;

    /**
     * Attempts after which an undelivered entry is reported as an error rather than a warning, and no
     * longer holds up the entries after it.
     */
    static final int ATTEMPTS_BEFORE_ESCALATION = 10;

    /**
     * A hand-off to the broker that takes this long is reported: whoever waited for it, waited that
     * long.
     */
    static final long SLOW_SEND_MILLIS = 1000;

    /** How often a relay that waits for a hand-off looks whether the outbox was stopped. */
    private static final long HAND_OFF_POLL_MILLIS = 100;

    private static final long NANOS_PER_MILLI = 1_000_000L;

    private static final String DISPATCH_CALLER = "caller";

    private static final String DISPATCH_BACKGROUND = "background";

    private final EventOutboxStore store;

    /** What records more rows with the events, in the same transaction - e.g. webhook deliveries. */
    private final ObjectProvider<OutboxRecordingParticipant> participantProvider;

    /** The participants, resolved on first use: none of them is needed to construct the outbox. */
    private volatile List<OutboxRecordingParticipant> participants;

    /** Whether every write is sent off the writing thread, not only one that holds a connection. */
    private final boolean alwaysInBackground;

    /**
     * The entries a hand-off is sending at this moment, by id, with whether they were sent. The grace
     * period can run out during a send, and the entry is then due for the relay while the broker is
     * still taking it (#9788).
     */
    private final Map<String, CompletableFuture<Boolean>> handingOff = new ConcurrentHashMap<>();

    /** What sends off the writing thread. */
    private final BackgroundDispatcher backgroundDispatcher;

    /** What sends the entries waiting in the table, in either mode. */
    private final BacklogSender backlogSender;

    EventOutbox(EventOutboxStore store, ObjectProvider<OutboxRecordingParticipant> participantProvider, TenantContext tenantContext) {
        this.store = store;
        this.participantProvider = participantProvider;
        this.alwaysInBackground = backgroundDispatch();
        this.backgroundDispatcher = new BackgroundDispatcher(tenantContext, this::deliver);
        this.backlogSender = new BacklogSender(tenantContext, this::sendPage);
        LOGGER.info("Event outbox dispatch is [{}] ({})", alwaysInBackground ? DISPATCH_BACKGROUND : DISPATCH_CALLER,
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
     * Stops sending. What was not sent yet is in the outbox table, and the next start, or another
     * instance, publishes it.
     */
    @PreDestroy
    void stop() {
        backgroundDispatcher.stop();
        backlogSender.stop();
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
        // A job's entries have no such dispatch and are due at once.
        boolean fromJob = JobThread.isRunningJob();
        Instant relayTakesOverAt = fromJob ? Instant.now() : nextAttemptAt();
        session.doWork(connection -> {
            store.insert(connection, pending, relayTakesOverAt);
            recordWithParticipants(connection, pending);
        });
        return new Batch(fromJob ? backlogSender::wake : () -> handOff(pending, relayTakesOverAt));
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
     * the outbox's own, as for a write ({@link DirigibleConfig#EVENT_OUTBOX_DISPATCH}), and a job's
     * announcement follows the events of the job's writes. If even the recording fails (the outbox
     * table unreachable), the message is handed to the broker directly — the caller's work has already
     * committed and an at-most-once attempt beats failing a caller whose announcement machinery is
     * down.
     *
     * @param topic the topic to publish on
     * @param payload the message body
     */
    @Override
    public void publishToTopic(String topic, String payload) {
        PendingEvent event = new PendingEvent(UUID.randomUUID()
                                                  .toString(),
                topic, payload, 0, originatingUser(), originatingLanguage());
        boolean fromJob = JobThread.isRunningJob();
        Instant relayTakesOverAt = fromJob ? Instant.now() : nextAttemptAt();
        try {
            prepare();
            store.insert(event, relayTakesOverAt, connection -> recordWithParticipants(connection, List.of(event)));
        } catch (RuntimeException | SQLException ex) {
            LOGGER.error("Failed to record a durable publish on topic [{}]; attempting the direct publish instead.", topic, ex);
            MessagingFacade.sendToTopic(topic, payload);
            return;
        }
        if (fromJob) {
            backlogSender.wake();
        } else {
            handOff(List.of(event), relayTakesOverAt);
        }
    }

    /**
     * Hands committed entries to the broker, in the order they were recorded: on this thread, or
     * through the background dispatch - always the latter when this thread holds a pooled connection,
     * see {@link #holdsConnection()}. Never raises: everything that is not delivered stays in the
     * outbox for the relay, because the write these belong to has already succeeded and must not be
     * reported as failed.
     *
     * @param events the entries one committed transaction recorded
     * @param relayTakesOverAt when the relay starts sending these entries itself
     */
    private void handOff(List<PendingEvent> events, Instant relayTakesOverAt) {
        if (alwaysInBackground || holdsConnection()) {
            backgroundDispatcher.handOff(events, relayTakesOverAt);
            return;
        }
        int sent = 0;
        for (PendingEvent event : events) {
            if (sent > 0 && hasPassed(relayTakesOverAt)) {
                // From here on these are due for the relay: sending them here too would double them.
                LOGGER.warn("Handed [{}] of [{}] events to the broker before the grace period ran out; the relay sends the others.", sent,
                        events.size());
                backlogSender.wake();
                return;
            }
            // The first one is sent however long the commit took.
            if (!deliver(event, sent == 0 ? Instant.MAX : relayTakesOverAt)) {
                return;
            }
            sent++;
        }
    }

    /**
     * Whether the calling thread holds a pooled connection that outlives this hand-off: that of a
     * Spring-managed transaction it is inside of (a process step runs in the engine's, and the
     * connection is given back only after the transaction's after-commit callbacks), or that of an open
     * unit of work a durable publish is made in. Such a thread must not wait for the broker (#9829):
     * the embedded broker stores a message on a connection of the engine's own pool, so ten process
     * steps waiting for it held all ten connections it needed to answer them.
     */
    private static boolean holdsConnection() {
        return TransactionSynchronizationManager.isActualTransactionActive() || JavaEntityStore.isUnitOpenOnThread();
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
     * Has everything in the current tenant's outbox that is due sent, on the outbox's own thread.
     * Called by the relay job inside a tenant execution scope.
     */
    void relay() {
        backlogSender.wake();
    }

    /**
     * Sends the oldest entries of the current tenant that are due, in the order they were recorded.
     *
     * @return true when there may be more to send now
     */
    boolean sendPage() {
        Instant now = Instant.now();
        Instant claimedUntil = now.plus(CLAIM);
        // Read after "now" and before the claim: a hand-off registers its entry before it looks at the
        // clock, so an entry that is due now and still being sent is in here.
        Map<String, CompletableFuture<Boolean>> beingSent = Map.copyOf(handingOff);
        List<PendingEvent> page;
        try {
            if (!store.tableExists()) {
                return false;
            }
            page = store.claimDue(now, claimedUntil, PAGE_SIZE);
        } catch (SQLException ex) {
            LOGGER.error("Failed to read the event outbox; will retry on the next tick.", ex);
            return false;
        }
        int sent = 0;
        int cleared = 0;
        PendingEvent refused = null;
        for (PendingEvent event : page) {
            if (sent > 0 && (backlogSender.isStopped() || hasPassed(claimedUntil))) {
                break;
            }
            CompletableFuture<Boolean> handOff = beingSent.get(event.id());
            if (handOff != null) {
                // What was sent must not stay in the table for as long as this waits.
                clear(page.subList(cleared, sent));
                cleared = sent;
                if (!awaitHandOff(handOff, claimedUntil)) {
                    break;
                }
            }
            boolean sentByHandOff = handOff != null && handOff.join();
            if (!sentByHandOff && !send(event)) {
                refused = event;
                break;
            }
            sent++;
            if (sent - cleared == CLEAR_BATCH_SIZE) {
                clear(page.subList(cleared, sent));
                cleared = sent;
            }
        }
        clear(page.subList(cleared, sent));
        release(refused, page.subList(refused == null ? sent : sent + 1, page.size()));
        // After a refusal the broker is very likely still unavailable: the next tick tries again.
        return refused == null && (sent < page.size() || page.size() == PAGE_SIZE);
    }

    /**
     * Waits for the hand-off that is sending an entry this page has claimed: sending it here as well
     * would double it, and going on would let the later entries overtake it.
     *
     * @return false when the hand-off did not end before the claim runs out, or the outbox was stopped
     */
    private boolean awaitHandOff(CompletableFuture<Boolean> handOff, Instant claimedUntil) {
        while (!backlogSender.isStopped() && !hasPassed(claimedUntil)) {
            try {
                handOff.get(HAND_OFF_POLL_MILLIS, TimeUnit.MILLISECONDS);
                return true;
            } catch (TimeoutException ex) {
                LOGGER.trace("A hand-off is still waiting for the broker.", ex);
            } catch (ExecutionException ex) {
                throw new IllegalStateException("A hand-off never ends with an exception", ex);
            } catch (InterruptedException ex) {
                LOGGER.debug("Interrupted while waiting for a hand-off; its entry stays in the outbox.", ex);
                Thread.currentThread()
                      .interrupt();
                return false;
            }
        }
        return false;
    }

    /**
     * Gives back what a page did not send, so that the next tick starts where this one ended. That
     * includes the entry the broker refused, or the ones after it would overtake it - until it was
     * refused so often that the reason is more likely the entry than the broker: then it waits for its
     * claim to run out and the others go on.
     */
    private void release(PendingEvent refused, List<PendingEvent> untried) {
        try {
            if (refused != null && refused.attempts() < ATTEMPTS_BEFORE_ESCALATION) {
                store.retryNow(refused, Instant.now());
            }
            store.release(untried, Instant.now());
        } catch (SQLException ex) {
            LOGGER.warn("Failed to give back [{}] outbox entries; they are sent once their claim runs out.", untried.size(), ex);
        }
    }

    /**
     * Publishes one entry right after its commit and, on success, drops it from the outbox. The relay
     * of this instance leaves the entry alone meanwhile, even when the grace period runs out.
     *
     * @param event the entry to deliver
     * @param relayTakesOverAt from when on the entry is the relay's and is not sent here
     * @return true if the broker accepted it
     */
    private boolean deliver(PendingEvent event, Instant relayTakesOverAt) {
        CompletableFuture<Boolean> handOff = new CompletableFuture<>();
        boolean sent = false;
        // Registered before the clock is read, see sendPage().
        handingOff.put(event.id(), handOff);
        try {
            if (hasPassed(relayTakesOverAt)) {
                backlogSender.wake();
                return false;
            }
            sent = send(event);
            if (sent) {
                clear(List.of(event));
            }
            return sent;
        } finally {
            handingOff.remove(event.id());
            handOff.complete(sent);
        }
    }

    /**
     * Publishes one entry. A refusal is logged and recorded with the entry, which stays in the outbox.
     *
     * @param event the entry to publish
     * @return true if the broker accepted it
     */
    private boolean send(PendingEvent event) {
        try {
            // Bound from the entry, not from the delivering thread: the outbox's threads have no user and
            // no language, and the producer stamps whatever is bound here onto the message.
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
            return true;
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
    }

    private void clear(List<PendingEvent> sent) {
        if (sent.isEmpty()) {
            return;
        }
        try {
            store.delete(sent);
        } catch (SQLException ex) {
            // Published but not cleared: the relay will publish them once more. At-least-once is the
            // contract, so this is a duplicate, not a loss.
            LOGGER.warn("Published [{}] outbox entries but failed to clear them; they may be delivered again.", sent.size(), ex);
        }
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
     * @return when an entry written now becomes the relay's to take over
     */
    private static Instant nextAttemptAt() {
        return Instant.now()
                      .plus(Duration.ofSeconds(DirigibleConfig.EVENT_OUTBOX_RELAY_GRACE_SECONDS.getIntValue()));
    }

    private static boolean hasPassed(Instant moment) {
        return !Instant.now()
                       .isBefore(moment);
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

        private static final Batch EMPTY = new Batch(() -> {
        });

        private final Runnable handOff;

        private Batch(Runnable handOff) {
            this.handOff = handOff;
        }

        /**
         * Publishes the recorded events, in the order they were recorded - on this thread, or through the
         * background dispatch ({@link DirigibleConfig#EVENT_OUTBOX_DISPATCH}), and for a scheduled job
         * always in the background, from the table. Never raises: everything that is not delivered stays in
         * the outbox for the relay, because the write this batch belongs to has already succeeded and must
         * not be reported as failed.
         */
        public void dispatch() {
            handOff.run();
        }
    }

}
