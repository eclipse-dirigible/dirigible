/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.administration;

import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Who makes a tool call, in which tenant, and through which assistant.
 *
 * @param tenantId the tenant the call runs in
 * @param username the person
 * @param signIn how the caller signed in
 * @param connectionId the connection an assistant's token belongs to, {@code null} for any other
 *        sign-in
 * @param clientId the assistant's client id, {@code null} for any other sign-in
 * @param clientName the name the assistant gave itself, {@code null} for any other sign-in
 */
public record McpCaller(String tenantId, String username, McpCall.SignIn signIn, Long connectionId, String clientId, String clientName) {

    private static final String BEARER = "bearer ";

    private static final String BASIC = "basic ";

    /**
     * The caller of a request.
     *
     * @param tenantId the tenant the request runs in
     * @param authentication the signed-in caller
     * @param request the request
     * @return the caller
     */
    public static McpCaller of(String tenantId, Authentication authentication, HttpServletRequest request) {
        if (authentication instanceof AssistantAuthentication assistant) {
            return new McpCaller(tenantId, authentication.getName(), McpCall.SignIn.OAUTH, assistant.connectionId(), assistant.clientId(),
                    assistant.clientName());
        }
        return new McpCaller(tenantId, authentication.getName(), signInOf(request), null, null, null);
    }

    /**
     * The person who decides on a proposal in the application: how they are signed in now, and the
     * assistant the proposal came through.
     *
     * @param tenantId the tenant the request runs in
     * @param authentication the signed-in person
     * @param request the request
     * @param proposer the caller the proposal was made by, which names the assistant
     * @return the caller
     */
    public static McpCaller deciding(String tenantId, Authentication authentication, HttpServletRequest request, McpCaller proposer) {
        return new McpCaller(tenantId, authentication.getName(), signInOf(request), proposer.connectionId(), proposer.clientId(),
                proposer.clientName());
    }

    private static McpCall.SignIn signInOf(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return McpCall.SignIn.BEARER;
        }
        if (header != null && header.regionMatches(true, 0, BASIC, 0, BASIC.length())) {
            return McpCall.SignIn.BASIC;
        }
        return McpCall.SignIn.SESSION;
    }
}
