/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.api.security;

import static java.text.MessageFormat.format;

import java.util.Collection;
import java.util.Optional;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.api.http.HttpRequestFacade;
import org.eclipse.dirigible.components.api.http.HttpSessionFacade;
import org.eclipse.dirigible.components.base.context.ContextException;
import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.eclipse.dirigible.components.base.context.ThreadContextFacade;
import org.eclipse.dirigible.components.base.http.roles.Roles;
import org.eclipse.dirigible.components.base.i18n.EffectiveLanguage;
import org.eclipse.dirigible.components.base.util.AuthoritiesUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.websocket.Session;

/**
 * The Class UserFacade.
 */
@Component
public class UserFacade {

    /** The Constant DIRIGIBLE_ANONYMOUS_USER_NAME_PROPERTY_NAME. */
    private static final String DIRIGIBLE_ANONYMOUS_USER_NAME_PROPERTY_NAME = "DIRIGIBLE_ANONYMOUS_USER_NAME_PROPERTY_NAME";

    /** The Constant DIRIGIBLE_ANONYMOUS_IDENTIFIER. */
    private static final String DIRIGIBLE_ANONYMOUS_IDENTIFIER = "dirigible-anonymous-identifier";

    /** The Constant DIRIGIBLE_ANONYMOUS_USER. */
    private static final String DIRIGIBLE_ANONYMOUS_USER = "dirigible-anonymous-user";

    /** The Constant DIRIGIBLE_JWT_USER. */
    private static final String DIRIGIBLE_JWT_USER = "dirigible-jwt-user";

    /** The Constant NO_VALID_REQUEST. */
    private static final String NO_VALID_REQUEST = "Trying to use HTTP Session Facade without a valid Session (HTTP Request/Response)";

    /** The Constant INVOCATION_COUNT. */
    private static final String INVOCATION_COUNT = "invocation.count";


    /** The Constant ANY_LANGUAGE. */
    private static final String ANY_LANGUAGE = "*";

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(UserFacade.class);

    /** The Constant GUEST. */
    private static final String GUEST = "guest";

    /** The Constant AUTH. */
    private static final String AUTH = "authorization";

    /**
     * Checks if the user is in role.
     *
     * @param role the role
     * @return true, if the user is in role
     */
    public static final boolean isInRole(String role) {
        if (Configuration.isAnonymousModeEnabled() || Configuration.isAnonymousUserEnabled()) {
            return true;
        }
        if (HttpRequestFacade.isUserInRole(Roles.DEVELOPER.getRoleName())
                || HttpRequestFacade.isUserInRole(Roles.ADMINISTRATOR.getRoleName())) {
            return true;
        }
        try {
            return HttpRequestFacade.isUserInRole(role);
        } catch (Exception e) {
            if (logger.isErrorEnabled()) {
                logger.error(e.getMessage());
            }
        }

        return false;
    }

    /**
     * Gets the user name by a given request as parameter.
     *
     * @param request the request
     * @return the user name
     */
    public static final String getName(HttpServletRequest request) {
        if (request == null) {
            return getName();
        }
        // HTTP case
        String userName = null;
        try {
            userName = request.getRemoteUser();
        } catch (Exception e) {
            if (logger.isErrorEnabled()) {
                logger.error(e.getMessage());
            }
        }
        if (userName != null) {
            return userName;
        }
        return getName();
    }

    /**
     * Gets the user name.
     *
     * @return the user name
     */
    public static final String getName() {
        return findName().orElse(GUEST);
    }

    /**
     * Gets the user name when one is known: the request's user, else the user whose action raised the
     * event the current thread is handling ({@link OriginatingUser}), else the anonymous user.
     * {@link #getName()} answers the same, falling back to {@code guest} where this answers nothing.
     *
     * @return the user name, or empty when no user is known on the current thread
     */
    public static final Optional<String> findName() {
        // HTTP case
        String userName = getRemoteUser();

        // Event case - a handler running off an event raised by a user's write
        if (userName == null) {
            userName = OriginatingUser.get()
                                      .orElse(null);
        }

        // Anonymous case
        if (userName == null) {
            userName = getAnonymousUser();
        }
        return Optional.ofNullable(userName);
    }

    /**
     * Gets the remote user.
     *
     * @return the remote user
     */
    private static String getRemoteUser() {
        try {
            if (HttpRequestFacade.isValid()) {
                return HttpRequestFacade.getRemoteUser();
            }
        } catch (Exception e) {
            if (logger.isErrorEnabled()) {
                logger.error(e.getMessage());
            }
        }
        return null;
    }

