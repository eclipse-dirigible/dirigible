/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package com.zaxxer.hikari.pool;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * What a borrowed connection is being used for: the operations running on it now and the end of the
 * last one. The pool itself records an access only when the connection is returned.
 */
public final class ConnectionActivity {

    /**
     * A call that reaches the database.
     *
     * @param <T> the type of the result
     * @param <E> the type of the failure
     */
    @FunctionalInterface
    public interface Operation<T, E extends Throwable> {

        /**
         * Runs the operation.
         *
         * @return the result
         * @throws E when the operation fails
         */
        T run() throws E;
    }

    private final AtomicInteger running = new AtomicInteger();
    private volatile long lastUsedAt = System.currentTimeMillis();

    /**
     * Runs an operation, during which the connection counts as used however long it takes.
     *
     * @param <T> the type of the result
     * @param <E> the type of the failure
     * @param operation the operation
     * @return the result of the operation
     * @throws E when the operation fails
     */
    public <T, E extends Throwable> T track(Operation<T, E> operation) throws E {
        running.incrementAndGet();
        try {
            return operation.run();
        } finally {
            // before the decrement, so that a check which sees nothing running sees when it ended
            lastUsedAt = System.currentTimeMillis();
            running.decrementAndGet();
        }
    }

    boolean isIdleLongerThan(long millis) {
        return running.get() == 0 && System.currentTimeMillis() - lastUsedAt > millis;
    }
}
