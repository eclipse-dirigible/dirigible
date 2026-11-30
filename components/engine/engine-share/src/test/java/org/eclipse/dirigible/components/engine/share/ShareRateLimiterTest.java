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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

/** The throttle of the public share route (dirigible #8613). */
class ShareRateLimiterTest {

    private final AtomicLong now = new AtomicLong(1_000_000L);

    private final ShareRateLimiter limiter = new ShareRateLimiter(now::get, 3, 2);

    @Test
    void aLinkIsThrottledWhoeverAsksForIt() {
        for (int i = 0; i < 3; i++) {
            assertEquals(0, limiter.acquire("one-link"));
        }
        long wait = limiter.acquire("one-link");
        assertTrue(wait > 0 && wait <= 60, "the wait is what is left of the minute, was " + wait);
        // Another link is not affected by it.
        assertEquals(0, limiter.acquire("another-link"));
    }

    @Test
    void theWindowEndsAndTheLinkIsAnsweredAgain() {
        for (int i = 0; i < 4; i++) {
            limiter.acquire("one-link");
        }
        now.addAndGet(ShareRateLimiter.REQUEST_WINDOW.toMillis());
        assertEquals(0, limiter.acquire("one-link"));
    }

    @Test
    void anAddressThatKeepsMissingHasEveryFurtherMissRefusedForTheRestOfTheMissWindow() {
        assertEquals(0, limiter.miss("10.0.0.7"));
        assertEquals(0, limiter.miss("10.0.0.7"));
        // Two misses is the limit: the third is refused, and a minute does not lift it.
        assertTrue(limiter.miss("10.0.0.7") > 0);
        now.addAndGet(ShareRateLimiter.REQUEST_WINDOW.toMillis());
        assertTrue(limiter.miss("10.0.0.7") > 60);
        // Another address is not affected by it.
        assertEquals(0, limiter.miss("10.0.0.8"));
        now.addAndGet(ShareRateLimiter.MISS_WINDOW.toMillis());
        assertEquals(0, limiter.miss("10.0.0.7"));
    }

    /**
     * Readers behind one proxy share its address, so an address past its miss limit must not take the
     * links that answer away from them: a lookup is never refused for the address it comes from.
     */
    @Test
    void anAddressPastItsMissLimitStillHasItsLinksLookedUp() {
        for (int i = 0; i < 5; i++) {
            limiter.miss("10.0.0.7");
        }
        assertEquals(0, limiter.acquire("valid-link"));
    }
}
