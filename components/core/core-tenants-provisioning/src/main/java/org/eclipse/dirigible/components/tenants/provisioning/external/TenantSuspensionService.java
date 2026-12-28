/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.provisioning.external;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.tenant.TenantResumeGuard;
import org.eclipse.dirigible.components.base.tenant.TenantSuspensionParticipant;
import org.eclipse.dirigible.components.base.tenant.TenantSuspensionSupersededException;
import org.eclipse.dirigible.components.tenants.domain.TenantIds;
import org.eclipse.dirigible.components.tenants.domain.Tenant;
import org.eclipse.dirigible.components.tenants.domain.TenantStatus;
import org.eclipse.dirigible.components.tenants.service.TenantService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.ClassUtils;
import org.springframework.web.server.ResponseStatusException;

/**
 * Suspends and resumes a tenant on behalf of an external provisioner, without touching its data.
 *
 * <p>
 * <b>Suspend: the status first, then the runtime stops.</b> The tenant is saved
 * {@link TenantStatus#SUSPENDED} before anything is stopped - saving evicts the tenant resolution
 * caches, so its people and integration clients are refused from their next request on, and
 * {@code executeForEachTenant} skips it from that moment, across a restart too. Then every
 * {@link TenantSuspensionParticipant} stops its work of the tenant, lower order first.
 *
 * <p>
 * <b>Resume: the participants first, then the status.</b> Every participant restarts its work, in
 * reverse order unless it asks for another one, while the tenant is still suspended, then the
 * tenant is saved {@link TenantStatus#PROVISIONED} and every participant is told it is running
 * again, which is how the work that reaches tenants through the provisioned fan-out only is picked
 * up at once.
 *
 * <p>
 * A participant that throws stops the run with a 500 naming it. The tenant is left as it was:
 * {@code SUSPENDED} in both directions - the safe side, still refused - and the repeated request
 * finishes the run, since both halves are idempotent. That is also why suspending a suspended
 * tenant and resuming a provisioned one are not refused: they run their half again.
 *
 * <p>
 * <b>One change of a tenant's status at a time.</b> A further one is refused with a 409 while one
 * runs - except a resume, which supersedes a suspend: that one gives up, whatever it waits for, and
 * the resume starts once it has ended, so that nothing is stopped after the tenant was resumed.
 *
 * <p>
 * The runtime half acts on this instance only, so an application is expected to run as a single
 * instance - as for deprovisioning.
 */
@Service
@Conditional(TenantProvisioningApiEnabledCondition.class)
class TenantSuspensionService {

    /** The Constant LOGGER. */
    private static final Logger LOGGER = LoggerFactory.getLogger(TenantSuspensionService.class);

    /** The statuses a caller may ask for. */
    private static final Set<TenantStatus> REQUESTABLE = Set.of(TenantStatus.SUSPENDED, TenantStatus.PROVISIONED);

    /** The tenant service. */
    private final TenantService tenantService;

    /** Renders the tenant the way every route of this API answers it. */
    private final TenantRegistrationService registrationService;

    /** Every participant, in the order they suspend. */
    private final List<TenantSuspensionParticipant> participants;

    /** Every participant, in the order they resume. */
    private final List<TenantSuspensionParticipant> resumingParticipants;

    /** Keeps the default tenant out of this API: it can never be suspended. */
    private final DefaultTenantGuard defaultTenantGuard;

    /** What may refuse the resume of a suspended tenant. */
    private final List<TenantResumeGuard> resumeGuards;

    /**
     * How long a resume waits for the suspend it superseded to end. It waits for no work of the tenant,
     * only for the participant that is just stopping something.
     */
    private static final Duration MAX_WAIT_FOR_SUPERSEDED = Duration.ofSeconds(30);

    /** How often a superseded suspend is told so. */
    private static final Duration SUPERSEDE_INTERVAL = Duration.ofMillis(100);

    /** The changes that run, by tenant id. */
    private final Map<String, StatusChange> running = new ConcurrentHashMap<>();

    /** One run of {@link #changeStatus}. */
    private static final class StatusChange {

        private final TenantStatus requested;
        private final CountDownLatch ended = new CountDownLatch(1);
        private volatile boolean superseded;

        private StatusChange(TenantStatus requested) {
            this.requested = requested;
        }
    }

