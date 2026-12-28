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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.api.messaging.TestMessaging;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.store.java.repository.DomainEvent;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.database.DirigibleConnection;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.eclipse.dirigible.components.jobs.handler.JobThread;
import org.eclipse.dirigible.components.listeners.service.MessageProducer;
import org.hibernate.Session;
import org.hibernate.jdbc.Work;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * What waits in the outbox table is sent in pages (#9525): the events of a scheduled job, whose run
 * does not wait for them, and what a hand-off after a write left behind. In order, once, and across
 * a restart or a second instance. Against a real (H2) outbox table.
 */
class EventOutboxBacklogTest {

    private static final String TOPIC = "outbox-backlog-test";

    private static final long WAIT_SECONDS = 30;

    /** More than two pages. */
    private static final int MANY = 2 * EventOutbox.PAGE_SIZE + 50;

    private String url;

    private EventOutboxStore store;

    private TenantContext tenantContext;

    private Session session;

    private final List<EventOutbox> outboxes = new ArrayList<>();

    /** The payloads the broker took, in order. */
    private final List<String> published = Collections.synchronizedList(new ArrayList<>());

    /** What the broker does with a payload before it takes it. */
    private volatile Consumer<String> broker = payload -> {
    };

    @BeforeEach
    void setUp() throws Exception {
        url = "jdbc:h2:mem:outbox-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000";
        DirigibleDataSource dataSource = mock(DirigibleDataSource.class);
        when(dataSource.getConnection()).thenAnswer(invocation -> h2Connection());
        DataSourcesManager dataSourcesManager = mock(DataSourcesManager.class);
        when(dataSourcesManager.getDefaultDataSource()).thenReturn(dataSource);
        tenantContext = mock(TenantContext.class);
        when(tenantContext.isNotInitialized()).thenReturn(true);
        store = new EventOutboxStore(dataSourcesManager, tenantContext);
        store.prepare();

        session = mock(Session.class);
        doAnswer(invocation -> {
            try (Connection connection = h2Connection()) {
                ((Work) invocation.getArgument(0)).execute(connection);
            }
            return null;
        }).when(session)
          .doWork(any());

        MessageProducer producer = mock(MessageProducer.class);
        doAnswer(invocation -> {
            broker.accept(invocation.getArgument(1));
            published.add(invocation.getArgument(1));
            return null;
        }).when(producer)
          .sendMessageToTopic(anyString(), anyString());
        TestMessaging.use(producer);
    }

    @AfterEach
    void tearDown() {
        outboxes.forEach(EventOutbox::stop);
        TestMessaging.use(null);
        DirigibleConfig.EVENT_OUTBOX_RELAY_GRACE_SECONDS.setStringValue(DirigibleConfig.EVENT_OUTBOX_RELAY_GRACE_SECONDS.getDefaultValue());
    }

    @Test
    void aJobDoesNotWaitForTheBrokerAlthoughTheWritesOfTheDeploymentDo() throws Exception {
        CountDownLatch answers = new CountDownLatch(1);
        broker = payload -> awaitLatch(answers);
        EventOutbox outbox = instance();

        // Returns although the broker answers nothing, in the default mode.
        recordAsJob(outbox, payloads(MANY)).dispatch();
        assertThat(published).isEmpty();
        assertThat(count()).isEqualTo(MANY);

        answers.countDown();
        await(this::isOutboxEmpty);
        assertThat(published).containsExactlyElementsOf(payloads(MANY));
    }

    @Test
    void aJobsAnnouncementFollowsTheEventsOfItsWrites() throws Exception {
        CountDownLatch answers = new CountDownLatch(1);
        broker = payload -> awaitLatch(answers);
        EventOutbox outbox = instance();

        recordAsJob(outbox, List.of("one", "two")).dispatch();
        try (JobThread.Scope job = JobThread.enter()) {
            outbox.publishToTopic(TOPIC, "announced");
        }

        answers.countDown();
        await(this::isOutboxEmpty);
        assertThat(published).containsExactly("one", "two", "announced");
    }

    @Test
    void anOrdinaryWriteDoesNotQueueBehindAJobsEvents() throws Exception {
        CountDownLatch answers = new CountDownLatch(1);
        broker = payload -> {
            if (!"saved".equals(payload)) {
                awaitLatch(answers);
            }
        };
        EventOutbox outbox = instance();
        recordAsJob(outbox, payloads(MANY)).dispatch();

        record(outbox, List.of("saved")).dispatch();

        assertThat(published).containsExactly("saved");
        answers.countDown();
        await(this::isOutboxEmpty);
    }

    @Test
    void whatAStoppedInstanceDidNotSendTheNextOneDoesAndNothingTwice() throws Exception {
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch answers = new CountDownLatch(1);
        broker = payload -> {
            // In the middle of a page, and of a batch of cleared entries.
            if (payload.equals(payloads(MANY).get(130))) {
                reached.countDown();
                awaitLatch(answers);
            }
        };
        EventOutbox stopped = instance();
        recordAsJob(stopped, payloads(MANY)).dispatch();
        awaitLatch(reached);
        Thread stopping = new Thread(stopped::stop);
        stopping.start();
        await(() -> stopping.getState() == Thread.State.TIMED_WAITING);
        answers.countDown();
        stopping.join();
        assertThat(published).hasSize(131);
        assertThat(count()).isEqualTo(MANY - 131);

        instance().relay();

        await(this::isOutboxEmpty);
        assertThat(published).containsExactlyElementsOf(payloads(MANY));
    }

    @Test
    void whatAnInstanceThatDiedHadClaimedIsDueOnceItsClaimRunsOutAndNotBefore() throws Exception {
        EventOutbox outbox = instance();
        recordAsJob(outbox, payloads(MANY));
        Instant now = Instant.now();
        Instant claimedUntil = now.plusSeconds(60);
        assertThat(store.claimDue(now, claimedUntil, EventOutbox.PAGE_SIZE)).hasSize(EventOutbox.PAGE_SIZE);

        // The entries after the claimed ones are due, but would overtake them.
        assertThat(store.claimDue(now.plusSeconds(1), claimedUntil.plusSeconds(1), EventOutbox.PAGE_SIZE)).isEmpty();

        List<PendingEvent> next = store.claimDue(claimedUntil, claimedUntil.plusSeconds(60), EventOutbox.PAGE_SIZE);
        assertThat(next).extracting(PendingEvent::payload)
                        .containsExactlyElementsOf(payloads(EventOutbox.PAGE_SIZE));
        assertThat(next).extracting(PendingEvent::attempts)
                        .containsOnly(2);
    }

    /** On a coarse clock the sender reads the very moment the entry was recorded at. */
    @Test
    void anEntryIsDueAtTheVeryMomentItIsSetToAlthoughTheColumnIsCoarserThanTheClock() throws Exception {
        Instant now = Instant.now()
                             .truncatedTo(ChronoUnit.MICROS)
                             .plusNanos(600);
        Instant claimedUntil = now.plusSeconds(60);
        store.insert(new PendingEvent("due-now", TOPIC, "{}", 0, null, null), now, connection -> {
        });

        PendingEvent recorded = onlyDue(now, claimedUntil);
        store.release(List.of(recorded), now);
        PendingEvent released = onlyDue(now, claimedUntil);
        store.retryNow(released, now);
        onlyDue(now, claimedUntil);
        onlyDue(claimedUntil, claimedUntil.plusSeconds(60));
    }

    private PendingEvent onlyDue(Instant now, Instant claimedUntil) throws SQLException {
        List<PendingEvent> due = store.claimDue(now, claimedUntil, EventOutbox.PAGE_SIZE);
        assertThat(due).hasSize(1);
        return due.get(0);
    }

    @Test
    void twoInstancesOnOneDatabaseSendEveryEventOnceAndInOrder() throws Exception {
        EventOutbox first = instance();
        EventOutbox second = instance();
        recordAsJob(first, payloads(MANY)).dispatch();

        await(() -> {
            first.relay();
            second.relay();
            return isOutboxEmpty();
        });

        assertThat(published).containsExactlyElementsOf(payloads(MANY));
    }

    @Test
    void anEventTheBrokerRefusedIsTheFirstOfTheNextAttempt() throws Exception {
        String refusedOnce = payloads(MANY).get(210);
        CountDownLatch refused = new CountDownLatch(1);
        broker = payload -> {
            if (payload.equals(refusedOnce) && refused.getCount() > 0) {
                refused.countDown();
                throw new IllegalStateException("the broker is away");
            }
        };
        EventOutbox outbox = instance();
        recordAsJob(outbox, payloads(MANY)).dispatch();
        awaitLatch(refused);

        await(() -> {
            outbox.relay();
            return isOutboxEmpty();
        });

        assertThat(published).containsExactlyElementsOf(payloads(MANY));
    }

    @Test
    void anEventTheBrokerNeverTakesDoesNotHoldUpTheOthersForGood() throws Exception {
        broker = payload -> {
            if ("poison".equals(payload)) {
                throw new IllegalStateException("too large");
            }
        };
        EventOutbox outbox = instance();
        recordAsJob(outbox, List.of("poison", "one", "two")).dispatch();

        // The two that were sent are cleared together, after the second.
        await(() -> {
            outbox.relay();
            return count() == 1;
        });

        assertThat(published).containsExactly("one", "two");
    }

    @Test
    void aHandOffLongerThanTheGracePeriodLeavesTheRestToTheRelayInsteadOfSendingItTwice() throws Exception {
        DirigibleConfig.EVENT_OUTBOX_RELAY_GRACE_SECONDS.setStringValue("1");
        List<Thread> senders = Collections.synchronizedList(new ArrayList<>());
        broker = payload -> {
            senders.add(Thread.currentThread());
            sleep(5);
        };
        EventOutbox outbox = instance();

        // Five seconds' worth, of which the writing thread has one.
        EventOutbox.Batch batch = record(outbox, payloads(1000));
        Thread relay = new Thread(() -> {
            while (!isOutboxEmpty()) {
                outbox.relay();
                sleep(50);
            }
        });
        relay.setDaemon(true);
        relay.start();
        batch.dispatch();

        relay.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
        assertThat(isOutboxEmpty()).isTrue();
        assertThat(senders).contains(Thread.currentThread());
        assertThat(senders.stream()
                          .distinct()).hasSizeGreaterThan(1);
        assertThat(published).containsExactlyElementsOf(payloads(1000));
    }

    @Test
    void anEntryTheGracePeriodRunsOutForWhileItIsSentIsNotSentTwice() throws Exception {
        CountDownLatch answers = new CountDownLatch(1);
        Thread writer = holdUpAHandOffPastItsGracePeriod(answers, () -> {
        });

        answers.countDown();
        writer.join();
        await(this::isOutboxEmpty);

        assertThat(published).containsExactly("one", "two");
    }

    @Test
    void anEntryTheHandOffCouldNotSendIsSentByTheRelayThatWaitedForIt() throws Exception {
        CountDownLatch answers = new CountDownLatch(1);
        Thread writer = holdUpAHandOffPastItsGracePeriod(answers, () -> {
            throw new IllegalStateException("refused");
        });

        answers.countDown();
        writer.join();
        await(this::isOutboxEmpty);

        assertThat(published).containsExactly("one", "two");
    }

    /**
     * Has a write hand over two events, the first of which the broker answers only on the latch, and
     * returns once the relay has claimed both.
     */
    private Thread holdUpAHandOffPastItsGracePeriod(CountDownLatch answers, Runnable answer) throws InterruptedException {
        DirigibleConfig.EVENT_OUTBOX_RELAY_GRACE_SECONDS.setStringValue("1");
        EventOutbox outbox = instance();
        EventOutbox.Batch batch = record(outbox, List.of("one", "two"));
        CountDownLatch sending = new CountDownLatch(1);
        Thread writer = new Thread(batch::dispatch);
        broker = payload -> {
            if (Thread.currentThread() == writer) {
                sending.countDown();
                awaitLatch(answers);
                answer.run();
            }
        };
        writer.start();
        awaitLatch(sending);
        await(() -> {
            outbox.relay();
            return claimed() == 2;
        });
        // Time for a relay that does not wait to send them.
        sleep(300);
        assertThat(published).isEmpty();
        return writer;
    }

    private static List<String> payloads(int count) {
        return IntStream.range(0, count)
                        .mapToObj(i -> "event-" + i)
                        .toList();
    }

    /** One instance of the platform; several share the database. */
    private EventOutbox instance() {
        EventOutbox outbox =
                new EventOutbox(store, new StaticListableBeanFactory().getBeanProvider(OutboxRecordingParticipant.class), tenantContext);
        outboxes.add(outbox);
        return outbox;
    }

    private EventOutbox.Batch recordAsJob(EventOutbox outbox, List<String> payloads) {
        try (JobThread.Scope job = JobThread.enter()) {
            return record(outbox, payloads);
        }
    }

    /** Records the events as a transaction that raised them does. */
    private EventOutbox.Batch record(EventOutbox outbox, List<String> payloads) {
        EventOutbox.Collector collector = new EventOutbox.Collector(outbox);
        collector.add(payloads.stream()
                              .map(payload -> new DomainEvent(TOPIC, payload))
                              .toList());
        return collector.record(session);
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("not reached in time");
            }
        } catch (InterruptedException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void sleep(long millis) {
        try {
            TimeUnit.MILLISECONDS.sleep(millis);
        } catch (InterruptedException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("reached in time")
                                         .isLessThan(deadline);
            sleep(10);
        }
    }

    private boolean isOutboxEmpty() {
        return count() == 0;
    }

    private int count() {
        return count("1 = 1");
    }

    private int claimed() {
        return count("EVENT_ATTEMPTS > 0");
    }

    private int count(String condition) {
        try (Connection connection = h2Connection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM \"DIRIGIBLE_EVENT_OUTBOX\" WHERE " + condition)) {
            resultSet.next();
            return resultSet.getInt(1);
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /**
     * A plain H2 connection, typed as the platform's own so the SQL dialect is resolved as in
     * production.
     */
    private DirigibleConnection h2Connection() throws SQLException {
        Connection connection = DriverManager.getConnection(url);
        return (DirigibleConnection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {DirigibleConnection.class},
                (proxy, method, args) -> {
                    if ("getDatabaseSystem".equals(method.getName())) {
                        return DatabaseSystem.H2;
                    }
                    if ("isOfType".equals(method.getName())) {
                        return args[0] == DatabaseSystem.H2;
                    }
                    try {
                        return method.invoke(connection, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}
