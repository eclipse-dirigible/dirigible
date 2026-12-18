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

import java.util.List;

/**
 * An assistant as its own metadata document describes it. The address of the document is the
 * assistant's client identifier: no assistant is registered with the platform beforehand.
 *
 * @param clientId the address of the document
 * @param name the name the assistant gives itself, which a person is shown next to the host the
 *        document came from - a name alone proves nothing
 * @param redirectUris the addresses the assistant may ask to be answered at
 */
record ClientMetadata(String clientId, String name, List<String> redirectUris) {

    /**
     * Whether the assistant may be answered at an address.
     *
     * @param redirectUri the address of an authorization request
     * @return {@code true} when the document declares it
     */
    boolean declares(String redirectUri) {
        return redirectUri != null && McpUrls.isRedirectAddress(redirectUri) && redirectUris.stream()
                                                                                            .anyMatch(declared -> McpUrls.redirectMatches(
                                                                                                    declared, redirectUri));
    }
}
