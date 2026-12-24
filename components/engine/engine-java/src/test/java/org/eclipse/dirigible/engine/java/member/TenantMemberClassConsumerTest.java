/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.engine.java.member;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.eclipse.dirigible.components.base.callable.CallableResultAndException;
import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.base.tenant.TenantMemberEvent;
import org.eclipse.dirigible.components.configurations.tenant.TenantConfigurationService;
import org.eclipse.dirigible.engine.java.component.ComponentContainer;
import org.eclipse.dirigible.engine.java.spi.LoadedClass;
import org.eclipse.dirigible.sdk.security.TenantMember;
import org.eclipse.dirigible.sdk.security.TenantMemberHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

class TenantMemberClassConsumerTest {

    private static final Duration WAIT = Duration.ofSeconds(30);

    private ComponentContainer container;
    private TenantContext tenantContext;
    private TenantConfigurationService configuration;
    private TenantMemberClassConsumer consumer;
    private final List<String> tenants = new ArrayList<>();

    @BeforeEach
    @SuppressWarnings({"rawtypes", "unchecked"})
    void setUp() throws Throwable {
        container = mock(ComponentContainer.class);
        tenantContext = mock(TenantContext.class);
        when(tenantContext.execute(any(String.class), any())).thenAnswer(invocation -> {
            tenants.add(invocation.getArgument(0));
            return ((CallableResultAndException) invocation.getArgument(1)).call();
        });
        configuration = mock(TenantConfigurationService.class);
        when(configuration.resolveInjectableForCurrentTenant()).thenReturn(Map.of());
        consumer = new TenantMemberClassConsumer(container, tenantContext, configuration, new DirectExecutor(), WAIT);
    }

    @Test
    void acceptsAHandlerClassOnly() {
        assertTrue(consumer.accepts(Recording.class));
        assertFalse(consumer.accepts(TenantMemberHandler.class));
        assertFalse(consumer.accepts(String.class));
    }

