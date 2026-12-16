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

import java.io.Serializable;
import java.time.Instant;

/**
 * What an assistant asked for, kept in the person's session while the person decides: the assistant
 * as its metadata document names it, where to send the answer, the PKCE challenge the code will be
 * bound to, the MCP endpoint the tokens will be for, and the person and tenant the request was made
 * in.
 *
 * @param clientId the address of the assistant's metadata document, which is its identifier
 * @param clientName the name the document gives the assistant
 * @param redirectUri where the answer is sent
 * @param state the assistant's own value, returned untouched; may be {@code null}
 * @param codeChallenge the S256 challenge of the assistant's code verifier
 * @param resource the MCP endpoint, in its one spelling
 * @param application the application the endpoint belongs to; {@code null} for the endpoint of
 *        every application together
 * @param issuer the address the platform was reached at
 * @param tenantId the tenant the person works in
 * @param username the person
 * @param createdAt when the request arrived
 */
record AuthorizationRequest(String clientId, String clientName, String redirectUri, String state, String codeChallenge, String resource,
        String application, String issuer, String tenantId, String username, Instant createdAt) implements Serializable {

    boolean isExpired(Instant now) {
        return createdAt.plus(McpOAuth.REQUEST_LIFETIME)
                        .isBefore(now);
    }
}
