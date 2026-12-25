/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.dirigible.components.data.store.java.manager.JavaEntityManager;
import org.eclipse.dirigible.components.data.store.java.outbox.EventOutbox;
import org.eclipse.dirigible.sdk.db.ConcurrentWriteException;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.StaleObjectStateException;
import org.hibernate.Transaction;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.exception.LockAcquisitionException;
import org.hibernate.jdbc.ReturningWork;
import org.hibernate.jdbc.Work;
import org.hibernate.resource.jdbc.spi.PhysicalJdbcTransaction;
import org.hibernate.resource.transaction.spi.TransactionStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PessimisticLockException;

/**
 * What {@code inUnitOfWork} owes its caller when the block fails: the transaction is rolled back
 * explicitly, before the session is closed, whatever the block threw. An {@link Error} — an
 * assertion, a {@link StackOverflowError} from a handler that recursed, an OOME — used to skip the
 * rollback and reach the {@code finally}, closing the session with the transaction still open and
 * leaving the outcome to the connection pool.
 */
class JavaEntityStoreUnitOfWorkTest {

    private Session session;

    private Transaction transaction;

    /** The JDBC transaction under the session - what carries Hibernate's rollback mark. */
    private PhysicalJdbcTransaction jdbcTransaction;

    private JavaEntityStore store;

    @BeforeEach
    void setUp() {
        session = mock(Session.class);
        transaction = mock(Transaction.class);
        when(session.beginTransaction()).thenReturn(transaction);
        when(transaction.isActive()).thenReturn(true);
        SharedSessionContractImplementor implementor = mock(SharedSessionContractImplementor.class, RETURNS_DEEP_STUBS);
        jdbcTransaction = mock(PhysicalJdbcTransaction.class);
        when(jdbcTransaction.getStatus()).thenReturn(TransactionStatus.ACTIVE);
        when(implementor.getJdbcCoordinator()
                        .getLogicalConnection()
                        .getPhysicalJdbcTransaction()).thenReturn(jdbcTransaction);
        when(session.unwrap(SharedSessionContractImplementor.class)).thenReturn(implementor);

        SessionFactory sessionFactory = mock(SessionFactory.class);
        when(sessionFactory.openSession()).thenReturn(session);
        JavaEntityManager entityManager = mock(JavaEntityManager.class);
        when(entityManager.getSessionFactory()).thenReturn(sessionFactory);

        store = new JavaEntityStore(entityManager, mock(EventOutbox.class));
        pauses = new ArrayList<>();
        now = new AtomicLong();
        store.setPauser(millis -> {
            pauses.add(millis);
            now.addAndGet(millis);
        });
        store.setClock(now::get);
    }

    /** The pauses taken between deadlock repeats, recorded instead of slept. */
    private List<Long> pauses;

    /** The time the repeats are measured on: moved on by the pauses and by the attempts that wait. */
    private AtomicLong now;

    @Test
    void commitsWhenTheBlockReturns() {
        assertEquals("done", store.inUnitOfWork(() -> "done"));

        verify(transaction).commit();
        verify(transaction, never()).rollback();
        verify(session).close();
    }

    @Test
    void rollsBackWhenTheBlockThrowsARuntimeException() {
        RuntimeException failure = new IllegalStateException("boom");

        RuntimeException thrown = assertThrows(IllegalStateException.class, () -> store.inUnitOfWork(() -> {
            throw failure;
        }));

        assertSame(failure, thrown);
        assertRolledBackBeforeClose();
    }

    @Test
    void rollsBackWhenTheBlockThrowsAnError() {
        Error failure = new StackOverflowError();

        Error thrown = assertThrows(StackOverflowError.class, () -> store.inUnitOfWork(() -> {
            throw failure;
        }));

        assertSame(failure, thrown);
        assertRolledBackBeforeClose();
    }

