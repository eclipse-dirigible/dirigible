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
import java.util.Collection;
import java.util.List;
import org.eclipse.dirigible.components.base.util.AuthoritiesUtil;
import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

/**
 * Whether assistants may use the MCP endpoints of a tenant: off unless somebody turned it on, and
 * then optionally only for people holding one of a few roles.
 *
 * <p>
 * Every MCP request asks, so the answer is kept for a few seconds; a change made here is seen at
 * once on this instance, and on another one within that time.
 */
@Component
public class McpTenantAccessService {

    private static final Logger LOGGER = LoggerFactory.getLogger(McpTenantAccessService.class);

    /** How long an answer is kept. */
    private static final Duration KEPT = Duration.ofSeconds(10);

    /** The key under which the answer "is it on anywhere" is kept. */
    private static final String ANYWHERE = "";

    /** What a request may do with an assistant. */
    public enum Admission {
        /** The tenant has assistant access on, and the person may use it. */
        ADMITTED,
        /** The tenant has assistant access off: its MCP endpoints answer nothing. */
        OFF,
        /** The tenant has assistant access on for roles the person holds none of. */
        ROLE
    }

    /**
     * The assistant access of a tenant, as it is shown and set.
     *
     * @param enabled whether it is on
     * @param roles the roles one of which a person must hold, none for every signed-in person
     * @param changedBy who set it last, {@code null} when nobody has
     * @param changedAt when it was set last, {@code null} when nobody has
     */
    public record Policy(boolean enabled, List<String> roles, String changedBy, Instant changedAt) {

        /** The access of a tenant nobody has set: off. */
        static final Policy OFF = new Policy(false, List.of(), null, null);
    }

    private final McpTenantAccessRepository repository;

    private final List<McpAccessEndParticipant> participants;

    private final TransactionTemplate writes;

    private final Clock clock;

    private final Cache<String, Policy> policies = Caffeine.newBuilder()
                                                           .expireAfterWrite(KEPT)
                                                           .maximumSize(10_000)
                                                           .build();

    @Autowired
    McpTenantAccessService(McpTenantAccessRepository repository, List<McpAccessEndParticipant> participants,
            @Qualifier("transactionManager") PlatformTransactionManager transactionManager) {
        this(repository, participants, transactionManager, Clock.systemUTC());
    }

    McpTenantAccessService(McpTenantAccessRepository repository, List<McpAccessEndParticipant> participants,
            PlatformTransactionManager transactionManager, Clock clock) {
        this.repository = repository;
        this.participants = List.copyOf(participants);
        this.writes = new TransactionTemplate(transactionManager);
        this.writes.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    /**
     * The assistant access of a tenant.
     *
     * @param tenantId the tenant
     * @return its access, off when nobody has set it
     */
    public Policy policyOf(String tenantId) {
        return policies.get(tenantId, id -> repository.findById(id)
                                                      .map(McpTenantAccessService::policyOf)
                                                      .orElse(Policy.OFF));
    }

    /**
     * Whether a tenant has assistant access on.
     *
     * @param tenantId the tenant
     * @return {@code true} when it has
     */
    public boolean isOn(String tenantId) {
        return policyOf(tenantId).enabled();
    }

    /**
     * Whether the discovery of the MCP endpoints answers for a request that names no tenant yet.
     *
     * @param tenantId the tenant the request is confined to; {@code null} where one address serves
     *        every tenant, and the request's tenant is known only once a person has signed in
     * @return {@code true} when that tenant has assistant access on or, without one, when any tenant
     *         has
     */
    public boolean answersFor(String tenantId) {
        if (tenantId != null) {
            return isOn(tenantId);
        }
        return policies.get(ANYWHERE, key -> repository.existsByEnabledTrue() ? new Policy(true, List.of(), null, null) : Policy.OFF)
                       .enabled();
    }

    /**
     * What a signed-in caller may do with an assistant in a tenant.
     *
     * @param tenantId the tenant
     * @param authentication the caller
     * @return the admission
     */
    public Admission admission(String tenantId, Authentication authentication) {
        return admission(tenantId, AuthoritiesUtil.toRoleNames(authentication.getAuthorities()));
    }

    /**
     * What a person holding some roles may do with an assistant in a tenant.
     *
     * @param tenantId the tenant
     * @param held the roles the person holds there
     * @return the admission
     */
    public Admission admission(String tenantId, Collection<String> held) {
        Policy policy = policyOf(tenantId);
        if (!policy.enabled()) {
            return Admission.OFF;
        }
        if (policy.roles()
                  .isEmpty()
                || policy.roles()
                         .stream()
                         .anyMatch(held::contains)) {
            return Admission.ADMITTED;
        }
        return Admission.ROLE;
    }

    /**
     * Sets the assistant access of a tenant. Turning it off ends every connection of an assistant in
     * the tenant: the people allow them again once it is on again.
     *
     * @param tenantId the tenant
     * @param enabled whether it is on
     * @param roles the roles one of which a person must hold, none for every signed-in person, already
     *        checked; {@code null} keeps the roles the tenant has
     * @param by who sets it
     * @return the access as it is now
     */
    public Policy set(String tenantId, boolean enabled, Collection<String> roles, String by) {
        Instant now = clock.instant();
        McpTenantAccess saved = writes.execute(status -> {
            McpTenantAccess access = repository.findById(tenantId)
                                               .orElseGet(() -> new McpTenantAccess(tenantId));
            // a change that names no roles keeps the ones read here; the row is not locked, so of two
            // changes at once the later save wins, as it did before
            access.set(enabled, roles == null ? access.getRoles() : roles, by, now);
            return repository.save(access);
        });
        policies.invalidate(tenantId);
        policies.invalidate(ANYWHERE);
        Policy policy = policyOf(saved);
        LOGGER.info("Assistant access of tenant [{}] is now {}{}.", LogSanitizer.sanitize(tenantId), enabled ? "on" : "off",
                enabled && !policy.roles()
                                  .isEmpty() ? " for " + policy.roles()
                                                               .size()
                                          + " role(s)" : "");
        if (!enabled) {
            participants.forEach(participant -> participant.accessEnded(tenantId, by));
        }
        return policy;
    }

    /**
     * Deletes the assistant access of a tenant: it is off again.
     *
     * @param tenantId the tenant
     */
    void delete(String tenantId) {
        writes.executeWithoutResult(status -> repository.findById(tenantId)
                                                        .ifPresent(repository::delete));
        policies.invalidate(tenantId);
        policies.invalidate(ANYWHERE);
    }

    private static Policy policyOf(McpTenantAccess access) {
        return new Policy(access.isEnabled(), List.copyOf(access.getRoles()), access.getChangedBy(), access.getChangedAt());
    }
}
