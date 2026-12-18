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

/**
 * A request the authorization server refuses, as the protocol names the reason (RFC 6749, 5.2). The
 * description is for the developer of the assistant, who reads it in a log; a person never does.
 */
final class OAuthRefusal extends Exception {

    private static final long serialVersionUID = 1L;

    static final String INVALID_REQUEST = "invalid_request";

    static final String INVALID_CLIENT = "invalid_client";

    static final String INVALID_GRANT = "invalid_grant";

    static final String INVALID_TARGET = "invalid_target";

    static final String UNSUPPORTED_GRANT_TYPE = "unsupported_grant_type";

    static final String ACCESS_DENIED = "access_denied";

    private final String error;

    private final String description;

    OAuthRefusal(String error, String description) {
        super(error + ": " + description);
        this.error = error;
        this.description = description;
    }

    String error() {
        return error;
    }

    String description() {
        return description;
    }
}
