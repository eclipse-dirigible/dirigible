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
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.processes.tenant.PausedCommits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The import's process starts running before its id is on the import's row, so the first step and
 * the request write one row at the same time, from two threads (#9688). Neither may put back what
 * the other wrote: without the id the import is suspended with its tenant and later taken to have
 * never started.
 */
@Timeout(60)
class TenantImportConcurrentWritesTest {

    private static final String PROCESS = "process-1";

    private PausedCommits database;
    private TenantImportRepository imports;
    private TenantImportProcess process;
    private TenantImportService service;

    @BeforeEach
    void setUp() {
        database = new PausedCommits(TenantImport.class);
        imports = database.repository(TenantImportRepository.class);
        process = mock(TenantImportProcess.class);
        service = new TenantImportService(imports, process, mock(TenantImportFiles.class), mock(TenantContext.class),
                database.transactionManager(), Instant::now);
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    /** The step reads the row, the request writes the id, the step writes the row. */
    @Test
    void theFirstStepDoesNotTakeTheProcessIdBack() {
        CountDownLatch stepHasRead = new CountDownLatch(1);
        CountDownLatch idIsWritten = new CountDownLatch(1);
        CompletableFuture<Void> step = new CompletableFuture<>();
        when(process.start(anyLong())).thenAnswer(invocation -> {
            long id = invocation.getArgument(0);
            step.completeAsync(() -> {
                database.beforeNextCommit(() -> {
                    stepHasRead.countDown();
                    await(idIsWritten);
                });
                service.markRunning(id);
                return null;
            });
            await(stepHasRead);
            return PROCESS;
        });

        long id = service.request("acme", "provisioner", new TenantImportService.Source("globex", null, "/globex.zip"))
                         .getId();
        assertEquals(PROCESS, row(id).getProcessInstanceId());
        idIsWritten.countDown();
        step.join();

        assertRunsWithItsProcess(id);
    }

    /** The request reads the row, the step writes that it runs, the request writes the id. */
    @Test
    void theProcessIdDoesNotTakeTheFirstStepBack() {
        when(process.start(anyLong())).thenAnswer(invocation -> {
            long id = invocation.getArgument(0);
            database.beforeNextCommit(() -> CompletableFuture.runAsync(() -> service.markRunning(id))
                                                             .join());
            return PROCESS;
        });

        long id = service.request("acme", "provisioner", new TenantImportService.Source("globex", null, "/globex.zip"))
                         .getId();

        assertRunsWithItsProcess(id);
    }

    private void assertRunsWithItsProcess(long id) {
        assertEquals(PROCESS, row(id).getProcessInstanceId());
        assertEquals(TenantImportStatus.RUNNING, row(id).getStatus());
    }

    private TenantImport row(long id) {
        return imports.findById(id)
                      .orElseThrow();
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("The other writer did not get there");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread()
                  .interrupt();
            throw new IllegalStateException(ex);
        }
    }
}
