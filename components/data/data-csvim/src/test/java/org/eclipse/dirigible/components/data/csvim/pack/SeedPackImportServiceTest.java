/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;

import org.eclipse.dirigible.components.base.callable.CallableResultAndException;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.csvim.domain.CsvFile;
import org.eclipse.dirigible.components.data.csvim.domain.Csvim;
import org.eclipse.dirigible.components.data.csvim.processor.CsvimProcessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * The choice of an optional seed pack and its import (#9275): one import of a pack per tenant at a
 * time, its files imported in the tenant's scope with their progress, and its outcome recorded.
 */
class SeedPackImportServiceTest {

    private static final String TENANT = "alpha";
    private static final String PACK = "cities-de";

    private final SeedPackImportRepository imports = mock(SeedPackImportRepository.class);
    private final SeedPacks packs = mock(SeedPacks.class);
    private final CsvimProcessor processor = mock(CsvimProcessor.class);
    private final TenantContext tenantContext = mock(TenantContext.class);
    /** Every state the row was saved in, in order. */
    private final List<SeedPackImportStatus> saved = new ArrayList<>();
    private final List<Long> savedDone = new ArrayList<>();
    private SeedPackImportService service;
    private CsvFile cities;
    private CsvFile translations;
    private SeedPack pack;

    @BeforeEach
    void setUp() throws Exception {
        cities = file("/project/data/cities-de.csv");
        translations = file("/project/data/cities-de_lang.csv");
        pack = new SeedPack(PACK, "Germany - municipalities", List.of(cities, translations));
        when(packs.find(PACK)).thenReturn(Optional.of(pack));
        when(packs.countRecords(any())).thenReturn(5L);
        when(packs.content(any())).thenReturn(new byte[0]);
        when(imports.findByTenantIdAndPack(TENANT, PACK)).thenReturn(Optional.empty());
        when(imports.saveAndFlush(any())).thenAnswer(invocation -> record(invocation.getArgument(0)));
        when(imports.save(any())).thenAnswer(invocation -> record(invocation.getArgument(0)));
        when(tenantContext.execute(eq(TENANT), any())).thenAnswer(invocation -> {
            CallableResultAndException<?, ?> callable = invocation.getArgument(1);
            return callable.call();
        });
        // the cities file holds three records, its translations two
        doAnswer(invocation -> {
            LongConsumer progress = invocation.getArgument(3);
            CsvFile file = invocation.getArgument(0);
            progress.accept(file == cities ? 3 : 2);
            return null;
        }).when(processor)
          .process(any(CsvFile.class), any(byte[].class), any(), any(LongConsumer.class));
        service = new SeedPackImportService(imports, packs, processor, tenantContext, new SameThreadExecutor());
    }

    @Test
    void anImportRunsEveryFileOfThePackForTheTenantAndCompletes() throws Exception {
        SeedPackView view = service.request(TENANT, PACK);

        assertEquals(SeedPackImportStatus.RUNNING, view.status());
        InOrder order = inOrder(tenantContext, processor);
        order.verify(tenantContext)
             .execute(eq(TENANT), any());
        order.verify(processor)
             .process(eq(cities), any(byte[].class), eq("DefaultDB"), any(LongConsumer.class));
        order.verify(processor)
             .process(eq(translations), any(byte[].class), eq("DefaultDB"), any(LongConsumer.class));
        assertEquals(SeedPackImportStatus.COMPLETED, saved.get(saved.size() - 1));
        assertEquals(5L, savedDone.get(savedDone.size() - 1), "the records of both files are reported as done");
    }

    @Test
    void aFailedImportIsRecordedFailed() throws Exception {
        doThrow(new IllegalStateException("refused")).when(processor)
                                                     .process(eq(translations), any(byte[].class), any(), any(LongConsumer.class));

        service.request(TENANT, PACK);

        assertEquals(SeedPackImportStatus.FAILED, saved.get(saved.size() - 1));
        assertEquals(3L, savedDone.get(savedDone.size() - 1), "the records done before the failure are kept");
    }

    @Test
    void anImportedPackIsNotImportedAgain() throws Exception {
        SeedPackImport completed = new SeedPackImport(TENANT, PACK, Instant.now());
        completed.end(SeedPackImportStatus.COMPLETED, Instant.now());
        when(imports.findByTenantIdAndPack(TENANT, PACK)).thenReturn(Optional.of(completed));

        Refusal refusal = assertThrows(Refusal.class, () -> service.request(TENANT, PACK));

        assertEquals(HttpStatus.CONFLICT, refusal.getStatus());
        assertEquals("application-core:refusals.seedPacks.imported", refusal.getMessageKey());
        verify(processor, never()).process(any(CsvFile.class), any(byte[].class), any(), any(LongConsumer.class));
    }

    @Test
    void aRunningImportIsNotStartedTwice() throws Exception {
        when(imports.findByTenantIdAndPack(TENANT, PACK)).thenReturn(Optional.of(new SeedPackImport(TENANT, PACK, Instant.now())));

        Refusal refusal = assertThrows(Refusal.class, () -> service.request(TENANT, PACK));

        assertEquals("application-core:refusals.seedPacks.running", refusal.getMessageKey());
        verify(processor, never()).process(any(CsvFile.class), any(byte[].class), any(), any(LongConsumer.class));
    }

    @Test
    void anInterruptedImportReadsFailedAndCanBeStartedAgain() throws Exception {
        Instant longAgo = Instant.now()
                                 .minus(SeedPackImportService.STALE_AFTER)
                                 .minusSeconds(60);
        SeedPackImport interrupted = new SeedPackImport(TENANT, PACK, longAgo);
        when(imports.findByTenantIdAndPack(TENANT, PACK)).thenReturn(Optional.of(interrupted));
        when(imports.findByTenantId(TENANT)).thenReturn(List.of(interrupted));
        when(packs.list()).thenReturn(List.of(pack));

        assertEquals(SeedPackImportStatus.FAILED, service.list(TENANT)
                                                         .get(0)
                                                         .status());

        service.request(TENANT, PACK);

        assertEquals(SeedPackImportStatus.COMPLETED, saved.get(saved.size() - 1));
    }

    @Test
    void anUnknownPackIsNotFound() {
        when(packs.find("unknown")).thenReturn(Optional.empty());

        ResponseStatusException notFound = assertThrows(ResponseStatusException.class, () -> service.request(TENANT, "unknown"));

        assertEquals(HttpStatus.NOT_FOUND, notFound.getStatusCode());
    }

    @Test
    void aPackTheTenantHasNotChosenIsListedWithoutAStatus() {
        when(imports.findByTenantId(TENANT)).thenReturn(List.of());
        when(packs.list()).thenReturn(List.of(pack));

        SeedPackView view = service.list(TENANT)
                                   .get(0);

        assertEquals(PACK, view.pack());
        assertEquals("Germany - municipalities", view.label());
        assertEquals(5L, view.rows());
        assertNull(view.status());
    }

    @Test
    void theSynchronizationAsksForTheCurrentTenantsCompletedImport() {
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(TENANT);
        when(tenantContext.isInitialized()).thenReturn(true);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        when(imports.existsByTenantIdAndPackAndStatus(TENANT, PACK, SeedPackImportStatus.COMPLETED)).thenReturn(true);

        assertTrue(service.isChosenByCurrentTenant(PACK));
        assertFalse(service.isChosenByCurrentTenant(null));
        when(tenantContext.isInitialized()).thenReturn(false);
        assertFalse(service.isChosenByCurrentTenant(PACK));
        verify(imports, never()).existsByTenantIdAndPackAndStatus(anyString(), eq(null), any());
    }

    private SeedPackImport record(SeedPackImport row) {
        saved.add(row.getStatus());
        savedDone.add(row.getRowsDone());
        return row;
    }

    private static CsvFile file(String path) {
        Csvim csvim = new Csvim();
        csvim.setDatasource("DefaultDB");
        CsvFile file = new CsvFile();
        file.setFile(path);
        file.setOptional(true);
        file.setPack(PACK);
        file.setCsvim(csvim);
        return file;
    }

    /** Runs each import on the calling thread, so a test reads its outcome when the request returns. */
    private static final class SameThreadExecutor extends AbstractExecutorService {

        private boolean shutdown;

        @Override
        public void execute(Runnable command) {
            command.run();
        }

        @Override
        public void shutdown() {
            shutdown = true;
        }

        @Override
        public List<Runnable> shutdownNow() {
            shutdown = true;
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return shutdown;
        }

        @Override
        public boolean isTerminated() {
            return shutdown;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }
    }
}