    /**
     * Instantiates a new tenant suspension service.
     *
     * @param tenantService the tenant service
     * @param registrationService renders the tenant
     * @param participants every suspension participant
     * @param defaultTenantGuard keeps the default tenant out of this API
     * @param resumeGuards what may refuse the resume of a suspended tenant
     */
    TenantSuspensionService(TenantService tenantService, TenantRegistrationService registrationService,
            List<TenantSuspensionParticipant> participants, DefaultTenantGuard defaultTenantGuard, List<TenantResumeGuard> resumeGuards) {
        this.resumeGuards = List.copyOf(resumeGuards);
        this.tenantService = tenantService;
        this.registrationService = registrationService;
        this.participants = participants.stream()
                                        .sorted(Comparator.comparingInt(TenantSuspensionParticipant::order))
                                        .toList();
        this.resumingParticipants = this.participants.reversed()
                                                     .stream()
                                                     .sorted(Comparator.comparingInt(TenantSuspensionParticipant::resumeOrder))
                                                     .toList();
        this.defaultTenantGuard = defaultTenantGuard;
    }

    /**
     * Suspends or resumes the tenant.
     *
     * @param tenantId the tenant id
     * @param requested {@link TenantStatus#SUSPENDED} to suspend, {@link TenantStatus#PROVISIONED} to
     *        resume
     * @return the tenant as it now stands
     */
    TenantProvisioningState changeStatus(String tenantId, TenantStatus requested) {
        if (!TenantIds.isValid(tenantId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, TenantIds.invalidMessage(tenantId));
        }
        defaultTenantGuard.rejectDefaultTenant(tenantId, "be suspended");
        if (requested == null || !REQUESTABLE.contains(requested)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid status [" + requested + "]. A tenant is suspended with ["
                    + TenantStatus.SUSPENDED + "] and resumed with [" + TenantStatus.PROVISIONED + "].");
        }
        Tenant found = requireChangeable(tenantId);
        if (TenantStatus.PROVISIONED == requested) {
            // asked before a running suspend is ended for a resume that is refused
            requireNoRefusal(found);
        }
        StatusChange change = begin(tenantId, requested);
        try {
            // read again: another change may have ended since
            Tenant tenant = requireChangeable(tenantId);
            Tenant changed = TenantStatus.SUSPENDED == requested ? suspend(tenant, change) : resume(tenant);
            return registrationService.toState(changed);
        } finally {
            running.remove(tenantId, change);
            change.ended.countDown();
        }
    }

