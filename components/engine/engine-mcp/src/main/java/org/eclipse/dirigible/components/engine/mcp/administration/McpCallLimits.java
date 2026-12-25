/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.administration;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The limits on what assistants may ask of a tenant: how many tool calls a person, and everybody in
 * a tenant together, may make within a minute, and how large a result may be. A call over a limit
 * is refused with a sentence the assistant can explain to its person.
 *
 * <p>
 * The calls are counted in this instance's memory, over the last minute as it slides: an instance
 * restarted forgets them, and two instances each count their own.
 */
@Component
public class McpCallLimits {

    /** The window the rate limits count in. */
    private static final Duration WINDOW = Duration.ofMinutes(1);

    /** How often the counts of whoever stopped calling are forgotten. */
    private static final long FORGET_INTERVAL_MILLIS = 300_000;

    private static final long BYTES_PER_KB = 1024;

    private static final long MILLIS_PER_SECOND = 1000;

    /** The moments of the calls each person, and each tenant, made in the window, the oldest first. */
    private final Map<String, Deque<Long>> calls = new ConcurrentHashMap<>();

    /**
     * When the last refused call of each person, and refused confirmation of each proposal, was put on
     * the record.
     */
    private final Map<String, Long> recordedRefusals = new ConcurrentHashMap<>();

    private final Clock clock;

    @Autowired
    McpCallLimits() {
        this(Clock.systemUTC());
    }

    McpCallLimits(Clock clock) {
        this.clock = clock;
    }

    /**
     * Counts a tool call, unless a rate limit refuses it. A refused call is not counted.
     *
     * @param tenantId the tenant
     * @param username the person
     * @return the refusal, empty when the call may go on
     */
    public Optional<Refusal> admit(String tenantId, String username) {
        int perPerson = DirigibleConfig.MCP_CALLS_PER_PERSON_PER_MINUTE.getIntValue();
        int perTenant = DirigibleConfig.MCP_CALLS_PER_TENANT_PER_MINUTE.getIntValue();
        String personKey = personKey(tenantId, username);
        String tenantKey = "tenant\n" + tenantId;
        while (true) {
            long now = clock.millis();
            Deque<Long> person = calls.computeIfAbsent(personKey, key -> new ArrayDeque<>());
            Deque<Long> tenant = calls.computeIfAbsent(tenantKey, key -> new ArrayDeque<>());
            // the tenant's lock first, then the person's: the two counts of a call change together
            synchronized (tenant) {
                synchronized (person) {
                    if (calls.get(personKey) != person || calls.get(tenantKey) != tenant) {
                        // forgotten as idle in between: count in the deques that are kept now
                        continue;
                    }
                    long personWait = waitOf(person, perPerson, now);
                    if (personWait > 0) {
                        return Optional.of(Refusal.conflict("application-core:refusals.mcp.personRateLimited",
                                "Too many tool calls: at most {limit} a minute are allowed for one person. Try again in {seconds} s.",
                                "limit", perPerson, "seconds", seconds(personWait)));
                    }
                    long tenantWait = waitOf(tenant, perTenant, now);
                    if (tenantWait > 0) {
                        return Optional.of(Refusal.conflict("application-core:refusals.mcp.tenantRateLimited",
                                "Too many tool calls in this tenant: at most {limit} a minute are allowed for everybody together. Try again in {seconds} s.",
                                "limit", perTenant, "seconds", seconds(tenantWait)));
                    }
                    if (perPerson > 0) {
                        person.addLast(now);
                    }
                    if (perTenant > 0) {
                        tenant.addLast(now);
                    }
                    return Optional.empty();
                }
            }
        }
    }

    /**
     * Whether a call a rate limit refused goes on the record. Refused calls are not counted, so nothing
     * else bounds how many of them a person sends: the record takes one of a person within the window.
     *
     * @param tenantId the tenant
     * @param username the person
     * @return {@code true} for the first refused call of the person within the window
     */
    public boolean recordsRefusal(String tenantId, String username) {
        return firstInWindow(personKey(tenantId, username));
    }

    /**
     * Whether a refused confirmation of a proposal goes on the record. A proposal its person may not
     * confirm keeps waiting, and nothing else bounds how often they try: the record takes one refused
     * confirmation of a proposal within the window.
     *
     * @param proposalId the proposal
     * @return {@code true} for the first refused confirmation of the proposal within the window
     */
    public boolean recordsRefusedConfirmation(long proposalId) {
        return firstInWindow("proposal\n" + proposalId);
    }

    private boolean firstInWindow(String key) {
        long now = clock.millis();
        boolean[] first = new boolean[1];
        recordedRefusals.compute(key, (kept, recorded) -> {
            first[0] = recorded == null || recorded <= now - WINDOW.toMillis();
            return first[0] ? Long.valueOf(now) : recorded;
        });
        return first[0];
    }

    /**
     * Refuses a result larger than a result may be.
     *
     * @param bytes the size of the result, in bytes of UTF-8
     * @return the refusal, empty when the result may be handed over
     */
    public Optional<Refusal> refusalOfResult(long bytes) {
        long limit = DirigibleConfig.MCP_MAX_RESULT_BYTES.getIntValue();
        if (limit <= 0 || bytes <= limit) {
            return Optional.empty();
        }
        return Optional.of(Refusal.conflict("application-core:refusals.mcp.resultTooLarge",
                "The result of this tool is {size} KB, more than the {limit} KB a result may carry. Ask for less, for example a smaller page or a narrower filter.",
                "size", kilobytes(bytes), "limit", Math.max(1, limit / BYTES_PER_KB)));
    }

    /**
     * Forgets the counts of whoever has made no call within the window, so a person who stopped calling
     * holds no memory.
     */
    @Scheduled(initialDelay = FORGET_INTERVAL_MILLIS, fixedDelay = FORGET_INTERVAL_MILLIS)
    void forgetIdle() {
        long now = clock.millis();
        calls.entrySet()
             .removeIf(entry -> {
                 synchronized (entry.getValue()) {
                     trim(entry.getValue(), now);
                     return entry.getValue()
                                 .isEmpty();
                 }
             });
        recordedRefusals.values()
                        .removeIf(recorded -> recorded <= now - WINDOW.toMillis());
    }

    /**
     * How long, in milliseconds, a call has to wait for the window to have room under a limit.
     *
     * @return 0 when it has room now
     */
    private static long waitOf(Deque<Long> moments, int limit, long now) {
        if (limit <= 0) {
            moments.clear();
            return 0;
        }
        trim(moments, now);
        if (moments.size() < limit) {
            return 0;
        }
        return moments.peekFirst() + WINDOW.toMillis() - now;
    }

    private static String personKey(String tenantId, String username) {
        return "person\n" + tenantId + "\n" + username;
    }

    private static void trim(Deque<Long> moments, long now) {
        long since = now - WINDOW.toMillis();
        while (!moments.isEmpty() && moments.peekFirst() <= since) {
            moments.removeFirst();
        }
    }

    private static long seconds(long millis) {
        return Math.max(1, (millis + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND);
    }

    private static long kilobytes(long bytes) {
        return (bytes + BYTES_PER_KB - 1) / BYTES_PER_KB;
    }
}
