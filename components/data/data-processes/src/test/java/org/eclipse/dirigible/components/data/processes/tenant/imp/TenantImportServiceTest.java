/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.imp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.eclipse.dirigible.components.base.callable.CallableResultAndException;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;

/**
 * The rows of imports: one import of a tenant at a time, a failed one asked for again with its own
 * request, the link kept no longer than the fetch, and what may be removed.
 */
class TenantImportServiceTest {

    private static final String ACME = "acme";
    private static final String LINK = "https://source.example.com/public/tenant-export/secret-token";
    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");

    private final Map<Long, TenantImport> rows = new LinkedHashMap<>();
    private long nextId = 1;

    private TenantImportRepository imports;
    private TenantImportProcess process;
    private TenantImportFiles files;
    private TenantContext tenantContext;
    private TenantImportService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Throwable {
        imports = mock(TenantImportRepository.class);
        when(imports.save(any())).thenAnswer(invocation -> {
            TenantImport saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(nextId++);
            }
            rows.put(saved.getId(), saved);
            return saved;
        });
        when(imports.findById(anyLong())).thenAnswer(invocation -> Optional.ofNullable(rows.get(invocation.<Long>getArgument(0))));
        when(imports.findByIdAndTenantId(anyLong(), anyString())).thenAnswer(
                invocation -> Optional.ofNullable(rows.get(invocation.<Long>getArgument(0)))
                                      .filter(row -> row.getTenantId()
                                                        .equals(invocation.getArgument(1))));
        when(imports.findByTenantIdOrderByIdDesc(anyString())).thenAnswer(invocation -> {
            List<TenantImport> found = new ArrayList<>(rows.values()
                                                           .stream()
                                                           .filter(row -> row.getTenantId()
                                                                             .equals(invocation.getArgument(0)))
                                                           .toList());
            found.sort((left, right) -> right.getId()
                                             .compareTo(left.getId()));
            return found;
        });
        when(imports.findByStatusIn(any())).thenAnswer(invocation -> rows.values()
                                                                         .stream()
                                                                         .filter(row -> invocation.<Collection<TenantImportStatus>>getArgument(
                                                                                 0)
                                                                                                  .contains(row.getStatus()))
                                                                         .toList());
        doAnswer(invocation -> rows.remove(invocation.<Long>getArgument(0))).when(imports)
                                                                            .deleteById(anyLong());
        process = mock(TenantImportProcess.class);
        when(process.start(anyLong())).thenAnswer(invocation -> "process-" + invocation.getArgument(0));
        when(process.failure(anyString())).thenReturn(Optional.empty());
        files = mock(TenantImportFiles.class);
        tenantContext = mock(TenantContext.class);
        when(tenantContext.execute(anyString(), any(CallableResultAndException.class))).thenAnswer(
                invocation -> invocation.<CallableResultAndException<Object, Throwable>>getArgument(1)
                                        .call());
        // A mock manager runs every TransactionTemplate callback inline.
        service = new TenantImportService(imports, process, files, tenantContext, mock(PlatformTransactionManager.class), () -> NOW);
    }

    private static TenantImportService.Source from(String tenantId, String link) {
        return new TenantImportService.Source(tenantId, link, null);
    }

    @Test
    void anImportIsAskedForAndItsProcessStarted() {
        TenantImport asked = service.request(ACME, "provisioner", from("source", LINK));

        assertEquals(TenantImportStatus.REQUESTED, asked.getStatus());
        assertEquals("source", asked.getSourceTenantId());
        assertEquals("provisioner", asked.getRequestedBy());
        assertEquals(NOW, asked.getRequestedAt());
        assertEquals("process-1", asked.getProcessInstanceId());
        assertEquals(LINK, asked.getLink(), "kept until it is fetched");
        assertFalse(asked.isTouched());
    }

    /**
     * An import is named to the suspension from the moment its process has started: a suspend that asks
     * between the start and the save of the instance's id leaves it running (#9877). A real in-memory
     * Flowable runs the real {@code import-tenant} process, and another tenant has an import with the
     * same id.
     */
    @Test
    void anImportIsNamedToTheSuspensionBeforeItsInstanceIdIsSaved() {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:tenant-import-start-test;DB_CLOSE_DELAY=-1");
        ProcessEngine engine = configuration.buildProcessEngine();
        try {
            for (String tenantId : List.of(ACME, "globex")) {
                engine.getRepositoryService()
                      .createDeployment()
                      .addClasspathResource("system-processes/import-tenant.bpmn")
                      .tenantId(tenantId)
                      .deploy();
            }
            engine.getRuntimeService()
                  .startProcessInstanceByKeyAndTenantId(TenantImportProcess.KEY, "1", "globex");
            TenantImportRunsWhileSuspended exemption = new TenantImportRunsWhileSuspended(imports, engine);
            Set<String> namedMeanwhile = new HashSet<>();
            BpmService bpmService = mock(BpmService.class);
            when(bpmService.startProcess(anyString(), anyString(), anyMap())).thenAnswer(invocation -> {
                String started = engine.getRuntimeService()
                                       .startProcessInstanceByKeyAndTenantId(invocation.getArgument(0), invocation.getArgument(1),
                                               invocation.getArgument(2), ACME)
                                       .getId();
                // the suspension asks now: the process has started, and the import has not saved its id
                assertNull(rows.get(1L)
                               .getProcessInstanceId());
                namedMeanwhile.addAll(exemption.processInstanceIds(ACME));
                return started;
            });
            service = new TenantImportService(imports, new TenantImportProcess(bpmService, engine), files, tenantContext,
                    mock(PlatformTransactionManager.class), () -> NOW);

            TenantImport started = service.request(ACME, "provisioner", from("source", LINK));

            assertNotNull(started.getProcessInstanceId());
            assertEquals(Set.of(started.getProcessInstanceId()), namedMeanwhile);
        } finally {
            engine.close();
        }
    }

    @Test
    void askedAgainWhileItRunsTheSameRequestAnswersTheImportThatRuns() {
        TenantImport first = service.request(ACME, "provisioner", from("source", LINK));
        service.markRunning(first.getId());

        TenantImport again = service.request(ACME, "provisioner", from("source", LINK));

        assertEquals(first.getId(), again.getId());
        verify(process, times(1)).start(anyLong());
    }

    /** An export's link is good once, so a caller that asks again has a new one. */
    @Test
    void askedAgainWhileItRunsWithANewLinkToTheSameTenantsArchiveAnswersTheImportThatRuns() {
        TenantImport first = service.request(ACME, "provisioner", from("source", LINK));

        TenantImport again = service.request(ACME, "provisioner", from("source", LINK + "-a-newer-link"));

        assertEquals(first.getId(), again.getId());
        assertEquals(LINK + "-a-newer-link", again.getLink(), "not fetched yet: the newer link ended the one it was asked with");
        assertEquals(1, rows.size());
        verify(process, times(1)).start(anyLong());

        service.archived(first.getId(), "/__IMPORTS/tenant-imports/1/archive.zip");
        TenantImport afterTheFetch = service.request(ACME, "provisioner", from("source", LINK + "-a-third-link"));
        assertEquals(first.getId(), afterTheFetch.getId());
        assertNull(afterTheFetch.getLink(), "fetched: no link is kept any more");
    }

    @Test
    void anImportFromAnotherTenantsArchiveIsRefusedWhileOneRuns() {
        service.request(ACME, "provisioner", from("source", LINK));

        ResponseStatusException refused =
                assertThrows(ResponseStatusException.class, () -> service.request(ACME, "provisioner", from("another-source", LINK)));

        assertEquals(HttpStatus.CONFLICT, refused.getStatusCode());
        assertFalse(refused.getReason()
                           .contains("secret-token"));
        assertEquals(1, rows.size());
    }

    @Test
    void aFailedImportAskedForAgainIsTheSameImportWithTheArchiveItFetched() {
        TenantImport first = service.request(ACME, "provisioner", from("source", LINK));
        service.markRunning(first.getId());
        service.archived(first.getId(), "/__IMPORTS/tenant-imports/1/archive.zip");
        service.at(first.getId(), TenantImportStep.LOAD, "INVOICE");
        assertTrue(service.fail(first.getId(), "The import failed at [LOAD] of table [INVOICE]"));

        TenantImport again = service.request(ACME, "provisioner", from("source", LINK));

        assertEquals(first.getId(), again.getId(), "the same import, not a second one");
        assertEquals(TenantImportStatus.REQUESTED, again.getStatus());
        assertNull(again.getError());
        assertNull(again.getStep());
        assertNull(again.getLink(), "the link is used up: the archive is in the tenant's documents");
        assertEquals("/__IMPORTS/tenant-imports/1/archive.zip", again.getArchivePath());
        assertTrue(again.isTouched(), "it stays an import that has changed the tenant");
        verify(process, times(2)).start(first.getId());
    }

    @Test
    void aFailedImportThatFetchedNothingTakesTheLinkOfTheRepeat() {
        TenantImport first = service.request(ACME, "provisioner", from("source", LINK));
        service.markRunning(first.getId());
        service.fail(first.getId(), "The archive could not be fetched");
        assertNull(rows.get(first.getId())
                       .getLink(),
                "a failed import keeps no link");

        TenantImport again = service.request(ACME, "provisioner", from("source", LINK));

        assertEquals(first.getId(), again.getId());
        assertEquals(LINK, again.getLink());
    }

    @Test
    void aFailedImportIsNotTakenUpByARequestForAnotherArchive() {
        TenantImport first = service.request(ACME, "provisioner", from("source", LINK));
        service.fail(first.getId(), "refused");

        TenantImport other = service.request(ACME, "provisioner", from("source", LINK + "-other"));

        assertNotEquals(first.getId(), other.getId());
        assertEquals(TenantImportStatus.FAILED, rows.get(first.getId())
                                                    .getStatus());
    }

    @Test
    void theLinkIsForgottenOnceItIsFetchedAndIsInNoText() {
        TenantImport asked = service.request(ACME, "provisioner", from("source", LINK));

        service.archived(asked.getId(), "/__IMPORTS/tenant-imports/1/archive.zip");

        assertNull(rows.get(asked.getId())
                       .getLink());
        assertFalse(from("source", LINK).toString()
                                        .contains("secret-token"),
                "a record prints its fields: this one does not print the link");
        assertEquals(64, from("source", LINK).hash()
                                             .length());
        assertNotEquals(from("source", LINK).hash(), from("another", LINK).hash());
    }

    @Test
    void theStepsThatChangeTheTenantMarkTheImport() {
        TenantImport asked = service.request(ACME, "provisioner", from("source", LINK));

        assertEquals(TenantImportStep.FETCH, service.markRunning(asked.getId())
                                                    .getStep());
        assertFalse(service.at(asked.getId(), TenantImportStep.CHECK, null)
                           .isTouched());
        assertTrue(service.at(asked.getId(), TenantImportStep.DOCUMENTS, null)
                          .isTouched());
        TenantImport loading = service.at(asked.getId(), TenantImportStep.LOAD, "INVOICE");
        assertEquals("INVOICE", loading.getTableName());

        service.complete(asked.getId());
        assertEquals(TenantImportStatus.COMPLETED, rows.get(asked.getId())
                                                       .getStatus());
        assertEquals(NOW, rows.get(asked.getId())
                              .getCompletedAt());
        assertFalse(service.fail(asked.getId(), "too late"), "an import that is over is not failed");
        assertThrows(IllegalStateException.class, () -> service.at(asked.getId(), TenantImportStep.LOAD, "INVOICE"));
    }

    @Test
    void anImportThatRunsAndOneThatLeftTheTenantBetweenCopiesAreNotRemoved() throws Exception {
        TenantImport asked = service.request(ACME, "provisioner", from("source", LINK));
        assertEquals(HttpStatus.CONFLICT,
                assertThrows(ResponseStatusException.class, () -> service.delete(ACME, asked.getId())).getStatusCode());

        service.markRunning(asked.getId());
        service.at(asked.getId(), TenantImportStep.EMPTY, null);
        service.fail(asked.getId(), "broke");
        ResponseStatusException refused = assertThrows(ResponseStatusException.class, () -> service.delete(ACME, asked.getId()));
        assertEquals(HttpStatus.CONFLICT, refused.getStatusCode());
        assertTrue(refused.getReason()
                          .contains("between two copies"),
                refused.getReason());
        verify(files, never()).delete(anyLong());

        // a later import that completes made it good
        TenantImport later = service.request(ACME, "provisioner", from("source", LINK + "-new"));
        service.markRunning(later.getId());
        service.complete(later.getId());
        service.delete(ACME, asked.getId());
        verify(files).delete(asked.getId());
        assertFalse(rows.containsKey(asked.getId()));
    }

    @Test
    void aRefusedImportThatTouchedNothingIsRemoved() throws Exception {
        TenantImport asked = service.request(ACME, "provisioner", from("source", LINK));
        service.markRunning(asked.getId());
        service.at(asked.getId(), TenantImportStep.CHECK, null);
        service.fail(asked.getId(), "The archive is not of the tenant the import names");

        service.delete(ACME, asked.getId());

        verify(files).delete(asked.getId());
        assertTrue(rows.isEmpty());
        assertEquals(HttpStatus.NOT_FOUND,
                assertThrows(ResponseStatusException.class, () -> service.find(ACME, asked.getId())).getStatusCode());
    }

    @Test
    void anImportOfAnotherTenantIsNotFound() {
        TenantImport asked = service.request(ACME, "provisioner", from("source", LINK));

        assertEquals(HttpStatus.NOT_FOUND,
                assertThrows(ResponseStatusException.class, () -> service.find("another", asked.getId())).getStatusCode());
    }

    @Test
    void anImportWhoseStepGaveUpIsFailedWithTheStepsMessageAndItsProcessEnded() {
        TenantImport asked = service.request(ACME, "provisioner", from("source", LINK));
        service.markRunning(asked.getId());
        service.at(asked.getId(), TenantImportStep.LOAD, "INVOICE");
        when(process.failure("process-1")).thenReturn(
                Optional.of("The import failed at [LOAD] of table [INVOICE]: the database refused it"));

        service.failStuck();

        TenantImport failed = rows.get(asked.getId());
        assertEquals(TenantImportStatus.FAILED, failed.getStatus());
        assertEquals("The import failed at [LOAD] of table [INVOICE]: the database refused it", failed.getError());
        assertEquals(TenantImportStep.LOAD, failed.getStep());
        assertTrue(failed.leftTheTenantBetweenCopies());
        verify(process).cancel("process-1");
    }

    @Test
    void theGuardKeepsATenantSuspendedWhileItsDataIsNotOneCopy() {
        TenantImportResumeGuard guard = new TenantImportResumeGuard(imports);
        assertTrue(guard.refusal(ACME)
                        .isEmpty(),
                "a tenant that was never imported into");

        TenantImport asked = service.request(ACME, "provisioner", from("source", LINK));
        assertTrue(guard.refusal(ACME)
                        .orElseThrow()
                        .contains("is running"));

        service.markRunning(asked.getId());
        service.at(asked.getId(), TenantImportStep.CHECK, null);
        service.fail(asked.getId(), "refused");
        assertTrue(guard.refusal(ACME)
                        .isEmpty(),
                "refused before anything was touched");

        TenantImport second = service.request(ACME, "provisioner", from("source", LINK + "-2"));
        service.markRunning(second.getId());
        service.at(second.getId(), TenantImportStep.LOAD, "INVOICE");
        service.fail(second.getId(), "broke");
        String reason = guard.refusal(ACME)
                             .orElseThrow();
        assertTrue(reason.contains("between two copies") && reason.contains("[LOAD]"), reason);
        assertTrue(guard.refusal("another")
                        .isEmpty());

        TenantImport third = service.request(ACME, "provisioner", from("source", LINK + "-3"));
        service.markRunning(third.getId());
        service.complete(third.getId());
        assertTrue(guard.refusal(ACME)
                        .isEmpty(),
                "a later import that completed made it one copy again");
    }

}
