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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.ibatis.exceptions.PersistenceException;
import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.h2.api.Trigger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * A tenant is suspended while its processes run, so the suspension of an instance can meet the
 * transaction of one of its jobs. The two lock the same rows in opposite orders: the database rolls
 * one of them back, and when that is the suspension, the platform repeats it - the caller hears
 * nothing of it (#9688). The engine is a real in-memory Flowable.
 */
@Timeout(60)
class BpmTenantSuspensionConcurrencyTest {

    private static final String URL = "jdbc:h2:mem:tenant-suspension-concurrency-test;DB_CLOSE_DELAY=-1";
    private static final String ACME = "acme";

    private static ProcessEngine engine;

    private ProcessEngine spied;
    private RuntimeService runtime;
    private BpmTenantSuspension suspension;

    @BeforeAll
    static void startEngine() throws SQLException {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl(URL);
        engine = configuration.buildProcessEngine();
        engine.getRepositoryService()
              .createDeployment()
              .addString("reminder.bpmn20.xml", BpmTenantSuspensionTest.PROCESS_XML)
              .tenantId(ACME)
              .deploy();
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TRIGGER EXECUTION_UPDATED AFTER UPDATE ON ACT_RU_EXECUTION FOR EACH ROW CALL '"
                    + ExecutionUpdated.class.getName() + "'");
        }
    }

    @AfterAll
    static void stopEngine() {
        engine.close();
    }

    @BeforeEach
    void setUp() {
        runtime = spy(engine.getRuntimeService());
        spied = mock(ProcessEngine.class, delegatesTo(engine));
        when(spied.getRuntimeService()).thenReturn(runtime);
        suspension = new BpmTenantSuspension(spied, BpmTenantSuspensionTest.suspendedTenants(), List.of());
    }

    @AfterEach
    void cancelInstances() {
        ExecutionUpdated.ACTION.set(null);
        engine.getRuntimeService()
              .createProcessInstanceQuery()
              .list()
              .forEach(instance -> engine.getRuntimeService()
                                         .deleteProcessInstance(instance.getId(), "test cleanup"));
    }

    /**
     * A deadlock of the database's own: another transaction holds the instance's timer and waits for
     * its execution, which the suspension has just changed; then the suspension asks for the timer.
     */
    @Test
    void aSuspensionTheDatabaseRolledBackToBreakADeadlockIsRepeated() throws Exception {
        ProcessInstance instance = start();
        try (Connection job = connect();
                PreparedStatement lock =
                        job.prepareStatement("SELECT ID_ FROM ACT_RU_TIMER_JOB WHERE PROCESS_INSTANCE_ID_ = ? FOR UPDATE")) {
            job.setAutoCommit(false);
            lock.setString(1, instance.getId());
            assertTrue(lock.executeQuery()
                           .next());
            AtomicReference<CompletableFuture<Void>> rival = new AtomicReference<>();
            ExecutionUpdated.ACTION.set(() -> {
                rival.set(CompletableFuture.runAsync(() -> renameAndCommit(job, instance)));
                awaitABlockedSession();
            });

            suspension.suspend(ACME);

            rival.get()
                 .join();
        }

        verify(runtime, times(2)).suspendProcessInstanceById(instance.getId());
        assertSuspendedWithItsTimer(instance);
        assertEquals("the job was here", read(instance).getName(), "the transaction that won is kept");
    }

    @Test
    void aSuspensionThatLostTheOptimisticLockIsRepeated() {
        ProcessInstance instance = start();
        doThrow(lostLock()).doThrow(refused("40P01"))
                           .doCallRealMethod()
                           .when(runtime)
                           .suspendProcessInstanceById(instance.getId());

        suspension.suspend(ACME);

        assertSuspendedWithItsTimer(instance);
    }

    /** A step ended and its execution went, while the suspension was moving the step's job. */
    @Test
    void aSuspensionThatMovedAJobOfAGoneExecutionIsRepeated() {
        ProcessInstance instance = start();
        doThrow(refused("23503")).doThrow(refused("23506"))
                                 .doCallRealMethod()
                                 .when(runtime)
                                 .suspendProcessInstanceById(instance.getId());

        suspension.suspend(ACME);

        assertSuspendedWithItsTimer(instance);
    }

    @Test
    void anInstanceThatEndedMeanwhileIsNothingToSuspend() {
        ProcessInstance ending = start();
        ProcessInstance other = start();
        afterTheListing(() -> engine.getRuntimeService()
                                    .deleteProcessInstance(ending.getId(), "it ended"));

        assertDoesNotThrow(() -> suspension.suspend(ACME));

        assertNull(read(ending));
        assertSuspendedWithItsTimer(other);
    }

    /** Two calls suspend the tenant at once - the caller repeated one that had not answered yet. */
    @Test
    void anInstanceAnotherCallSuspendedMeanwhileIsDone() {
        ProcessInstance instance = start();
        afterTheListing(() -> engine.getRuntimeService()
                                    .suspendProcessInstanceById(instance.getId()));

        suspension.suspend(ACME);

        verify(runtime, never()).suspendProcessInstanceById(instance.getId());
        assertSuspendedWithItsTimer(instance);
    }

    @Test
    void theRepeatsAreBounded() {
        ProcessInstance instance = start();
        PersistenceException deadlock = refused("40P01");
        doThrow(deadlock).when(runtime)
                         .suspendProcessInstanceById(anyString());

        assertSame(deadlock, assertThrows(PersistenceException.class, () -> suspension.suspend(ACME)));

        verify(runtime, times(BpmProviderFlowable.CONCURRENT_TRANSACTION_ATTEMPTS)).suspendProcessInstanceById(instance.getId());
    }

    @Test
    void anyOtherFailureIsNotRepeated() {
        ProcessInstance instance = start();
        PersistenceException lockTimeout = refused("55P03");
        doThrow(lockTimeout).when(runtime)
                            .suspendProcessInstanceById(anyString());

        assertSame(lockTimeout, assertThrows(PersistenceException.class, () -> suspension.suspend(ACME)));

        verify(runtime, times(1)).suspendProcessInstanceById(instance.getId());
        assertFalse(read(instance).isSuspended());
    }

    @Test
    void aResumeIsRepeatedTheSameWay() {
        ProcessInstance instance = start();
        suspension.suspend(ACME);
        doThrow(refused("40P01")).doCallRealMethod()
                                 .when(runtime)
                                 .activateProcessInstanceById(instance.getId());

        suspension.resume(ACME);

        assertFalse(read(instance).isSuspended());
        verify(runtime, times(2)).activateProcessInstanceById(instance.getId());
        verify(runtime, never()).deleteProcessInstance(anyString(), anyString());
    }

    /** The exemptions are asked for once the active instances have been listed. */
    private void afterTheListing(Runnable meanwhile) {
        AtomicReference<Runnable> once = new AtomicReference<>(meanwhile);
        suspension = new BpmTenantSuspension(spied, BpmTenantSuspensionTest.suspendedTenants(), List.of(tenantId -> {
            Runnable action = once.getAndSet(null);
            if (action != null) {
                action.run();
            }
            return Set.of();
        }));
    }

    private static ProcessInstance start() {
        return engine.getRuntimeService()
                     .startProcessInstanceByKeyAndTenantId(BpmTenantSuspensionTest.PROCESS_KEY, null, Map.of(), ACME);
    }

    private static ProcessInstance read(ProcessInstance instance) {
        return engine.getRuntimeService()
                     .createProcessInstanceQuery()
                     .processInstanceId(instance.getId())
                     .singleResult();
    }

    private static void assertSuspendedWithItsTimer(ProcessInstance instance) {
        assertTrue(read(instance).isSuspended());
        assertEquals(0, engine.getManagementService()
                              .createTimerJobQuery()
                              .processInstanceId(instance.getId())
                              .count());
        assertEquals(1, engine.getManagementService()
                              .createSuspendedJobQuery()
                              .processInstanceId(instance.getId())
                              .count());
    }

    private static void renameAndCommit(Connection connection, ProcessInstance instance) {
        try (PreparedStatement update =
                connection.prepareStatement("UPDATE ACT_RU_EXECUTION SET NAME_ = 'the job was here' WHERE ID_ = ?")) {
            update.setString(1, instance.getId());
            update.executeUpdate();
            connection.commit();
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void awaitABlockedSession() {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            boolean blocked = false;
            while (!blocked) {
                Thread.sleep(10);
                try (ResultSet sessions =
                        statement.executeQuery("SELECT 1 FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL")) {
                    blocked = sessions.next();
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread()
                  .interrupt();
            throw new IllegalStateException(ex);
        }
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(URL + ";LOCK_TIMEOUT=30000", "sa", "");
    }

    /**
     * The shape Flowable surfaces a statement the database rolled back in: MyBatis over the driver's.
     */
    private static PersistenceException refused(String sqlState) {
        return new PersistenceException("### Error updating database", new SQLException("ERROR: refused", sqlState));
    }

    private static FlowableOptimisticLockingException lostLock() {
        return new FlowableOptimisticLockingException("Execution was updated by another transaction concurrently");
    }

    /** Stops the transaction that has just changed an execution, once, for the action to run. */
    public static final class ExecutionUpdated implements Trigger {

        static final AtomicReference<Runnable> ACTION = new AtomicReference<>();

        @Override
        public void fire(Connection connection, Object[] oldRow, Object[] newRow) {
            Runnable action = ACTION.getAndSet(null);
            if (action != null) {
                action.run();
            }
        }
    }
}
