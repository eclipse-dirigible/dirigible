/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.proposal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCall;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCallRecord;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCaller;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The proposals of assistants that wait for their person: stored by a tool call, read by their
 * person alone, and removed when the person decides, when they expire, and with whatever they
 * depended on - the assistant's connection, the tenant's assistant access, the tenant, the person.
 * Nothing here changes a proposal after it is stored, and nothing here makes the change it stands
 * for.
 */
@Component
public class McpProposals {

    private static final Logger LOGGER = LoggerFactory.getLogger(McpProposals.class);

    /** How often the proposals that stopped waiting are removed. */
    private static final long EXPIRY_INTERVAL_MILLIS = 3_600_000;

    private static final int KIBIBYTE = 1024;

    /**
     * What a decision made while a proposal is locked leaves behind.
     *
     * @param <T> what the decision answers
     * @param remove whether the proposal is removed: it was confirmed or dismissed
     * @param answer the answer of the decision
     */
    public record Decision<T>(boolean remove, T answer) {

        /**
         * A decision after which the proposal keeps waiting.
         *
         * @param <T> what the decision answers
         * @param answer the answer
         * @return the decision
         */
        public static <T> Decision<T> keep(T answer) {
            return new Decision<>(false, answer);
        }

        /**
         * A decision that ends the proposal.
         *
         * @param <T> what the decision answers
         * @param answer the answer
         * @return the decision
         */
        public static <T> Decision<T> remove(T answer) {
            return new Decision<>(true, answer);
        }
    }

    private final McpProposalRepository repository;

    private final McpCallRecord record;

    private final TransactionTemplate writes;

    private final TransactionTemplate reads;

    private final Clock clock;

    @Autowired
    McpProposals(McpProposalRepository repository, McpCallRecord record,
            @Qualifier("transactionManager") PlatformTransactionManager transactionManager) {
        this(repository, record, transactionManager, Clock.systemUTC());
    }

    McpProposals(McpProposalRepository repository, McpCallRecord record, PlatformTransactionManager transactionManager, Clock clock) {
        this.repository = repository;
        this.record = record;
        this.writes = new TransactionTemplate(transactionManager);
        this.writes.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.reads = new TransactionTemplate(transactionManager);
        this.reads.setReadOnly(true);
        this.clock = clock;
    }

    /**
     * How long a proposal waits.
     *
     * @return the time, at least an hour
     */
    public static Duration lifetime() {
        return Duration.ofHours(Math.max(1, DirigibleConfig.MCP_PROPOSAL_EXPIRY_HOURS.getIntValue()));
    }

    /**
     * How many proposals one person may have waiting in one tenant.
     *
     * @return the limit, at least one
     */
    public static int maxWaiting() {
        return Math.max(1, DirigibleConfig.MCP_PROPOSALS_MAX_PENDING_PER_PERSON.getIntValue());
    }

    /**
     * The largest proposal kept, in bytes of UTF-8 of its arguments.
     *
     * @return the limit, at least a kibibyte
     */
    public static int maxBytes() {
        return Math.max(KIBIBYTE, DirigibleConfig.MCP_PROPOSAL_MAX_BYTES.getIntValue());
    }

    /**
     * Whether a person has as many proposals waiting in a tenant as one person may.
     *
     * @param tenantId the tenant
     * @param username the person, as signed in
     * @return {@code true} when one more is not stored
     */
    public boolean isFull(String tenantId, String username) {
        Long waiting = reads.execute(status -> repository.countWaiting(tenantId, username, clock.instant()));
        return waiting != null && waiting >= maxWaiting();
    }

    /**
     * Stores a proposal.
     *
     * @param caller on whose behalf it is proposed, in which tenant, through which assistant
     * @param groupEndpoint whether the tool was called at the endpoint of every application
     * @param application the application whose tool proposes it
     * @param tool the tool, by its name in its application
     * @param arguments the arguments of the call, a JSON object
     * @return the stored proposal
     */
    public McpProposal store(McpCaller caller, boolean groupEndpoint, String application, String tool, String arguments) {
        Instant now = clock.instant();
        return writes.execute(
                status -> repository.save(new McpProposal(caller, groupEndpoint, application, tool, arguments, now, now.plus(lifetime()))));
    }

    /**
     * Removes a proposal that was stored by a call whose record could not be written: what is not on
     * the record does not wait.
     *
     * @param id the proposal
     */
    public void discard(long id) {
        writes.executeWithoutResult(status -> repository.deleteOne(id));
    }

