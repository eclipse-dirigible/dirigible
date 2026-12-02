/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.service;

import java.util.function.Supplier;

/**
 * Runs a block as ONE unit of work on the application's records: the writes made inside it commit
 * together when it returns and roll back together when it throws (issue #8962).
 *
 * <p>
 * The engine runs on the system database and the records a process's steps write live in the
 * application's, so the engine's own transaction cannot take those writes back. The module that
 * stores the records implements this; a task completion runs its steps inside it, and each step on
 * a savepoint of it.
 */
public interface RecordsUnitOfWork {

    /**
     * Runs the block as one unit of work; inside a unit that is already open, the block joins it.
     *
     * @param <R> the block's result type
     * @param work the block to run
     * @return whatever the block returned
     */
    <R> R inUnitOfWork(Supplier<R> work);

    /**
     * Runs the block as a nested unit of the open one, on a savepoint: when it throws, its own writes
     * are taken back and the failure is rethrown, while the enclosing unit stays usable and still owns
     * the commit.
     *
     * @param <R> the block's result type
     * @param work the block to run
     * @return whatever the block returned
     */
    <R> R inNestedUnitOfWork(Supplier<R> work);

    /**
     * Whether the current thread runs inside a unit of work.
     *
     * @return {@code true} while a unit of work is open on this thread
     */
    boolean isInUnitOfWork();
}
