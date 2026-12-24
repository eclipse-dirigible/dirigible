/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.security;

import java.util.Collection;
import java.util.Optional;

import org.eclipse.dirigible.commons.config.AppLanguage;
import org.eclipse.dirigible.components.api.security.ActAsFacade;
import org.eclipse.dirigible.components.api.security.UserFacade;

/**
 * Identity and role lookup for the user behind the current request. The methods return whatever the
 * platform's authentication chain populated — Spring Security principal, OIDC subject, basic-auth
 * username, etc.
 * <p>
 * {@link #isInRole(String)} is the authoritative check used by {@code @Roles} dispatch in
 * controllers; {@link #getRoles()} returns the full set if you need to make a finer-grained
 * decision inside a method body.
 * <p>
 * In an unauthenticated context (anonymous request, scheduled job) the user name resolves to the
 * platform's anonymous user; role checks then defer to the platform's anonymous-mode configuration.
 */
public final class User {

    private User() {}

    public static String getName() {
        return UserFacade.getName();
    }

    /**
     * The identity PERSONAL surfaces resolve against: the acting identity when an entitled user armed
     * "act as" (delegated entry - a manager filling a timesheet in a worker's name), else the real
     * login. Use it ONLY where the question is "whose records/whose tasks" - roles, security checks and
     * audit stamping stay on {@link #getName()}, so a record entered on behalf of someone always shows
     * whose it is AND who really entered it.
     *
     * @return the effective username for personal-identity resolution
     */
    public static String getEffectiveName() {
        return ActAsFacade.effectiveUser();
    }

    public static boolean isInRole(String role) {
        return UserFacade.isInRole(role);
    }

    public static Collection<String> getRoles() {
        return UserFacade.getUserRoles();
    }

    public static String getAuthType() {
        return UserFacade.getAuthType();
    }

    public static String getSecurityToken() {
        return UserFacade.getSecurityToken();
    }

    public static String getInvocationCount() {
        return UserFacade.getInvocationCount();
    }

    /**
     * The language of the current thread's work, as the platform decides it: the language bound to the
     * thread, else the language of the request. A request that names no language answers {@code *}, and
     * work without a request (a job, a route, a timer step) and without a bound language answers
     * {@code null} and logs an error on every call.
     *
     * @return the language, {@code *} or {@code null}
     * @deprecated use {@link #findLanguage()}, which answers empty when no language is known and logs
     *             nothing (#9374)
     */
    @Deprecated
    public static String getLanguage() {
        return UserFacade.getLanguage();
    }

    /**
     * The language of the current thread when one is known, without logging anything when none is: the
     * language bound to the thread, else the request's {@code Accept-Language} negotiated against the
     * offered languages - one not offered is none. Work without a request (a job, a route, a timer
     * step) and without a bound language answers empty, where {@link #getLanguage()} logs an error.
     *
     * @return the language, or empty when none is known
     */
    public static Optional<String> findLanguage() {
        return UserFacade.findLanguage();
    }

    /**
     * The code of {@link #findLanguage()}: its primary subtag, lower case ({@code bg} of
     * {@code bg-BG}), the code the rows of a multilingual entity's language table carry - reduced by
     * the one rule the platform reads a language by.
     *
     * @return the language code, or empty when no language is known
     */
    public static Optional<String> findLanguageCode() {
        return findLanguage().flatMap(AppLanguage::of)
                             .map(AppLanguage::code);
    }

    /**
     * Binds a language to the current thread, preferred over the request's Accept-Language by every
     * read that resolves the language through {@link #findLanguage()} - the multilingual translation
     * overlay in particular. Intended for in-process renders that run outside an HTTP request (a
     * document snapshot, a mailed PDF attachment): the caller MUST clear it in a finally via
     * {@link #clearLanguage()}. Within an HTTP request the platform also clears it when the request
     * ends.
     *
     * @param language the language to bind; a null or blank value clears the binding - nothing is
     *        bound, the request's language applies - which also ends a {@link #bindNoLanguage()}
     * @deprecated use {@link #bindLanguage(String)} in a try-with-resources block, which restores the
     *             language bound before it (#9162)
     */
    @Deprecated
    public static void setLanguage(String language) {
        UserFacade.setLanguage(language);
    }

    /**
     * Clears the thread-bound language override set by {@link #setLanguage(String)}: nothing is bound,
     * the request's language applies.
     *
     * @deprecated use {@link #bindLanguage(String)} in a try-with-resources block, whose {@code close}
     *             restores the language bound before it instead of clearing it (#9374)
     */
    @Deprecated
    public static void clearLanguage() {
        UserFacade.clearLanguage();
    }

    /**
     * Binds a language to the current thread for the scope of a try-with-resources block, and restores
     * the language bound before it when the block ends. Prefer it to {@link #setLanguage(String)} and
     * {@link #clearLanguage()}: inside the handler of an event, which is bound to the language of the
     * write that raised it, clearing would leave the rest of the handler with no language (#8776).
     *
     * <pre>{@code
     * try (User.LanguageBinding binding = User.bindLanguage(language)) {
     *     // render in the language
     * }
     * }</pre>
     *
     * @param language the language to bind; a null or blank value binds nothing for the scope - the
     *        request's language applies, unlike {@link #bindNoLanguage()}
     * @return the binding; closing it restores the previous language
     */
    public static LanguageBinding bindLanguage(String language) {
        return UserFacade.bindLanguage(language)::close;
    }

    /**
     * Binds no language for the scope of a try-with-resources block - not even the request's
     * {@code Accept-Language}: a multilingual read inside it returns the base values - and restores
     * what was bound before it when the block ends. It is what a file for another system reads its rows
     * under, whose content must not depend on who produces it (#9159).
     *
     * <pre>{@code
     * try (User.LanguageBinding binding = User.bindNoLanguage()) {
     *     // read the base values
     * }
     * }</pre>
     *
     * @return the binding; closing it restores the previous language
     */
    public static LanguageBinding bindNoLanguage() {
        return UserFacade.bindNoLanguage()::close;
    }

    /**
     * A language bound by {@link #bindLanguage(String)} or {@link #bindNoLanguage()}; closing it
     * restores the language bound before.
     */
    @FunctionalInterface
    public interface LanguageBinding extends AutoCloseable {

        /** Restores the language bound before the binding. */
        @Override
        void close();
    }

    public static Integer getTimeout() {
        return UserFacade.getTimeout();
    }
}