    /**
     * The proposals of one person that wait in a tenant, the newest first.
     *
     * @param tenantId the tenant
     * @param username the person, as signed in
     * @return the proposals, the expired ones left out
     */
    public List<McpProposal> waitingOf(String tenantId, String username) {
        Instant now = clock.instant();
        List<McpProposal> found = reads.execute(status -> repository.findOf(tenantId, username));
        return found == null ? List.of()
                : found.stream()
                       .filter(proposal -> !proposal.isExpired(now))
                       .toList();
    }

    /**
     * One proposal of one person in a tenant.
     *
     * @param id the proposal
     * @param tenantId the tenant
     * @param username the person, as signed in
     * @return the proposal; empty for another person's, another tenant's or none
     */
    public Optional<McpProposal> find(long id, String tenantId, String username) {
        return reads.execute(status -> repository.findOne(id, tenantId, username));
    }

    /**
     * Decides on one proposal of one person while it is locked: a second decision on the same proposal
     * waits for the first and then finds what the first left.
     *
     * @param <T> what the decision answers
     * @param id the proposal
     * @param tenantId the tenant
     * @param username the person, as signed in
     * @param decision what is decided on the proposal, empty for another person's, another tenant's or
     *        none
     * @return the answer of the decision
     */
    public <T> T decide(long id, String tenantId, String username, Function<Optional<McpProposal>, Decision<T>> decision) {
        return writes.execute(status -> {
            Optional<McpProposal> found = repository.findForUpdate(id, tenantId, username);
            Decision<T> decided = decision.apply(found);
            if (decided.remove() && found.isPresent()) {
                repository.delete(found.get());
            }
            return decided.answer();
        });
    }

    /**
     * Whether a proposal no longer waits.
     *
     * @param proposal the proposal
     * @return {@code true} from its expiry on
     */
    public boolean isExpired(McpProposal proposal) {
        return proposal.isExpired(clock.instant());
    }

    /**
     * Removes the proposals that stopped waiting and records each as expired.
     */
    @Scheduled(initialDelay = EXPIRY_INTERVAL_MILLIS, fixedDelay = EXPIRY_INTERVAL_MILLIS)
    void expire() {
        Instant now = clock.instant();
        List<McpProposal> expired = writes.execute(status -> {
            List<McpProposal> removed = new ArrayList<>();
            for (McpProposal proposal : repository.findExpired(now)) {
                // another instance may have removed it in the meantime: only one records it
                if (repository.deleteOne(proposal.getId()) == 1) {
                    removed.add(proposal);
                }
            }
            return removed;
        });
        if (expired == null || expired.isEmpty()) {
            return;
        }
        for (McpProposal proposal : expired) {
            try {
                record.record(proposal.proposer(), new McpCallRecord.Call(proposal.isGroupEndpoint(), proposal.getApplication(),
                        proposal.getTool(), McpCall.Outcome.EXPIRED, 0, 0, proposal.getId()), now);
            } catch (RuntimeException e) {
                LOGGER.error("The expiry of the proposal [{}] of an assistant could not be recorded.", proposal.getId(), e);
            }
        }
        LOGGER.info("Removed [{}] proposal(s) of assistants that were not confirmed in time.", expired.size());
    }

    /**
     * Removes the proposals of a tenant.
     *
     * @param tenantId the tenant
     * @return how many were removed
     */
    int deleteOfTenant(String tenantId) {
        Integer deleted = writes.execute(status -> repository.deleteOfTenant(tenantId));
        return deleted == null ? 0 : deleted;
    }

    /**
     * Removes the proposals of one person in a tenant.
     *
     * @param tenantId the tenant
     * @param username the person's name, matched ignoring case
     * @return how many were removed
     */
    int deleteOfPerson(String tenantId, String username) {
        Integer deleted = writes.execute(status -> repository.deleteOfPerson(tenantId, username.toLowerCase(Locale.ROOT)));
        return deleted == null ? 0 : deleted;
    }

    /**
     * Removes the proposals that came through one connection of an assistant.
     *
     * @param connectionId the connection
     * @return how many were removed
     */
    int deleteOfConnection(long connectionId) {
        Integer deleted = writes.execute(status -> repository.deleteOfConnection(connectionId));
        return deleted == null ? 0 : deleted;
    }
}
