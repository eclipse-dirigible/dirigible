/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.security.filter;

import com.google.common.html.HtmlEscapers;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.http.access.UserRequestVerifier;
import org.eclipse.dirigible.components.security.domain.Access;
import org.eclipse.dirigible.components.security.verifier.AccessVerifier;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.Principal;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The Security Filter.
 */
@Component
public class SecurityFilter implements Filter {

    /**
     * The Constant CONSTRAINT_SCOPE_HTTP.
     */
    public static final String CONSTRAINT_SCOPE_HTTP = "HTTP";
    /**
     * The Constant ROLE_PUBLIC.
     */
    public static final String ROLE_PUBLIC = "Public";
    /**
     * The Constant logger.
     */
    private static final Logger logger = LoggerFactory.getLogger(SecurityFilter.class);
    /**
     * The Constant SECURED_PREFIXES.
     */
    private static final Set<String> SECURED_PREFIXES = new HashSet<>();
    /**
     * The Constant ALLOWED_PREFIXES.
     */
    private static final Set<String> ALLOWED_PREFIXES = new HashSet<>();

    /** The security access verifier. */
    private final AccessVerifier securityAccessVerifier;

    /**
     * Instantiates a new security filter.
     *
     * @param securityAccessVerifier the security access verifier
     */
    @Autowired
    public SecurityFilter(AccessVerifier securityAccessVerifier) {
        this.securityAccessVerifier = securityAccessVerifier;
    }

    /**
     * Inits the security filter.
     *
     * @param filterConfig the filter config
     */
    @Override
    public void init(FilterConfig filterConfig) {
        SECURED_PREFIXES.add("/services/js");
        SECURED_PREFIXES.add("/services/ts");
        SECURED_PREFIXES.add("/services/java");
        SECURED_PREFIXES.add("/services/public");
        SECURED_PREFIXES.add("/services/web");
        SECURED_PREFIXES.add("/services/pages");
        SECURED_PREFIXES.add("/services/wiki");
        SECURED_PREFIXES.add("/services/command");
        SECURED_PREFIXES.add("/public/java");

        ALLOWED_PREFIXES.add("/services/web/resources");
        ALLOWED_PREFIXES.add("/services/js/platform");
        ALLOWED_PREFIXES.add("/services/web/theme-blimpkit");
        ALLOWED_PREFIXES.add("/public/web/resources");
        ALLOWED_PREFIXES.add("/public/js/platform");
        ALLOWED_PREFIXES.add("/public/web/theme-blimpkit");
    }

    /**
     * Do filter.
     *
     * @param request the request
     * @param response the response
     * @param chain the chain
     * @throws ServletException the servlet exception
     * @throws IOException Signals that an I/O exception has occurred.
     */
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws ServletException, IOException {

        HttpServletRequest httpServletRequest = (HttpServletRequest) request;
        HttpServletResponse httpServletResponse = (HttpServletResponse) response;

        String path =
                !"".equals(httpServletRequest.getServletPath()) ? httpServletRequest.getServletPath() : IRepositoryStructure.SEPARATOR;
        if (!isAllowed(path)) {
            for (String prefix : SECURED_PREFIXES) {
                if (path.startsWith(prefix)) {
                    path = path.substring(prefix.length());
                    break;
                }
            }
            Optional<String> refusal = refusal(httpServletRequest, path, httpServletRequest.getMethod());
            if (refusal.isPresent()) {
                forbidden(path, refusal.get(), httpServletResponse);
                return;
            }
        }

        chain.doFilter(request, response);
    }

    /**
     * Decides whether the caller of a request may reach a path, by the access constraints that match
     * the path and the method. The filter asks for the request's own path; a component that reaches an
     * operation on a caller's behalf by another way than its URL asks for the path the operation is
     * served at, so the constraints hold on both ways.
     *
     * @param request the request that carries the caller
     * @param path the path the constraints are matched against, without its secured prefix
     * @param method the HTTP method the constraints are matched against
     * @return the reason the caller is refused, or empty when the caller may pass
     */
    public Optional<String> refusal(HttpServletRequest request, String path, String method) {
        Principal principal = request.getUserPrincipal();
        List<Access> securityAccesses = securityAccessVerifier.getMatchingSecurityAccesses(CONSTRAINT_SCOPE_HTTP, path, method);
        if (securityAccesses.isEmpty()) {
            if (!Configuration.isAnonymousModeEnabled() && principal == null && !Configuration.isJwtModeEnabled()) {
                return Optional.of("No logged in user and no white list constraints");
            }
            return Optional.empty();
        }
        if (principal == null && !Configuration.isJwtModeEnabled()) {
            // white list check
            for (Access securityAccess : securityAccesses) {
                if (ROLE_PUBLIC.equalsIgnoreCase(securityAccess.getRole())) {
                    return Optional.empty();
                }
            }
            return Optional.of("No logged in user");
        }
        for (Access securityAccess : securityAccesses) {
            if (ROLE_PUBLIC.equalsIgnoreCase(securityAccess.getRole())
                    || UserRequestVerifier.isUserInRole(request, securityAccess.getRole())) {
                return Optional.empty();
            }
        }
        return Optional.of("The logged in user does not have any of the required roles for the requested URI");
    }

    /**
     * Checks if is allowed.
     *
     * @param path the path
     * @return true, if is allowed
     */
    private boolean isAllowed(String path) {
        for (String prefix : ALLOWED_PREFIXES) {
            if (path.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Forbidden.
     *
     * @param uri the uri
     * @param message the message
     * @param response the response
     * @throws IOException Signals that an I/O exception has occurred.
     */
    private void forbidden(String uri, String message, HttpServletResponse response) throws IOException {
        String error = String.format("Requested URI [%s] is forbidden: %s", uri, message);
        if (logger.isWarnEnabled()) {
            logger.warn(error);
        }
        response.sendError(HttpServletResponse.SC_FORBIDDEN, HtmlEscapers.htmlEscaper()
                                                                         .escape(error));
    }

    /**
     * Destroy.
     */
    @Override
    public void destroy() {
        // Not Used
    }

}
