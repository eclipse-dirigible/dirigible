/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.jobs.handler;

/**
 * Whether the current thread is running a scheduled job's handler, whoever started the run - the
 * scheduler or a person's "Run now".
 *
 * <p>
 * Nobody waits for the answer of such a run the way a person waits for a save, so what a job's
 * writes trigger can be done after it: the event outbox hands a job's events to the broker in the
 * background, whatever the deployment chose for the other writes (#9525).
 */
public final class JobThread {

    private static final ThreadLocal<Boolean> RUNNING = new ThreadLocal<>();

    private JobThread() {}

    /**
     * @return true while a job's handler runs on this thread
     */
    public static boolean isRunningJob() {
        return RUNNING.get() != null;
    }

    /**
     * Marks the current thread as running a job until the returned scope is closed, which restores what
     * was before - use it in a try-with-resources, so a pooled thread never keeps the mark.
     *
     * @return the scope to close
     */
    public static Scope enter() {
        Boolean previous = RUNNING.get();
        RUNNING.set(Boolean.TRUE);
        return () -> {
            if (previous == null) {
                RUNNING.remove();
            }
        };
    }

    /** The span of one job run; closing it ends the mark. */
    @FunctionalInterface
    public interface Scope extends AutoCloseable {

        @Override
        void close();
    }
}
