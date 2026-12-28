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

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.components.data.store.java.hbm.JavaEntityToHbmMapper;
import org.eclipse.dirigible.components.data.store.java.manager.JavaEntityManager;
import org.eclipse.dirigible.components.data.store.java.manager.RegisteredEntity;
import org.eclipse.dirigible.components.data.store.java.outbox.EventOutbox;
import org.eclipse.dirigible.components.data.store.java.repository.Criteria;
import org.eclipse.dirigible.components.data.store.java.repository.DerivedWrite;
import org.eclipse.dirigible.components.data.store.java.repository.DomainEvent;
import org.eclipse.dirigible.components.data.store.java.repository.GroupedQuery;
import org.eclipse.dirigible.components.data.store.java.repository.Groups;
import org.eclipse.dirigible.components.data.store.java.repository.Totals;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.RecordsUnitOfWork;
import org.eclipse.dirigible.components.engine.numbering.WriteTransaction;
import org.eclipse.dirigible.sdk.db.ConcurrentWriteException;
import org.eclipse.dirigible.sdk.utils.Json;
import org.hibernate.Session;
import org.hibernate.StaleStateException;
import org.hibernate.Transaction;
import org.hibernate.dialect.Dialect;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.engine.spi.SharedSessionContractImplementor;
import org.hibernate.query.MutationQuery;
import org.hibernate.query.Query;
import org.hibernate.resource.jdbc.spi.PhysicalJdbcTransaction;
import org.hibernate.resource.transaction.spi.TransactionStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import jakarta.persistence.LockModeType;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PessimisticLockException;

/**
 * Public CRUD facade for Dirigible Java entities. Designed to be used directly from client
 * {@code JavaHandler} classes (resolve via {@code BeanProvider.getBean(JavaEntityStore.class)}).
 *
 * <p>
 * All methods are typed: take and return the user's own {@link Class}, not a string entity name.
 * Internally we go through Hibernate in dynamic-map mode, with {@link EntityBeanMapper} bridging
 * the two representations.
 *
 * <p>
 * Audit fields ({@code @CreatedAt}, {@code @UpdatedAt}, {@code @CreatedBy}, {@code @UpdatedBy}) are
 * populated automatically on {@link #save(Object)} / {@link #update(Object)} from
 * {@link UserFacade#getName()} and {@link Instant#now()}; an update keeps the stored creation stamp
 * whatever the entity it is given carries.
 */
@Component
public class JavaEntityStore implements WriteTransaction, RecordsUnitOfWork {

    private static final Logger LOGGER = LoggerFactory.getLogger(JavaEntityStore.class);

    /** The bound minimum size of a group; a name no generated or criteria parameter takes. */
    private static final String GROUP_MINIMUM_PARAMETER = "groupMinimumSize";

    /** The decimal places an average is answered to. */
    private static final int GROUP_AVERAGE_SCALE = 6;

    private final JavaEntityManager entityManager;

    private final EventOutbox outbox;

    /**
     * @param entityManager the manager that owns the dynamic Hibernate {@code SessionFactory}
     * @param outbox the transactional outbox that records a write's events alongside the write
     */
    @Autowired
    public JavaEntityStore(JavaEntityManager entityManager, EventOutbox outbox) {
        this.entityManager = entityManager;
        this.outbox = outbox;
    }

    /**
     * Runs a block of entity work as ONE unit: every write and read this thread makes through the store
     * inside it joins a single session and a single transaction, which commits when the block returns
     * and rolls back whole when it throws — for any failure the block raises, an {@link Error}
     * included.
     *
     * <p>
     * Without it each store call is its own transaction, so a multi-write operation that fails halfway
     * leaves the writes that already succeeded behind — a document minted with no lines, its source
     * already marked as billed. Reads inside the block go through the same session, so the block sees
     * its own uncommitted writes (the status a create-from just flipped, the master a line was just
     * attached to).
     *
     * <p>
     * The events those writes record ride the same transaction, as they always did, and are handed to
     * the broker only once the whole unit has committed — never for work that was rolled back. Calls
     * nest: an inner {@code inUnitOfWork} joins the outer one, which alone owns the commit.
     *
     * <p>
     * A document number drawn inside the block joins it (#8113), so a unit that rolls back takes its
     * number back and the gap-free series keeps no hole for it. What is deliberately NOT in the unit:
     * the change history ({@code History}) and the outbox table's own DDL run on their own connection,
     * so a rolled-back unit can leave a history row - an append-only record of an attempt, not business
     * state. The history is written once the unit has ended - see {@link #runAfter(Runnable)}.
     *
     * <p>
     * A task completion runs the steps after the task in one such unit (#8962), so a step that refuses
     * takes back the record writes of the steps before it.
     *
     * @param <R> the block's result type
     * @param work the block to run
     * @return whatever the block returned
     */
    @Override
    public <R> R inUnitOfWork(Supplier<R> work) {
        if (isInUnitOfWork()) {
            return work.get();
        }
        List<Runnable> after = new ArrayList<>();
        try {
            return runUnit(work, after, null);
        } finally {
            after.forEach(Runnable::run);
        }
    }

    /**
     * Runs the block as a unit of its own.
     *
     * @param after collects the work to run once the unit has ended - see {@link #runAfter(Runnable)}
     * @param given collects the entities to put back before the unit is run again - see
     *        {@link #restoreOnRepeat(Object)}; {@code null} for a unit nobody repeats
     */
    private <R> R runUnit(Supplier<R> work, List<Runnable> after, Deque<EntitySnapshot> given) {
        UnitOfWork unit = new UnitOfWork(entityManager.getSessionFactory()
                                                      .openSession(),
                new EventOutbox.Collector(outbox), after, given);
        UNIT_OF_WORK.set(unit);
        R result;
        EventOutbox.Batch batch;
        try {
            try {
                result = work.get();
                requireNoSwallowedFailure(unit.transaction);
                batch = unit.events.record(unit.session);
                unit.transaction.commit();
            } catch (Throwable ex) {
                // Throwable, not RuntimeException: an Error — an assertion, a StackOverflow from a
                // handler that recursed, an OOME — is exactly the failure that must not leave the
                // unit's writes behind, and it would otherwise reach the finally below and close the
                // session with the transaction still active, making the outcome depend on what the
                // pool does with such a connection rather than on an explicit rollback.
                rollback(unit.transaction, ex);
                requireNoConcurrentWrite(ex);
                throw ex;
            }
        } finally {
            UNIT_OF_WORK.remove();
            unit.session.close();
        }
        // Only now: the hand-off may wait for the broker, and does so only on a thread that has no unit
        // open and so no pooled connection (#9829).
        batch.dispatch();
        return result;
    }

    /**
     * Runs a block as a NESTED unit of the thread's open one (dirigible #8491): on a savepoint, so a
     * block that throws takes back exactly its own writes - and the events they recorded - while the
     * enclosing unit stays usable and still owns the commit. A plain nested {@link #inUnitOfWork} joins
     * the outer unit and cannot do that: a failure there can only roll back everything.
     *
     * <p>
     * The block's failure is rethrown for the caller to decide on; one that catches it and goes on (a
     * scheduled generation leaving out a child the target refused) keeps the rest of the unit. The
     * session's cache is cleared with the rollback, so no row the block wrote - or a parent total it
     * moved - is read back from memory afterwards. The block's writes are sent to the database before
     * it ends, so a statement the database refuses fails inside the block, where its savepoint takes it
     * back - and with it the mark a failed statement leaves on the transaction (#8962).
     *
     * <p>
     * Outside a unit of work this is {@link #inUnitOfWork}. A database without savepoints cannot take
     * back part of a transaction, so there a failure is rethrown wrapped in an
     * {@link IllegalStateException}: the caller cannot mistake it for the block's own refusal and keep
     * the half the block wrote, and the enclosing unit rolls back whole.
     *
     * @param <R> the block's result type
     * @param work the block to run
     * @return whatever the block returned
     */
    @Override
    public <R> R inNestedUnitOfWork(Supplier<R> work) {
        UnitOfWork unit = UNIT_OF_WORK.get();
        if (unit == null) {
            return inUnitOfWork(work);
        }
        // Flushed first: what the unit wrote before the block belongs before the savepoint, so the
        // rollback below cannot take it back.
        unit.session.flush();
        Savepoint savepoint = unit.session.doReturningWork(connection -> connection.getMetaData()
                                                                                   .supportsSavepoints() ? connection.setSavepoint()
                                                                                           : null);
        int collected = unit.events.size();
        int lockChanges = unit.lockChanges.size();
        boolean markedBefore = unit.transaction.getRollbackOnly();
        try {
            R result = work.get();
            unit.session.flush();
            return result;
        } catch (Throwable ex) {
            if (savepoint == null) {
                throw new IllegalStateException("The database does not support savepoints, so a failed nested unit of work cannot be"
                        + " taken back on its own - the enclosing unit rolls back whole", ex);
            }
            // A rollback that fails leaves the unit in an unknown state: its own failure is what the
            // caller sees, so it is never caught as the block's refusal and the enclosing unit is not
            // committed.
            try {
                unit.session.doWork(connection -> connection.rollback(savepoint));
            } catch (RuntimeException rollbackFailure) {
                rollbackFailure.addSuppressed(ex);
                throw rollbackFailure;
            }
            unit.session.clear();
            unit.events.truncate(collected);
            // PostgreSQL gives back the locks taken since the savepoint, so they no longer count as held.
            unit.revertLocks(lockChanges);
            unit.lockedRows.clear();
            if (!markedBefore) {
                clearRollbackOnly(unit.session);
            }
            throw ex;
        }
    }

    /**
     * Refuses to commit a unit whose transaction Hibernate marked for rollback (#8962). A statement
     * inside it failed - a constraint, a value too long - and the failure was caught on its way out of
     * the block, so its commit would quietly roll every write of the unit back while the caller takes
     * it for done. The unit rolls back with this failure instead. A nested unit whose block failed
     * takes the statement back on its savepoint and clears the mark, so its enclosing unit still
     * commits.
     */
    private static void requireNoSwallowedFailure(Transaction transaction) {
        if (transaction.getRollbackOnly()) {
            throw new IllegalStateException(
                    "A statement of this unit of work failed and the failure was caught inside it - the unit is rolled back, nothing was saved");
        }
    }

    /**
     * Clears the rollback mark Hibernate sets on the transaction when a statement fails (#8962). Called
     * once a nested unit's savepoint has taken the failed statement back - on PostgreSQL that also ends
     * the aborted state the failure left the transaction in - so the transaction is sound again; with
     * the mark kept, the enclosing unit could not commit. Hibernate has no call that clears the mark,
     * and beginning the JDBC transaction again is what resets it: the connection is already out of
     * auto-commit, so nothing happens on it.
     */
    private static void clearRollbackOnly(Session session) {
        // ponytail: internal Hibernate SPI (begin() resets the status); re-check it on a Hibernate upgrade.
        PhysicalJdbcTransaction transaction = session.unwrap(SharedSessionContractImplementor.class)
                                                     .getJdbcCoordinator()
                                                     .getLogicalConnection()
                                                     .getPhysicalJdbcTransaction();
        if (transaction.getStatus() == TransactionStatus.MARKED_ROLLBACK) {
            transaction.begin();
        }
    }

