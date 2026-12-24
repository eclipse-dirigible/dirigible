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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.eclipse.dirigible.components.api.security.ActAsFacade;
import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.PrincipalType;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.task.api.Task;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

/**
 * A task action asks the engine about the ONE task acted on (issue #9241), against a real Flowable
 * engine: the answer is the one the caller's listing gives (offered to a role, to the user as
 * candidate, assigned to the user; not when claimed by another, addressed to others, or of another
 * tenant), and the statements and rows it takes do not grow with the open tasks addressed to the
 * caller. Before, every claim and completion listed all of them to look one id up - 1.2 s at 30 640
 * open tasks.
 */
class TaskAddressedToCallerEngineTest {

    private static final String TENANT = "addressed-test-tenant";

    private static final String USER = "ann";

    static final AtomicInteger STATEMENTS = new AtomicInteger();

    static final AtomicInteger ROWS = new AtomicInteger();

    private static ProcessEngine engine;

    private static TaskServiceImpl tasks;

    private MockedStatic<UserFacade> user;

    private MockedStatic<ActAsFacade> actAs;

    @BeforeAll
    static void startEngine() {
        JdbcDataSource h2 = new JdbcDataSource();
        h2.setURL("jdbc:h2:mem:task-addressed-test;DB_CLOSE_DELAY=-1");
        h2.setUser("sa");
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setDataSource(counting(h2));
        engine = configuration.buildProcessEngine();
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn(TENANT);
        TenantContext tenantContext = mock(TenantContext.class);
        when(tenantContext.getCurrentTenant()).thenReturn(tenant);
        tasks = new TaskServiceImpl(engine.getTaskService(), engine.getRuntimeService(), tenantContext,
                mock(FlowableArtefactsValidator.class));
    }

    @AfterAll
    static void stopEngine() {
        if (engine != null) {
            engine.close();
        }
    }

    @BeforeEach
    void signIn() {
        user = mockStatic(UserFacade.class);
        user.when(UserFacade::getUserRoles)
            .thenReturn(List.of("Approver"));
        user.when(UserFacade::getName)
            .thenReturn(USER);
        actAs = mockStatic(ActAsFacade.class);
        actAs.when(ActAsFacade::effectiveUser)
             .thenReturn(USER);
    }

    @AfterEach
    void signOut() {
        actAs.close();
        user.close();
    }

    @Test
    void aTaskOfferedToTheCallersRoleIsAddressed() {
        assertTrue(tasks.isTaskAddressedToCaller(task(TENANT, null, "Approver", null)));
    }

    @Test
    void aTaskOfferedToTheCallerAsCandidateUserIsAddressed() {
        assertTrue(tasks.isTaskAddressedToCaller(task(TENANT, null, null, USER)));
    }

    @Test
    void aTaskAssignedToTheCallerIsAddressed() {
        assertTrue(tasks.isTaskAddressedToCaller(task(TENANT, USER, null, null)));
    }

    @Test
    void aTaskOfTheCallersRoleClaimedByAnotherIsNot() {
        assertFalse(tasks.isTaskAddressedToCaller(task(TENANT, "bob", "Approver", null)));
    }

    @Test
    void aTaskOfferedToAnotherRoleOnlyIsNot() {
        assertFalse(tasks.isTaskAddressedToCaller(task(TENANT, null, "Accountant", null)));
    }

    @Test
    void aTaskOfAnotherTenantIsNot() {
        assertFalse(tasks.isTaskAddressedToCaller(task("another-tenant", null, "Approver", null)));
    }

    @Test
    void anUnknownTaskIsNot() {
        assertFalse(tasks.isTaskAddressedToCaller("no-such-task"));
    }

    @Test
    void aCallerWithoutRolesHasNoTasksAsInTheListing() {
        String id = task(TENANT, USER, null, null);
        user.when(UserFacade::getUserRoles)
            .thenReturn(List.of());

        assertFalse(tasks.isTaskAddressedToCaller(id));
    }

    @Test
    void oneAnswerReadsTheSameStatementsAndRowsWhateverTheOpenTasksOfTheCaller() {
        String assigned = task(TENANT, USER, null, null);
        String offered = task(TENANT, null, "Approver", null);
        for (int i = 0; i < 10; i++) {
            task(TENANT, null, "Approver", null);
            task(TENANT, USER, null, null);
        }
        int[] few = costOf(assigned, offered);

        for (int i = 0; i < 1000; i++) {
            task(TENANT, null, "Approver", null);
            task(TENANT, USER, null, null);
        }
        int[] many = costOf(assigned, offered);

        assertTrue(tasks.findTasks(PrincipalType.ASSIGNEE)
                        .size() > 1000,
                "the caller does hold the open tasks");
        assertEquals(few[0], many[0], "statements, with 22 and with 2 022 open tasks addressed to the caller");
        assertEquals(few[1], many[1], "rows read, with 22 and with 2 022 open tasks addressed to the caller");
    }

    /** The statements and the rows the answers about the two tasks take. */
    private static int[] costOf(String... taskIds) {
        STATEMENTS.set(0);
        ROWS.set(0);
        for (String taskId : taskIds) {
            assertTrue(tasks.isTaskAddressedToCaller(taskId));
        }
        return new int[] {STATEMENTS.get(), ROWS.get()};
    }

    private static String task(String tenant, String assignee, String candidateGroup, String candidateUser) {
        Task task = engine.getTaskService()
                          .newTask();
        task.setTenantId(tenant);
        task.setAssignee(assignee);
        engine.getTaskService()
              .saveTask(task);
        if (candidateGroup != null) {
            engine.getTaskService()
                  .addCandidateGroup(task.getId(), candidateGroup);
        }
        if (candidateUser != null) {
            engine.getTaskService()
                  .addCandidateUser(task.getId(), candidateUser);
        }
        return task.getId();
    }

    /**
     * A data source whose connections count every statement they prepare and every row their result
     * sets hand out.
     */
    static DataSource counting(DataSource target) {
        return wrap(target, DataSource.class);
    }

    private static <T> T wrap(Object target, Class<T> type) {
        InvocationHandler handler = (proxy, method, args) -> {
            String name = method.getName();
            if (name.startsWith("prepare") || name.equals("createStatement")) {
                STATEMENTS.incrementAndGet();
            }
            Object result = invoke(target, method, args);
            if (type == ResultSet.class && name.equals("next") && Boolean.TRUE.equals(result)) {
                ROWS.incrementAndGet();
            }
            if (result instanceof ResultSet resultSet && type != ResultSet.class) {
                return wrap(resultSet, ResultSet.class);
            }
            if (result instanceof PreparedStatement statement) {
                return wrap(statement, PreparedStatement.class);
            }
            if (result instanceof Statement statement) {
                return wrap(statement, Statement.class);
            }
            if (result instanceof Connection connection) {
                return wrap(connection, Connection.class);
            }
            return result;
        };
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    private static Object invoke(Object target, java.lang.reflect.Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
