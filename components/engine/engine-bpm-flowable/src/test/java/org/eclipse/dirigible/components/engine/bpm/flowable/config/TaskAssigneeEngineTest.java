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

import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * A user's assigned tasks are those carrying their login as signed in (a claim records it) or its
 * canonical form (an assignment to a record's owner records the stored identity value) - matched
 * exactly, so a task of another login that merely resembles it is not theirs.
 */
class TaskAssigneeEngineTest {

    private static final String TENANT = "assignee-test-tenant";

    private static ProcessEngine engine;

    private static TaskServiceImpl tasks;

    @BeforeAll
    static void startEngine() {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:task-assignee-test;DB_CLOSE_DELAY=-1");
        engine = configuration.buildProcessEngine();
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(TENANT);
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        tasks = new TaskServiceImpl(engine.getTaskService(), engine.getRuntimeService(), tenantContext,
                mock(FlowableArtefactsValidator.class));
        assign("Ann.Lee");
        assign("ann.lee");
        assign("ANN.LEE");
        assign("ann.leeds");
        assign("annXlee");
    }

    @AfterAll
    static void stopEngine() {
        if (engine != null) {
            engine.close();
        }
    }

    private static void assign(String assignee) {
        Task task = engine.getTaskService()
                          .newTask();
        task.setTenantId(TENANT);
        task.setAssignee(assignee);
        engine.getTaskService()
              .saveTask(task);
    }

    @Test
    void aLoginWithCapitalsHasItsClaimedTasksAndItsPersonallyAssignedOnes() {
        assertEquals(2, tasks.countTasksByAssignee("Ann.Lee"));
    }

    @Test
    void aLowerCaseLoginHasOnlyTheTasksAssignedExactlyToIt() {
        assertEquals(1, tasks.countTasksByAssignee("ann.lee"));
    }
}
