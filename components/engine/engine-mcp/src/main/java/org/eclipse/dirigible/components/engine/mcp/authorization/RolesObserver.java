/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.authorization;

import java.time.Duration;
import java.util.Set;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Where the roles of a person arrive from the identity provider at sign-in, records them on the
 * person's connections every time the person is seen: a request the security chain has let through
 * carries the person, the tenant and the roles the person holds there right now. A change of roles
 * is recorded at once, the same roles again at most every few minutes.
 *
 * <p>
 * It is an interceptor of the served request and no filter of the chain: only after the whole chain
 * are the tenant and the roles the ones the request is served with.
 */
@Component
class RolesObserver implements HandlerInterceptor, WebMvcConfigurer {

    private static final Duration RECORDED_AGAIN_AFTER = Duration.ofMinutes(5);

    private static final long MAX_PEOPLE = 10_000;

    private final Cache<String, Set<String>> recorded = Caffeine.newBuilder()
                                                                .maximumSize(MAX_PEOPLE)
                                                                .expireAfterWrite(RECORDED_AGAIN_AFTER)
                                                                .build();

    private final McpConnections connections;

    private final McpTenants tenants;

    private final PersonRoles roles;

    RolesObserver(McpConnections connections, McpTenants tenants, PersonRoles roles) {
        this.connections = connections;
        this.tenants = tenants;
        this.roles = roles;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!McpOAuth.enabled() || roles.readFromUsers()) {
            return true;
        }
        Authentication authentication = SecurityContextHolder.getContext()
                                                             .getAuthentication();
        if (authentication == null || !authentication.isAuthenticated() || authentication instanceof AnonymousAuthenticationToken
                || authentication instanceof McpTokenAuthentication) {
            return true;
        }
        String tenantId = tenants.current()
                                 .getId();
        String username = authentication.getName();
        Set<String> held = PersonRoles.heldBy(authentication);
        String person = tenantId + "\n" + username;
        if (!held.equals(recorded.getIfPresent(person))) {
            connections.observe(tenantId, username, held);
            recorded.put(person, held);
        }
        return true;
    }
}
