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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.dirigible.components.api.messaging.TestMessaging;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.store.config.CurrentTenantIdentifierResolverImpl;
import org.eclipse.dirigible.components.data.store.config.MultiTenantConnectionProviderImpl;
import org.eclipse.dirigible.components.data.store.java.manager.JavaEntityManager;
import org.eclipse.dirigible.components.data.store.java.outbox.OutboxFixture;
import org.eclipse.dirigible.components.data.store.java.outbox.EventOutbox;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.database.DirigibleConnection;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.eclipse.dirigible.components.listeners.service.MessageProducer;
import org.eclipse.dirigible.sdk.db.Column;
import org.eclipse.dirigible.sdk.db.Entity;
import org.eclipse.dirigible.sdk.db.GeneratedValue;
import org.eclipse.dirigible.sdk.db.GenerationType;
import org.eclipse.dirigible.sdk.db.Id;
import org.eclipse.dirigible.sdk.db.Table;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * No thread waits for the broker while it holds a pooled connection (dirigible #9829): many
 * parallel writes on small pools, and a broker that does not answer. The embedded broker stores a
 * message on a connection of the engine's pool, so process steps that waited for it inside the
 * engine's transaction used that pool up and left it none to answer them with.
 */
class EventOutboxConnectionPoolTest {

    private static final String TOPIC = "outbox-pool-test";

    private static final int POOL_SIZE = 4;

    private static final int WRITERS = 40;

    private static final long WAIT_SECONDS = 10;

    /** The pool the entities and the outbox are written on. */
    private HikariDataSource pool;

    /** The pool of the transaction a process step runs in. */
    private HikariDataSource enginePool;

    private JavaEntityManager entityManager;

    private EventOutbox outbox;

    private JavaEntityStore store;

    private ExecutorService writers;

    /** Closed while the broker does not answer. */
    private final CountDownLatch brokerAnswers = new CountDownLatch(1);

    private final AtomicInteger reachedBroker = new AtomicInteger();

    private final AtomicInteger published = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        pool = pool("outbox-pool");
        enginePool = pool("outbox-engine");
        DirigibleDataSource dataSource = mock(DirigibleDataSource.class);
        when(dataSource.getConnection()).thenAnswer(invocation -> dirigibleConnection(pool.getConnection()));
        DataSourcesManager dataSourcesManager = mock(DataSourcesManager.class);
        when(dataSourcesManager.getDefaultDataSource()).thenReturn(dataSource);
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.isNotInitialized()).thenReturn(true);

        entityManager = new JavaEntityManager(dataSourcesManager, new MultiTenantConnectionProviderImpl(dataSourcesManager, dataSource),
                new CurrentTenantIdentifierResolverImpl(tenantContext));
        entityManager.register("test::" + Thing.class.getName(), Thing.class);
        outbox = OutboxFixture.outbox(dataSourcesManager, tenantContext);
        outbox.prepare();
        store = new JavaEntityStore(entityManager, outbox);

        MessageProducer producer = mock(MessageProducer.class);
        doAnswer(invocation -> {
            reachedBroker.incrementAndGet();
            if (!brokerAnswers.await(3 * WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the broker of this test never answered");
            }
            published.incrementAndGet();
            return null;
        }).when(producer)
          .sendMessageToTopic(anyString(), anyString());
        TestMessaging.use(producer);
        writers = Executors.newFixedThreadPool(WRITERS);
    }

    @AfterEach
    void tearDown() throws Exception {
        brokerAnswers.countDown();
        writers.shutdown();
        writers.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS);
        OutboxFixture.stop(outbox);
        TestMessaging.use(null);
        entityManager.destroy();
        pool.close();
        enginePool.close();
    }

    @Test
    void parallelWritesHoldNoConnectionWhileTheBrokerDoesNotAnswer() throws Exception {
        assertNoConnectionIsHeldAtTheBroker(this::save);
    }

    @Test
    void parallelUnitsOfWorkHoldNoConnectionWhileTheBrokerDoesNotAnswer() throws Exception {
        assertNoConnectionIsHeldAtTheBroker(() -> store.inUnitOfWorkRetryingDeadlock(() -> {
            save();
            return null;
        }));
    }

    /**
     * A process step writes inside the engine's transaction, whose connection it cannot give back: it
     * does not wait for the broker at all, and the events follow once the broker answers.
     */
    @Test
    void parallelWritesInsideAnotherTransactionDoNotWaitForTheBroker() throws Exception {
        TransactionTemplate engine = new TransactionTemplate(new DataSourceTransactionManager(enginePool));

        List<Future<?>> writes = start(() -> engine.executeWithoutResult(status -> save()));

        await(writes);
        assertThat(enginePool.getHikariPoolMXBean()
                             .getActiveConnections()).isZero();
        assertThat(published).hasValue(0);
        assertThat(count("DIRIGIBLE_EVENT_OUTBOX")).isEqualTo(WRITERS);
        assertEveryEventIsPublishedOnceTheBrokerAnswers();
    }

    @Test
    void aDurablePublishInsideAUnitOfWorkDoesNotWaitForTheBroker() throws Exception {
        List<Future<?>> publishes = new ArrayList<>();
        publishes.add(writers.submit(() -> store.inUnitOfWork(() -> {
            save();
            outbox.publishToTopic(TOPIC, "announced");
            return null;
        })));

        // The unit went past the announcement and committed; only its own event waits, outside of it.
        awaitUntil(() -> count("OUTBOX_POOL_THING") == 1);
        awaitUntil(() -> pool.getHikariPoolMXBean()
                             .getActiveConnections() == 0);
        assertThat(published).hasValue(0);

        brokerAnswers.countDown();
        await(publishes);
        awaitUntil(() -> count("DIRIGIBLE_EVENT_OUTBOX") == 0);
        assertThat(published).hasValue(2);
    }

    /**
     * Every writer reaches the broker, although they are ten times as many as the connections, and none
     * of them has a connection there.
     */
    private void assertNoConnectionIsHeldAtTheBroker(Runnable write) throws Exception {
        List<Future<?>> writes = start(write);

        awaitUntil(() -> reachedBroker.get() == WRITERS);
        assertThat(pool.getHikariPoolMXBean()
                       .getActiveConnections()).isZero();
        assertThat(count("OUTBOX_POOL_THING")).isEqualTo(WRITERS);

        brokerAnswers.countDown();
        await(writes);
        assertThat(published).hasValue(WRITERS);
        assertThat(count("DIRIGIBLE_EVENT_OUTBOX")).isZero();
    }

    private void assertEveryEventIsPublishedOnceTheBrokerAnswers() throws Exception {
        brokerAnswers.countDown();
        awaitUntil(() -> count("DIRIGIBLE_EVENT_OUTBOX") == 0);
        assertThat(published).hasValue(WRITERS);
    }

    private List<Future<?>> start(Runnable write) {
        List<Future<?>> writes = new ArrayList<>();
        for (int i = 0; i < WRITERS; i++) {
            writes.add(writers.submit(write));
        }
        return writes;
    }

    private static void await(List<Future<?>> writes) throws Exception {
        for (Future<?> write : writes) {
            write.get(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    private void save() {
        Thing thing = new Thing();
        thing.Name = "thing";
        store.save(thing, TOPIC);
    }

    private static void awaitUntil(Condition condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (!condition.holds()) {
            assertThat(System.nanoTime()).as("still waiting after %s s", WAIT_SECONDS)
                                         .isLessThan(deadline);
            TimeUnit.MILLISECONDS.sleep(10);
        }
    }

    private int count(String table) throws SQLException {
        try (Connection connection = pool.getConnection();
                Statement statement = connection.createStatement();
                ResultSet resultSet = statement.executeQuery("SELECT COUNT(*) FROM \"" + table + "\"")) {
            resultSet.next();
            return resultSet.getInt(1);
        }
    }

    private static HikariDataSource pool(String name) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:" + name + "-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        config.setMaximumPoolSize(POOL_SIZE);
        config.setConnectionTimeout(TimeUnit.SECONDS.toMillis(WAIT_SECONDS / 2));
        return new HikariDataSource(config);
    }

    /**
     * The pooled connection, typed as the platform's own so the SQL dialect is resolved as in
     * production.
     */
    private static DirigibleConnection dirigibleConnection(Connection connection) {
        return (DirigibleConnection) Proxy.newProxyInstance(EventOutboxConnectionPoolTest.class.getClassLoader(),
                new Class<?>[] {DirigibleConnection.class}, (proxy, method, args) -> {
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

    @FunctionalInterface
    private interface Condition {
        boolean holds() throws Exception;
    }

    @Entity
    @Table(name = "OUTBOX_POOL_THING")
    public static class Thing {

        @Id
        @GeneratedValue(strategy = GenerationType.IDENTITY)
        @Column(name = "THING_ID")
        public Integer Id;

        @Column(name = "THING_NAME")
        public String Name;
    }
}
