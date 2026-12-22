/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.repository;

import java.util.function.Supplier;

import org.eclipse.dirigible.components.base.spring.BeanProvider;
import org.eclipse.dirigible.components.data.store.java.store.JavaEntityStore;

/**
 * Runs several entity writes as ONE unit: they share a transaction, so either all of them are
 * durable or none is.
 *
 * <p>
 * Each repository call is otherwise its own transaction, which is right for a single write and
 * wrong for an operation built out of several — an invoice created from a timesheet writes the
 * header, then its lines, then flips the source's status, and a failure on the third line used to
 * leave the first two, the header and the flipped source behind: a document that exists, is marked
 * as the month's billing, and is missing what it was for.
 *
 * <p>
 * Usage from client Java: {@code return UnitOfWork.call(() -> { var header = invoices.save(...);
 * ...; return header; });}
 *
 * <p>
 * Reads made inside the block see the block's own uncommitted writes, so a guard that re-reads the
 * row it just wrote behaves as it would after a commit. Blocks nest; the outermost one owns the
 * commit. The events the writes record are handed to the broker only once the whole unit committed.
 * A document number drawn inside the block is part of it and comes back if the unit rolls back. The
 * change history deliberately stays outside it — a record of an attempt, not business state — and
 * is written once the unit has ended.
 */
public final class UnitOfWork {

    private UnitOfWork() {}

    /**
     * Runs the given work as one transaction and returns its result.
     *
     * @param <T> the result type
     * @param work the writes to perform together
     * @return whatever the work returned
     */
    public static <T> T call(Supplier<T> work) {
        return BeanProvider.getBean(JavaEntityStore.class)
                           .inUnitOfWork(work);
    }

    /**
     * Runs the given work as one transaction and returns its result, running it again (after a short
     * pause, for as long as a lock wait could last) when the database rolled it back to break a
     * deadlock - see {@link JavaEntityStore#inUnitOfWorkRetryingDeadlock(Supplier)}. Only for work that
     * is safe to run again: it builds what it writes from its arguments and from what it reads inside
     * the block.
     *
     * @param <T> the result type
     * @param work the writes to perform together
     * @return whatever the work returned
     */
    public static <T> T callRetryingDeadlock(Supplier<T> work) {
        return BeanProvider.getBean(JavaEntityStore.class)
                           .inUnitOfWorkRetryingDeadlock(work);
    }

    /**
     * {@link #callRetryingDeadlock(Supplier)} for work that writes an entity its caller built, and
     * changes it on the way (fills defaults, draws a number, takes over the generated key): every run
     * starts from the entity as it was handed over - see
     * {@link JavaEntityStore#inUnitOfWorkRetryingDeadlock(Object, Supplier)}.
     *
     * @param <T> the result type
     * @param entity the entity the work writes
     * @param work the writes to perform together
     * @return whatever the work returned
     */
    public static <T> T callRetryingDeadlock(Object entity, Supplier<T> work) {
        return BeanProvider.getBean(JavaEntityStore.class)
                           .inUnitOfWorkRetryingDeadlock(entity, work);
    }

    /**
     * Runs the given work as one transaction.
     *
     * @param work the writes to perform together
     */
    public static void run(Runnable work) {
        call(() -> {
            work.run();
            return null;
        });
    }

    /**
     * Runs the given work as a nested unit of the open one: when it throws, its own writes and their
     * events are taken back and the failure is rethrown, while the enclosing unit keeps everything else
     * and still owns the commit - see {@link JavaEntityStore#inNestedUnitOfWork(Supplier)}. Outside a
     * unit it is {@link #run(Runnable)}.
     *
     * @param work the writes that stand or fall together, apart from the rest of the unit
     */
    public static void runNested(Runnable work) {
        BeanProvider.getBean(JavaEntityStore.class)
                    .inNestedUnitOfWork(() -> {
                        work.run();
                        return null;
                    });
    }

}