    /**
     * Runs JDBC work on the connection of this thread's unit of work, inside its transaction - what a
     * document-number allocation joins, so the number commits or rolls back with the unit (#8113). The
     * work must return a non-null result.
     *
     * @param <R> the result type
     * @param work the statements to run
     * @return the work's result, or empty when no unit of work is open on this thread
     */
    @Override
    public <R> Optional<R> join(WriteTransaction.Work<R> work) {
        UnitOfWork unit = UNIT_OF_WORK.get();
        if (unit == null) {
            return Optional.empty();
        }
        unit.lockedRows.clear();
        return Optional.of(unit.session.doReturningWork(work::run));
    }

    /**
     * Runs the block as {@link #inUnitOfWork(Supplier)} does, and runs it again when the database
     * rolled the unit back to break a deadlock (dirigible #8341, #8507, #9483) - for as long as
     * {@value #DEADLOCK_RETRY_MILLIS} ms after the first attempt started, the longest the platform's H2
     * lets one statement wait for a lock, pausing a little longer before each repeat.
     *
     * <p>
     * A deadlock is not a conflict over data: two transactions each wait for a row the other holds, and
     * the database rolls one of them back so that the other can go on. Nothing the victim wrote
     * survives and nothing it read was wrong, so the remedy every database prescribes is to run the
     * transaction again. The reference check share-locks the rows a write names (dirigible #8252), and
     * H2 has no shared row lock: its share lock is the exclusive {@code FOR UPDATE}, so two writes
     * naming the same records in a different order - a payment naming its invoice and then its
     * customer, and the posting of the previous payment naming the customer and then the invoice -
     * deadlock, and the caller was told its record had been changed by another write when nothing had
     * changed it.
     *
     * <p>
     * The repeats are bounded by time, not counted (#9483): H2 rolls back the YOUNGEST transaction of a
     * deadlock, and every repeat is a new transaction, younger than the asynchronous derived writes
     * (postings, roll-ups) the previous write left running. So the caller loses every deadlock with
     * them until they have committed, and five attempts were spent by four postings of one approval
     * before the last of them was done - the next document of the same supplier answered 409 while
     * nothing had changed it. Being made the victim is a lock wait the database turned into a restart:
     * the caller is given the time a lock wait would have had, and the derived writes, never the
     * victim, are certain to finish. Each repeat first waits for them to get further (a randomised
     * pause that doubles from about 25-50 ms up to 200-400 ms, then stays there). A write still losing
     * when the time is up, and every other conflict - a lock-wait timeout, a stale row - reaches the
     * caller as the {@link ConcurrentWriteException}.
     *
     * <p>
     * The block must be safe to run again: whatever it writes it builds from its own arguments and what
     * it reads inside the block. An entity handed to the block and changed by it is put back first -
     * see {@link #restoreOnRepeat(Object)}. A document number drawn inside it came back with the
     * rollback (#8113) and is drawn again, the events of the attempt went with its transaction, and its
     * change history is dropped (#9618), so a repeated write leaves the one row, number, event and
     * history entry a write that ran once does. Joining a unit that is already open runs the block
     * once, as {@link #inUnitOfWork(Supplier)} does - the outermost unit owns the transaction, and only
     * its owner can repeat it.
     *
     * @param <R> the block's result type
     * @param work the block to run
     * @return whatever the block returned
     */
    public <R> R inUnitOfWorkRetryingDeadlock(Supplier<R> work) {
        if (isInUnitOfWork()) {
            return work.get();
        }
        List<Runnable> after = new ArrayList<>();
        try {
            return repeatDeadlockVictim(work, after);
        } finally {
            after.forEach(Runnable::run);
        }
    }

    private <R> R repeatDeadlockVictim(Supplier<R> work, List<Runnable> after) {
        Deque<EntitySnapshot> given = new ArrayDeque<>();
        long deadline = clock.getAsLong() + DEADLOCK_RETRY_MILLIS;
        for (int attempt = 1;; attempt++) {
            try {
                return runUnit(work, after, given);
            } catch (ConcurrentWriteException conflict) {
                if (!isDeadlockVictim(conflict)) {
                    throw conflict;
                }
                long pause = deadlockPause(attempt);
                if (clock.getAsLong() + pause >= deadline) {
                    throw conflict;
                }
                LOGGER.debug("A unit of work was rolled back to break a deadlock (attempt {}) - running it again in {} ms", attempt, pause,
                        conflict);
                try {
                    pauser.pause(pause);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread()
                          .interrupt();
                    conflict.addSuppressed(interrupted);
                    throw conflict;
                }
                after.clear();
                // Last handed over first: an entity handed over twice ends as it was the first time.
                while (!given.isEmpty()) {
                    given.pop()
                         .restore();
                }
            }
        }
    }

    /**
     * {@link #inUnitOfWorkRetryingDeadlock(Supplier)} for a block that writes an entity its caller
     * built, and changes it on the way: every run starts from the entity as it was handed over.
     *
     * @param <R> the block's result type
     * @param entity the entity the block writes
     * @param work the block to run
     * @return whatever the block returned
     */
    public <R> R inUnitOfWorkRetryingDeadlock(Object entity, Supplier<R> work) {
        return inUnitOfWorkRetryingDeadlock(() -> {
            restoreOnRepeat(entity);
            return work.get();
        });
    }

    /**
     * Has the given entity put back to its present state should the open unit be run again as a
     * deadlock victim (#9618). A write completes the entity it is handed - it trims, rounds, fills what
     * was left out from a default or from the stored row, draws a number, takes over the generated key.
     * On a second run those values would read as the caller's own: a value kept from the stored row
     * would overwrite what another write put there since, and a key would make the insert an update of
     * a row that was rolled back. Does nothing in a unit that is not repeated, or outside one.
     */
    private static void restoreOnRepeat(Object entity) {
        UnitOfWork unit = UNIT_OF_WORK.get();
        if (unit != null && unit.given != null && entity != null) {
            unit.given.push(new EntitySnapshot(entity));
        }
    }

    /**
     * {@inheritDoc}
     *
     * <p>
     * The unit on this thread is the write transaction. A block that fails for good still runs the
     * work: the history it left is the record of an attempt.
     */
    @Override
    public boolean runAfter(Runnable work) {
        UnitOfWork unit = UNIT_OF_WORK.get();
        if (unit == null) {
            return false;
        }
        unit.after.add(work);
        return true;
    }

    /**
     * How long after its first attempt started a deadlock victim is still run again (#9483): the lock
     * timeout the platform's H2 data sources set, so a write the database made the victim waits as long
     * as one that simply waited for the lock.
     */
    static final long DEADLOCK_RETRY_MILLIS = 10_000;

    /** The longest pause before the first repeat; it doubles before each further one, up to a cap. */
    static final long DEADLOCK_PAUSE_MILLIS = 50;

    /** How many times the pause doubles before it stays the same. */
    static final int DEADLOCK_PAUSE_DOUBLINGS = 3;

    /**
     * The pause before the repeat that follows the given failed attempt: a random value in the upper
     * half of {@code 50 ms * 2^(attempt - 1)}, the exponent capped at
     * {@value #DEADLOCK_PAUSE_DOUBLINGS}, so that two victims of the same deadlock do not come back in
     * step.
     */
    static long deadlockPause(int attempt) {
        long ceiling = DEADLOCK_PAUSE_MILLIS << Math.min(attempt - 1, DEADLOCK_PAUSE_DOUBLINGS);
        return ceiling / 2 + ThreadLocalRandom.current()
                                              .nextLong(ceiling / 2 + 1);
    }

    /** Waits between deadlock repeats; replaced by tests that should not sleep. */
    interface Pauser {
        void pause(long millis) throws InterruptedException;
    }

    private Pauser pauser = Thread::sleep;

    void setPauser(Pauser pauser) {
        this.pauser = pauser;
    }