    private Tenant requireChangeable(String tenantId) {
        Tenant tenant = registrationService.requireTenant(tenantId);
        if (!REQUESTABLE.contains(tenant.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Tenant [" + tenantId + "] is [" + tenant.getStatus()
                    + "] - only a provisioned or a suspended tenant can be suspended or resumed");
        }
        return tenant;
    }

    /** Makes this the tenant's running change, once a suspend that a resume supersedes has ended. */
    private StatusChange begin(String tenantId, TenantStatus requested) {
        StatusChange change = new StatusChange(requested);
        for (StatusChange other = running.putIfAbsent(tenantId, change); other != null; other = running.putIfAbsent(tenantId, change)) {
            if (TenantStatus.SUSPENDED != other.requested || TenantStatus.PROVISIONED != requested) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Tenant [" + tenantId + "] is just being "
                        + (TenantStatus.SUSPENDED == other.requested ? "suspended" : "resumed") + " - repeat the call later");
            }
            LOGGER.info("Tenant [{}] is resumed while it is still being suspended. Ending the suspension.",
                    LogSanitizer.sanitize(tenantId));
            supersede(tenantId, other);
        }
        return change;
    }

    /** Makes a running suspend give up and waits until it has. */
    private void supersede(String tenantId, StatusChange suspend) {
        suspend.superseded = true;
        long giveUp = System.nanoTime() + MAX_WAIT_FOR_SUPERSEDED.toNanos();
        try {
            do {
                // told again, as a participant may have begun its suspend only after it was told
                participants.forEach(participant -> participant.supersedeSuspend(tenantId));
                if (suspend.ended.await(SUPERSEDE_INTERVAL.toMillis(), TimeUnit.MILLISECONDS)) {
                    return;
                }
            } while (System.nanoTime() < giveUp);
        } catch (InterruptedException ex) {
            Thread.currentThread()
                  .interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Interrupted while the suspension of tenant [" + tenantId + "] was ending", ex);
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Tenant [" + tenantId + "] is still being suspended, which is ending now - repeat the call later");
    }

    private Tenant suspend(Tenant tenant, StatusChange change) {
        String tenantId = tenant.getId();
        Tenant suspended = tenant;
        if (TenantStatus.SUSPENDED != tenant.getStatus()) {
            LOGGER.info("Suspending tenant [{}] - moving it from [{}] to [{}].", LogSanitizer.sanitize(tenantId), tenant.getStatus(),
                    TenantStatus.SUSPENDED);
            tenant.setStatus(TenantStatus.SUSPENDED);
            // persisted before anything is stopped, and saving evicts the tenant caches as well
            suspended = tenantService.save(tenant);
        } else {
            LOGGER.info("Tenant [{}] is already suspended. Suspending its runtime again.", LogSanitizer.sanitize(tenantId));
        }
        for (TenantSuspensionParticipant participant : participants) {
            if (change.superseded) {
                throw superseded(tenantId, new TenantSuspensionSupersededException(tenantId));
            }
            run(participant, tenantId, "Suspending", TenantStatus.SUSPENDED, () -> participant.suspend(tenantId));
        }
        LOGGER.info("Suspended tenant [{}].", LogSanitizer.sanitize(tenantId));
        return suspended;
    }

    private Tenant resume(Tenant tenant) {
        String tenantId = tenant.getId();
        TenantStatus before = tenant.getStatus();
        if (TenantStatus.PROVISIONED == before) {
            LOGGER.info("Tenant [{}] is already provisioned. Resuming its runtime again.", LogSanitizer.sanitize(tenantId));
        } else {
            // asked before anything is started: a refused tenant stays suspended as a whole
            requireNoRefusal(tenant);
        }
        for (TenantSuspensionParticipant participant : resumingParticipants) {
            run(participant, tenantId, "Resuming", before, () -> participant.resume(tenantId));
        }
        Tenant resumed = tenant;
        if (TenantStatus.PROVISIONED != tenant.getStatus()) {
            LOGGER.info("Resuming tenant [{}] - moving it from [{}] to [{}].", LogSanitizer.sanitize(tenantId), tenant.getStatus(),
                    TenantStatus.PROVISIONED);
            tenant.setStatus(TenantStatus.PROVISIONED);
            // saving evicts the tenant caches, so the tenant is resolvable at once
            resumed = tenantService.save(tenant);
        }
        for (TenantSuspensionParticipant participant : participants) {
            try {
                participant.resumed();
            } catch (RuntimeException ex) {
                // The tenant is running again; what this participant did not pick up now, its own
                // reconciliation picks up on its next pass.
                LOGGER.warn("Tenant [{}] is resumed, but [{}] could not pick it up at once: {}", LogSanitizer.sanitize(tenantId),
                        nameOf(participant), ex.getMessage(), ex);
            }
        }
        LOGGER.info("Resumed tenant [{}].", LogSanitizer.sanitize(tenantId));
        return resumed;
    }

    private void requireNoRefusal(Tenant tenant) {
        if (TenantStatus.PROVISIONED == tenant.getStatus()) {
            return;
        }
        String tenantId = tenant.getId();
        for (TenantResumeGuard guard : resumeGuards) {
            Optional<String> refusal = guard.refusal(tenantId);
            if (refusal.isPresent()) {
                LOGGER.info("Tenant [{}] stays [{}]: [{}] refuses its resume.", LogSanitizer.sanitize(tenantId), tenant.getStatus(),
                        ClassUtils.getUserClass(guard)
                                  .getSimpleName());
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Tenant [" + tenantId + "] cannot be resumed: " + refusal.get());
            }
        }
    }

    private static ResponseStatusException superseded(String tenantId, TenantSuspensionSupersededException ex) {
        LOGGER.info("The suspension of tenant [{}] was given up.", LogSanitizer.sanitize(tenantId), ex);
        return new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
    }

    /**
     * Runs one participant's half, turning its failure into the 500 that names it.
     *
     * @param participant the participant
     * @param tenantId the tenant id
     * @param action what is being done, for the messages
     * @param status the status the tenant stays in should the participant fail
     * @param step the participant's half
     */
    private void run(TenantSuspensionParticipant participant, String tenantId, String action, TenantStatus status, Runnable step) {
        String name = nameOf(participant);
        try {
            step.run();
        } catch (TenantSuspensionSupersededException ex) {
            throw superseded(tenantId, ex);
        } catch (RuntimeException ex) {
            LOGGER.error("{} tenant [{}] stopped at [{}]. The tenant stays [{}]; repeating the call finishes it.", action,
                    LogSanitizer.sanitize(tenantId), name, status, ex);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, action + " tenant [" + tenantId + "] stopped at [" + name
                    + "]: " + ex.getMessage() + " - the tenant stays " + status + ", and repeating the call finishes it", ex);
        }
        LOGGER.debug("{} tenant [{}]: [{}] done.", action, LogSanitizer.sanitize(tenantId), name);
    }

    private static String nameOf(TenantSuspensionParticipant participant) {
        return ClassUtils.getUserClass(participant)
                         .getSimpleName();
    }
}
