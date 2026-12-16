/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp;

import tools.jackson.databind.JsonNode;

/**
 * What a message sent to the endpoint is answered with.
 *
 * @param status the HTTP status
 * @param body the JSON-RPC response, or {@code null} for a message that is only acknowledged
 */
record McpAnswer(int status, JsonNode body) {

    private static final int ACCEPTED = 202;

    /** The answer to a notification: taken, with nothing to say. */
    static McpAnswer accepted() {
        return new McpAnswer(ACCEPTED, null);
    }

}
