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

import java.util.List;
import java.util.Locale;
import java.util.Objects;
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
 * The request's language is negotiated against the languages the installation offers
 * ({@link ApplicationLanguages#get()}, #9376): its ranges are walked by weight, {@code q=0} and
 * {@code *} skipped, and the first one an offered language matches by {@link AppLanguage#pick}
 * wins, answered in the offered language's form. A header that names no offered language names
 * none: the installation answers in its own language rather than in one it does not offer.
 *
 * <p>
 * {@link #find()} is the "if any" variant, for what must stay without a language when no person is
 * behind the work: an event's originating language, the data overlay's base values. A thread bound
 * to no language on purpose ({@link ThreadLanguage#bindNone()}) has none, whatever its request says
 * (#9159).
 */
public final class EffectiveLanguage {

    /** The range a request sends when any language will do - it names none. */
    private static final String ANY = "*";

    /** The request attribute that keeps the request's negotiated language. */
    private static final String NEGOTIATED = EffectiveLanguage.class.getName() + ".negotiated";

    private EffectiveLanguage() {}

    /**
     * The language of the current thread's work, when a person's is known.
     *
     * @return the bound language, else the current request's negotiated against the offered ones, else
     *         empty
     */
    public static Optional<String> find() {
        return find(UserRequestVerifier.getRequest());
    }

    /**
     * The language a request is answered in, when one is known.
     *
     * @param request the request, may be {@code null}
     * @return the bound language, else the request's negotiated against the offered ones, else empty
     */
    public static Optional<String> find(HttpServletRequest request) {
        if (ThreadLanguage.isBoundToNone()) {
            return Optional.empty();
        }
        Optional<String> bound = normalized(ThreadLanguage.get());
        if (bound.isPresent() || request == null) {
            return bound;
        }
        return negotiated(request, request.getHeader(RequestLanguage.HEADER));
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

    /**
     * The request's negotiated language, kept on the request: every multilingual read, refusal and
     * message of the request asks for it, and the header and the offered languages do not change while
     * it is served. Reused only for the same header and the same offered languages.
     */
    private static Optional<String> negotiated(HttpServletRequest request, String header) {
        List<String> offered = ApplicationLanguages.get();
        if (request.getAttribute(NEGOTIATED) instanceof Negotiation kept && kept.answers(header, offered)) {
            return kept.language();
        }
        Optional<String> language = negotiated(RequestLanguage.ranges(header), offered);
        request.setAttribute(NEGOTIATED, new Negotiation(header, offered, language));
        return language;
    }

    /**
     * The first acceptable range an offered language matches, in that language's form - the
     * administrator's order deciding between offered languages of one primary subtag (#9376).
     */
    private static Optional<String> negotiated(List<Locale.LanguageRange> ranges, List<String> offered) {
        for (Locale.LanguageRange range : ranges) {
            if (range.getWeight() == 0 || ANY.equals(range.getRange())) {
                continue;
            }
            Optional<String> match = normalized(AppLanguage.pickInOrder(offered, range.getRange()));
            if (match.isPresent()) {
                return match;
            }
        }
        return Optional.empty();
    }

    /**
     * A request's negotiated language, with the header and the offered languages it was negotiated for.
     */
    private record Negotiation(String header, List<String> offered, Optional<String> language) {

        boolean answers(String otherHeader, List<String> otherOffered) {
            return Objects.equals(header, otherHeader) && offered.equals(otherOffered);
        }
    }

    private static Optional<String> normalized(Optional<String> language) {
        return language.flatMap(AppLanguage::of)
                       .map(AppLanguage::locale);
    }
}
