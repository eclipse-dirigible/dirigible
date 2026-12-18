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
import org.eclipse.dirigible.components.data.csvim.service.CsvimService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * A csvim limited to empty tables decides once per tenant (#9323), and the decision is final.
 */
class CsvimImportGuardTest {

    private final CsvimImportGuardRepository decisions = mock(CsvimImportGuardRepository.class);
    private final CsvimProcessor processor = mock(CsvimProcessor.class);
    private final CsvimService csvimService = mock(CsvimService.class);
    private final TenantContext tenantContext = mock(TenantContext.class);
    private final CsvimImportGuard guard = new CsvimImportGuard(decisions, processor, csvimService, tenantContext);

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
        when(processor.allTablesEmpty(anyList(), isNull())).thenReturn(true);

        assertTrue(guard.admits(csvim("emptyTables")));

        assertEquals(CsvimImportDecision.IMPORTED, saved().getDecision());
    }

    @Test
    void aTableWithRowsSkipsTheCsvimAndTheDecisionIsRecorded() throws Exception {
        when(processor.allTablesEmpty(anyList(), isNull())).thenReturn(false);

        assertFalse(guard.admits(csvim("emptyTables")));

        assertEquals(CsvimImportDecision.SKIPPED, saved().getDecision());
    }

    @Test
    void aSkippedCsvimStaysSkippedAfterTheTablesAreEmptiedAgain() throws Exception {
        when(decisions.findByTenantIdAndCsvimKey("t1", "demo")).thenReturn(
                Optional.of(new CsvimImportGuardRecord("t1", "demo", CsvimImportDecision.SKIPPED, java.time.Instant.now())));

        assertFalse(guard.admits(csvim("emptyTables")));

        verify(processor, never()).allTablesEmpty(anyList(), any());
    }

    @Test
    void anImportedCsvimIsImportedAgainWhateverTheTablesHold() throws Exception {
        when(decisions.findByTenantIdAndCsvimKey("t1", "demo")).thenReturn(
                Optional.of(new CsvimImportGuardRecord("t1", "demo", CsvimImportDecision.IMPORTED, java.time.Instant.now())));

        assertTrue(guard.admits(csvim("emptyTables")));

        verify(processor, never()).allTablesEmpty(anyList(), any());
    }

    @Test
    void aListedTableWithTheTenantsOwnRowsSkipsTheCsvim() throws Exception {
        Csvim child = childListing("CUSTOMERS_CUSTOMER");
        Csvim parent = parentInto("CUSTOMERS_CUSTOMER", "emptyTables");
        when(csvimService.getAll()).thenReturn(List.of(child, parent));
        when(decisions.findByTenantIdAndCsvimKey("t1", "parent")).thenReturn(Optional.of(decided("parent", CsvimImportDecision.SKIPPED)));

        assertFalse(guard.admits(child));

        assertEquals(CsvimImportDecision.SKIPPED, saved().getDecision());
    }

    @Test
    void aListedTableFilledByAnAdmittedParentCsvimDoesNotSkipTheChildSynchronizedAfterIt() throws Exception {
        Csvim child = childListing("CUSTOMERS_CUSTOMER");
        Csvim parent = parentInto("CUSTOMERS_CUSTOMER", "emptyTables");
        when(csvimService.getAll()).thenReturn(List.of(child, parent));
        when(decisions.findByTenantIdAndCsvimKey("t1", "parent")).thenReturn(Optional.of(decided("parent", CsvimImportDecision.IMPORTED)));

        assertTrue(guard.admits(child));

        assertEquals(CsvimImportDecision.IMPORTED, saved().getDecision());
    }

    @Test
    void aListedTableWithRowsOfACsvimNotYetDecidedSkipsTheCsvim() throws Exception {
        Csvim child = childListing("CUSTOMERS_CUSTOMER");
        when(csvimService.getAll()).thenReturn(List.of(child, parentInto("CUSTOMERS_CUSTOMER", "emptyTables")));
        when(decisions.findByTenantIdAndCsvimKey("t1", "parent")).thenReturn(Optional.empty());

        assertFalse(guard.admits(child));
    }

    @Test
    void aListedTableFilledByACsvimWithoutTheGuardSkipsTheCsvim() throws Exception {
        Csvim child = childListing("CUSTOMERS_CUSTOMER");
        when(csvimService.getAll()).thenReturn(List.of(child, parentInto("CUSTOMERS_CUSTOMER", null)));
        when(decisions.findByTenantIdAndCsvimKey("t1", "parent")).thenReturn(Optional.of(decided("parent", CsvimImportDecision.IMPORTED)));

        assertFalse(guard.admits(child));
    }

    @Test
    void anAdmittedCsvimOfAnotherTableOrDataSourceDoesNotExcuseAListedTable() throws Exception {
        Csvim child = childListing("CUSTOMERS_CUSTOMER");
        Csvim otherTable = parentInto("STORES_STORE", "emptyTables");
        Csvim otherDataSource = parentInto("CUSTOMERS_CUSTOMER", "emptyTables");
        otherDataSource.setKey("elsewhere");
        otherDataSource.setDatasource("Other");
        when(processor.isSameDataSource(isNull(), eq("Other"))).thenReturn(false);
        when(csvimService.getAll()).thenReturn(List.of(child, otherTable, otherDataSource));
        when(decisions.findByTenantIdAndCsvimKey("t1", "parent")).thenReturn(Optional.of(decided("parent", CsvimImportDecision.IMPORTED)));
        when(decisions.findByTenantIdAndCsvimKey("t1", "elsewhere")).thenReturn(
                Optional.of(decided("elsewhere", CsvimImportDecision.IMPORTED)));

        assertFalse(guard.admits(child));
    }

    @Test
    void theOwnTablesAreCheckedBeforeTheListedOnes() throws Exception {
        when(processor.allTablesEmpty(anyList(), isNull())).thenReturn(false);
        Csvim child = csvim("emptyTables");
        child.setAlsoEmpty(new String[] {"CUSTOMERS_CUSTOMER"});

        assertFalse(guard.admits(child));

        verify(processor, never()).listedTablesWithRows(anyList(), any(), any());
    }

    private Csvim childListing(String table) throws Exception {
        Csvim child = csvim("emptyTables");
        child.setAlsoEmpty(new String[] {table});
        when(processor.allTablesEmpty(anyList(), isNull())).thenReturn(true);
        when(processor.listedTablesWithRows(anyList(), eq(new String[] {table}), isNull())).thenReturn(List.of(table));
        when(processor.isSameDataSource(isNull(), isNull())).thenReturn(true);
        return child;
    }

    private static Csvim parentInto(String table, String importInto) {
        CsvFile file = new CsvFile();
        file.setTable(table);
        Csvim parent = new Csvim();
        parent.setKey("parent");
        parent.setImportInto(importInto);
        parent.setFiles(List.of(file));
        return parent;
    }

    private static CsvimImportGuardRecord decided(String key, CsvimImportDecision decision) {
        return new CsvimImportGuardRecord("t1", key, decision, java.time.Instant.now());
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
