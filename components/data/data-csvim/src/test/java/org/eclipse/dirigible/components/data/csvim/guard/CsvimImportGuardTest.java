/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.guard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.csvim.domain.CsvFile;
import org.eclipse.dirigible.components.data.csvim.domain.Csvim;
import org.eclipse.dirigible.components.data.csvim.processor.CsvimProcessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * A csvim limited to empty tables decides once per tenant (#9323), and the decision is final.
 */
class CsvimImportGuardTest {

    private final CsvimImportGuardRepository decisions = mock(CsvimImportGuardRepository.class);
    private final CsvimProcessor processor = mock(CsvimProcessor.class);
    private final TenantContext tenantContext = mock(TenantContext.class);
    private final CsvimImportGuard guard = new CsvimImportGuard(decisions, processor, tenantContext);

    @BeforeEach
    void setUp() {
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn("t1");
        when(tenantContext.isInitialized()).thenReturn(true);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        when(decisions.findByTenantIdAndCsvimKey("t1", "demo")).thenReturn(Optional.empty());
    }

    @Test
    void aCsvimWithoutTheGuardIsAlwaysImported() throws Exception {
        assertTrue(guard.admits(csvim(null)));

        verify(decisions, never()).save(any());
    }

    @Test
    void emptyTablesAreImportedAndTheDecisionIsRecordedBeforeTheImport() throws Exception {
        when(processor.allTablesEmpty(anyList(), any(), isNull())).thenReturn(true);

        assertTrue(guard.admits(csvim("emptyTables")));

        assertEquals(CsvimImportDecision.IMPORTED, saved().getDecision());
    }

    @Test
    void aTableWithRowsSkipsTheCsvimAndTheDecisionIsRecorded() throws Exception {
        when(processor.allTablesEmpty(anyList(), any(), isNull())).thenReturn(false);

        assertFalse(guard.admits(csvim("emptyTables")));

        assertEquals(CsvimImportDecision.SKIPPED, saved().getDecision());
    }

    @Test
    void aSkippedCsvimStaysSkippedAfterTheTablesAreEmptiedAgain() throws Exception {
        when(decisions.findByTenantIdAndCsvimKey("t1", "demo")).thenReturn(
                Optional.of(new CsvimImportGuardRecord("t1", "demo", CsvimImportDecision.SKIPPED, java.time.Instant.now())));

        assertFalse(guard.admits(csvim("emptyTables")));

        verify(processor, never()).allTablesEmpty(anyList(), any(), any());
    }

    @Test
    void anImportedCsvimIsImportedAgainWhateverTheTablesHold() throws Exception {
        when(decisions.findByTenantIdAndCsvimKey("t1", "demo")).thenReturn(
                Optional.of(new CsvimImportGuardRecord("t1", "demo", CsvimImportDecision.IMPORTED, java.time.Instant.now())));

        assertTrue(guard.admits(csvim("emptyTables")));

        verify(processor, never()).allTablesEmpty(anyList(), any(), any());
    }

    @Test
    void theListedTablesAreHandedToTheCheckAndAnotherCsvimsRowsSkipTheCsvim() throws Exception {
        when(processor.allTablesEmpty(anyList(), eq(new String[] {"CUSTOMERS_CUSTOMER"}), isNull())).thenReturn(false);
        Csvim csvim = csvim("emptyTables");
        csvim.setAlsoEmpty(new String[] {"CUSTOMERS_CUSTOMER"});

        assertFalse(guard.admits(csvim));

        assertEquals(CsvimImportDecision.SKIPPED, saved().getDecision());
    }

    private CsvimImportGuardRecord saved() {
        ArgumentCaptor<CsvimImportGuardRecord> captor = ArgumentCaptor.forClass(CsvimImportGuardRecord.class);
        verify(decisions).save(captor.capture());
        return captor.getValue();
    }

    private static Csvim csvim(String importInto) {
        Csvim csvim = new Csvim();
        csvim.setKey("demo");
        csvim.setImportInto(importInto);
        csvim.setFiles(List.of(new CsvFile()));
        return csvim;
    }
}