    /**
     * Gets the anonymous user.
     *
     * @return the anonymous user
     */
    private static String getAnonymousUser() {
        String userName = null;
        if (Configuration.isAnonymousModeEnabled()) {
            try {
                userName = getContextProperty(DIRIGIBLE_ANONYMOUS_IDENTIFIER);
            } catch (ContextException e) {
                if (logger.isErrorEnabled()) {
                    logger.error(e.getMessage());
                }
            }
        } else if (Configuration.isAnonymousUserEnabled()) {
            try {
                userName = getContextProperty(DIRIGIBLE_ANONYMOUS_USER);
                if (userName == null) {
                    userName = setAnonymousUser();
                }
            } catch (ContextException e) {
                if (logger.isErrorEnabled()) {
                    logger.error(e.getMessage());
                }
            }
        } else if (Configuration.isJwtModeEnabled()) {
            try {
                userName = getContextProperty(DIRIGIBLE_JWT_USER);
            } catch (ContextException e) {
                if (logger.isErrorEnabled()) {
                    logger.error(e.getMessage());
                }
            }
        }
        return userName;
    }

    /**
     * Gets the context property.
     *
     * @param property the property
     * @return the context property
     * @throws ContextException the context exception
     */
    private static String getContextProperty(String property) throws ContextException {
        if (HttpSessionFacade.isValid()) {
            return HttpSessionFacade.getAttribute(property);
        } else if (ThreadContextFacade.isValid()) {
            Object value = ThreadContextFacade.get(property);
            if ((value != null) && (value instanceof String)) {
                return (String) value;
            }
        }
        return null;
    }

    /**
     * Sets the anonymous user.
     *
     * @return the string
     */
    private static String setAnonymousUser() {
        String userName = null;
        String anonymousUserNamePropertyName = Configuration.get(DIRIGIBLE_ANONYMOUS_USER_NAME_PROPERTY_NAME);
        if (anonymousUserNamePropertyName != null) {
            userName = Configuration.get(anonymousUserNamePropertyName);
            try {
                setName(userName);
            } catch (ContextException e) {
                if (logger.isInfoEnabled()) {
                    logger.info("Error while setting userName from DIRIGIBLE_ANONYMOUS_USER_PROPERTY_NAME.", e);
                }
            }
        }
        return userName;
    }

    /**
     * Sets the user name.
     *
     * @param userName the user name
     * @throws ContextException in case of not initialized ThreadContext
     */
    public static final void setName(String userName) throws ContextException {
        if (Configuration.isAnonymousModeEnabled()) {
            setContextProperty(DIRIGIBLE_ANONYMOUS_IDENTIFIER, userName);
            if (logger.isDebugEnabled()) {
                logger.debug(
                        format("User name has been set programmatically {0} to the session as the anonymous mode is enabled", userName));
            }
        } else if (Configuration.isAnonymousUserEnabled()) {
            setContextProperty(DIRIGIBLE_ANONYMOUS_USER, userName);
            if (logger.isDebugEnabled()) {
                logger.debug(
                        format("User name has been set programmatically {0} to the session as the anonymous mode is enabled", userName));
            }
        } else if (Configuration.isJwtModeEnabled()) {
            setContextProperty(DIRIGIBLE_JWT_USER, userName);
            if (logger.isDebugEnabled()) {
                logger.debug(format("User name has been set programmatically {0} to the session as the JWT mode is enabled", userName));
            }
        } else {
            throw new SecurityException("Setting the user name programmatically is supported only when the anonymous mode is enabled");
        }
    }

    /**
     * Sets the context property.
     *
     * @param property the property
     * @param value the value
     * @throws ContextException the context exception
     */
    private static void setContextProperty(String property, String value) throws ContextException {
        if (HttpSessionFacade.isValid()) {
            HttpSessionFacade.setAttribute(property, value);
        } else {
            if (ThreadContextFacade.isValid()) {
                ThreadContextFacade.set(property, value);
            }
        }
    }

    /**
     * Gets the user name by a given request as parameter.
     *
     * @param session the session
     * @return the user name
     */
    public static final String getName(Session session) {
        if (session == null) {
            return getName();
        }
        // WebSockets case
        String userName = null;
        try {
            userName = session.getUserPrincipal()
                              .getName();
        } catch (Exception e) {
            if (logger.isErrorEnabled()) {
                logger.error(e.getMessage());
            }
        }
        if (userName != null) {
            return userName;
        }
        return getName();
    }

    /**
     * Gets the timeout.
     *
     * @return the timeout
     */
    public static final Integer getTimeout() {
        if (HttpSessionFacade.isValid()) {
            return HttpSessionFacade.getMaxInactiveInterval();
        } else {
            if (logger.isErrorEnabled()) {
                logger.error(NO_VALID_REQUEST);
            }
        }
        return 0;
    }

