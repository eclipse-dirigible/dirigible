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

import java.util.Optional;

/**
 * The language bound to the current thread, preferred over a request's {@code Accept-Language}
 * wherever the platform resolves a language: the multilingual overlay, a print template, a catalog
 * message.
 *
 * <p>
 * It exists for work that runs without a request yet knows whose language it serves: a render bound
 * by generated code ({@code User.setLanguage}), and the handler of an event, which is bound - with
 * its {@link OriginatingUser} - to the language of the write that raised the event (#8776). It is
 * attribution for message and data resolution only and grants nothing.
 *
 * <p>
 * A thread may also be bound to NO language ({@link #bindNone()}): its reads take the base values
 * even inside a request whose {@code Accept-Language} names one - what an export file holds must
 * not depend on who runs it (#9159).
 */
public final class ThreadLanguage {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    /** What {@link #CURRENT} holds while no language is bound on purpose - never a language tag. */
    private static final String NONE = "";

    private ThreadLanguage() {}

    /**
     * The language bound to the current thread.
     *
     * @return the language, or empty when none is bound
     */
    public static Optional<String> get() {
        String language = CURRENT.get();
        return language == null || language.isEmpty() ? Optional.empty() : Optional.of(language);
    }

    /**
     * Whether the current thread is bound to no language on purpose ({@link #bindNone()}) - then the
     * request's language does not apply either.
     *
     * @return whether no language is bound on purpose
     */
    public static boolean isBoundToNone() {
        return NONE.equals(CURRENT.get());
    }

    /**
     * Binds a language to the current thread; whoever binds it clears it, so a pooled thread never
     * keeps it - an HTTP request's binding also ends with the request (#9043). Prefer
     * {@link OriginatingUser#bind(String, String)}, whose scope restores what was bound before.
     *
     * @param language the language; {@code null} or blank clears the binding - nothing is bound, the
     *        request's language applies - which also ends a {@link #bindNone()}
     */
    public static void set(String language) {
        if (language == null || language.isBlank()) {
            CURRENT.remove();
        } else {
            CURRENT.set(language);
        }
    }

    /** Clears the language bound to the current thread. */
    public static void clear() {
        CURRENT.remove();
    }

    /**
     * Binds a language for the scope of a try-with-resources block and, when the block ends, restores
     * the language bound before it - not none: a render inside an event handler must leave the handler
     * bound to the event's language (#8776).
     *
     * @param language the language; {@code null} or blank binds nothing for the scope - the request's
     *        language applies, unlike {@link #bindNone()}
     * @return the scope, whose {@code close} restores the previous language
     */
    public static Scope bind(String language) {
        Scope scope = new Scope(CURRENT.get());
        set(language);
        return scope;
    }

    /**
     * Binds no language for the scope of a try-with-resources block - not even the request's: the
     * multilingual overlay reads the base values - and, when the block ends, restores what was bound
     * before it.
     *
     * @return the scope, whose {@code close} restores the previous language
     */
    public static Scope bindNone() {
        Scope scope = new Scope(CURRENT.get());
        CURRENT.set(NONE);
        return scope;
    }

    /**
     * Leaves the language as it is for the scope of a try-with-resources block and, when the block
     * ends, restores what was bound before it - a binding of no language included. For a scope that
     * binds something else beside the language ({@link OriginatingUser#bind(String)}), and for a unit
     * of work on a pooled thread that runs client code, which may set a language and not clear it
     * (#9693).
     *
     * @return the scope, whose {@code close} restores the language bound before it
     */
    public static Scope keep() {
        return new Scope(CURRENT.get());
    }

    /**
     * A language bound by {@link #bind(String)} or {@link #bindNone()}; closing it restores what was
     * bound before.
     */
    public static final class Scope implements AutoCloseable {

        private final String previous;

        private Scope(String previous) {
            this.previous = previous;
        }

        /** Restores the language bound before the scope. */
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