    /** The monotonic time in milliseconds the repeats are measured on; replaced by tests. */
    private LongSupplier clock = () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime());

    void setClock(LongSupplier clock) {
        this.clock = clock;
    }

    /**
     * Whether the database rolled the transaction back to break a deadlock: SQLSTATE {@code 40001} (H2,
     * and the standard's serialization failure, which MySQL and SQL Server report a deadlock as) or
     * PostgreSQL's {@code 40P01}. A lock-wait timeout is not one: it ends a wait that may have been for
     * a long-running writer, and repeating it would double the caller's wait.
     */
    private static boolean isDeadlockVictim(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (cause instanceof SQLException sql && DEADLOCK_SQL_STATES.contains(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    private static final Set<String> DEADLOCK_SQL_STATES = Set.of("40001", "40P01");

    /**
     * Whether the current thread runs inside a unit of work - see {@link #inUnitOfWork(Supplier)}.
     *
     * @return {@code true} while a unit of work is open on this thread
     */
    @Override
    public boolean isInUnitOfWork() {
        return isUnitOpenOnThread();
    }

    /**
     * {@link #isInUnitOfWork()} for the outbox, which the store is built on and so cannot ask it: a
     * thread with an open unit holds the unit's pooled connection.
     *
     * @return {@code true} while a unit of work is open on this thread
     */
    public static boolean isUnitOpenOnThread() {
        return UNIT_OF_WORK.get() != null;
    }

    /**
     * Locks one row against every other writer until the current unit of work ends - a
     * {@code SELECT ... FOR UPDATE}. A writer that reads a row and then writes it whole holds the row
     * from the read on, so a targeted write another transaction makes in between (the process id a
     * trigger stamps) waits for this unit's commit and lands after it, instead of being overwritten
     * with the value read before it.
     *
     * <p>
     * Only meaningful inside a unit of work: outside one the lock would be released the moment the
     * statement's own transaction ended, so that is refused rather than silently doing nothing.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param id the primary-key value
     * @return {@code true} when the row exists and is now locked, {@code false} when there is no such
     *         row
     * @throws IllegalStateException when no unit of work is open on this thread
     */
    public <T> boolean lockForUpdate(Class<T> type, Object id) {
        UnitOfWork unit = requireUnitForLock(type.getName());
        return lock(unit, resolve(type), id, LockModeType.PESSIMISTIC_WRITE);
    }

    /**
     * Locks every row of an entity against every other writer until the current unit of work ends - a
     * {@code SELECT ... FOR UPDATE} over the whole table, in primary-key order so two lockers queue
     * rather than deadlock. It is the serialization point of a rule that compares a row with ALL the
     * others (a period register whose windows must not overlap, dirigible #7829): a writer holding it
     * makes the next writer wait for its commit, and that writer's own read then sees the row. A table
     * with no rows locks nothing, so two writers of its very first rows are not serialized by it.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @return how many rows are now locked
     * @throws IllegalStateException when no unit of work is open on this thread
     */
    public <T> int lockAllForUpdate(Class<T> type) {
        UnitOfWork unit = requireUnitForLock(type.getName());
        RegisteredEntity meta = resolve(type);
        unit.session.flush();
        int locked = unit.session.createQuery("from " + meta.entityName() + " order by " + meta.idField()
                                                                                               .getName(),
                Map.class)
                                 .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                                 .getResultList()
                                 .size();
        release(unit.session);
        return locked;
    }

    /**
     * Locks one row against its delete and its update until the current unit of work ends, while other
     * share-lockers proceed - a {@code SELECT ... FOR SHARE} where the database has one (PostgreSQL),
     * an exclusive lock where it does not (H2). It is what makes a to-one reference check hold until
     * the referencing write commits (dirigible #8252): a delete of the referenced row, which locks it
     * first, waits for that commit and then counts the new reference - and a check that waited for a
     * delete finds the row gone. The entity is named rather than typed, as
     * {@link #existsById(String, Object)}'s caller names it.
     *
     * @param entityClassName the entity class's fully-qualified name
     * @param id the primary key
     * @return {@code true} when the row exists and is now locked, {@code false} when there is no such
     *         row
     * @throws IllegalStateException when no unit of work is open on this thread, or no entity of that
     *         class name is registered
     */
    public boolean lockForShare(String entityClassName, Object id) {
        UnitOfWork unit = requireUnitForLock(entityClassName);
        RegisteredEntity meta = entityManager.findForClassName(entityClassName)
                                             .orElseThrow(() -> new IllegalStateException(
                                                     "Class [" + entityClassName + "] is not a registered @Entity"));
        return lock(unit, meta, id, LockModeType.PESSIMISTIC_READ);
    }

    /**
     * The unit of work a row lock lives in. Outside one the lock would be released the moment the
     * statement's own transaction ended, so that is refused rather than silently doing nothing.
     */
    private static UnitOfWork requireUnitForLock(String entityName) {
        UnitOfWork unit = UNIT_OF_WORK.get();
        if (unit == null) {
            throw new IllegalStateException(
                    "A row lock lasts as long as its transaction - lock [" + entityName + "] inside a unit of work (UnitOfWork.run)");
        }
        return unit;
    }

    /**
     * Locks one row, asking the database only when the unit does not hold the row already (dirigible
     * #9525): a row lock lasts until the transaction ends, so a unit that writes many children of one
     * parent locks the parent once, and the reference check's share lock adds nothing to a parent
     * locked for update. A row the unit holds exists - nobody else can delete it, and the unit's own
     * delete forgets the lock.
     */
    private static boolean lock(UnitOfWork unit, RegisteredEntity meta, Object id, LockModeType mode) {
        LockedRow row = new LockedRow(meta.entityName(), String.valueOf(id));
        LockModeType held = unit.locks.get(row);
        if (held == LockModeType.PESSIMISTIC_WRITE || held == mode) {
            return true;
        }
        unit.session.flush();
        boolean found = !unit.session.createQuery("from " + meta.entityName() + " where " + meta.idField()
                                                                                                .getName()
                + " = :id", Map.class)
                                     .setParameter("id", id)
                                     .setLockMode(mode)
                                     .getResultList()
                                     .isEmpty();
        release(unit.session);
        if (found) {
            unit.changeLock(row, mode);
        }
        return found;
    }

    /**
     * Locks one row as {@link #lockForUpdate(Class, Object)} does and answers what it holds. A unit
     * that asks again for the same row - a guard that holds every child it writes to one parent - is
     * answered from its first read, without a statement (dirigible #9525).
     *
     * <p>
     * Why that read is still true: the row is read while this transaction holds its write lock, so no
     * other transaction has changed it since, and the unit itself forgets every row it read this way
     * <ul>
     * <li>before any write that can change a stored row - an update, a targeted write, a delete, work
     * on its connection ({@link #join}), of whatever entity: two entities may be mapped to one table.
     * Only an insert, which changes no stored row, keeps them;</li>
     * <li>when a nested unit is rolled back to its savepoint, which may take back a change and may give
     * the lock back.</li>
     * </ul>
     * What a database trigger changes on an insert is therefore not seen; the platform creates none.
     * Nothing else is answered this way: every other read asks the database. Each call answers an
     * instance of its own.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param id the primary-key value
     * @return the row as stored, in its base values, or {@code null} when there is no such row
     * @throws IllegalStateException when no unit of work is open on this thread
     */
    public <T> T lockAndFind(Class<T> type, Object id) {
        UnitOfWork unit = requireUnitForLock(type.getName());
        RegisteredEntity meta = resolve(type);
        if (!lock(unit, meta, id, LockModeType.PESSIMISTIC_WRITE)) {
            return null;
        }
        LockedRow row = new LockedRow(meta.entityName(), String.valueOf(id));
        Map<String, Object> data = unit.lockedRows.get(row);
        if (data == null) {
            data = read(session -> mapById(session, meta, id));
            if (data == null) {
                return null;
            }
            unit.lockedRows.put(row, data);
        }
        return EntityBeanMapper.fromMap(type, copyOf(data), meta);
    }

    /** A copy of a row that shares no value a caller could change in place. */
    private static Map<String, Object> copyOf(Map<String, Object> data) {
        Map<String, Object> copy = new HashMap<>(data);
        copy.replaceAll((property, value) -> switch (value) {
            case Date date -> date.clone();
            case byte[] bytes -> bytes.clone();
            case null, default -> value;
        });
        return copy;
    }

    /** A row the open unit deletes is one it can no longer answer for by the lock it holds. */
    private static void forgetLock(RegisteredEntity meta, Object id) {
        UnitOfWork unit = UNIT_OF_WORK.get();
        if (unit != null) {
            unit.changeLock(new LockedRow(meta.entityName(), String.valueOf(id)), null);
        }
    }

    /**
     * Insert a new entity. The id field is back-filled when a generator produced it.
     *
     * @param <T> the entity type
     * @param entity the entity to insert
     * @return the same entity (with any generated identifier populated)
     */
    public <T> T save(T entity) {
        return save(entity, null);
    }

    /**
     * Insert a new entity and publish it on the given topic, atomically: the event is recorded in the
     * tenant's outbox inside the insert's own transaction, so the row and its event commit together,
     * and the broker only sees the event once the row is durable. A broker that refuses it leaves the
     * entry for the relay instead of failing this call.
     *
     * @param <T> the entity type
     * @param entity the entity to insert
     * @param eventTopic the topic to publish the saved entity on; {@code null} publishes nothing
     * @return the same entity (with any generated identifier populated)
     */
    public <T> T save(T entity, String eventTopic) {
        return save(entity, eventTopic, List.of());
    }

    /**
     * Insert a new entity, publishing it on the given topic plus any further events the write emits
     * about other rows. All of them share the insert's transaction.
     *
     * @param <T> the entity type
     * @param entity the entity to insert
     * @param eventTopic the topic to publish the saved entity on; {@code null} publishes nothing
     * @param additionalEvents further events to record with the same write
     * @return the same entity (with any generated identifier populated)
     */
    public <T> T save(T entity, String eventTopic, List<DomainEvent> additionalEvents) {
        RegisteredEntity meta = resolve(entity.getClass());
        restoreOnRepeat(entity);
        applyCreateAudit(entity, meta);
        Map<String, Object> data = EntityBeanMapper.toMap(entity, meta);
        prepareOutbox(eventTopic != null || !additionalEvents.isEmpty());
        return insert((session, events) -> {
            // Hibernate 7 removed the legacy save(...) overloads. persist() returns void; for
            // dynamic-map entities the generator-produced id is populated into `data` under the
            // id property's key. Read it back to mirror it onto the caller's typed bean.
            session.persist(meta.entityName(), data);
            Object generatedId = data.get(meta.idField()
                                              .getName());
            if (generatedId != null) {
                // Back-filled before the event is recorded: the payload must carry the identifier
                // the row was actually inserted with.
                writeId(entity, meta, generatedId);
            }
            events.add(eventsOf(eventTopic, entity, additionalEvents));
            return entity;
        });
    }

    /**
     * Update an existing entity by id. Its {@code @UpdatedAt} / {@code @UpdatedBy} properties are
     * stamped and its {@code @CreatedAt} / {@code @CreatedBy} properties are set back to the stored
     * values, on the given object too, whatever it carried.
     *
     * @param <T> the entity type
     * @param entity the entity to update
     * @return the same entity
     */
    public <T> T update(T entity) {
        return update(entity, null, List.of());
    }

    /**
     * Update an existing entity and publish it on the given topic, atomically — see
     * {@link #save(Object, String)} for what that buys.
     *
     * @param <T> the entity type
     * @param entity the entity to update
     * @param eventTopic the topic to publish the updated entity on; {@code null} publishes nothing
     * @return the same entity
     */
    public <T> T update(T entity, String eventTopic) {
        return update(entity, eventTopic, List.of());
    }

    /**
     * Update an existing entity, publishing it on the given topic plus any further events the write
     * emits about other rows — an aggregate's {@code "-rekeyed"} notice about the tuple it just left.
     * All of them share the update's transaction.
     *
     * @param <T> the entity type
     * @param entity the entity to update
     * @param eventTopic the topic to publish the updated entity on; {@code null} publishes nothing
     * @param additionalEvents further events to record with the same write
     * @return the same entity
     */
    public <T> T update(T entity, String eventTopic, List<DomainEvent> additionalEvents) {
        RegisteredEntity meta = resolve(entity.getClass());
        restoreOnRepeat(entity);
        applyUpdateAudit(entity, meta);
        prepareOutbox(eventTopic != null || !additionalEvents.isEmpty());
        return write((session, events) -> {
            keepCreateAudit(session, entity, meta);
            Map<String, Object> data = EntityBeanMapper.toMap(entity, meta);
            // Hibernate 7: update(entityName, ...) is gone. merge() is the standardized
            // replacement — copies state from the detached map onto the managed instance.
            session.merge(meta.entityName(), data);
            events.add(eventsOf(eventTopic, entity, additionalEvents));
            return entity;
        });
    }

    /**
     * Update a single property of one entity row, touching nothing else — the primitive for
     * workflow/system write-backs (e.g. the process trigger persisting {@code ProcessId}). A full-row
     * {@link #update(Object)} writes every column from the caller's possibly stale snapshot and
     * silently reverts concurrent writes (a document's recalculated totals, a workflow status); this
     * targeted mutation cannot, because only the named column is in the statement. No audit stamping,
     * no events — a system column write, not a user edit.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param id the primary-key value
     * @param property the entity property to set (a plain identifier)
     * @param value the new value
     * @return the number of updated rows ({@code 0} when the id does not exist)
     */
    public <T> int updateProperty(Class<T> type, Object id, String property, Object value) {
        if (property == null || !PLAIN_PROPERTY.matcher(property)
                                               .matches()) {
            throw new IllegalArgumentException("Invalid property name: [" + property + "]");
        }
        RegisteredEntity meta = resolve(type);
        String idProperty = meta.idField()
                                .getName();
        return write((session, events) -> {
            flushBeforeMutation(session);
            int updated = session
                                 .createMutationQuery(
                                         "update " + meta.entityName() + " set " + property + " = :value where " + idProperty + " = :id")
                                 .setParameter("value", value)
                                 .setParameter("id", id)
                                 .executeUpdate();
            return updated;
        });
    }

    /**
     * Update several properties of one entity row in a single statement, touching nothing else — the
     * multi-column sibling of {@link #updateProperty(Class, Object, String, Object)} for
     * workflow/system write-backs that persist more than one field (e.g. a user task's reviewed edits).
     * All named columns are written atomically by one mutation query; every other column is untouched,
     * so a concurrent write to an unrelated column cannot be reverted. No audit stamping, no events — a
     * system write, not a user edit.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param id the primary-key value
     * @param values the properties to set (plain identifiers) with their new values; iteration order is
     *        the statement's column order
     * @return the number of updated rows ({@code 0} when the id does not exist or {@code values} is
     *         empty)
     */
    public <T> int updateProperties(Class<T> type, Object id, Map<String, Object> values) {
        return updateProperties(type, id, values, null);
    }

    /**
     * Targeted multi-column write that publishes the resulting row on the given topic, atomically — the
     * derived-column path (a roll-up total, a keyed aggregate) that must both leave every other column
     * alone and keep the {@code "-updated"} contract downstream reactions cascade on.
     *
     * <p>
     * The payload is read back on the write's own connection after the mutation and before the commit,
     * so it is the row as this statement left it — not a re-read that a concurrent write could have
     * moved on in the meantime.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param id the primary-key value
     * @param values the properties to set (plain identifiers) with their new values
     * @param eventTopic the topic to publish the resulting row on; {@code null} publishes nothing
     * @return the number of updated rows ({@code 0} when the id does not exist or {@code values} is
     *         empty)
     */
    public <T> int updateProperties(Class<T> type, Object id, Map<String, Object> values, String eventTopic) {
        return updateProperties(type, id, values, eventTopic, List.of());
    }

    /**
     * Targeted multi-column write publishing the resulting row on the given topic plus any further
     * events the write emits about other rows — an aggregate's {@code "-rekeyed"} notice about the
     * tuple the row just left. All of them share the mutation's transaction and are recorded only when
     * the row actually existed to be written.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param id the primary-key value
     * @param values the properties to set (plain identifiers) with their new values
     * @param eventTopic the topic to publish the resulting row on; {@code null} publishes nothing
     * @param additionalEvents further events to record with the same write
     * @return the number of updated rows ({@code 0} when the id does not exist or {@code values} is
     *         empty)
     */
    public <T> int updateProperties(Class<T> type, Object id, Map<String, Object> values, String eventTopic,
            List<DomainEvent> additionalEvents) {
        if (values == null || values.isEmpty()) {
            return 0;
        }
        StringBuilder assignments = new StringBuilder();
        int index = 0;
        for (String property : values.keySet()) {
            if (property == null || !PLAIN_PROPERTY.matcher(property)
                                                   .matches()) {
                throw new IllegalArgumentException("Invalid property name: [" + property + "]");
            }
            if (index > 0) {
                assignments.append(", ");
            }
            assignments.append(property)
                       .append(" = :value")
                       .append(index++);
        }
        RegisteredEntity meta = resolve(type);
        String idProperty = meta.idField()
                                .getName();
        prepareOutbox(eventTopic != null || !additionalEvents.isEmpty());
        return write((session, events) -> {
            flushBeforeMutation(session);
            MutationQuery query =
                    session.createMutationQuery("update " + meta.entityName() + " set " + assignments + " where " + idProperty + " = :id");
            int parameter = 0;
            for (Object value : values.values()) {
                query.setParameter("value" + parameter++, value);
            }
            int updated = query.setParameter("id", id)
                               .executeUpdate();
            events.add(updated == 0 ? List.of()
                    : eventsOf(eventTopic, eventTopic == null ? null : readInTransaction(session, type, meta, id), additionalEvents));
            return updated;
        });
    }

    /**
     * The update-audit values of an AUTHORED targeted write (issue #8690): the entity's
     * {@code @UpdatedAt} property with the current moment and its {@code @UpdatedBy} property with the
     * acting user, typed as the entity declares them - what {@link #update(Object)} stamps on a
     * full-row write. A targeted write stamps nothing on its own (it is also how the platform writes
     * its derived and bookkeeping columns), so a caller writing a change somebody made - a transition,
     * a workflow setter - adds these to the values it writes, and they land in the same statement.
     *
     * @param type the entity class
     * @return the audit properties with their values, in no particular order; empty for an entity
     *         without update-audit properties
     */
    public Map<String, Object> updateAuditValues(Class<?> type) {
        RegisteredEntity meta = resolve(type);
        Map<String, Object> values = new LinkedHashMap<>();
        if (!meta.audit()
                 .any()) {
            return values;
        }
        Instant now = auditNow();
        String user = currentUserSafely();
        for (RegisteredEntity.PropertyInfo p : meta.properties()) {
            if (p.updatedAt()) {
                Object moment = temporalValue(p.field()
                                               .getType(),
                        now);
                if (moment != null) {
                    values.put(p.propertyName(), moment);
                }
            }
            if (p.updatedBy() && user != null) {
                values.put(p.propertyName(), user);
            }
        }
        return values;
    }

    /** Property names must be plain identifiers so nothing can be injected into the mutation HQL. */
    private static final Pattern PLAIN_PROPERTY = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    /**
     * Find by id, or {@code null} when there is no such row — an absent id is an ordinary outcome of a
     * lookup, not a failure. Callers that require the row to exist use {@link #findOne} and decide the
     * failure themselves (a {@code 404} at a controller boundary, a skip in an event handler).
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param id the primary key
     * @return the entity, or {@code null} if not found
     */
    public <T> T findById(Class<T> type, Object id) {
        return findOne(type, id).orElse(null);
    }

    /**
     * Find by id.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param id the primary key
     * @return the entity, or empty if not found
     */
    public <T> Optional<T> findOne(Class<T> type, Object id) {
        RegisteredEntity meta = resolve(type);
        return read(session -> {
            Map<String, Object> data = mapById(session, meta, id);
            if (data == null) {
                return Optional.empty();
            }
            return Optional.of(EntityBeanMapper.fromMap(type, data, meta));
        });
    }

    /**
     * Whether an entity whose class has the given fully-qualified name is registered - the question to
     * ask before {@link #existsById(String, Object)} when the entity may belong to a model that is not
     * deployed.
     *
     * @param entityClassName the entity class's fully-qualified name
     * @return {@code true} when such an entity is registered
     */
    public boolean isRegistered(String entityClassName) {
        return entityManager.findForClassName(entityClassName)
                            .isPresent();
    }

    /**
     * Whether a row exists, for an entity named rather than typed: the existence check of a to-one
     * reference, made by a repository that may be generated by another model than the target's and so
     * does not compile against the target's class (#8100). Inside a unit of work it sees the unit's own
     * uncommitted rows - a document header created earlier in the same block.
     *
     * @param entityClassName the entity class's fully-qualified name
     * @param id the primary key
     * @return {@code true} when the row exists
     * @throws IllegalStateException when no entity of that class name is registered
     */
    public boolean existsById(String entityClassName, Object id) {
        RegisteredEntity meta = entityManager.findForClassName(entityClassName)
                                             .orElseThrow(() -> new IllegalStateException(
                                                     "Class [" + entityClassName + "] is not a registered @Entity"));
        return read(session -> mapById(session, meta, id) != null);
    }

    /**
     * Loads one row as its dynamic-map by id, seeing the caller's own uncommitted writes.
     *
     * <p>
     * Outside a unit of work each store call is its own session and the row is already committed, so a
     * plain {@code session.find} serves it (Hibernate 7: {@code get(entityName, ...)} is
     * deprecated-for-removal in favour of {@code find}). Inside a unit the row may have been persisted
     * earlier in the SAME session, and there {@code find} by id does NOT return it: an
     * {@code IDENTITY}-generated dynamic-map entity that has been flushed once (as it is the moment any
     * later write in the block flushes the session) is not served back by a subsequent {@code find} on
     * its id — it returns {@code null}. That is what made a generated document's synchronous total
     * recompute reload its own just-created header as {@code null} and give up before summing a single
     * line, so the header committed with the zeros it was inserted with while the identical line
     * recomputed correctly when POSTed on its own connection (issue #7096). An HQL query by id, run
     * after a flush, reads through to the row the block wrote — the read-your-own-writes guarantee the
     * unit makes — so inside a unit that is the path taken.
     */
    private static Map<String, Object> mapById(Session session, RegisteredEntity meta, Object id) {
        if (UNIT_OF_WORK.get() == null) {
            @SuppressWarnings("unchecked")
            Map<String, Object> found = (Map<String, Object>) session.find(meta.entityName(), id);
            return found;
        }
        session.flush();
        List<Map> rows = session.createQuery("from " + meta.entityName() + " where " + meta.idField()
                                                                                           .getName()
                + " = :id", Map.class)
                                .setParameter("id", id)
                                .getResultList();
        if (rows.isEmpty()) {
            return null;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) rows.get(0);
        return data;
    }

    /**
     * @param <T> the entity type
     * @param type the entity class
     * @return every entity of the given type
     */
    public <T> List<T> findAll(Class<T> type) {
        return findAll(type, -1, -1);
    }

    /**
     * @param <T> the entity type
     * @param type the entity class
     * @param limit max rows to return; non-positive means unlimited
     * @param offset rows to skip; non-positive means none
     * @return the requested page
     */
    public <T> List<T> findAll(Class<T> type, int limit, int offset) {
        return findAll(type, limit, offset, null);
    }

    /**
     * The same page, in a declared order. The order is an HQL fragment over the alias {@code e} (
     * {@code e.Number asc, e.Date desc}) - the generated list endpoint's default row order, which has
     * to be applied by the database rather than by the caller, or paging would hand out a different
     * slice of an undefined order on every call.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param limit max rows to return; non-positive means unlimited
     * @param offset rows to skip; non-positive means none
     * @param orderBy the {@code order by} fragment, without the keywords; blank means unordered
     * @return the requested page
     */
    public <T> List<T> findAll(Class<T> type, int limit, int offset, String orderBy) {
        RegisteredEntity meta = resolve(type);
        return read(session -> {
            String from = "from " + meta.entityName() + " e";
            Query<Map> query = session.createQuery(orderBy == null || orderBy.isBlank() ? from : from + " order by " + orderBy, Map.class);
            if (limit > 0) {
                query.setMaxResults(limit);
            }
            if (offset > 0) {
                query.setFirstResult(offset);
            }
            return mapRows(type, meta, query.getResultList());
        });
    }

    /**
     * Delete an entity instance.
     *
     * @param <T> the entity type
     * @param entity the entity to delete
     */
    public <T> void delete(T entity) {
        delete(entity, null);
    }

    /**
     * Delete an entity instance and publish it on the given topic, atomically — see
     * {@link #save(Object, String)} for what that buys. The payload is the row as it was read inside
     * the deleting transaction, not the caller's instance: a caller legitimately holds a partial
     * snapshot — an id and the couple of fields their code cares about — and publishing that hands
     * every delete reaction a payload whose unset columns are null. The abort listener that stops a
     * record's running process reads {@code ProcessIds} off it and would silently no-op, leaving the
     * process alive after its record. Before the removal the row is still there to be read, so it is.
     *
     * @param <T> the entity type
     * @param entity the entity to delete
     * @param eventTopic the topic to publish the deleted row on; {@code null} publishes nothing
     */
    public <T> void delete(T entity, String eventTopic) {
        Object id = idOf(entity);
        if (id == null) {
            return;
        }
        removeById(entity.getClass(), resolve(entity.getClass()), id, eventTopic);
    }

    /**
     * The primary-key value an entity instance carries.
     *
     * @param entity a registered entity instance
     * @return its primary key, or {@code null} when it carries none
     */
    public Object idOf(Object entity) {
        RegisteredEntity meta = resolve(entity.getClass());
        return EntityBeanMapper.toMap(entity, meta)
                               .get(meta.idField()
                                        .getName());
    }

    /**
     * Delete an entity by primary key.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param id the primary-key value
     */
    public <T> void deleteById(Class<T> type, Object id) {
        deleteById(type, id, null);
    }

    /**
     * Delete an entity by primary key and publish the deleted row on the given topic, atomically. The
     * payload is the row as it was read inside the deleting transaction, so it describes exactly what
     * was removed.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param id the primary-key value
     * @param eventTopic the topic to publish the deleted row on; {@code null} publishes nothing
     */
    public <T> void deleteById(Class<T> type, Object id, String eventTopic) {
        removeById(type, resolve(type), id, eventTopic);
    }

    /**
     * Hibernate 7 removed {@code delete(entityName, ...)} entirely. The replacement is to load the
     * managed instance first and then call {@link Session#remove(Object)} on it — Hibernate routes to
     * the correct entity type via the persistence-context state of the loaded {@link Map}.
     *
     * <p>
     * The instance loaded here is also the event payload, so a delete describes exactly what was
     * removed however the caller addressed it. It is read under the row's write lock (dirigible #9908):
     * a writer that locks the row in between - a trigger stamping its process instance - would
     * otherwise commit a value the DELETE then removes and the payload never carried. Under the lock
     * that writer either committed before the read, and the payload carries its value, or waits for the
     * delete and finds no row.
     */
    private void removeById(Class<?> type, RegisteredEntity meta, Object id, String eventTopic) {
        prepareOutbox(eventTopic != null);
        write((session, events) -> {
            Object managed = session.find(meta.entityName(), id, LockModeType.PESSIMISTIC_WRITE);
            Object deleted = eventTopic == null ? null : toBean(type, meta, managed);
            if (managed != null) {
                forgetLock(meta, id);
                session.remove(managed);
                removeTranslations(session, meta, id);
            }
            events.add(eventsOf(eventTopic, deleted, List.of()));
            return null;
        });
    }

    /**
     * @param <T> the entity type
     * @param type the entity class
     * @return the number of stored entities of the given type
     */
    public <T> long count(Class<T> type) {
        RegisteredEntity meta = resolve(type);
        return read(session -> {
            Long result = session.createQuery("select count(*) from " + meta.entityName(), Long.class)
                                 .getSingleResult();
            return result == null ? 0L : result;
        });
    }

    /**
     * Count the entities of the given type matching a typed {@link Criteria} - in the database, without
     * loading a row. Any ordering on the criteria is ignored.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param criteria the query criteria
     * @return the number of matching entities
     */
    public <T> long count(Class<T> type, Criteria criteria) {
        RegisteredEntity meta = resolve(type);
        String hql = criteria.appendConditions("select count(*) from " + meta.entityName());
        return read(session -> {
            Query<Long> query = session.createQuery(hql, Long.class);
            criteria.parameters()
                    .forEach(query::setParameter);
            Long result = query.getSingleResult();
            return result == null ? 0L : result;
        });
    }

    /**
     * Count the rows of a GENERATED entity matching a {@link Criteria}, the entity named by its owner
     * model and its name rather than typed - for a repository whose model cannot compile against the
     * owner's classes (a {@code notExists} check, dirigible #8623). Inside a unit of work it sees the
     * unit's own uncommitted rows.
     *
     * @param genFolder the owner model's generated folder name
     * @param entity the entity's name
     * @param criteria the query criteria
     * @return the number of matching rows, or empty when no such entity is registered - its model is
     *         not deployed
     */
    public OptionalLong countGenerated(String genFolder, String entity, Criteria criteria) {
        Optional<RegisteredEntity> meta = entityManager.findGenerated(genFolder, entity);
        return meta.isPresent() ? OptionalLong.of(count(meta.get()
                                                            .entityClass(),
                criteria)) : OptionalLong.empty();
    }

    /**
     * {@link #totals(Class, Criteria, List, String)} of a GENERATED entity named as in
     * {@link #countGenerated(String, String, Criteria)}, over the base values - a {@code notExists}
     * check with {@code having:} on a model it cannot compile against (dirigible #9106).
     *
     * @param genFolder the owner model's generated folder name
     * @param entity the entity's name
     * @param criteria the query criteria
     * @param sumProperties the numeric properties to sum; may be empty
     * @return the count and the sums, or empty when no such entity is registered - its model is not
     *         deployed
     */
    public Optional<Totals> totalsGenerated(String genFolder, String entity, Criteria criteria, List<String> sumProperties) {
        return entityManager.findGenerated(genFolder, entity)
                            .map(meta -> totals(meta.entityClass(), criteria, sumProperties, null));
    }

    /**
     * Execute an HQL/JPQL query against the entity. Parameters are bound by name. The query must select
     * map projections (default for dynamic-map entities — {@code from <entityName>} works out of the
     * box).
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param hql the HQL/JPQL query string
     * @param parameters named parameter bindings; may be {@code null}
     * @return the query results
     */
    public <T> List<T> query(Class<T> type, String hql, Map<String, Object> parameters) {
        return query(type, hql, parameters, -1, -1);
    }

    /**
     * One page of {@link #query(Class, String, Map)}, bounded in the database (dirigible #7982): a
     * caller that asks for a page must not be handed - and must not make the server materialise - every
     * row the query matches. The query should carry an {@code order by}, or the page is a slice of an
     * undefined order.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param hql the HQL/JPQL query string
     * @param parameters named parameter bindings; may be {@code null}
     * @param limit max rows to return; non-positive means unlimited
     * @param offset rows to skip; non-positive means none
     * @return the requested page
     */
    public <T> List<T> query(Class<T> type, String hql, Map<String, Object> parameters, int limit, int offset) {
        RegisteredEntity meta = resolve(type);
        return read(session -> {
            Query<Map> q = session.createQuery(hql, Map.class);
            if (parameters != null) {
                parameters.forEach(q::setParameter);
            }
            if (limit > 0) {
                q.setMaxResults(limit);
            }
            if (offset > 0) {
                q.setFirstResult(offset);
            }
            return mapRows(type, meta, q.getResultList());
        });
    }

    /**
     * Run a {@code select count(...)} HQL query and return its number - a filtered count in the
     * database, without loading the rows it counts (dirigible #7982).
     *
     * @param <T> the entity type the query is about (resolved, so an unregistered type fails fast)
     * @param type the entity class
     * @param countHql the HQL query, selecting a single count
     * @param parameters named parameter bindings; may be {@code null}
     * @return the count, 0 when the query yields none
     */
    public <T> long countQuery(Class<T> type, String countHql, Map<String, Object> parameters) {
        resolve(type);
        return read(session -> {
            Query<Long> q = session.createQuery(countHql, Long.class);
            if (parameters != null) {
                parameters.forEach(q::setParameter);
            }
            Long result = q.getSingleResult();
            return result == null ? 0L : result;
        });
    }

    /**
     * Find every entity of the given type matching a typed {@link Criteria}. Builds an HQL query from
     * the criteria's conditions and ordering and runs it through the same map-projection path as
     * {@link #query(Class, String, Map)} — values are bound as named parameters, never inlined.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param criteria the query criteria; {@code null} returns all rows
     * @return the matching entities
     */
    public <T> List<T> findAll(Class<T> type, Criteria criteria) {
        if (criteria == null) {
            return findAll(type);
        }
        RegisteredEntity meta = resolve(type);
        String hql = criteria.append("from " + meta.entityName());
        return query(type, hql, criteria.parameters());
    }

    /**
     * One page of {@link #findAll(Class, Criteria)}, bounded in the database (dirigible #7982).
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param criteria the query criteria; {@code null} pages over all rows
     * @param limit max rows to return; non-positive means unlimited
     * @param offset rows to skip; non-positive means none
     * @return the requested page
     */
    public <T> List<T> findAll(Class<T> type, Criteria criteria, int limit, int offset) {
        if (criteria == null) {
            return findAll(type, limit, offset);
        }
        RegisteredEntity meta = resolve(type);
        String hql = criteria.append("from " + meta.entityName());
        return query(type, hql, criteria.parameters(), limit, offset);
    }

    /**
     * Find by id in a language: a multilingual entity's translatable properties carry their translation
     * where the row has one (dirigible #9165). Without a language, or for an entity that is not
     * multilingual, this is {@link #findOne(Class, Object)}.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param id the primary key
     * @param language the language code to read in, or {@code null} for the base values
     * @return the entity, or empty if not found
     */
    public <T> Optional<T> findOne(Class<T> type, Object id, String language) {
        RegisteredEntity meta = resolve(type);
        if (!translates(meta, language)) {
            return findOne(type, id);
        }
        return read(session -> {
            if (UNIT_OF_WORK.get() != null) {
                session.flush(); // see mapById: the unit's own rows are read back by query
            }
            List<T> rows = selectTranslated(session, type, meta, language, TranslatedRead.ALIAS + "." + meta.idField()
                                                                                                            .getName()
                    + " = :id", Map.of("id", id), null, -1, -1);
            return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
        });
    }

    /**
     * Find by id in a language, or {@code null} - {@link #findOne(Class, Object, String)}.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param id the primary key
     * @param language the language code to read in, or {@code null} for the base values
     * @return the entity, or {@code null} if not found
     */
    public <T> T findById(Class<T> type, Object id, String language) {
        return findOne(type, id, language).orElse(null);
    }

    /**
     * One page in a declared order, in a language: a multilingual entity's translatable properties are
     * read, ordered and paged by their translation (dirigible #9165). Without a language, or for an
     * entity that is not multilingual, this is {@link #findAll(Class, int, int, String)}.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param limit max rows to return; non-positive means unlimited
     * @param offset rows to skip; non-positive means none
     * @param orderBy the {@code order by} fragment over the alias {@code e}; blank means unordered
     * @param language the language code to read in, or {@code null} for the base values
     * @return the requested page
     */
    public <T> List<T> findAll(Class<T> type, int limit, int offset, String orderBy, String language) {
        return findWhere(type, null, null, orderBy, limit, offset, language);
    }

    /**
     * One page of the rows matching a condition, in a declared order and a language - the read of a
     * generated list, search or master's lines. The condition and the order are HQL fragments over the
     * alias {@code e} ({@code e.Status = :status}, {@code e.Name asc}); on a multilingual entity read
     * in a language a reference to a translatable property reads its translation, so the database
     * matches, orders and pages by what the reader sees (dirigible #9165).
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param where the condition, without the keyword; blank means every row
     * @param parameters the condition's named parameters; may be {@code null}
     * @param orderBy the {@code order by} fragment, without the keywords; blank means unordered
     * @param limit max rows to return; non-positive means unlimited
     * @param offset rows to skip; non-positive means none
     * @param language the language code to read in, or {@code null} for the base values
     * @return the requested page
     */
    public <T> List<T> findWhere(Class<T> type, String where, Map<String, Object> parameters, String orderBy, int limit, int offset,
            String language) {
        RegisteredEntity meta = resolve(type);
        if (!translates(meta, language)) {
            StringBuilder hql = new StringBuilder("from ").append(meta.entityName())
                                                          .append(' ')
                                                          .append(TranslatedRead.ALIAS);
            appendClauses(hql, where, orderBy);
            return query(type, hql.toString(), parameters, limit, offset);
        }
        return read(session -> selectTranslated(session, type, meta, language, where, parameters, orderBy, limit, offset));
    }

    /**
     * Count the rows matching a condition over the alias {@code e}, in a language - the count of
     * {@link #findWhere(Class, String, Map, String, int, int, String)}.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param where the condition, without the keyword; blank means every row
     * @param parameters the condition's named parameters; may be {@code null}
     * @param language the language code to read in, or {@code null} for the base values
     * @return the number of matching rows
     */
    public <T> long countWhere(Class<T> type, String where, Map<String, Object> parameters, String language) {
        RegisteredEntity meta = resolve(type);
        if (!translates(meta, language) || where == null || where.isBlank()) {
            StringBuilder hql = new StringBuilder("select count(").append(TranslatedRead.ALIAS)
                                                                  .append(") from ")
                                                                  .append(meta.entityName())
                                                                  .append(' ')
                                                                  .append(TranslatedRead.ALIAS);
            appendClauses(hql, where, null);
            return countQuery(type, hql.toString(), parameters);
        }
        return read(session -> {
            TranslatedRead translated = new TranslatedRead(meta, language, null);
            Query<Long> query = session.createQuery(
                    "select count(" + TranslatedRead.ALIAS + ") " + translated.from() + " where " + translated.where(where), Long.class);
            translated.parameters(parameters)
                      .forEach(query::setParameter);
            Long result = query.getSingleResult();
            return result == null ? 0L : result;
        });
    }

    /**
     * One page of the rows matching a {@link Criteria}, in a language: a condition or an ordering on a
     * translatable property of a multilingual entity applies to its translation (dirigible #9165).
     * Without a language, or for an entity that is not multilingual, this is
     * {@link #findAll(Class, Criteria, int, int)}.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param criteria the query criteria; {@code null} pages over all rows
     * @param limit max rows to return; non-positive means unlimited
     * @param offset rows to skip; non-positive means none
     * @param language the language code to read in, or {@code null} for the base values
     * @return the requested page
     */
    public <T> List<T> findAll(Class<T> type, Criteria criteria, int limit, int offset, String language) {
        RegisteredEntity meta = resolve(type);
        if (!translates(meta, language)) {
            return criteria == null ? findAll(type, limit, offset) : findAll(type, criteria, limit, offset);
        }
        return read(session -> {
            TranslatedRead translated = new TranslatedRead(meta, language, collation(session, language));
            String hql = criteria == null ? translated.select() + " " + translated.from()
                    : criteria.append(translated.select() + " " + translated.from(), translated::expression, translated::orderExpression);
            return runTranslated(session, type, translated, hql, criteria == null ? null : criteria.parameters(), limit, offset);
        });
    }

    /**
     * Count the rows matching a {@link Criteria}, in a language - the count of
     * {@link #findAll(Class, Criteria, int, int, String)}.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param criteria the query criteria
     * @param language the language code to read in, or {@code null} for the base values
     * @return the number of matching rows
     */
    public <T> long count(Class<T> type, Criteria criteria, String language) {
        RegisteredEntity meta = resolve(type);
        if (!translates(meta, language)) {
            return count(type, criteria);
        }
        return read(session -> {
            TranslatedRead translated = new TranslatedRead(meta, language, null);
            Query<Long> query = session.createQuery(
                    criteria.appendConditions("select count(" + TranslatedRead.ALIAS + ") " + translated.from(), translated::expression),
                    Long.class);
            translated.parameters(criteria.parameters())
                      .forEach(query::setParameter);
            Long result = query.getSingleResult();
            return result == null ? 0L : result;
        });
    }

    /**
     * The count of the rows matching a {@link Criteria} and the sum of the given properties over them,
     * in one statement, in a language - a condition on a translatable property applies to its
     * translation, as in {@link #count(Class, Criteria, String)} (dirigible #9309).
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param criteria the query criteria
     * @param sumProperties the numeric properties to sum; may be empty
     * @param language the language code to read in, or {@code null} for the base values
     * @return the count and the sums, a sum of no value being zero
     */
    public <T> Totals totals(Class<T> type, Criteria criteria, List<String> sumProperties, String language) {
        RegisteredEntity meta = resolve(type);
        return read(session -> {
            boolean translated = translates(meta, language);
            TranslatedRead read = translated ? new TranslatedRead(meta, language, null) : null;
            UnaryOperator<String> expression = translated ? read::expression : property -> TranslatedRead.ALIAS + "." + property;
            StringBuilder select = new StringBuilder("select count(*)");
            for (String property : sumProperties) {
                select.append(", sum(")
                      .append(expression.apply(property))
                      .append(')');
            }
            String from = translated ? read.from() : "from " + meta.entityName() + " " + TranslatedRead.ALIAS;
            Query<?> query = session.createQuery(criteria.appendConditions(select + " " + from, expression));
            Map<String, Object> parameters = translated ? read.parameters(criteria.parameters()) : criteria.parameters();
            parameters.forEach(query::setParameter);
            Object result = query.getSingleResult();
            Object[] columns = result instanceof Object[] row ? row : new Object[] {result};
            Map<String, BigDecimal> sums = new LinkedHashMap<>();
            for (int i = 0; i < sumProperties.size(); i++) {
                sums.put(sumProperties.get(i), toDecimal(columns[i + 1]));
            }
            return new Totals(((Number) columns[0]).longValue(), sums);
        });
    }

    /**
     * The rows of an entity counted, summed and averaged by group, in a language (dirigible #9352): a
     * key or a condition on a translatable property of a multilingual entity reads its translation, as
     * in {@link #totals(Class, Criteria, List, String)}. A group of fewer rows than the query's minimum
     * is not answered; that one was left out is told, never which or how many. A measure of an answered
     * group that fewer rows than the minimum have a value for is not answered either: it is
     * {@code null}, as where no row has one.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param query what to group by, what to compute and which rows to count
     * @param language the language code to read in, or {@code null} for the base values
     * @return the groups, in the query's order
     */
    public <T> Groups groups(Class<T> type, GroupedQuery query, String language) {
        RegisteredEntity meta = resolve(type);
        return read(session -> {
            boolean translated = translates(meta, language);
            TranslatedRead read = translated ? new TranslatedRead(meta, language, null) : null;
            UnaryOperator<String> expression = translated ? read::expression : property -> TranslatedRead.ALIAS + "." + property;
            List<String> keys = new ArrayList<>();
            for (GroupedQuery.Key key : query.keys()) {
                String reference = expression.apply(key.property());
                keys.add(key.period() == null ? reference
                        : key.period()
                             .expression(reference));
            }
            List<String> measures = new ArrayList<>();
            for (GroupedQuery.Measure measure : query.measures()) {
                // a sum or an average skips the rows without a value, so the minimum is held to the values
                // it is computed from: of fewer, it would be one record's value in a group of many rows
                String value = expression.apply(measure.property());
                measures.add("case when count(" + value + ") >= :" + GROUP_MINIMUM_PARAMETER + " then " + measure.function()
                                                                                                                 .hql()
                        + "(" + value + ") end");
            }
            StringBuilder source = new StringBuilder(translated ? read.from() : "from " + meta.entityName() + " " + TranslatedRead.ALIAS);
            String where = translated ? read.where(query.where()) : query.where();
            if (where != null && !where.isBlank()) {
                source.append(" where ")
                      .append(where);
            }
            if (!keys.isEmpty()) {
                source.append(" group by ")
                      .append(String.join(", ", keys));
            }
            StringBuilder select = new StringBuilder("select ");
            keys.forEach(key -> select.append(key)
                                      .append(", "));
            select.append("count(*)");
            measures.forEach(measure -> select.append(", ")
                                              .append(measure));
            if (keys.isEmpty()) {
                // every row is one group: its size is held to the minimum here, a query without a
                // group by having no having
                Query<Object[]> total = session.createQuery(select.append(' ')
                                                                  .append(source)
                                                                  .toString(),
                        Object[].class);
                query.parameters()
                     .forEach(total::setParameter);
                if (!measures.isEmpty()) {
                    total.setParameter(GROUP_MINIMUM_PARAMETER, query.minimumGroupSize());
                }
                if (translated) {
                    total.setParameter(TranslatedRead.LANGUAGE_PARAMETER, language);
                }
                Groups.Group all = group(query, total.getSingleResult());
                boolean answered = all.count() >= query.minimumGroupSize();
                return new Groups(answered ? List.of(all) : List.of(), !answered && all.count() > 0, false);
            }
            Map<String, Object> parameters = translated ? read.parameters(query.parameters()) : query.parameters();
            parameters.put(GROUP_MINIMUM_PARAMETER, query.minimumGroupSize());
            select.append(' ')
                  .append(source)
                  .append(" having count(*) >= :")
                  .append(GROUP_MINIMUM_PARAMETER)
                  .append(groupOrder(query, keys, measures));
            Query<Object[]> groups = session.createQuery(select.toString(), Object[].class);
            parameters.forEach(groups::setParameter);
            if (query.limit() > 0) {
                groups.setMaxResults(query.limit() + 1);
            }
            List<Groups.Group> answered = new ArrayList<>();
            for (Object[] row : groups.getResultList()) {
                answered.add(group(query, row));
            }
            boolean more = query.limit() > 0 && answered.size() > query.limit();
            if (more) {
                answered = answered.subList(0, query.limit());
            }

            boolean smallGroupsLeftOut = false;
            if (query.minimumGroupSize() > 1) {
                Query<Long> small =
                        session.createQuery("select count(*) " + source + " having count(*) < :" + GROUP_MINIMUM_PARAMETER, Long.class);
                parameters.forEach(small::setParameter);
                small.setMaxResults(1);
                smallGroupsLeftOut = !small.getResultList()
                                           .isEmpty();
            }
            return new Groups(List.copyOf(answered), smallGroupsLeftOut, more);
        });
    }

    /**
     * The order of the groups: by their keys where one is a period, so that time reads forward;
     * otherwise the largest first, by the measure the query names or by the number of rows, the keys
     * after it so that the same call answers the same order.
     */
    private static String groupOrder(GroupedQuery query, List<String> keys, List<String> measures) {
        List<String> terms = new ArrayList<>();
        boolean byPeriod = query.keys()
                                .stream()
                                .anyMatch(key -> key.period() != null);
        if (!byPeriod) {
            terms.add((query.orderMeasure() < 0 ? "count(*)" : measures.get(query.orderMeasure())) + " desc nulls last");
        }
        keys.forEach(key -> terms.add(key + " asc nulls last"));
        return " order by " + String.join(", ", terms);
    }

    /** One answered row as a group: its keys, a period by its name, then its size and its measures. */
    private static Groups.Group group(GroupedQuery query, Object[] row) {
        List<GroupedQuery.Key> keys = query.keys();
        List<Object> values = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            GroupedQuery.Period period = keys.get(i)
                                             .period();
            values.add(period == null || row[i] == null ? row[i] : period.label(((Number) row[i]).longValue()));
        }
        long count = ((Number) row[keys.size()]).longValue();
        List<BigDecimal> measures = new ArrayList<>();
        for (int i = 0; i < query.measures()
                                 .size(); i++) {
            measures.add(measureOf(row[keys.size() + 1 + i]));
        }
        return new Groups.Group(Collections.unmodifiableList(values), count, Collections.unmodifiableList(measures));
    }

    /**
     * A measure as the exact decimal the database answered; an average, which the database answers as a
     * floating-point number, to six decimal places.
     */
    private static BigDecimal measureOf(Object value) {
        return switch (value) {
            case null -> null;
            case BigDecimal decimal -> decimal;
            case Double average -> BigDecimal.valueOf(average)
                                             .setScale(GROUP_AVERAGE_SCALE, java.math.RoundingMode.HALF_UP)
                                             .stripTrailingZeros();
            case Number number -> new BigDecimal(number.toString());
            default -> throw new IllegalStateException("A measure of [" + value.getClass() + "] is not numeric");
        };
    }

    private static BigDecimal toDecimal(Object sum) {
        return switch (sum) {
            case null -> BigDecimal.ZERO;
            case BigDecimal decimal -> decimal;
            case Number number -> new BigDecimal(number.toString());
            default -> throw new IllegalStateException("A sum of [" + sum.getClass() + "] is not numeric");
        };
    }

    /**
     * Put the translations of a language onto entities a caller's own query read - the overlay of a
     * hand-written {@code query(hql, ...)}, whose order is the query's own (dirigible #9165). Only the
     * rows of the given entities are read from the language table, a bounded number at a time, and a
     * property keeps its base value where the row has no translation. Without a language, or for an
     * entity that is not multilingual, the entities are returned as they are.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param entities the entities to translate, changed in place
     * @param language the language code to read in, or {@code null} for the base values
     * @return the same entities
     */
    public <T> List<T> translate(Class<T> type, List<T> entities, String language) {
        RegisteredEntity meta = resolve(type);
        if (!translates(meta, language) || entities.isEmpty()) {
            return entities;
        }
        Map<Object, List<T>> byId = new LinkedHashMap<>();
        for (T entity : entities) {
            Object id = idOf(entity);
            if (id != null) {
                byId.computeIfAbsent(id, key -> new ArrayList<>())
                    .add(entity);
            }
        }
        List<RegisteredEntity.PropertyInfo> properties = meta.translations()
                                                             .properties();
        StringBuilder select = new StringBuilder("select l.Id");
        properties.forEach(property -> select.append(", l.")
                                             .append(property.propertyName()));
        String hql = select.append(" from ")
                           .append(meta.translations()
                                       .entityName())
                           .append(" l where l.Language = :language and l.Id in (:ids)")
                           .toString();
        List<Object> ids = new ArrayList<>(byId.keySet());
        read(session -> {
            for (int from = 0; from < ids.size(); from += OVERLAY_BATCH) {
                List<Object[]> rows = session.createQuery(hql, Object[].class)
                                             .setParameter("language", language)
                                             .setParameter("ids", ids.subList(from, Math.min(ids.size(), from + OVERLAY_BATCH)))
                                             .getResultList();
                for (Object[] row : rows) {
                    for (T entity : byId.getOrDefault(row[0], List.of())) {
                        overlay(entity, properties, row);
                    }
                }
            }
            return null;
        });
        return entities;
    }

    /**
     * Put back, onto an entity about to be updated, the stored base value of every translatable
     * property the record has a translation of in the language and the entity still carries unchanged -
     * so a record read translated and written whole keeps its base values (dirigible #8735). A property
     * whose value differs from its translation is an edit of the translation, which the application
     * does not store (the language table is read only): it is left as sent and named in the answer, for
     * the caller to refuse rather than drop (dirigible #9597). Without a language, for an entity that
     * is not multilingual, or for a record without a translation in the language, the entity is left as
     * it is and the stored row is not read.
     *
     * @param <T> the entity type
     * @param type the entity class
     * @param entity the entity about to be updated, changed in place
     * @param language the language code the write is made in, or {@code null}
     * @return the fields whose value differs from their translation in the language, empty when none
     */
    public <T> List<String> keepBaseValues(Class<T> type, T entity, String language) {
        RegisteredEntity meta = resolve(type);
        Object id = entity == null ? null : idOf(entity);
        if (id == null || !translates(meta, language)) {
            return List.of();
        }
        List<RegisteredEntity.PropertyInfo> properties = meta.translations()
                                                             .properties();
        StringBuilder select = new StringBuilder("select l.Id");
        properties.forEach(property -> select.append(", l.")
                                             .append(property.propertyName()));
        String hql = select.append(" from ")
                           .append(meta.translations()
                                       .entityName())
                           .append(" l where l.Language = :language and l.Id = :id")
                           .toString();
        return read(session -> {
            List<Object[]> rows = session.createQuery(hql, Object[].class)
                                         .setParameter("language", language)
                                         .setParameter("id", id)
                                         .getResultList();
            if (rows.isEmpty()) {
                return List.of();
            }
            Map<String, Object> stored = mapById(session, meta, id);
            if (stored == null) {
                return List.of();
            }
            Object[] translation = rows.get(0);
            List<String> edited = new ArrayList<>();
            for (int i = 0; i < properties.size(); i++) {
                if (translation[i + 1] == null) {
                    continue;
                }
                Field field = properties.get(i)
                                        .field();
                if (Objects.equals(translation[i + 1], readField(entity, field))) {
                    writeField(entity, field, stored.get(properties.get(i)
                                                                   .propertyName()));
                } else {
                    edited.add(field.getName());
                }
            }
            return edited;
        });
    }

    /** How many ids one overlay query binds - below every supported database's parameter limit. */
    private static final int OVERLAY_BATCH = 1000;

    /** A language code that may be written into SQL: a primary subtag, letters only. */
    private static final Pattern LANGUAGE_CODE = Pattern.compile("[a-z]{2,8}");

    private final LanguageCollations collations = new LanguageCollations();

    private static boolean translates(RegisteredEntity meta, String language) {
        return meta.translations() != null && language != null && LANGUAGE_CODE.matcher(language)
                                                                               .matches();
    }

    private String collation(Session session, String language) {
        return collations.of(session, language);
    }

    private <T> List<T> selectTranslated(Session session, Class<T> type, RegisteredEntity meta, String language, String where,
            Map<String, Object> parameters, String orderBy, int limit, int offset) {
        TranslatedRead translated =
                new TranslatedRead(meta, language, orderBy == null || orderBy.isBlank() ? null : collation(session, language));
        StringBuilder hql = new StringBuilder(translated.select()).append(' ')
                                                                  .append(translated.from());
        appendClauses(hql, translated.where(where), translated.orderBy(orderBy));
        return runTranslated(session, type, translated, hql.toString(), parameters, limit, offset);
    }

    private static <T> List<T> runTranslated(Session session, Class<T> type, TranslatedRead translated, String hql,
            Map<String, Object> parameters, int limit, int offset) {
        Query<Object[]> query = session.createQuery(hql, Object[].class);
        translated.parameters(parameters)
                  .forEach(query::setParameter);
        if (limit > 0) {
            query.setMaxResults(limit);
        }
        if (offset > 0) {
            query.setFirstResult(offset);
        }
        RegisteredEntity meta = translated.meta();
        List<T> out = new ArrayList<>();
        for (Object[] row : query.getResultList()) {
            out.add(EntityBeanMapper.fromMap(type, translated.merge(row), meta));
        }
        return out;
    }

    private static void appendClauses(StringBuilder hql, String where, String orderBy) {
        if (where != null && !where.isBlank()) {
            hql.append(" where ")
               .append(where);
        }
        if (orderBy != null && !orderBy.isBlank()) {
            hql.append(" order by ")
               .append(orderBy);
        }
    }

    private static void overlay(Object entity, List<RegisteredEntity.PropertyInfo> properties, Object[] row) {
        for (int i = 0; i < properties.size(); i++) {
            if (row[i + 1] != null) {
                writeField(entity, properties.get(i)
                                             .field(),
                        row[i + 1]);
            }
        }
    }

    private static Object readField(Object entity, Field field) {
        try {
            field.setAccessible(true);
            return field.get(entity);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot read [" + field.getName() + "] of " + entity.getClass()
                                                                                                .getName(),
                    e);
        }
    }

    private static void writeField(Object entity, Field field, Object value) {
        try {
            field.setAccessible(true);
            field.set(entity, value);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot set [" + field.getName() + "] on " + entity.getClass()
                                                                                               .getName(),
                    e);
        }
    }

    /**
     * @return the number of currently registered entity types — useful in tests
     */
    public int registeredCount() {
        return entityManager.size();
    }

    /**
     * Creates the tenant's outbox table if this is the first event it records — outside the write
     * transaction, so its DDL can never poison one.
     */
    private void prepareOutbox(boolean hasEvents) {
        if (hasEvents) {
            outbox.prepare();
        }
    }

    /**
     * Builds the events a write records: the written row on its own topic, plus whatever the caller
     * wants published about other rows. A missing row publishes nothing rather than the string
     * {@code "null"}.
     */
    private static List<DomainEvent> eventsOf(String topic, Object entity, List<DomainEvent> additional) {
        if (topic == null && additional.isEmpty()) {
            return List.of();
        }
        List<DomainEvent> events = new ArrayList<>(additional.size() + 1);
        if (topic != null && entity != null) {
            events.add(new DomainEvent(topic, DerivedWrite.mark(Json.stringify(entity))));
        }
        events.addAll(additional);
        return events;
    }

    /**
     * Reads a row on the given session — inside the caller's open transaction, so it sees that
     * transaction's own uncommitted changes (the just-written row a targeted update publishes on its
     * topic). Goes through {@link #mapById} so a row written earlier in the same unit is seen here too.
     */
    private static <T> T readInTransaction(Session session, Class<T> type, RegisteredEntity meta, Object id) {
        return toBean(type, meta, mapById(session, meta, id));
    }

    @SuppressWarnings("unchecked")
    private static <T> T toBean(Class<T> type, RegisteredEntity meta, Object data) {
        return data == null ? null : EntityBeanMapper.fromMap(type, (Map<String, Object>) data, meta);
    }

    /**
     * Flushes the session's pending writes before a bulk mutation query runs inside a unit of work. A
     * targeted update is an {@code update … where id = :id} executed straight against the connection;
     * Hibernate does not first flush the block's still-in-memory {@code persist}s, so without this the
     * statement would run ahead of the very rows it depends on — the master a line was just attached
     * to, a header just created. Outside a unit there is nothing pending on this session, so it no-ops.
     */
    private static void flushBeforeMutation(Session session) {
        if (UNIT_OF_WORK.get() != null) {
            session.flush();
        }
    }

    /**
     * Removes a deleted record's rows from its language table, in the deleting transaction (dirigible
     * #9597): nothing else references them by a foreign key, so they would outlive the record. The
     * language table is mapped read only, hence a native statement, quoted the way the dialect quotes.
     */
    private static void removeTranslations(Session session, RegisteredEntity meta, Object id) {
        if (meta.translations() == null) {
            return;
        }
        Dialect dialect = session.getSessionFactory()
                                 .unwrap(SessionFactoryImplementor.class)
                                 .getJdbcServices()
                                 .getDialect();
        String table = dialect.openQuote() + meta.translations()
                                                 .tableName()
                + dialect.closeQuote();
        String idColumn = dialect.openQuote() + JavaEntityToHbmMapper.LANGUAGE_ROW_ID + dialect.closeQuote();
        session.createNativeMutationQuery("delete from " + table + " where " + idColumn + " = :id")
               .setParameter("id", id)
               .executeUpdate();
    }

    /**
     * Runs a write on the thread's open unit of work when there is one — its transaction commits it,
     * which records and dispatches the events of all its writes — otherwise in a transaction of its
     * own. The unit forgets the rows it read under a lock first - see
     * {@link #lockAndFind(Class, Object)}.
     */
    private <R> R write(Write<R> work) {
        UnitOfWork unit = UNIT_OF_WORK.get();
        if (unit != null) {
            unit.lockedRows.clear();
        }
        return insert(work);
    }

    /** {@link #write(Write)} for work that only inserts a row, so it changes none the unit has read. */
    private <R> R insert(Write<R> work) {
        UnitOfWork joined = UNIT_OF_WORK.get();
        if (joined != null) {
            R result = work.apply(joined.session, joined.events);
            release(joined.session);
            return result;
        }
        try (Session session = entityManager.getSessionFactory()
                                            .openSession()) {
            Transaction tx = session.beginTransaction();
            EventOutbox.Collector events = new EventOutbox.Collector(outbox);
            EventOutbox.Batch batch;
            R result;
            try {
                result = work.apply(session, events);
                batch = events.record(session);
                tx.commit();
            } catch (Throwable ex) {
                // Throwable for the same reason as in inUnitOfWork: an Error must roll this write
                // back rather than ride out on the try-with-resources close.
                rollback(tx, ex);
                requireNoConcurrentWrite(ex);
                throw ex;
            }
            batch.dispatch();
            return result;
        }
    }

    /**
     * Runs a read on the thread's open unit of work when there is one — so it sees that unit's own
     * uncommitted writes — otherwise on a session of its own.
     */
    private <R> R read(Function<Session, R> work) {
        UnitOfWork joined = UNIT_OF_WORK.get();
        if (joined != null) {
            R result = work.apply(joined.session);
            release(joined.session);
            return result;
        }
        try (Session session = entityManager.getSessionFactory()
                                            .openSession()) {
            return work.apply(session);
        }
    }

    /**
     * Ends a store call made inside a unit of work: what it left pending is written to the database,
     * and the session lets go of every row it holds (dirigible #9478). The unit's session lives as long
     * as the unit, and every flush - the one before each read by id, each lock and each targeted write,
     * and the one Hibernate runs before any query - compares every row the session holds with the state
     * it was read in. A session that kept what the unit wrote and read therefore made each call cost as
     * much as the unit had touched so far: a scheduled generation writing one parent, 600 children and
     * 23 lines under each took over three times as long per row as one with 100 children, with four
     * fifths of its thread's samples inside that comparison.
     *
     * <p>
     * Nothing is lost with the rows: a caller is handed a bean copied from the row and never the
     * session's own instance, the transaction and its row locks belong to the connection, and a later
     * read is answered by the database, which has every write of the unit. For the same reason no call
     * is handed a row as an earlier call left it in memory - the copy a targeted write did not touch,
     * or the instance of a row the unit inserted, which a later {@code merge} did not find.
     */
    private static void release(Session session) {
        session.flush();
        session.clear();
    }

    /** A store write: the session to write on, and where to collect the events it raises. */
    @FunctionalInterface
    private interface Write<R> {

        R apply(Session session, EventOutbox.Collector events);
    }

    /** A row by its entity and the string form of its key: callers box one key differently. */
    private record LockedRow(String entityName, String id) {
    }

    /** A change of what a unit holds, with the mode it replaced ({@code null} for none). */
    private record LockChange(LockedRow row, LockModeType previous) {
    }

    /** How many rows read under a lock a unit remembers. */
    private static final int LOCKED_ROWS = 16;

    /** The session, transaction, locks and pending events of an open {@link #inUnitOfWork} block. */
    private static final class UnitOfWork {

        private final Session session;

        private final Transaction transaction;

        /**
         * The events of the unit's writes, recorded in the outbox together as the unit's last act: in the
         * same transaction as the rows they are about, in batches instead of a statement each (#9525).
         */
        private final EventOutbox.Collector events;

        /** The row locks this unit's transaction holds. */
        private final Map<LockedRow, LockModeType> locks = new HashMap<>();

        /** How {@link #locks} came about, for a nested unit's rollback to undo. */
        private final List<LockChange> lockChanges = new ArrayList<>();

        /**
         * The rows read under {@link #locks} and not written since - see
         * {@link JavaEntityStore#lockAndFind(Class, Object)}. The latest few: children are written parent
         * by parent, and a long unit must not keep every parent it has passed.
         */
        private final Map<LockedRow, Map<String, Object>> lockedRows = new LinkedHashMap<>() {

            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<LockedRow, Map<String, Object>> eldest) {
                return size() > LOCKED_ROWS;
            }
        };

        /** What runs once the unit has ended - see {@link #runAfter(Runnable)}. */
        private final List<Runnable> after;

        /** The entities put back before the unit is run again; {@code null} when it never is. */
        private final Deque<EntitySnapshot> given;

        private UnitOfWork(Session session, EventOutbox.Collector events, List<Runnable> after, Deque<EntitySnapshot> given) {
            this.session = session;
            this.events = events;
            this.after = after;
            this.given = given;
            this.transaction = session.beginTransaction();
        }

        /** Notes what the unit now holds on a row, {@code null} for nothing. */
        private void changeLock(LockedRow row, LockModeType mode) {
            LockModeType previous = mode == null ? locks.remove(row) : locks.put(row, mode);
            lockChanges.add(new LockChange(row, previous));
        }

        /** Undoes every change noted after the first {@code count}, the latest first. */
        private void revertLocks(int count) {
            for (int i = lockChanges.size() - 1; i >= count; i--) {
                LockChange change = lockChanges.remove(i);
                if (change.previous() == null) {
                    locks.remove(change.row());
                } else {
                    locks.put(change.row(), change.previous());
                }
            }
        }
    }

    /**
     * The unit of work the current thread has open, if any. Thread-bound rather than passed around
     * because the writers that must join it — a generated repository, a calculated-field action — are
     * reached through their own objects and never see the caller's session.
     */
    private static final ThreadLocal<UnitOfWork> UNIT_OF_WORK = new ThreadLocal<>();

    /**
     * What a failed write's caller is told when the write found a row it had read already changed or
     * removed by another writer (a delete counting one row and deleting none), or could not take a row
     * lock another writer held - a lock wait that timed out, or the victim a database chose to break a
     * deadlock (dirigible #8252): a {@link ConcurrentWriteException} - a conflict with current state
     * the caller can repeat - in place of the persistence failure. Every other failure is left for the
     * caller to rethrow as it was.
     */
    private static void requireNoConcurrentWrite(Throwable failure) {
        if (!(failure instanceof ConcurrentWriteException) && isConcurrentWrite(failure)) {
            throw ConcurrentWriteException.collided(failure);
        }
    }

    private static boolean isConcurrentWrite(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (cause instanceof StaleStateException || cause instanceof OptimisticLockException
                    || cause instanceof org.hibernate.PessimisticLockException || cause instanceof PessimisticLockException
                    || cause instanceof LockTimeoutException) {
                return true;
            }
        }
        return false;
    }

    /**
     * Rolls back a transaction whose work failed, keeping the original failure as the one the caller
     * sees. A rollback that itself fails is attached to it as suppressed rather than replacing it.
     */
    private static void rollback(Transaction tx, Throwable cause) {
        try {
            if (tx.isActive()) {
                tx.rollback();
            }
        } catch (RuntimeException ex) {
            cause.addSuppressed(ex);
        }
    }

    private <T> List<T> mapRows(Class<T> type, RegisteredEntity meta, List<Map> rows) {
        if (rows == null || rows.isEmpty()) {
            return Collections.emptyList();
        }
        List<T> out = new ArrayList<>(rows.size());
        for (Map row : rows) {
            @SuppressWarnings("unchecked")
            Map<String, Object> data = (Map<String, Object>) row;
            out.add(EntityBeanMapper.fromMap(type, data, meta));
        }
        return out;
    }

    private RegisteredEntity resolve(Class<?> entityClass) {
        return entityManager.findForClass(entityClass)
                            .orElseThrow(() -> new IllegalStateException("Class [" + entityClass.getName()
                                    + "] is not a registered @Entity. "
                                    + "Ensure it has been picked up by the synchronizer (file present in the registry, no compile errors)."));
    }

    private void applyCreateAudit(Object entity, RegisteredEntity meta) {
        if (!meta.audit()
                 .any()) {
            return;
        }
        try {
            Instant now = auditNow();
            String user = currentUserSafely();
            for (RegisteredEntity.PropertyInfo p : meta.properties()) {
                if (p.createdAt()) {
                    writeTemporal(entity, p.field(), now);
                }
                if (p.createdBy() && user != null) {
                    Field f = p.field();
                    f.setAccessible(true);
                    f.set(entity, user);
                }
            }
        } catch (ReflectiveOperationException e) {
            LOGGER.warn("Failed to apply create-audit fields: {}", e.getMessage());
        }
    }

    /**
     * Puts the stored creation stamp back on an entity about to be written as a full row. The store is
     * the only writer of the {@code @CreatedAt} / {@code @CreatedBy} properties, as it is of the
     * update-audit ones: an update carries whatever the caller's object holds, so without this a body
     * that omits the stamp nulls both columns and a body that sends one rewrites who created the row
     * and when. Read on the write's own session, so inside a unit of work it sees a row the unit
     * created. A row that does not exist yet is inserted by the merge, so it is stamped as a create.
     */
    private void keepCreateAudit(Session session, Object entity, RegisteredEntity meta) {
        RegisteredEntity.AuditFlags audit = meta.audit();
        if (audit.createdAtProperty() == null && audit.createdByProperty() == null) {
            return;
        }
        Object id = EntityBeanMapper.toMap(entity, meta)
                                    .get(meta.idField()
                                             .getName());
        Map<String, Object> stored = id == null ? null : mapById(session, meta, id);
        if (stored == null) {
            applyCreateAudit(entity, meta);
            return;
        }
        Object storedEntity = toBean(entity.getClass(), meta, stored);
        try {
            for (RegisteredEntity.PropertyInfo p : meta.properties()) {
                if (p.createdAt() || p.createdBy()) {
                    Field field = p.field();
                    field.setAccessible(true);
                    field.set(entity, field.get(storedEntity));
                }
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot keep the creation stamp of [" + meta.entityName() + "] with id [" + id + "]", e);
        }
    }

    private void applyUpdateAudit(Object entity, RegisteredEntity meta) {
        if (!meta.audit()
                 .any()) {
            return;
        }
        try {
            Instant now = auditNow();
            String user = currentUserSafely();
            for (RegisteredEntity.PropertyInfo p : meta.properties()) {
                if (p.updatedAt()) {
                    writeTemporal(entity, p.field(), now);
                }
                if (p.updatedBy() && user != null) {
                    Field f = p.field();
                    f.setAccessible(true);
                    f.set(entity, user);
                }
            }
        } catch (ReflectiveOperationException e) {
            LOGGER.warn("Failed to apply update-audit fields: {}", e.getMessage());
        }
    }

    /**
     * The moment an audit stamp records, at the precision the databases store a timestamp in
     * (microseconds on H2 and PostgreSQL). {@link Instant#now()} carries nanoseconds where the clock
     * has them (Linux), so a stamp written at full precision was answered to the caller with digits the
     * stored row does not have, and the same record read back carried another value.
     */
    private static Instant auditNow() {
        return Instant.now()
                      .truncatedTo(ChronoUnit.MICROS);
    }

    private static String currentUserSafely() {
        try {
            return UserFacade.getName();
        } catch (RuntimeException e) {
            // In contexts without an authenticated user (background jobs, tests) UserFacade can
            // raise — we treat that as "no user available" and leave the field null.
            return null;
        }
    }

    private static void writeTemporal(Object entity, Field field, Instant instant) throws IllegalAccessException {
        Object value = temporalValue(field.getType(), instant);
        if (value != null) {
            field.setAccessible(true);
            field.set(entity, value);
        }
    }

    /**
     * The given moment as the given temporal type, or {@code null} for a type the audit fields do not
     * support - the entity author chose an unsupported type, and the field is left alone.
     */
    private static Object temporalValue(Class<?> type, Instant instant) {
        if (type == Instant.class) {
            return instant;
        } else if (type == Timestamp.class) {
            return Timestamp.from(instant);
        } else if (type == java.util.Date.class) {
            return java.util.Date.from(instant);
        } else if (type == java.time.LocalDateTime.class) {
            return java.time.LocalDateTime.ofInstant(instant, java.time.ZoneId.systemDefault());
        }
        return null;
    }

    private static void writeId(Object entity, RegisteredEntity meta, Object idValue) {
        try {
            Field id = meta.idField();
            id.setAccessible(true);
            Class<?> t = id.getType();
            if (idValue instanceof Number n) {
                if (t == int.class || t == Integer.class) {
                    id.set(entity, n.intValue());
                    return;
                }
                if (t == long.class || t == Long.class) {
                    id.set(entity, n.longValue());
                    return;
                }
            }
            if (t.isInstance(idValue)) {
                id.set(entity, idValue);
            }
        } catch (ReflectiveOperationException e) {
            LOGGER.warn("Failed to back-fill generated id on {}: {}", entity.getClass()
                                                                            .getName(),
                    e.getMessage());
        }
    }

}
