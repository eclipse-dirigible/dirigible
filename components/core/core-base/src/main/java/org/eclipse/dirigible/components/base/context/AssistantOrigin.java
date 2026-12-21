/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.context;

/**
 * Whether the current thread is writing a change an assistant proposed and its author has just
 * confirmed. The write is the person's own - their roles, their name on it - and this is what lets
 * the record of the change say where it came from.
 *
 * <p>
 * Bound only by the platform, around the one write a confirmation makes. Nothing a caller sends
 * binds it.
 */
public final class AssistantOrigin {

    private static final ThreadLocal<Boolean> CURRENT = new ThreadLocal<>();

    private AssistantOrigin() {}

    /**
     * Whether the thread is writing a confirmed proposal of an assistant.
     *
     * @return {@code true} between {@link #bind()} and the close of its binding
     */
    public static boolean isBound() {
        return Boolean.TRUE.equals(CURRENT.get());
    }

    /**
     * Marks the thread as writing a confirmed proposal until the returned binding is closed, which
     * restores what was bound before - use it in a try-with-resources, so a pooled thread never keeps
     * it.
     *
     * @return the binding to close
     */
    public static Binding bind() {
        Binding binding = new Binding(CURRENT.get());
        CURRENT.set(Boolean.TRUE);
        return binding;
    }

    /** A mark made by {@link #bind()}; closing it restores what was bound before. */
    public static final class Binding implements AutoCloseable {

        private final Boolean previous;

        private Binding(Boolean previous) {
            this.previous = previous;
        }

        /** Restores what was bound before this binding. */
        @Override
        public void close() {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }
}
