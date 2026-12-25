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
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.dirigible.components.base.callable.CallableResultAndException;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.base.tenant.TenantResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Whose turn it is to send a page (#9525): the tenants with something waiting, one after another.
 */
class BacklogSenderTest {

    private static final long WAIT_SECONDS = 10;

    private final TenantContext tenantContext = mock(TenantContext.class);

    /** The tenant and the scope of each thread, as the platform's own context keeps them. */
    private final ThreadLocal<String> current = new ThreadLocal<>();

    private final ThreadLocal<Set<String>> scope = new ThreadLocal<>();

    private final Set<String> running = ConcurrentHashMap.newKeySet();

    /** How many pages each tenant has left. */
    private final Map<String, Integer> pages = new ConcurrentHashMap<>();

    private final List<String> turns = Collections.synchronizedList(new ArrayList<>());

    private final CountDownLatch gate = new CountDownLatch(1);

    private BacklogSender sender;

    @BeforeEach
    void setUp() throws Exception {
        when(tenantContext.getCurrentTenant()).thenAnswer(invocation -> tenant(current.get()));
        when(tenantContext.executeScopedTo(anySet(), any())).thenAnswer(invocation -> {
            scope.set(invocation.getArgument(0));
            return invocation.<CallableResultAndException<?, Exception>>getArgument(1)
                             .call();
        });
        when(tenantContext.executeForEachTenant(any())).thenAnswer(invocation -> {
            List<TenantResult<Object>> results = new ArrayList<>();
            for (String tenant : scope.get()) {
                if (running.contains(tenant)) {
                    current.set(tenant);
                    Object result = invocation.<CallableResultAndException<?, Exception>>getArgument(0)
                                              .call();
                    results.add(result(tenant, result));
                }
            }
            return results;
        });
        sender = new BacklogSender(tenantContext, this::sendPage);
    }

    @AfterEach
    void tearDown() {
        gate.countDown();
        sender.stop();
    }

    @Test
    void aTenantWithALargeBacklogDelaysAnotherByOnePage() throws Exception {
        given("large", 5);
        given("small", 1);

        wake("large");
        wake("small");
        gate.countDown();

        awaitTurns(6);
        assertThat(turns).containsExactly("large", "small", "large", "large", "large", "large");
    }

    @Test
    void aTenantThatStopsRunningGetsNoFurtherPage() throws Exception {
        given("suspended", 3);
        given("other", 1);
        running.remove("suspended");

        wake("suspended");
        wake("other");
        gate.countDown();

        awaitTurns(1);
        assertThat(turns).containsExactly("other");
    }

    @Test
    void aFailedPageCostsTheOtherTenantsNothing() throws Exception {
        given("other", 1);
        running.add("broken");

        wake("broken");
        wake("other");
        gate.countDown();

        awaitTurns(1);
        assertThat(turns).containsExactly("other");
    }

    @Test
    void onceStoppedNothingIsSent() throws Exception {
        given("late", 1);
        gate.countDown();
        sender.stop();

        wake("late");

        TimeUnit.MILLISECONDS.sleep(100);
        assertThat(turns).isEmpty();
    }

    private boolean sendPage() {
        try {
            gate.await(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            throw new IllegalStateException(ex);
        }
        Integer left = pages.get(current.get());
        if (left == null) {
            throw new IllegalStateException("this tenant's outbox cannot be read");
        }
        turns.add(current.get());
        pages.put(current.get(), left - 1);
        return left > 1;
    }

    private void given(String tenant, int pageCount) {
        running.add(tenant);
        pages.put(tenant, pageCount);
    }

    private void wake(String tenant) {
        current.set(tenant);
        sender.wake();
    }

    private void awaitTurns(int count) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (turns.size() < count && System.nanoTime() < deadline) {
            TimeUnit.MILLISECONDS.sleep(10);
        }
        // Long enough for a turn too many to show.
        TimeUnit.MILLISECONDS.sleep(50);
    }

    private static Tenant tenant(String id) {
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(id);
        return tenant;
    }

    private static TenantResult<Object> result(String tenant, Object value) {
        return new TenantResult<>() {
            @Override
            public Tenant getTenant() {
                return tenant(tenant);
            }

            @Override
            public Object getResult() {
                return value;
            }
        };
    }
}