    /**
     * A rollback that itself fails must not replace the failure the caller came to see — it is attached
     * to it as suppressed.
     */
    @Test
    void keepsTheOriginalErrorWhenTheRollbackAlsoFails() {
        Error failure = new AssertionError("assertion in the block");
        RuntimeException rollbackFailure = new IllegalStateException("connection already gone");
        org.mockito.Mockito.doThrow(rollbackFailure)
                           .when(transaction)
                           .rollback();

        Error thrown = assertThrows(AssertionError.class, () -> store.inUnitOfWork(() -> {
            throw failure;
        }));

        assertSame(failure, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        assertSame(rollbackFailure, thrown.getSuppressed()[0]);
        verify(session).close();
    }

    /** A nested block joins the outer one, which alone owns the commit and the rollback. */
    @Test
    void anInnerBlockDoesNotCommitOnItsOwn() {
        assertEquals("inner", store.inUnitOfWork(() -> store.inUnitOfWork(() -> "inner")));

        verify(session).beginTransaction();
        verify(transaction).commit();
    }

    /**
     * The thread must be left without a unit of work even when the block failed with an Error, or every
     * later call on this thread would join a closed session.
     */
    @Test
    void clearsTheThreadAfterAnError() {
        assertThrows(StackOverflowError.class, () -> store.inUnitOfWork(() -> {
            throw new StackOverflowError();
        }));

        assertEquals("after", store.inUnitOfWork(() -> "after"));
        verify(session, org.mockito.Mockito.times(2)).beginTransaction();
    }

    /**
     * A commit that finds a row it read already changed or removed by another writer - a cascade
     * deleting a line a posting handler replaced meanwhile (#7716) - is a conflict the caller can
     * repeat, not a server fault: the unit is rolled back and the caller is handed a
     * {@link ConcurrentWriteException} carrying the persistence failure.
     */
    @Test
    void aCommitThatFindsAConcurrentWriteIsAConflict() {
        OptimisticLockException stale = new OptimisticLockException("Unexpected row count (expected row count 1 but was 0)");
        org.mockito.Mockito.doThrow(stale)
                           .when(transaction)
                           .commit();

        ConcurrentWriteException thrown = assertThrows(ConcurrentWriteException.class, () -> store.inUnitOfWork(() -> "work"));

        assertSame(stale, thrown.getCause());
        // The platform's shared sentence, whose key the 409 body carries (#9539).
        assertEquals("application-core:generated.checks.recordChangedConcurrently", thrown.getMessageKey());
        assertEquals(ConcurrentWriteException.COLLIDED_TEXT, thrown.getMessage());
        verify(transaction).rollback();
        verify(session).close();
    }

    /** The same failure raised by a flush inside the block, wrapped or not, reads the same way. */
    @Test
    void aFlushThatFindsAConcurrentWriteIsAConflict() {
        RuntimeException wrapped =
                new IllegalStateException("flush failed", new StaleObjectStateException("journal_JournalEntryItemEntity", 54));

        ConcurrentWriteException thrown = assertThrows(ConcurrentWriteException.class, () -> store.inUnitOfWork(() -> {
            throw wrapped;
        }));

        assertSame(wrapped, thrown.getCause());
        assertRolledBackBeforeClose();
    }

    /** The unit is visible to the code it runs, and to nothing after it. */
    @Test
    void reportsWhetherAUnitIsOpen() {
        assertFalse(store.isInUnitOfWork());
        assertTrue(store.inUnitOfWork(store::isInUnitOfWork));
        assertFalse(store.isInUnitOfWork());
    }

    /**
     * A row lock outside a unit would be released by its own statement's commit - refused, not a no-op.
     */
    @Test
    void refusesARowLockOutsideAUnit() {
        assertThrows(IllegalStateException.class, () -> store.lockForUpdate(Object.class, 1));
    }

    /** So is the whole-table lock a period register's overlap check takes (#7829). */
    @Test
    void refusesATableLockOutsideAUnit() {
        assertThrows(IllegalStateException.class, () -> store.lockAllForUpdate(Object.class));
    }

    /** The share lock of a reference check (#8252) is refused outside a unit, as the update lock is. */
    @Test
    void refusesAShareLockOutsideAUnit() {
        assertThrows(IllegalStateException.class, () -> store.lockForShare("gen.staff.data.employee.EmployeeEntity", 1));
    }

    /**
     * A row lock another writer held - the victim a database picked to break a deadlock - is a conflict
     * the caller can repeat, not a server fault (#8252).
     */
    @Test
    void aDeadlockVictimIsAConflict() {
        LockAcquisitionException deadlock = new LockAcquisitionException("deadlock detected", null);

        ConcurrentWriteException thrown = assertThrows(ConcurrentWriteException.class, () -> store.inUnitOfWork(() -> {
            throw deadlock;
        }));

        assertSame(deadlock, thrown.getCause());
        assertRolledBackBeforeClose();
    }

    /** So is a lock wait that timed out. */
    @Test
    void aLockTimeoutIsAConflict() {
        LockTimeoutException timeout = new LockTimeoutException("lock wait timed out");

        ConcurrentWriteException thrown = assertThrows(ConcurrentWriteException.class, () -> store.inUnitOfWork(() -> {
            throw timeout;
        }));

        assertSame(timeout, thrown.getCause());
        assertRolledBackBeforeClose();
    }

    /**
     * A unit the database rolled back to break a deadlock is run once more (#8341): nothing it wrote
     * survived and nothing it read was wrong, and by then the other transaction has committed.
     */
    @Test
    void aDeadlockVictimIsRunOnceMore() {
        AtomicInteger attempts = new AtomicInteger();

        String result = store.inUnitOfWorkRetryingDeadlock(() -> {
            if (attempts.incrementAndGet() == 1) {
                throw deadlock("40001");
            }
            return "saved";
        });

        assertEquals("saved", result);
        assertEquals(2, attempts.get());
        verify(transaction).rollback();
        verify(transaction).commit();
        verify(session, times(2)).close();
        assertEquals(1, pauses.size());
    }

    /** PostgreSQL reports a deadlock as 40P01. */
    @Test
    void aPostgreSqlDeadlockVictimIsRunOnceMore() {
        AtomicInteger attempts = new AtomicInteger();

        assertEquals("saved", store.inUnitOfWorkRetryingDeadlock(() -> {
            if (attempts.incrementAndGet() == 1) {
                throw deadlock("40P01");
            }
            return "saved";
        }));
        assertEquals(2, attempts.get());
    }

    /**
     * A repeat that is chosen as the victim again is repeated again (#8507): the survivor of the first
     * deadlock is still taking locks, so the repeat can collide with it once more. Each repeat waits
     * first, a little longer than the one before.
     */
    @Test
    void aRepeatedDeadlockVictimIsRunAgainAfterAPause() {
        AtomicInteger attempts = new AtomicInteger();

        assertEquals("saved", store.inUnitOfWorkRetryingDeadlock(() -> {
            if (attempts.incrementAndGet() < 4) {
                throw deadlock("40001");
            }
            return "saved";
        }));

        assertEquals(4, attempts.get());
        verify(transaction, times(3)).rollback();
        verify(transaction).commit();
        assertEquals(3, pauses.size());
        for (int i = 0; i < pauses.size(); i++) {
            long ceiling = JavaEntityStore.DEADLOCK_PAUSE_MILLIS << i;
            long pause = pauses.get(i);
            assertTrue(pause >= ceiling / 2 && pause <= ceiling, "pause " + (i + 1) + " was " + pause + " ms");
        }
    }

    /**
     * A write the database makes the victim of every deadlock until the writes it collides with are
     * done saves once they are (#9483): H2 rolls back the youngest transaction, and every repeat is
     * younger than the asynchronous postings the previous write left running, so it loses to each of
     * them in turn. Five attempts - the former bound - are not what decides it.
     */
    @Test
    void aVictimOfEveryDerivedWriteStillRunningSavesOnceTheyAreDone() {
        AtomicInteger attempts = new AtomicInteger();

        assertEquals("saved", store.inUnitOfWorkRetryingDeadlock(() -> {
            if (attempts.incrementAndGet() <= 8) {
                now.addAndGet(500); // the lock wait the attempt spent before it was made the victim
                throw deadlock("40001");
            }
            return "saved";
        }));

        assertEquals(9, attempts.get());
        verify(transaction, times(8)).rollback();
        verify(transaction).commit();
    }

    /**
     * A write that loses every attempt is the caller's conflict once a lock wait would have timed out -
     * the repeats are bounded by the time since the first attempt, the waits inside the attempts
     * included.
     */
    @Test
    void aDeadlockOnEveryAttemptIsTheCallersConflictOnceTheTimeIsUp() {
        AtomicInteger attempts = new AtomicInteger();

        assertThrows(ConcurrentWriteException.class, () -> store.inUnitOfWorkRetryingDeadlock(() -> {
            attempts.incrementAndGet();
            now.addAndGet(1000);
            throw deadlock("40001");
        }));

        long spent = now.get();
        assertTrue(spent < JavaEntityStore.DEADLOCK_RETRY_MILLIS + 1000, "repeated for " + spent + " ms");
        assertTrue(spent
                + (JavaEntityStore.DEADLOCK_PAUSE_MILLIS << JavaEntityStore.DEADLOCK_PAUSE_DOUBLINGS) >= JavaEntityStore.DEADLOCK_RETRY_MILLIS,
                "gave up after " + spent + " ms");
        assertEquals(pauses.size() + 1, attempts.get());
        verify(transaction, times(attempts.get())).rollback();
        verify(transaction, never()).commit();
    }

    /**
     * An interrupt during the pause ends the repeats: the conflict reaches the caller, interrupt kept.
     */
    @Test
    void anInterruptedPauseIsTheCallersConflict() {
        AtomicInteger attempts = new AtomicInteger();
        store.setPauser(millis -> {
            throw new InterruptedException("shutting down");
        });

        try {
            assertThrows(ConcurrentWriteException.class, () -> store.inUnitOfWorkRetryingDeadlock(() -> {
                attempts.incrementAndGet();
                throw deadlock("40001");
            }));
            assertEquals(1, attempts.get());
            assertTrue(Thread.currentThread()
                             .isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    /** The pauses double up to their cap and stay there, so a repeat never sleeps long. */
    @Test
    void thePausesDoubleUpToTheirCap() {
        long cap = JavaEntityStore.DEADLOCK_PAUSE_MILLIS << JavaEntityStore.DEADLOCK_PAUSE_DOUBLINGS;
        for (int attempt = 1; attempt <= 10; attempt++) {
            long ceiling = Math.min(JavaEntityStore.DEADLOCK_PAUSE_MILLIS << (attempt - 1), cap);
            for (int sample = 0; sample < 200; sample++) {
                long pause = JavaEntityStore.deadlockPause(attempt);
                assertTrue(pause >= ceiling / 2 && pause <= ceiling, "attempt " + attempt + " paused " + pause + " ms");
            }
        }
        assertEquals(400, cap);
    }

    /**
     * What a write hands over to run after its transaction - the change history - runs once the unit
     * has ended, and only for the attempt that decided it (#9618): the history of an attempt that was
     * run again would tell of a write that never was.
     */
    @Test
    void theWorkHandedOverByAnAttemptThatIsRunAgainIsDropped() {
        AtomicInteger attempts = new AtomicInteger();
        List<String> ran = new ArrayList<>();

        store.inUnitOfWorkRetryingDeadlock(() -> {
            String attempt = "attempt " + attempts.incrementAndGet();
            assertTrue(store.runAfter(() -> ran.add(attempt)));
            assertEquals(List.of(), ran, "nothing runs while the transaction is open");
            if (attempts.get() == 1) {
                throw deadlock("40001");
            }
            return null;
        });

        assertEquals(List.of("attempt 2"), ran);
    }

    /** A unit that fails for good keeps the record of its attempt, as it always did. */
    @Test
    void theWorkHandedOverRunsWhenTheUnitFailsForGood() {
        List<String> ran = new ArrayList<>();

        assertThrows(IllegalStateException.class, () -> store.inUnitOfWork(() -> {
            store.runAfter(() -> ran.add("unit"));
            throw new IllegalStateException("refused");
        }));
        assertThrows(IllegalStateException.class, () -> store.inUnitOfWorkRetryingDeadlock(() -> {
            store.runAfter(() -> ran.add("repeating unit"));
            throw new IllegalStateException("refused");
        }));

        assertEquals(List.of("unit", "repeating unit"), ran);
        assertFalse(store.runAfter(() -> ran.add("no unit")), "outside a unit the caller runs it itself");
    }

    /**
     * A lock wait that timed out is not repeated: it may have waited for a long-running writer, and
     * repeating it would double the caller's wait.
     */
    @Test
    void aLockTimeoutIsNotRunAgain() {
        AtomicInteger attempts = new AtomicInteger();

        assertThrows(ConcurrentWriteException.class, () -> store.inUnitOfWorkRetryingDeadlock(() -> {
            attempts.incrementAndGet();
            throw new LockTimeoutException("lock wait timed out", new SQLException("Timeout trying to lock table", "HYT00"));
        }));

        assertEquals(1, attempts.get());
    }

    /** Nor is a write that found a row it read already changed - that is a conflict over data. */
    @Test
    void aStaleRowIsNotRunAgain() {
        AtomicInteger attempts = new AtomicInteger();

        assertThrows(ConcurrentWriteException.class, () -> store.inUnitOfWorkRetryingDeadlock(() -> {
            attempts.incrementAndGet();
            throw new StaleObjectStateException("journal_JournalEntryItemEntity", 54);
        }));

        assertEquals(1, attempts.get());
    }

    /**
     * Joining an open unit runs the block once: only the owner of the whole transaction can repeat it,
     * and the outer unit's earlier writes are not this block's to repeat.
     */
    @Test
    void aJoiningBlockIsNotRunAgain() {
        AtomicInteger attempts = new AtomicInteger();

        assertThrows(ConcurrentWriteException.class, () -> store.inUnitOfWork(() -> store.inUnitOfWorkRetryingDeadlock(() -> {
            attempts.incrementAndGet();
            throw deadlock("40001");
        })));

        assertEquals(1, attempts.get());
        verify(session).beginTransaction();
    }

    /**
     * A nested unit that fails takes back its own writes on a savepoint and rethrows, and the enclosing
     * unit still commits the rest (#8491). Without savepoints the failure is wrapped, so it cannot be
     * caught as the block's own refusal while its half-done writes stay in the unit.
     */
    @Test
    void aFailedNestedUnitRollsBackToItsSavepointAndTheOuterUnitCommits() throws SQLException {
        Connection connection = mock(Connection.class);
        DatabaseMetaData metaData = mock(DatabaseMetaData.class);
        Savepoint savepoint = mock(Savepoint.class);
        when(connection.getMetaData()).thenReturn(metaData);
        when(metaData.supportsSavepoints()).thenReturn(true);
        when(connection.setSavepoint()).thenReturn(savepoint);
        when(session.doReturningWork(any())).thenAnswer(invocation -> invocation.<ReturningWork<?>>getArgument(0)
                                                                                .execute(connection));
        doAnswer(invocation -> {
            invocation.<Work>getArgument(0)
                      .execute(connection);
            return null;
        }).when(session)
          .doWork(any());
        RuntimeException refusal = new IllegalArgumentException("refused");

        assertEquals("kept", store.inUnitOfWork(() -> {
            assertSame(refusal, assertThrows(IllegalArgumentException.class, () -> store.inNestedUnitOfWork(() -> {
                throw refusal;
            })));
            return "kept";
        }));

        InOrder order = inOrder(session, connection, transaction);
        order.verify(session)
             .flush();
        order.verify(connection)
             .setSavepoint();
        order.verify(connection)
             .rollback(savepoint);
        order.verify(session)
             .clear();
        order.verify(transaction)
             .commit();
        verify(transaction, never()).rollback();

        when(metaData.supportsSavepoints()).thenReturn(false);
        IllegalStateException wrapped =
                assertThrows(IllegalStateException.class, () -> store.inUnitOfWork(() -> store.inNestedUnitOfWork(() -> {
                    throw refusal;
                })));
        assertSame(refusal, wrapped.getCause());
    }

    /**
     * A statement that failed inside a nested unit left Hibernate's rollback mark on the transaction
     * (#8962): once the savepoint took the statement back, the mark is cleared, so the enclosing unit -
     * a task completion whose failed step was routed to its error step - still commits.
     */
    @Test
    void aFailedNestedUnitClearsTheRollbackMarkItsStatementLeft() throws SQLException {
        Connection connection = mock(Connection.class);
        DatabaseMetaData metaData = mock(DatabaseMetaData.class);
        when(connection.getMetaData()).thenReturn(metaData);
        when(metaData.supportsSavepoints()).thenReturn(true);
        when(connection.setSavepoint()).thenReturn(mock(Savepoint.class));
        when(session.doReturningWork(any())).thenAnswer(invocation -> invocation.<ReturningWork<?>>getArgument(0)
                                                                                .execute(connection));
        RuntimeException failedStatement = new IllegalStateException("value too long for the column");

        store.inUnitOfWork(() -> {
            assertThrows(IllegalStateException.class, () -> store.inNestedUnitOfWork(() -> {
                when(jdbcTransaction.getStatus()).thenReturn(TransactionStatus.MARKED_ROLLBACK);
                throw failedStatement;
            }));
            return null;
        });

        InOrder order = inOrder(jdbcTransaction, transaction);
        order.verify(jdbcTransaction)
             .begin();
        order.verify(transaction)
             .commit();
    }

    /**
     * A failed statement whose failure the block caught and swallowed leaves the transaction marked for
     * rollback (#8962). Committing it would quietly roll every write back while the caller takes the
     * unit for done; the unit is refused and rolled back instead.
     */
    @Test
    void aUnitWithASwallowedFailureIsRolledBackNotCommitted() {
        when(transaction.getRollbackOnly()).thenReturn(true);

        assertThrows(IllegalStateException.class, () -> store.inUnitOfWork(() -> "looks done"));

        assertRolledBackBeforeClose();
    }

    /**
     * What H2 raises for the victim it picked: the SQLSTATE travels as the cause of the lock failure.
     */
    private static RuntimeException deadlock(String sqlState) {
        return new PessimisticLockException("Deadlock detected. The current transaction was rolled back.",
                new LockAcquisitionException("deadlock detected", new SQLException("Deadlock detected", sqlState)));
    }

    private void assertRolledBackBeforeClose() {
        InOrder order = inOrder(transaction, session);
        order.verify(transaction)
             .rollback();
        order.verify(session)
             .close();
        verify(transaction, never()).commit();
    }

}