    /**
     * Gets the auth type.
     *
     * @return the auth type
     */
    public static String getAuthType() {
        if (HttpRequestFacade.isValid()) {
            return HttpRequestFacade.getAuthType();
        } else {
            if (logger.isErrorEnabled()) {
                logger.error(NO_VALID_REQUEST);
            }
        }
        return null;
    }

    /**
     * The Authorization header returns the type + token. Substring from the empty space to only get the
     * token.
     *
     * @return the security token
     */
    public static String getSecurityToken() {
        if (HttpRequestFacade.isValid()) {
            String token = HttpRequestFacade.getHeader(AUTH);
            return token != null && !"".equals(token) ? token.substring(token.indexOf(" ")) : "";
        } else {
            if (logger.isErrorEnabled()) {
                logger.error(NO_VALID_REQUEST);
            }
        }
        return "";
    }

    /**
     * Gets the invocation count.
     *
     * @return the invocation count
     */
    public static String getInvocationCount() {
        if (HttpSessionFacade.isValid()) {
            return HttpSessionFacade.getAttribute(INVOCATION_COUNT);
        } else {
            if (logger.isErrorEnabled()) {
                logger.error(NO_VALID_REQUEST);
            }
        }
        return null;
    }

    /**
     * The language of the current thread ({@link EffectiveLanguage#find()}): the bound one, else the
     * request's {@code Accept-Language} negotiated against the offered languages, in the offered form
     * ({@code bg_BG} is {@code bg-BG}; a language not offered is none, #9376).
     *
     * @return the language; {@code *} in a request that names none, {@code null} outside a request
     */
    public static String getLanguage() {
        Optional<String> language = EffectiveLanguage.find();
        if (language.isPresent()) {
            return language.get();
        }
        if (HttpRequestFacade.isValid()) {
            return ANY_LANGUAGE;
        }
        if (logger.isErrorEnabled()) {
            logger.error(NO_VALID_REQUEST);
        }
        return null;
    }

    /**
     * The language of the current thread when one is known ({@link EffectiveLanguage#find()}, #9162),
     * without logging anything when none is: the thread-bound language ({@link ThreadLanguage} - a
     * render's override, or the language of the user whose write raised the event being handled), else
     * the request's {@code Accept-Language} negotiated against the offered languages (#9376). A request
     * that names no offered language, any language ({@code *}) or a malformed one answers empty.
     *
     * @return the language, or empty outside a request and without a bound language
     */
    public static Optional<String> findLanguage() {
        return EffectiveLanguage.find();
    }

    /**
     * Binds a language to the current thread, preferred by {@link #getLanguage()} over the request's
     * Accept-Language header, and leaves it there. It is kept for client code that still calls it; bind
     * a language with {@link #bindLanguage(String)} in a try-with-resources instead, which restores the
     * language bound before - a {@code set} followed by {@link #clearLanguage()} erases it, so inside
     * an event handler the rest of the handler loses the event's language (#8776). A language this
     * leaves on a pooled thread does not reach the next unit of work: every pool restores or clears it
     * (#9693).
     *
     * @param language the language to bind; a null or blank value clears the binding - nothing is
     *        bound, the request's language applies - which also ends a {@link #bindNoLanguage()}
     * @deprecated bind a language with {@link #bindLanguage(String)} in a try-with-resources
     */
    @Deprecated
    public static void setLanguage(String language) {
        ThreadLanguage.set(language);
    }

    /**
     * Clears the thread-bound language override set by {@link #setLanguage(String)}.
     */
    public static void clearLanguage() {
        ThreadLanguage.clear();
    }

    /**
     * Binds a language for the scope of a try-with-resources block and restores the one bound before it
     * when the block ends (#8776) - see {@link ThreadLanguage#bind(String)}.
     *
     * @param language the language to bind; a null or blank value binds nothing for the scope - the
     *        request's language applies, unlike {@link #bindNoLanguage()}
     * @return the scope, whose {@code close} restores the previous language
     */
    public static ThreadLanguage.Scope bindLanguage(String language) {
        return ThreadLanguage.bind(language);
    }

    /**
     * Binds no language for the scope of a try-with-resources block - not even the request's - and
     * restores what was bound before it when the block ends (#9159) - see
     * {@link ThreadLanguage#bindNone()}.
     *
     * @return the scope, whose {@code close} restores the previous language
     */
    public static ThreadLanguage.Scope bindNoLanguage() {
        return ThreadLanguage.bindNone();
    }

    public static Collection<String> getUserRoles() {
        Authentication authentication = SecurityContextHolder.getContext()
                                                             .getAuthentication();
        Collection<? extends GrantedAuthority> authorities = authentication.getAuthorities();
        return AuthoritiesUtil.toRoleNames(authorities);
    }
}
