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

import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.base.tenant.TenantResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sends what waits in the outbox tables, page by page, on a thread of its own: the events of
 * scheduled jobs, and whatever a hand-off right after a write did not deliver (#9525).
 *
 * <p>
 * It keeps no event in memory but the page being sent - only the ids of the tenants that have
 * something waiting. They take turns, one page each, so a tenant with a hundred thousand events
 * delays the others by a page at a time and not by its whole backlog. One thread, on purpose: it
 * keeps a tenant's events in order, and it costs no throughput, because the producer sends through
 * one shared session.
 *
 * <p>
 * A page is sent only for a tenant that is running. One that is suspended or being removed drops
 * out at its next turn; its entries stay in its table.
 */
final class BacklogSender {

    private static final Logger LOGGER = LoggerFactory.getLogger(BacklogSender.class);

    /** How long a stop waits for the message being sent and the bookkeeping after it. */
    private static final Duration STOP_TIMEOUT = Duration.ofSeconds(5);

    /** Stands for the work of a thread that has no tenant. */
    private static final String NO_TENANT = "";

    private final TenantContext tenantContext;

    /** Sends one page of the current tenant's entries; true when there may be more. */
    private final BooleanSupplier page;

    /** The tenants waiting for a turn, in the order they get it. Guarded by {@code this}. */
    private final Set<String> waiting = new LinkedHashSet<>();

    /** Guarded by {@code this}. */
    private Thread thread;

    private volatile boolean stopped;

    BacklogSender(TenantContext tenantContext, BooleanSupplier page) {
        this.tenantContext = tenantContext;
        this.page = page;
    }

    /** Gives the current tenant a turn, as soon as those already waiting have had theirs. */
    void wake() {
        wake(tenantContext.isNotInitialized() ? NO_TENANT
                : tenantContext.getCurrentTenant()
                               .getId());
    }

    private synchronized void wake(String tenantId) {
        if (stopped) {
            return;
        }
        waiting.add(tenantId);
        if (thread == null || !thread.isAlive()) {
            thread = new Thread(this::run, "event-outbox-backlog");
            thread.setDaemon(true);
            thread.start();
        } else {
            notifyAll();
        }
    }

    boolean isStopped() {
        return stopped;
    }

    /**
     * Stops after the message being sent. The thread is not interrupted: it may be in the middle of a
     * database call, and it still has to clear what it sent, or the next start sends that again.
     */
    void stop() {
        Thread running;
        synchronized (this) {
            stopped = true;
            running = thread;
            notifyAll();
        }
        if (running == null) {
            return;
        }
        try {
            if (!running.join(STOP_TIMEOUT)) {
                LOGGER.warn("The event outbox is still waiting for the broker after [{}]; the last events sent may be sent again.",
                        STOP_TIMEOUT);
            }
        } catch (InterruptedException ex) {
            LOGGER.debug("Interrupted while waiting for the event outbox to stop.", ex);
            Thread.currentThread()
                  .interrupt();
        }
    }

    private void run() {
        String tenantId = next();
        while (tenantId != null) {
            try {
                if (sendPage(tenantId)) {
                    wake(tenantId);
                }
            } catch (RuntimeException ex) {
                LOGGER.error("Sending the waiting events of tenant [{}] failed; they stay in the outbox and are tried again.", tenantId,
                        ex);
            }
            tenantId = next();
        }
    }

    /** Waits for a tenant to serve; {@code null} once stopped. */
    private synchronized String next() {
        try {
            while (waiting.isEmpty() && !stopped) {
                wait();
            }
        } catch (InterruptedException ex) {
            LOGGER.debug("Interrupted while waiting for events; the next one starts another thread.", ex);
            return null;
        }
        if (stopped) {
            return null;
        }
        Iterator<String> tenants = waiting.iterator();
        String next = tenants.next();
        tenants.remove();
        return next;
    }

    private boolean sendPage(String tenantId) {
        if (NO_TENANT.equals(tenantId)) {
            return page.getAsBoolean();
        }
        // The fan-out over the running tenants, restricted to this one: it visits none when the tenant
        // was suspended or is being removed.
        List<TenantResult<Boolean>> turns =
                tenantContext.executeScopedTo(Set.of(tenantId), () -> tenantContext.executeForEachTenant(page::getAsBoolean));
        return turns.stream()
                    .anyMatch(turn -> Boolean.TRUE.equals(turn.getResult()));
    }
}
