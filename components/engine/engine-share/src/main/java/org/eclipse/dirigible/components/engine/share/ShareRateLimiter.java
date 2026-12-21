/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.share;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.springframework.stereotype.Component;

/**
 * Bounds how often the public share route is asked for one link, and how often one remote address
 * may ask it for links that do not answer (issue #8613).
 *
 * <p>
 * Two fixed windows, counted in memory. The per-link window counts every request for a link, over a
 * minute, BEFORE the link is looked up: it is keyed by the hash of whatever was presented, existing
 * link or not, so a refusal says nothing about whether the link exists. The miss window counts the
 * MISSES of an address - unknown, expired and revoked links - over ten minutes, AFTER the lookup:
 * an address past its miss limit has every further miss answered 429 for the rest of that window.
 *
 * <p>
 * A link that answers is never refused because of the address it is opened from. That address is
 * the proxy's for every reader behind an ingress or a TLS-terminating proxy that is not configured
 * as trusted ({@code server.forward-headers-strategy}), so a throttle that refused the address
 * outright would let a few made-up tokens shut every reader of the instance out of their documents.
 * What keeps a link from being guessed is its 256 random bits; the miss window keeps the noise of
 * guessing from being answered as anything but a refusal.
 *
 * <p>
 * The counters are per node. That is deliberate: they are a throttle, not a decision about a link -
 * whether a link answers is read from the database on every request, so a revoke needs no counter
 * to agree with it. Behind N nodes the limits are N times looser, never unbounded.
 */
@Component
public class ShareRateLimiter {

    static final Duration REQUEST_WINDOW = Duration.ofMinutes(1);

    static final Duration MISS_WINDOW = Duration.ofMinutes(10);

    /** Past this many counters the expired ones are dropped, so the map cannot grow without bound. */
    private static final int PURGE_THRESHOLD = 10_000;

    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    private final LongSupplier clock;

    private final int requestLimit;

    private final int missLimit;

    ShareRateLimiter() {
        this(System::currentTimeMillis, DirigibleConfig.DOCUMENTS_SHARE_RATE_LIMIT_PER_MINUTE.getIntValue(),
                DirigibleConfig.DOCUMENTS_SHARE_MISS_LIMIT.getIntValue());
    }

    ShareRateLimiter(LongSupplier clock, int requestLimit, int missLimit) {
        this.clock = clock;
        this.requestLimit = requestLimit;
        this.missLimit = missLimit;
    }

    /**
     * Counts a request for a link, before it is looked up, and says whether it may be looked up.
     *
     * @param tokenHash the hash of the presented token
     * @return the seconds the caller is asked to wait, {@code 0} when the link may be looked up
     */
    public long acquire(String tokenHash) {
        long now = clock.getAsLong();
        purgeWhenLarge(now);
        return count("token:" + tokenHash, REQUEST_WINDOW, requestLimit, now);
    }

    /**
     * Counts a request for a link that does not answer, and says whether the address is past its miss
     * limit.
     *
     * @param address the remote address
     * @return the seconds the caller is asked to wait, {@code 0} when the miss may be answered as one
     */
    public long miss(String address) {
        return count("miss:" + address, MISS_WINDOW, missLimit, clock.getAsLong());
    }

    /** Counts one hit in a window and answers the wait once the window is over its limit. */
    private long count(String key, Duration length, int limit, long now) {
        Window window =
                windows.compute(key, (k, current) -> current == null || current.endsAt <= now ? new Window(now + length.toMillis(), 1)
                        : new Window(current.endsAt, current.count + 1));
        return window.count > limit ? secondsUntil(window.endsAt, now) : 0;
    }

    private void purgeWhenLarge(long now) {
        if (windows.size() > PURGE_THRESHOLD) {
            windows.values()
                   .removeIf(window -> window.endsAt <= now);
        }
    }

    private static long secondsUntil(long endsAt, long now) {
        return Math.max(1, (endsAt - now + 999) / 1000);
    }

    private record Window(long endsAt, int count) {
    }
}
