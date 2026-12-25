/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.synchronizer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.base.artefact.ArtefactPhase;
import org.eclipse.dirigible.components.base.artefact.topology.TopologyWrapper;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizerCallback;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.csvim.domain.CsvFile;
import org.eclipse.dirigible.components.data.csvim.domain.Csvim;
import org.eclipse.dirigible.components.data.csvim.guard.CsvimImportDecision;
import org.eclipse.dirigible.components.data.csvim.guard.CsvimImportGuard;
import org.eclipse.dirigible.components.data.csvim.guard.CsvimImportGuardRecord;
import org.eclipse.dirigible.components.data.csvim.guard.CsvimImportGuardRepository;
import org.eclipse.dirigible.components.data.csvim.pack.SeedPackImportService;
import org.eclipse.dirigible.components.data.csvim.processor.CsvimProcessor;
import org.eclipse.dirigible.components.data.csvim.service.CsvFileService;
import org.eclipse.dirigible.components.data.csvim.service.CsvimService;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * A csvim limited to empty tables is imported for a tenant until one import completed, and then
 * only when its content changes (#9570); so is a csvim without the limit (#9631). The decisions
 * live in a map in place of their table; every {@link #pass} is what the first synchronization of a
 * new process does with the artefact.
 */
class CsvimSynchronizerImportedOnceTest {

    private final Map<String, CsvimImportGuardRecord> rows = new HashMap<>();
    private final CsvimProcessor processor = mock(CsvimProcessor.class);
    private final TenantContext tenantContext = mock(TenantContext.class);
    private CsvimSynchronizer synchronizer;

    @BeforeEach
    void setUp() throws Exception {
        CsvimImportGuardRepository decisions = mock(CsvimImportGuardRepository.class);
        when(decisions.findByTenantIdAndCsvimKey(anyString(), anyString())).thenAnswer(
                call -> Optional.ofNullable(rows.get(call.getArgument(0))));
        when(decisions.save(any(CsvimImportGuardRecord.class))).thenAnswer(call -> {
            CsvimImportGuardRecord row = call.getArgument(0);
            rows.put(row.getTenantId(), row);
            return row;
        });
        when(tenantContext.isInitialized()).thenReturn(true);
        when(processor.allTablesEmpty(anyList(), isNull())).thenReturn(true);
        csv("1,one");

        synchronizer = new CsvimSynchronizer(mock(CsvimService.class), mock(DataSourcesManager.class), processor, "SystemDB",
                mock(CsvFileService.class), mock(SeedPackImportService.class),
                new CsvimImportGuard(decisions, processor, mock(CsvimService.class), tenantContext));
        SynchronizerCallback callback = mock(SynchronizerCallback.class);
        doAnswer(call -> {
            TopologyWrapper<?> wrapper = call.getArgument(1);
            wrapper.getArtefact()
                   .setLifecycle(call.getArgument(2));
            return null;
        }).when(callback)
          .registerState(any(), any(TopologyWrapper.class), any(ArtefactLifecycle.class));
        synchronizer.setCallback(callback);
    }

    @ParameterizedTest
    @EnumSource(value = ArtefactLifecycle.class, names = {"NEW", "CREATED", "UPDATED", "FAILED", "MODIFIED"})
    void anImportedCsvimIsNotImportedAgainWhateverLifecycleTheNextContainerFinds(ArtefactLifecycle lifecycle) throws Exception {
        assertTrue(pass("t1", demo(), ArtefactLifecycle.NEW));
        assertImports(1);

        assertTrue(pass("t1", demo(), lifecycle));

        assertImports(0);
    }

    @ParameterizedTest
    @EnumSource(value = ArtefactLifecycle.class, names = {"NEW", "MODIFIED"})
    void aChangedCsvIsImportedAlsoWhenItArrivesWithANewContainer(ArtefactLifecycle lifecycle) throws Exception {
        pass("t1", demo(), ArtefactLifecycle.NEW);
        assertImports(1);

        csv("1,one\n2,two");
        pass("t1", demo(), lifecycle);
        assertImports(1);

        pass("t1", demo(), ArtefactLifecycle.CREATED);
        assertImports(0);
    }

    @Test
    void aChangedCsvimIsImported() throws Exception {
        pass("t1", demo(), ArtefactLifecycle.NEW);
        assertImports(1);

        Csvim changed = demo();
        changed.setVersion("2");
        pass("t1", changed, ArtefactLifecycle.MODIFIED);

        assertImports(1);
    }

    @Test
    void aFailedImportIsCompletedAlthoughItsDecisionIsRecorded() throws Exception {
        doThrow(new IllegalStateException("refused")).when(processor)
                                                     .process(any(CsvFile.class), any(byte[].class), isNull());
        assertFalse(pass("t1", demo(), ArtefactLifecycle.NEW));
        assertImports(1);
        assertEquals(CsvimImportDecision.IMPORTED, rows.get("t1")
                                                       .getDecision());
        assertNull(rows.get("t1")
                       .getImportedChecksum());

        doNothing().when(processor)
                   .process(any(CsvFile.class), any(byte[].class), isNull());
        assertTrue(pass("t1", demo(), ArtefactLifecycle.FAILED));

        assertImports(1);
        assertNotNull(rows.get("t1")
                          .getImportedChecksum());
    }

    @Test
    void aFailedChangeIsCompletedAlthoughTheEarlierContentWasImported() throws Exception {
        pass("t1", demo(), ArtefactLifecycle.NEW);
        assertImports(1);
        csv("1,one\n2,two");
        doThrow(new IllegalStateException("refused")).when(processor)
                                                     .process(any(CsvFile.class), any(byte[].class), isNull());
        assertFalse(pass("t1", demo(), ArtefactLifecycle.MODIFIED));
        assertImports(1);

        doNothing().when(processor)
                   .process(any(CsvFile.class), any(byte[].class), isNull());
        assertTrue(pass("t1", demo(), ArtefactLifecycle.FAILED));

        assertImports(1);
    }

    @ParameterizedTest
    @EnumSource(value = ArtefactLifecycle.class, names = {"CREATED", "UPDATED"})
    void aTenantAnInterruptedPassDidNotReachIsCompletedAlthoughTheSharedRowReadsDone(ArtefactLifecycle shared) throws Exception {
        pass("t1", demo(), ArtefactLifecycle.NEW);
        pass("t2", demo(), ArtefactLifecycle.NEW);
        assertImports(2);
        csv("1,one\n2,two");
        pass("t1", demo(), ArtefactLifecycle.MODIFIED);
        assertImports(1);

        // the process ended here; the next one finds the state t1 left on the row
        pass("t1", demo(), shared);
        assertImports(0);
        pass("t2", demo(), shared);
        assertImports(1);
    }

    @Test
    void aTenantProvisionedLaterGetsItsDecisionAndItsImport() throws Exception {
        pass("t1", demo(), ArtefactLifecycle.NEW);
        assertImports(1);

        pass("t2", demo(), ArtefactLifecycle.NEW);

        assertImports(1);
        assertEquals(CsvimImportDecision.IMPORTED, rows.get("t2")
                                                       .getDecision());
    }

    @ParameterizedTest
    @EnumSource(value = ArtefactLifecycle.class, names = {"CREATED", "UPDATED"})
    void aDecisionOfAnEarlierVersionIsImportedOnceMoreAndThenLeftAlone(ArtefactLifecycle lifecycle) throws Exception {
        pass("t1", demo(), ArtefactLifecycle.NEW);
        assertImports(1);
        withoutChecksum("t1");

        pass("t1", demo(), lifecycle);
        assertImports(1);

        pass("t1", demo(), lifecycle);
        assertImports(0);
    }

    @Test
    void aCsvimWithoutTheGuardIsAlsoImportedOnceUntilItChanges() throws Exception {
        Csvim seed = demo();
        seed.setImportInto(null);
        pass("t1", seed, ArtefactLifecycle.NEW);
        assertImports(1);
        assertEquals(CsvimImportDecision.IMPORTED, rows.get("t1")
                                                       .getDecision());

        pass("t1", seed, ArtefactLifecycle.CREATED);
        assertImports(0);
        pass("t1", seed, ArtefactLifecycle.UPDATED);
        assertImports(0);

        csv("1,one\n2,two");
        pass("t1", seed, ArtefactLifecycle.CREATED);
        assertImports(1);
        pass("t2", seed, ArtefactLifecycle.CREATED);
        assertImports(1);
        verify(processor, never()).allTablesEmpty(anyList(), any());
    }

    /** Completes the artefact for one tenant in the phases of a pass that change data. */
    private boolean pass(String tenantId, Csvim csvim, ArtefactLifecycle lifecycle) {
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(tenantId);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        csvim.setLifecycle(lifecycle);
        TopologyWrapper<Csvim> wrapper = new TopologyWrapper<>(csvim, new HashMap<>(), synchronizer);
        return synchronizer.completeImpl(wrapper, ArtefactPhase.CREATE) && synchronizer.completeImpl(wrapper, ArtefactPhase.UPDATE);
    }

    private void assertImports(int count) throws Exception {
        verify(processor, count == 0 ? never() : times(count)).process(any(CsvFile.class), any(byte[].class), isNull());
        clearInvocations(processor);
    }

    private void csv(String records) throws Exception {
        when(processor.contentOf(any(CsvFile.class))).thenReturn(("ID,NAME\n" + records).getBytes(StandardCharsets.UTF_8));
    }

    /** Puts the row back to what a version that recorded no checksum wrote. */
    private void withoutChecksum(String tenantId) {
        ReflectionTestUtils.setField(rows.get(tenantId), "importedChecksum", null);
    }

    private static Csvim demo() {
        CsvFile file = new CsvFile();
        file.setTable("DEMO");
        file.setSchema("PUBLIC");
        file.setFile("/project/demo.csv");
        Csvim csvim = new Csvim();
        csvim.setKey("demo");
        csvim.setLocation("/project/demo.csvim");
        csvim.setImportInto(CsvimImportGuard.EMPTY_TABLES);
        csvim.setFiles(List.of(file));
        return csvim;
    }
}
