/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.flowable.engine.ProcessEngine;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.engine.runtime.ProcessInstanceQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Only a complete export that still runs goes on while its tenant is suspended - with the schema
 * export it called. An owner's export is the tenant's own work and stops with it.
 */
class TenantExportRunsWhileSuspendedTest {

    private static final String ACME = "acme";
    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");

    private TenantExportRepository exports;
    private ProcessInstanceQuery calledBy;
    private TenantExportRunsWhileSuspended exemption;

    @BeforeEach
    void setUp() {
        exports = mock(TenantExportRepository.class);
        calledBy = mock(ProcessInstanceQuery.class, RETURNS_SELF);
        when(calledBy.list()).thenReturn(List.of());
        RuntimeService runtime = mock(RuntimeService.class);
        when(runtime.createProcessInstanceQuery()).thenReturn(calledBy);
        ProcessEngine engine = mock(ProcessEngine.class);
        when(engine.getRuntimeService()).thenReturn(runtime);
        exemption = new TenantExportRunsWhileSuspended(exports, engine);
    }

    @Test
    void aRunningCompleteExportGoesOnWithTheSchemaExportItCalled() {
        TenantExport copy = export(TenantExportProfile.COMPLETE, TenantExportStatus.RUNNING, "copy");
        ProcessInstance schemaExport = mock(ProcessInstance.class);
        when(schemaExport.getId()).thenReturn("copy-schema");
        when(calledBy.list()).thenReturn(List.of(schemaExport));
        when(exports.findByTenantIdOrderByRequestedAtDescIdDesc(ACME)).thenReturn(List.of(copy));

        assertEquals(Set.of("copy", "copy-schema"), exemption.processInstanceIds(ACME));
        verify(calledBy, never()).processInstanceBusinessKey(anyString());
    }

    /**
     * Before the export saved its instance's id, the instance is found by the business key it was
     * started with, the export's id (#9877).
     */
    @Test
    void aCompleteExportThatIsStartingGoesOnByItsBusinessKey() {
        TenantExport starting = export(TenantExportProfile.COMPLETE, TenantExportStatus.REQUESTED, null);
        starting.setId(7L);
        when(exports.findByTenantIdOrderByRequestedAtDescIdDesc(ACME)).thenReturn(List.of(starting));
        ProcessInstance started = mock(ProcessInstance.class);
        when(started.getId()).thenReturn("starting");
        when(calledBy.list()).thenReturn(List.of(started), List.of());

        assertEquals(Set.of("starting"), exemption.processInstanceIds(ACME));
        verify(calledBy).processInstanceTenantId(ACME);
        verify(calledBy).processDefinitionKey(TenantExportProcess.KEY);
        verify(calledBy).processInstanceBusinessKey("7");
    }

    @Test
    void anOwnersExportAndAnEndedOneStopWithTheTenant() {
        when(exports.findByTenantIdOrderByRequestedAtDescIdDesc(anyString())).thenReturn(
                List.of(export(TenantExportProfile.APPLICATION, TenantExportStatus.RUNNING, "owners"),
                        export(TenantExportProfile.COMPLETE, TenantExportStatus.COMPLETED, "ended"),
                        export(TenantExportProfile.COMPLETE, TenantExportStatus.REQUESTED, null)));

        assertEquals(Set.of(), exemption.processInstanceIds(ACME));
    }

    private static TenantExport export(TenantExportProfile profile, TenantExportStatus status, String processInstanceId) {
        TenantExport export = new TenantExport(ACME, "somebody", NOW, profile);
        export.setStatus(status);
        export.setProcessInstanceId(processInstanceId);
        return export;
    }
}