    @Test
    void aSignInIsHandedToEveryHandlerInTheMembersTenantAsTheSystemUser() {
        Recording first = register("gen.events.a.EmployeeMembers", new Recording());
        Recording second = register("gen.events.b.ContactMembers", new Recording());

        consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.SIGN_IN, "acme", "ann@example.com", "Ann"));

        TenantMember expected = new TenantMember(TenantMember.Signal.SIGN_IN, "ann@example.com", "Ann");
        assertEquals(List.of(expected), first.members);
        assertEquals(List.of(expected), second.members);
        assertEquals(List.of("system"), first.users);
        assertEquals(List.of("acme", "acme"), tenants);
    }

    @Test
    void theSnapshotSignalsMapOntoTheirOwn() {
        Recording handler = register("gen.events.a.EmployeeMembers", new Recording());

        consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.SNAPSHOT, "acme", "ann@example.com", null));
        consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.REMOVED, "acme", "ann@example.com", null));

        assertEquals(List.of(TenantMember.Signal.SNAPSHOT, TenantMember.Signal.REMOVED), handler.members.stream()
                                                                                                        .map(TenantMember::signal)
                                                                                                        .toList());
    }

    @Test
    void withoutAHandlerNothingRuns() throws Throwable {
        consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.SIGN_IN, "acme", "ann@example.com", null));

        verify(tenantContext, never()).execute(any(String.class), any());
    }

    @Test
    void anUnloadedHandlerIsNoLongerCalled() {
        Recording handler = register("gen.events.a.EmployeeMembers", new Recording());
        consumer.onClassUnloaded(new LoadedClass("p", "gen.events.a.EmployeeMembers", Recording.class, getClass().getClassLoader()));

        consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.SIGN_IN, "acme", "ann@example.com", null));

        assertTrue(handler.members.isEmpty());
    }

    @Test
    void aClassThatIsNoBeanIsNotRegistered() {
        when(container.instanceOf(Recording.class)).thenReturn(Optional.empty());
        consumer.onClassLoaded(new LoadedClass("p", "gen.events.a.EmployeeMembers", Recording.class, getClass().getClassLoader()));

        assertDoesNotThrow(
                () -> consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.SIGN_IN, "acme", "ann@example.com", null)));
        assertTrue(tenants.isEmpty());
    }

    @Test
    void aFailingHandlerIsLoggedWithoutThePersonsDataAndTheOthersStillRun() {
        List<String> log = capture(() -> {
            register("gen.events.a.Broken", new Failing());
            Recording handler = register("gen.events.b.EmployeeMembers", new Recording());

            assertDoesNotThrow(
                    () -> consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.SIGN_IN, "acme", "ann@example.com", "Ann")));

            assertEquals(1, handler.members.size());
        });
        assertTrue(log.contains("Tenant member handler [gen.events.a.Broken] failed on a [SIGN_IN] in tenant [acme] with "
                + "[java.lang.IllegalStateException]"), log.toString());
        assertFalse(log.toString()
                       .contains("ann@example.com"),
                "a log line carries the person's address: " + log);
    }

    @Test
    void anErasureReachesEveryHandlerOnItsOwnThread() {
        Recording handler = register("gen.events.a.EmployeeMembers", new Recording());

        consumer.forget("acme", "ann@example.com");

        assertEquals(List.of(new TenantMember(TenantMember.Signal.FORGET, "ann@example.com", null)), handler.members);
        assertEquals(List.of("acme"), tenants);
    }

    @Test
    void aFailingErasureFailsTheErasureWithoutThePersonsData() {
        register("gen.events.a.Broken", new Failing());
        List<IllegalStateException> failures = new ArrayList<>();

        List<String> log =
                capture(() -> failures.add(assertThrows(IllegalStateException.class, () -> consumer.forget("acme", "ann@example.com"))));

        assertFalse(failures.get(0)
                            .getMessage()
                            .contains("ann@example.com"));
        assertEquals(null, failures.get(0)
                                   .getCause());
        assertFalse(log.isEmpty());
        assertFalse(log.toString()
                       .contains("ann@example.com"));
    }

    @Test
    void aSignalStillQueuedWhenThePersonIsErasedIsNeverHandedOver() {
        QueueingExecutor queue = new QueueingExecutor();
        consumer = new TenantMemberClassConsumer(container, tenantContext, configuration, queue, WAIT);
        Recording handler = register("gen.events.a.EmployeeMembers", new Recording());
        consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.SIGN_IN, "acme", "ann@example.com", "Ann O'Neil, Jr."));
        consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.SNAPSHOT, "acme", "ann@example.com", null));
        consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.SIGN_IN, "acme", "bob@example.com", "Bob"));
        consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.SIGN_IN, "other-co", "ann@example.com", "Ann"));

        consumer.forget("acme", "ann@example.com");
        queue.drain();

        assertEquals(List.of(new TenantMember(TenantMember.Signal.FORGET, "ann@example.com", null),
                new TenantMember(TenantMember.Signal.SIGN_IN, "bob@example.com", "Bob"),
                new TenantMember(TenantMember.Signal.SIGN_IN, "ann@example.com", "Ann")), handler.members);
        assertEquals(List.of("acme", "acme", "other-co"), tenants);
    }

    @Test
    void aSignInPublishedAfterTheErasureIsHandedOverAsANewMembers() {
        QueueingExecutor queue = new QueueingExecutor();
        consumer = new TenantMemberClassConsumer(container, tenantContext, configuration, queue, WAIT);
        Recording handler = register("gen.events.a.EmployeeMembers", new Recording());
        consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.SIGN_IN, "acme", "ann@example.com", "Ann"));
        consumer.forget("acme", "ann@example.com");

        consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.SIGN_IN, "acme", "ann@example.com", "Ann"));
        queue.drain();
        consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.SIGN_IN, "acme", "ann@example.com", "Ann"));
        queue.drain();

        assertEquals(List.of(TenantMember.Signal.FORGET, TenantMember.Signal.SIGN_IN, TenantMember.Signal.SIGN_IN), handler.members.stream()
                                                                                                                                   .map(TenantMember::signal)
                                                                                                                                   .toList());
    }

    @Test
    void anErasureWaitsForTheSignalBeingHandedOverAndThenBlanksWhatItMade() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            consumer = new TenantMemberClassConsumer(container, tenantContext, configuration, worker, WAIT);
            Blocking handler = register("gen.events.a.EmployeeMembers", new Blocking());
            consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.SIGN_IN, "acme", "ann@example.com", "Ann"));
            assertTrue(handler.entered.await(10, TimeUnit.SECONDS));

            CompletableFuture<Void> erasure = CompletableFuture.runAsync(() -> consumer.forget("acme", "ann@example.com"));
            assertThrows(TimeoutException.class, () -> erasure.get(500, TimeUnit.MILLISECONDS),
                    "the erasure ran while a handler was still making the person's record");
            handler.release.countDown();
            erasure.get(10, TimeUnit.SECONDS);

            assertEquals(List.of(TenantMember.Signal.SIGN_IN, TenantMember.Signal.FORGET), handler.finished);
        } finally {
            worker.shutdownNow();
        }
    }

    @Test
    void anErasureThatCannotGetItsTurnFailsWithoutThePersonsDataAndIsRepeatable() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            consumer = new TenantMemberClassConsumer(container, tenantContext, configuration, worker, Duration.ofMillis(200));
            Blocking handler = register("gen.events.a.EmployeeMembers", new Blocking());
            consumer.onTenantMember(new TenantMemberEvent(TenantMemberEvent.Kind.SIGN_IN, "acme", "bob@example.com", "Bob"));
            assertTrue(handler.entered.await(10, TimeUnit.SECONDS));

            List<IllegalStateException> failures = new ArrayList<>();
            List<String> log = capture(
                    () -> failures.add(assertThrows(IllegalStateException.class, () -> consumer.forget("acme", "ann@example.com"))));
            handler.release.countDown();
            consumer.forget("acme", "ann@example.com");

            assertFalse((failures.get(0)
                                 .getMessage()
                    + log).contains("example.com"), log.toString());
            assertEquals(List.of(TenantMember.Signal.SIGN_IN, TenantMember.Signal.FORGET), handler.finished);
        } finally {
            worker.shutdownNow();
        }
    }

    /** The formatted lines the consumer logs while the action runs, with their exceptions' messages. */
    private static List<String> capture(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(TenantMemberClassConsumer.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        List<String> lines = new ArrayList<>();
        for (ILoggingEvent event : appender.list) {
            lines.add(event.getFormattedMessage());
            if (event.getThrowableProxy() != null) {
                lines.add(event.getThrowableProxy()
                               .getMessage());
            }
        }
        return lines;
    }

    private <T extends TenantMemberHandler> T register(String fqn, T handler) {
        when(container.instanceOf(handler.getClass())).thenReturn(Optional.of(handler));
        consumer.onClassLoaded(new LoadedClass("p", fqn, handler.getClass(), getClass().getClassLoader()));
        return handler;
    }

    /** Records what it is handed, and who it ran as. */
    static class Recording implements TenantMemberHandler {

        final List<TenantMember> members = new ArrayList<>();
        final List<String> users = new ArrayList<>();

        @Override
        public void onMember(TenantMember member) {
            members.add(member);
            users.add(OriginatingUser.get()
                                     .orElse(null));
        }
    }

    /** Fails with the person's address in its message, as a duplicate-key refusal would. */
    static class Failing implements TenantMemberHandler {

        @Override
        public void onMember(TenantMember member) {
            throw new IllegalStateException("duplicate key " + member.email());
        }
    }

    /** Stays in a sign-in until released, and records each signal once it is through with it. */
    static class Blocking implements TenantMemberHandler {

        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final List<TenantMember.Signal> finished = new CopyOnWriteArrayList<>();

        @Override
        public void onMember(TenantMember member) {
            if (member.signal() == TenantMember.Signal.SIGN_IN) {
                entered.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread()
                          .interrupt();
                    throw new IllegalStateException(e);
                }
            }
            finished.add(member.signal());
        }
    }

    /** Keeps what it is handed until drained, as the worker does while it is busy. */
    static class QueueingExecutor extends DirectExecutor {

        private final List<Runnable> queued = new ArrayList<>();

        @Override
        public void execute(Runnable command) {
            queued.add(command);
        }

        void drain() {
            while (!queued.isEmpty()) {
                queued.remove(0)
                      .run();
            }
        }
    }

    /** Runs on the calling thread. */
    static class DirectExecutor extends AbstractExecutorService {

        @Override
        public void execute(Runnable command) {
            command.run();
        }

        @Override
        public void shutdown() {}

        @Override
        public List<Runnable> shutdownNow() {
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return false;
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }
    }
}
