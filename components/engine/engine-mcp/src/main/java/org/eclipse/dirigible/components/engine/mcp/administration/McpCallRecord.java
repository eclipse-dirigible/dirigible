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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import jakarta.persistence.criteria.Predicate;

/**
 * The record of the tool calls assistants made: one row per call, never what it asked or answered,
 * kept for {@link DirigibleConfig#MCP_CALL_RECORD_RETENTION_DAYS} days.
 */
@Component
public class McpCallRecord {

    private static final Logger LOGGER = LoggerFactory.getLogger(McpCallRecord.class);

    /** How often the calls older than the record keeps are deleted. */
    private static final long PURGE_INTERVAL_MILLIS = 3_600_000;

    /** The most calls one read answers. */
    static final int MAX_PAGE = 200;

    /**
     * What was called and how it ended.
     *
     * @param groupEndpoint whether the call was sent to the endpoint of every application
     * @param application the application whose tool was called, {@code null} when the call named no
     *        tool the endpoint offers
     * @param tool the tool as the call named it
     * @param outcome how the call ended
     * @param resultBytes how many bytes of UTF-8 the operation answered
     * @param durationMillis how long the call took
     * @param proposalId the proposal the call made, or the one a person confirmed, dismissed or let
     *        expire; {@code null} for a call that reads
     */
    public record Call(boolean groupEndpoint, String application, String tool, McpCall.Outcome outcome, long resultBytes,
            long durationMillis, Long proposalId) {

        /**
         * A call that made no proposal.
         *
         * @param groupEndpoint whether the call was sent to the endpoint of every application
         * @param application the application whose tool was called
         * @param tool the tool as the call named it
         * @param outcome how the call ended
         * @param resultBytes how many bytes of UTF-8 the operation answered
         * @param durationMillis how long the call took
         */
        public Call(boolean groupEndpoint, String application, String tool, McpCall.Outcome outcome, long resultBytes,
                long durationMillis) {
            this(groupEndpoint, application, tool, outcome, resultBytes, durationMillis, null);
        }
    }

    private final McpCallRepository repository;

    private final TransactionTemplate writes;

    private final TransactionTemplate reads;

    private final Clock clock;

    @Autowired
    McpCallRecord(McpCallRepository repository, @Qualifier("transactionManager") PlatformTransactionManager transactionManager) {
        this(repository, transactionManager, Clock.systemUTC());
    }

    McpCallRecord(McpCallRepository repository, PlatformTransactionManager transactionManager, Clock clock) {
        this.repository = repository;
        this.writes = new TransactionTemplate(transactionManager);
        this.writes.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.reads = new TransactionTemplate(transactionManager);
        this.reads.setReadOnly(true);
        this.clock = clock;
    }

    /**
     * Records a call, in a transaction of its own.
     *
     * @param caller who called
     * @param call what was called and how it ended
     * @param calledAt when the call arrived
     * @throws org.springframework.dao.DataAccessException when the call could not be recorded
     */
    public void record(McpCaller caller, Call call, Instant calledAt) {
        writes.executeWithoutResult(status -> repository.save(new McpCall(caller, call, calledAt)));
    }

    /**
     * Reads the calls of a tenant, the newest first.
     *
     * @param tenantId the tenant
     * @param person only the calls of this person, matched ignoring case; all when {@code null}
     * @param application only the calls of tools of this application; all when {@code null}
     * @param before only the calls recorded before the call of this id, for the next page; from the
     *        newest when {@code null}
     * @param limit the most calls answered, at most {@value #MAX_PAGE}
     * @return the calls
     */
    public List<McpCall> find(String tenantId, String person, String application, Long before, int limit) {
        Specification<McpCall> filter = (root, query, criteria) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(criteria.equal(root.get("tenantId"), tenantId));
            if (person != null) {
                predicates.add(criteria.equal(criteria.lower(root.get("username")), person.toLowerCase(Locale.ROOT)));
            }
            if (application != null) {
                predicates.add(criteria.equal(root.get("application"), application));
            }
            if (before != null) {
                predicates.add(criteria.lessThan(root.get("id"), before));
            }
            return criteria.and(predicates.toArray(Predicate[]::new));
        };
        PageRequest page = PageRequest.of(0, Math.clamp(limit, 1, MAX_PAGE), Sort.by(Sort.Direction.DESC, "id"));
        return reads.execute(status -> repository.findAll(filter, page)
                                                 .getContent());
    }

    /**
     * Deletes the calls older than the record keeps.
     */
    @Scheduled(initialDelay = PURGE_INTERVAL_MILLIS, fixedDelay = PURGE_INTERVAL_MILLIS)
    void purge() {
        Instant before = clock.instant()
                              .minus(Duration.ofDays(Math.max(1, DirigibleConfig.MCP_CALL_RECORD_RETENTION_DAYS.getIntValue())));
        Integer deleted = writes.execute(status -> repository.deleteCalledBefore(before));
        if (deleted != null && deleted > 0) {
            LOGGER.info("Deleted [{}] recorded tool call(s) of assistants made before [{}].", deleted, before);
        }
    }

    /**
     * Deletes the calls of a tenant.
     *
     * @param tenantId the tenant
     * @return how many were deleted
     */
    int deleteOfTenant(String tenantId) {
        Integer deleted = writes.execute(status -> repository.deleteOfTenant(tenantId));
        return deleted == null ? 0 : deleted;
    }

    /**
     * Deletes the calls of one person in a tenant.
     *
     * @param tenantId the tenant
     * @param username the person's name, matched ignoring case
     * @return how many were deleted
     */
    int deleteOfPerson(String tenantId, String username) {
        Integer deleted = writes.execute(status -> repository.deleteOfPerson(tenantId, username.toLowerCase(Locale.ROOT)));
        return deleted == null ? 0 : deleted;
    }
}
