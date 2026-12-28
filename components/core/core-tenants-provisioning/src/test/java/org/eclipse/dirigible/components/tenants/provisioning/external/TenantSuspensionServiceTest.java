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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.eclipse.dirigible.components.base.tenant.TenantResumeGuard;
import org.eclipse.dirigible.components.base.tenant.TenantSuspensionParticipant;
import org.eclipse.dirigible.components.base.tenant.TenantSuspensionSupersededException;
import org.eclipse.dirigible.components.tenants.domain.Tenant;
import org.eclipse.dirigible.components.tenants.domain.TenantStatus;
import org.eclipse.dirigible.components.tenants.service.TenantService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * The status route's transition table, cell by cell, and the order of a suspend and a resume: the
 * status before the first participant on suspend, the participants in reverse and then the status
 * and the {@code resumed} hook on resume (#8477).
 */
class TenantSuspensionServiceTest {

    private final TenantService tenantService = mock(TenantService.class);
    private final List<String> calls = new CopyOnWriteArrayList<>();

    private final List<String> resumeRefusals = new ArrayList<>();

    private RecordingParticipant jobs;
    private RecordingParticipant listeners;
    private TenantSuspensionService service;

    @BeforeEach
    void wire() {
        jobs = new RecordingParticipant("jobs", 100);
        listeners = new RecordingParticipant("listeners", 200);
        // registered out of order on purpose: the service sorts them
        service = service(List.of(listeners, jobs));
        when(tenantService.save(any())).thenAnswer(invocation -> {
            Tenant saved = invocation.getArgument(0);
            calls.add("save " + saved.getStatus());
            return saved;
        });
    }

    private TenantSuspensionService service(List<TenantSuspensionParticipant> participants) {
        TenantRegistrationService registrationService = new TenantRegistrationService(tenantService,
                mock(TenantInitializationStatusCalculator.class), new DefaultTenantGuard("default-tenant"));
        TenantResumeGuard guard = tenantId -> resumeRefusals.stream()
                                                            .findFirst();
        return new TenantSuspensionService(tenantService, registrationService, participants, new DefaultTenantGuard("default-tenant"),
                List.of(guard));
    }

    @Test
    void suspendSavesTheStatusBeforeTheFirstParticipantAndRunsThemInOrder() {
        Tenant tenant = known("acme", TenantStatus.PROVISIONED);

        TenantProvisioningState state = service.changeStatus("acme", TenantStatus.SUSPENDED);

        assertEquals(List.of("save SUSPENDED", "suspend jobs", "suspend listeners"), calls);
        assertEquals(TenantStatus.SUSPENDED, tenant.getStatus());
        assertEquals(TenantStatus.SUSPENDED, state.status(), "answers the tenant as GET does");
    }

    @Test
    void resumeRunsTheParticipantsInReverseThenSavesTheStatusThenReconciles() {
        Tenant tenant = known("acme", TenantStatus.SUSPENDED);

        TenantProvisioningState state = service.changeStatus("acme", TenantStatus.PROVISIONED);

        assertEquals(List.of("resume listeners", "resume jobs", "save PROVISIONED", "resumed jobs", "resumed listeners"), calls);
        assertEquals(TenantStatus.PROVISIONED, tenant.getStatus());
        assertEquals(TenantStatus.PROVISIONED, state.status());
    }

    /**
     * Suspending a suspended tenant runs the suspend half again - how a half-done suspend is finished.
     */
    @Test
    void aGuardRefusesTheResumeOfASuspendedTenantBeforeAnythingIsStarted() {
        Tenant tenant = known("acme", TenantStatus.SUSPENDED);
        resumeRefusals.add("its data is being imported");

        ResponseStatusException refused =
                assertThrows(ResponseStatusException.class, () -> service.changeStatus("acme", TenantStatus.PROVISIONED));

        assertEquals(HttpStatus.CONFLICT, refused.getStatusCode());
        assertTrue(refused.getReason()
                          .contains("its data is being imported"),
                refused.getReason());
        assertEquals(List.of(), calls, "no participant resumed and nothing saved");
        assertEquals(TenantStatus.SUSPENDED, tenant.getStatus());

        resumeRefusals.clear();
        service.changeStatus("acme", TenantStatus.PROVISIONED);
        assertEquals(TenantStatus.PROVISIONED, tenant.getStatus(), "resumed once the guard has nothing against it");
    }

    @Test
    void aGuardIsNotAskedForATenantThatRunsAndNeverForASuspend() {
        known("acme", TenantStatus.PROVISIONED);
        resumeRefusals.add("its data is being imported");

        service.changeStatus("acme", TenantStatus.PROVISIONED);
        service.changeStatus("acme", TenantStatus.SUSPENDED);

        assertTrue(calls.contains("suspend jobs"), calls.toString());
    }

    @Test
    void suspendingASuspendedTenantRunsTheSuspendHalfAgain() {
        known("acme", TenantStatus.SUSPENDED);

        service.changeStatus("acme", TenantStatus.SUSPENDED);

        assertEquals(List.of("suspend jobs", "suspend listeners"), calls, "nothing to save, every participant again");
    }

    /**
     * Resuming a provisioned tenant runs the resume half again - how a half-done resume is finished.
     */
    @Test
    void resumingAProvisionedTenantRunsTheResumeHalfAgain() {
        known("acme", TenantStatus.PROVISIONED);

        service.changeStatus("acme", TenantStatus.PROVISIONED);

        assertEquals(List.of("resume listeners", "resume jobs", "resumed jobs", "resumed listeners"), calls);
    }

    @Test
    void aFailingSuspendAnswers500NamingTheParticipantAndARepeatedCallFinishesIt() {
        Tenant tenant = known("acme", TenantStatus.PROVISIONED);
        listeners.failNext = true;

        ResponseStatusException stopped =
                assertThrows(ResponseStatusException.class, () -> service.changeStatus("acme", TenantStatus.SUSPENDED));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, stopped.getStatusCode());
        assertTrue(stopped.getReason()
                          .contains("RecordingParticipant")
                && stopped.getReason()
                          .contains("SUSPENDED"),
                stopped.getReason());
        assertEquals(TenantStatus.SUSPENDED, tenant.getStatus(), "the tenant stays suspended");

        calls.clear();
        service.changeStatus("acme", TenantStatus.SUSPENDED);
        assertEquals(List.of("suspend jobs", "suspend listeners"), calls);
    }

    @Test
    void aFailingResumeAnswers500AndLeavesTheTenantSuspendedAndARepeatedCallFinishesIt() {
        Tenant tenant = known("acme", TenantStatus.SUSPENDED);
        jobs.failNext = true;

        ResponseStatusException stopped =
                assertThrows(ResponseStatusException.class, () -> service.changeStatus("acme", TenantStatus.PROVISIONED));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, stopped.getStatusCode());
        assertTrue(stopped.getReason()
                          .contains("RecordingParticipant")
                && stopped.getReason()
                          .contains("SUSPENDED"),
                stopped.getReason());
        assertEquals(TenantStatus.SUSPENDED, tenant.getStatus(), "still refused: the safe side");
        assertEquals(List.of("resume listeners", "resume jobs"), calls, "never saved, never reconciled");

        calls.clear();
        service.changeStatus("acme", TenantStatus.PROVISIONED);
        assertEquals(TenantStatus.PROVISIONED, tenant.getStatus());
        assertEquals(List.of("resume listeners", "resume jobs", "save PROVISIONED", "resumed jobs", "resumed listeners"), calls);
    }

    /**
     * The orders of the platform's participants: the jobs stop first and come back last, the processes
     * stop last and come back after the listeners. When the processes fail to resume, only the
     * listeners run for a tenant that is still suspended, until either request is repeated.
     */
    @Test
    void aParticipantCanAskForItsOwnPlaceOnResume() {
        RecordingParticipant scheduled = resumingAt("scheduled", 90, 300);
        RecordingParticipant consumers = new RecordingParticipant("consumers", 100);
        RecordingParticipant processes = resumingAt("processes", 200, 200);
        service = service(List.of(processes, scheduled, consumers));
        Tenant tenant = known("acme", TenantStatus.PROVISIONED);
        List<String> suspends = List.of("suspend scheduled", "suspend consumers", "suspend processes");

        service.changeStatus("acme", TenantStatus.SUSPENDED);
        assertEquals(suspends, calls.subList(1, calls.size()));

        calls.clear();
        processes.failNext = true;
        ResponseStatusException stopped =
                assertThrows(ResponseStatusException.class, () -> service.changeStatus("acme", TenantStatus.PROVISIONED));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, stopped.getStatusCode());
        assertEquals(List.of("resume consumers", "resume processes"), calls, "the jobs stay paused");
        assertEquals(TenantStatus.SUSPENDED, tenant.getStatus());

        calls.clear();
        service.changeStatus("acme", TenantStatus.SUSPENDED);
        assertEquals(suspends, calls, "a repeated suspend stops what the failed resume had started");

        calls.clear();
        service.changeStatus("acme", TenantStatus.PROVISIONED);
        assertEquals(List.of("resume consumers", "resume processes", "resume scheduled", "save PROVISIONED"), calls.subList(0, 4));
    }

    private RecordingParticipant resumingAt(String name, int order, int resumeOrder) {
        return new RecordingParticipant(name, order) {
            @Override
            public int resumeOrder() {
                return resumeOrder;
            }
        };
    }

    /** The tenant is running once saved; a hook that fails then is left to its own next pass. */
    @Test
    void aFailingResumedHookDoesNotFailTheResume() {
        Tenant tenant = known("acme", TenantStatus.SUSPENDED);
        jobs.failResumed = true;

        service.changeStatus("acme", TenantStatus.PROVISIONED);

        assertEquals(TenantStatus.PROVISIONED, tenant.getStatus());
        assertTrue(calls.contains("resumed listeners"), "the other hooks still run: " + calls);
    }

    /**
     * The suspend waits for work of the tenant; the resume does not, and nothing is stopped after it.
     */
    @Test
    @Timeout(20)
    void aResumeSupersedesARunningSuspend() throws Exception {
        Tenant tenant = known("acme", TenantStatus.PROVISIONED);
        CompletableFuture<Void> suspending = suspendUntilSuperseded();

        TenantProvisioningState state = service.changeStatus("acme", TenantStatus.PROVISIONED);

        assertEquals(TenantStatus.PROVISIONED, state.status());
        assertEquals(TenantStatus.PROVISIONED, tenant.getStatus());
        assertConflict(suspending);
        assertEquals(List.of("save SUSPENDED", "suspend jobs", "superseded jobs", "resume listeners", "resume jobs", "save PROVISIONED",
                "resumed jobs", "resumed listeners"), calls, "the participant after the one that waited is not suspended");
    }

    @Test
    @Timeout(20)
    void aSecondSuspendIsRefusedWhileOneRuns() throws Exception {
        known("acme", TenantStatus.PROVISIONED);
        known("globex", TenantStatus.PROVISIONED);
        CompletableFuture<Void> suspending = suspendUntilSuperseded();

        ResponseStatusException refused =
                assertThrows(ResponseStatusException.class, () -> service.changeStatus("acme", TenantStatus.SUSPENDED));

        assertEquals(HttpStatus.CONFLICT, refused.getStatusCode());
        assertFalse(suspending.isDone(), "the one that runs goes on");
        service.changeStatus("globex", TenantStatus.SUSPENDED);
        service.changeStatus("acme", TenantStatus.PROVISIONED);
        assertConflict(suspending);
    }

    @Test
    @Timeout(20)
    void aRefusedResumeLeavesTheRunningSuspendAlone() throws Exception {
        known("acme", TenantStatus.PROVISIONED);
        CompletableFuture<Void> suspending = suspendUntilSuperseded();
        resumeRefusals.add("its data is being imported");

        assertThrows(ResponseStatusException.class, () -> service.changeStatus("acme", TenantStatus.PROVISIONED));

        assertFalse(suspending.isDone());
        assertFalse(calls.contains("superseded jobs"), calls.toString());
        resumeRefusals.clear();
        service.changeStatus("acme", TenantStatus.PROVISIONED);
        assertConflict(suspending);
    }

    /**
     * Suspends the tenant on another thread, where the first participant waits until it is superseded.
     */
    private CompletableFuture<Void> suspendUntilSuperseded() throws InterruptedException {
        jobs.superseded = new CountDownLatch(1);
        CompletableFuture<Void> suspending = CompletableFuture.runAsync(() -> service.changeStatus("acme", TenantStatus.SUSPENDED));
        assertTrue(jobs.suspending.await(10, TimeUnit.SECONDS));
        return suspending;
    }

    private static void assertConflict(CompletableFuture<Void> suspending) {
        ExecutionException ended = assertThrows(ExecutionException.class, () -> suspending.get(10, TimeUnit.SECONDS));
        assertEquals(HttpStatus.CONFLICT, assertInstanceOf(ResponseStatusException.class, ended.getCause()).getStatusCode());
    }

    @ParameterizedTest
    @EnumSource(value = TenantStatus.class, names = {"INITIAL", "PENDING_ACTIVATION", "DEPROVISIONING"})
    void aTenantNeitherProvisionedNorSuspendedIsAConflictInBothDirections(TenantStatus status) {
        Tenant tenant = known("acme", status);

        for (TenantStatus requested : new TenantStatus[] {TenantStatus.SUSPENDED, TenantStatus.PROVISIONED}) {
            ResponseStatusException refused = assertThrows(ResponseStatusException.class, () -> service.changeStatus("acme", requested));
            assertEquals(HttpStatus.CONFLICT, refused.getStatusCode());
        }
        assertEquals(status, tenant.getStatus());
        assertTrue(calls.isEmpty());
    }

    @Test
    void anUnknownTenantIsNotFoundInBothDirections() {
        when(tenantService.findById("ghost")).thenReturn(Optional.empty());

        for (TenantStatus requested : new TenantStatus[] {TenantStatus.SUSPENDED, TenantStatus.PROVISIONED}) {
            ResponseStatusException refused = assertThrows(ResponseStatusException.class, () -> service.changeStatus("ghost", requested));
            assertEquals(HttpStatus.NOT_FOUND, refused.getStatusCode());
        }
        assertTrue(calls.isEmpty());
    }

    @Test
    void theDefaultTenantAnInvalidIdAndAnyOtherStatusAreBadRequests() {
        known("acme", TenantStatus.PROVISIONED);

        assertBadRequest("default-tenant", TenantStatus.SUSPENDED);
        assertBadRequest("default-tenant", TenantStatus.PROVISIONED);
        assertBadRequest("not.a.tenant", TenantStatus.SUSPENDED);
        assertBadRequest("acme", TenantStatus.DEPROVISIONING);
        assertBadRequest("acme", TenantStatus.PENDING_ACTIVATION);
        assertBadRequest("acme", TenantStatus.INITIAL);
        assertBadRequest("acme", null);

        assertTrue(calls.isEmpty());
        verify(tenantService, never()).save(any());
    }

    private void assertBadRequest(String tenantId, TenantStatus requested) {
        ResponseStatusException refused = assertThrows(ResponseStatusException.class, () -> service.changeStatus(tenantId, requested));
        assertEquals(HttpStatus.BAD_REQUEST, refused.getStatusCode(), tenantId + " -> " + requested);
    }

    private Tenant known(String id, TenantStatus status) {
        Tenant tenant = new Tenant("-", id, "", id, status);
        tenant.setId(id);
        when(tenantService.findById(id)).thenReturn(Optional.of(tenant));
        return tenant;
    }

    /** A participant that records its runs, and can fail once. */
    private class RecordingParticipant implements TenantSuspensionParticipant {

        private final String name;
        private final int order;
        private boolean failNext;
        private boolean failResumed;
        private final CountDownLatch suspending = new CountDownLatch(1);
        private volatile CountDownLatch superseded;

        RecordingParticipant(String name, int order) {
            this.name = name;
            this.order = order;
        }

        @Override
        public int order() {
            return order;
        }

        @Override
        public void suspend(String tenantId) {
            record("suspend");
            CountDownLatch waitsFor = superseded;
            if (waitsFor != null && "acme".equals(tenantId)) {
                suspending.countDown();
                try {
                    waitsFor.await();
                } catch (InterruptedException ex) {
                    throw new IllegalStateException(ex);
                }
                superseded = null;
                calls.add("superseded " + name);
                throw new TenantSuspensionSupersededException(tenantId);
            }
        }

        @Override
        public void supersedeSuspend(String tenantId) {
            CountDownLatch waits = superseded;
            if (waits != null) {
                waits.countDown();
            }
        }

        @Override
        public void resume(String tenantId) {
            record("resume");
        }

        @Override
        public void resumed() {
            calls.add("resumed " + name);
            if (failResumed) {
                throw new IllegalStateException("the reconciler is away");
            }
        }

        private void record(String action) {
            calls.add(action + " " + name);
            if (failNext) {
                failNext = false;
                throw new IllegalStateException("the broker is away");
            }
        }
    }
}
