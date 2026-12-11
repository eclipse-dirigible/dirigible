/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.i18n;

import java.util.Optional;

import org.eclipse.dirigible.commons.config.AppLanguage;
import org.eclipse.dirigible.commons.config.ApplicationLanguages;
import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.eclipse.dirigible.components.base.http.access.UserRequestVerifier;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Which language a piece of work is in - the one answer every layer reads (#9162): the language
 * bound to the thread ({@link ThreadLanguage}: a render's, a listener's originating one, a process
 * step's), else the request's {@code Accept-Language}, else - for {@link #current()} - the
 * installation's default ({@link ApplicationLanguages#defaultLanguage()}, the tenant's within a
 * tenant scope). Each answer is normalized ({@link AppLanguage#locale()}).
 *
 * <p>
 * {@link #find()} is the "if any" variant, for what must stay without a language when no person is
 * behind the work: an event's originating language, the data overlay's base values. A thread bound
 * to no language on purpose ({@link ThreadLanguage#bindNone()}) has none, whatever its request says
 * (#9159).
 */
public final class EffectiveLanguage {

    private EffectiveLanguage() {}

    /**
     * The language of the current thread's work, when a person's is known.
     *
     * @return the bound language, else the current request's, else empty
     */
    public static Optional<String> find() {
        return find(UserRequestVerifier.getRequest());
    }

    /**
     * The language a request is answered in, when one is known.
     *
     * @param request the request, may be {@code null}
     * @return the bound language, else the request's, else empty
     */
    public static Optional<String> find(HttpServletRequest request) {
        if (ThreadLanguage.isBoundToNone()) {
            return Optional.empty();
        }
        Optional<String> bound = normalized(ThreadLanguage.get());
        if (bound.isPresent() || request == null) {
            return bound;
        }
        return normalized(RequestLanguage.firstRange(request.getHeader(RequestLanguage.HEADER)));
    }

    /**
     * The language of the current thread's work, the installation's default when no person's is known.
     *
     * @return the language
     */
    public static String current() {
        return find().orElseGet(ApplicationLanguages::defaultLanguage);
    }

    /**
     * The language a request is answered in, the installation's default when it names none.
     *
     * @param request the request, may be {@code null}
     * @return the language
     */
    public static String current(HttpServletRequest request) {
        return find(request).orElseGet(ApplicationLanguages::defaultLanguage);
    }

    private static Optional<String> normalized(Optional<String> language) {
        return language.flatMap(AppLanguage::of)
                       .map(AppLanguage::locale);
    }
}
