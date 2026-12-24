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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.PrincipalType;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.identitylink.api.IdentityLinkInfo;
import org.flowable.task.api.Task;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * The Inbox's paged listing against a REAL Flowable engine (issue #7977): a page of a
 * candidate-group inbox, with every task's process variables AND identity links joined into the one
 * query, must hold exactly the page's tasks - each with its own variables and its own links - in a
 * stable newest-first order. A joined query that paged over joined ROWS instead of tasks would
 * return fewer tasks than asked, or split one task's variables across pages; only the engine itself
 * can show it does not.
 * <p>
 * And what a page costs (issue #9346): the variables joined into the page query multiplied with the
 * identity links, a row per variable TIMES per link for every task. They are read apart now, so the
 * page is two statements and a row per link plus a row per variable, whatever its size.
 */
class TaskListingPagingEngineTest {

    private static final String PROCESS_XML =
            """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                      <process id="approve" name="Approve" isExecutable="true">
                        <startEvent id="start"></startEvent>
                        <userTask id="approveTask" name="Approve" flowable:candidateGroups="Approver,Owner,User"></userTask>
                        <endEvent id="end"></endEvent>
                        <sequenceFlow id="flow_start_task" sourceRef="start" targetRef="approveTask"></sequenceFlow>
                        <sequenceFlow id="flow_task_end" sourceRef="approveTask" targetRef="end"></sequenceFlow>
                      </process>
                    </definitions>
                    """;

    private static final int INSTANCES = 35;

    private static final String TENANT = "listing-test-tenant";

    /** The identity links of every task: its three candidate groups. */
    private static final int LINKS = 3;

    /** The process variables of every instance - see {@link #variables(int)}. */
    private static final int VARIABLES = 5;

    private static ProcessEngine engine;

    private static TaskServiceImpl tasks;

    private MockedStatic<UserFacade> user;

    @BeforeAll
    static void startEngine() {
        JdbcDataSource h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:task-listing-paging-test;DB_CLOSE_DELAY=-1");
        h2.setUser("sa");
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setDataSource(TaskAddressedToCallerEngineTest.counting(h2));
        engine = configuration.buildProcessEngine();
        engine.getRepositoryService()
              .createDeployment()
              .tenantId(TENANT)
              .addString("approve.bpmn20.xml", PROCESS_XML)
              .deploy();
        // one open task per instance, each instance with several variables - the joined query has many
        // rows per task, which is exactly what row-paging would get wrong
        for (int i = 0; i < INSTANCES; i++) {
            engine.getRuntimeService()
                  .startProcessInstanceByKeyAndTenantId("approve", String.valueOf(i), variables(i), TENANT);
        }
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(TENANT);
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        tasks = new TaskServiceImpl(engine.getTaskService(), engine.getRuntimeService(), tenantContext,
                mock(FlowableArtefactsValidator.class));
    }

    @BeforeEach
    void signIn() {
        user = mockStatic(UserFacade.class);
        user.when(UserFacade::getUserRoles)
            .thenReturn(List.of("Owner", "User"));
        user.when(UserFacade::getName)
            .thenReturn("ann");
    }

    @AfterEach
    void signOut() {
        user.close();
    }

    @AfterAll
    static void stopEngine() {
        if (engine != null) {
            engine.close();
        }
    }

    private static Map<String, Object> variables(int id) {
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("__entityUrl", "/services/java/billing/gen/billing/api/sales_invoice/SalesInvoiceController");
        variables.put("__entityId", id);
        variables.put("__subjectFields", "Number:text,Total:number");
        variables.put("Customer", "customer-" + id);
        variables.put("Total", id * 10);
        return variables;
    }

    /** A page of the caller's candidate-group inbox, as the Inbox endpoint asks for it. */
    private static List<Task> page(int offset, int limit) {
        return tasks.findTasksWithProcessVariables(PrincipalType.CANDIDATE_GROUPS, offset, limit);
    }

    @Test
    void aPageHoldsExactlyItsTasksEachWithItsOwnVariablesAndLinks() {
        List<Task> page = page(0, 10);

        assertEquals(10, page.size(), "a page of 10 is 10 tasks, not 10 joined rows");
        for (Task task : page) {
            Map<String, Object> variables = task.getProcessVariables();
            assertEquals(VARIABLES, variables.size(), "every variable of the task's own instance is loaded");
            String businessKey = engine.getRuntimeService()
                                       .createProcessInstanceQuery()
                                       .processInstanceId(task.getProcessInstanceId())
                                       .singleResult()
                                       .getBusinessKey();
            assertEquals(businessKey, String.valueOf(variables.get("__entityId")), "the variables are the task's own instance's");
            Set<String> groups = task.getIdentityLinks()
                                     .stream()
                                     .map(IdentityLinkInfo::getGroupId)
                                     .collect(Collectors.toSet());
            assertEquals(Set.of("Approver", "Owner", "User"), groups, "the identity links ride the query");
        }
    }

    @Test
    void thePagesCoverTheInboxOnceWithNoOverlap() {
        Set<String> seen = new HashSet<>();
        int pages = 0;
        for (int offset = 0; offset < INSTANCES; offset += 10) {
            List<Task> page = page(offset, 10);
            page.forEach(task -> assertTrue(seen.add(task.getId()), "task " + task.getId() + " is on two pages"));
            pages++;
        }
        assertEquals(INSTANCES, seen.size(), "every open task is on exactly one page");
        assertEquals(4, pages);
        assertEquals(INSTANCES, tasks.countTasks(PrincipalType.CANDIDATE_GROUPS), "the count the X-Total-Count header carries");
    }

    /** The instances of a page come back from ONE query by id. */
    @Test
    void theInstancesOfAPageAreReadTogether() {
        List<Task> page = page(0, 10);
        Set<String> ids = page.stream()
                              .map(Task::getProcessInstanceId)
                              .collect(Collectors.toSet());

        List<ProcessInstance> instances = engine.getRuntimeService()
                                                .createProcessInstanceQuery()
                                                .processInstanceIds(ids)
                                                .list();

        assertEquals(ids, instances.stream()
                                   .map(ProcessInstance::getId)
                                   .collect(Collectors.toSet()));
    }

    /**
     * A page costs the page query and one variable read, and a row per identity link plus a row per
     * variable of each task - never their product, never a read per task. Joined into one query, a page
     * of 10 here read 10 x 5 x 3 = 150 rows; a page of 1 000 tasks with 31 variables and two candidate
     * groups, ~62 000 (issue #9346).
     */
    @Test
    void aPageCostsTwoStatementsAndARowPerLinkPlusARowPerVariable() {
        int[] small = costOfPage(10);
        int[] large = costOfPage(30);

        assertEquals(10 * (LINKS + VARIABLES), small[1], "rows read for a page of 10");
        assertEquals(30 * (LINKS + VARIABLES), large[1], "rows read for a page of 30");
        assertEquals(2, small[0], "the page query and the one variable read");
        assertEquals(small[0], large[0], "the statements do not grow with the page - no read per task");
    }

    /** The statements and the rows a page of the given size takes. */
    private static int[] costOfPage(int size) {
        TaskAddressedToCallerEngineTest.STATEMENTS.set(0);
        TaskAddressedToCallerEngineTest.ROWS.set(0);
        assertEquals(size, page(0, size).size());
        return new int[] {TaskAddressedToCallerEngineTest.STATEMENTS.get(), TaskAddressedToCallerEngineTest.ROWS.get()};
    }
}
