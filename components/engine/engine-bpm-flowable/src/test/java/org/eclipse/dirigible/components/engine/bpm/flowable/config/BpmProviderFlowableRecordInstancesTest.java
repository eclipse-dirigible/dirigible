/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.BpmProviderFlowable.RecordInstance;
import org.eclipse.dirigible.repository.api.IRepository;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The running instances a record event started, listed for the repair of their stamps (#9909): by
 * the locators they were started with, in the current tenant, all of them across pages.
 */
class BpmProviderFlowableRecordInstancesTest {

    private static final String TENANT_ID = "record-instances-tenant";
    private static final String OTHER_TENANT_ID = "record-instances-other-tenant";
    private static final String JDBC_URL = "jdbc:h2:mem:record-instances-test";
    private static final String PROCESS = "ApprovalFlow";
    private static final String LETTERS = "/services/java/letters/gen/letters/api/letter/LetterController";
    private static final String INVOICES = "/services/java/invoices/gen/invoices/api/invoice/InvoiceController";

    /** One more instance than a page holds, so the listing has to read a second one. */
    private static final int PAGED = 1001;

    private static final String PROCESS_XML = """
            <?xml version="1.0" encoding="UTF-8"?>
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="http://www.flowable.org/processdef">
              <process id="%s" name="Approval" isExecutable="true">
                <startEvent id="start"></startEvent>
                <userTask id="approve" name="Approve"></userTask>
                <endEvent id="end"></endEvent>
                <sequenceFlow id="flow_start_task" sourceRef="start" targetRef="approve"></sequenceFlow>
                <sequenceFlow id="flow_task_end" sourceRef="approve" targetRef="end"></sequenceFlow>
              </process>
            </definitions>
            """;

    private static ProcessEngine engine;
    private static BpmProviderFlowable bpmProvider;

    @BeforeAll
    static void startEngine() {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl(JDBC_URL + ";DB_CLOSE_DELAY=-1");
        engine = configuration.buildProcessEngine();
        for (String tenant : List.of(TENANT_ID, OTHER_TENANT_ID)) {
            engine.getRepositoryService()
                  .createDeployment()
                  .addString(PROCESS + ".bpmn20.xml", PROCESS_XML.formatted(PROCESS))
                  .tenantId(tenant)
                  .deploy();
        }
        TenantContext tenantContext = mock(TenantContext.class);
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(TENANT_ID);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        bpmProvider = new BpmProviderFlowable(mock(IRepository.class), tenantContext, mock(FlowableArtefactsValidator.class), engine);
    }

    @AfterAll
    static void stopEngine() {
        if (engine != null) {
            engine.close();
        }
    }

    @Test
    void theInstancesAreListedByTheirLocatorsInTheTenantAcrossPages() {
        String integerKey = start(TENANT_ID, LETTERS, 42);
        String longKey = start(TENANT_ID, INVOICES, 3_000_000_000L);
        // started before the JSON reader kept whole numbers whole
        String doubleKey = start(TENANT_ID, LETTERS, 43.0d);
        start(TENANT_ID, null, 44);
        start(OTHER_TENANT_ID, LETTERS, 45);
        for (int i = 0; i < PAGED; i++) {
            start(TENANT_ID, LETTERS, 1000 + i);
        }

        List<RecordInstance> listed = bpmProvider.getRecordInstances(PROCESS);

        assertEquals(PAGED + 3, listed.size(), "every instance with both locators in the tenant, past the first page");
        assertEquals(new RecordInstance(integerKey, LETTERS, "42"), listed.get(0));
        assertEquals(new RecordInstance(longKey, INVOICES, "3000000000"), listed.get(1));
        assertEquals(new RecordInstance(doubleKey, LETTERS, "43"), listed.get(2));
        assertEquals(listed.size(), listed.stream()
                                          .map(RecordInstance::processInstanceId)
                                          .distinct()
                                          .count(),
                "no instance is listed twice");
    }

    @Test
    void aKeyWithAFractionIsKeptAsItIs() {
        assertEquals("42", BpmProviderFlowable.recordKey(42.0d));
        assertEquals("0", BpmProviderFlowable.recordKey(0.0d));
        assertEquals("42.5", BpmProviderFlowable.recordKey(42.5d));
        assertEquals("O'Brien, 7", BpmProviderFlowable.recordKey("O'Brien, 7"));
    }

    private static String start(String tenant, String entityUrl, Object recordId) {
        Map<String, Object> variables = new HashMap<>();
        variables.put("__entityId", recordId);
        if (entityUrl != null) {
            variables.put("__entityUrl", entityUrl);
        }
        return engine.getRuntimeService()
                     .startProcessInstanceByKeyAndTenantId(PROCESS, variables, tenant)
                     .getId();
    }
}
