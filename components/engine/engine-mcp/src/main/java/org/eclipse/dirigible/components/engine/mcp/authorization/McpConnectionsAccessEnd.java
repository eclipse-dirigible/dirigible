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

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.engine.mcp.administration.McpAccessEndParticipant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Ends the connections of assistants in a tenant whose assistant access was turned off, so a token
 * issued before is refused at its next call and the people allow their assistants again once access
 * is on again.
 */
@Component
class McpConnectionsAccessEnd implements McpAccessEndParticipant {

    private static final Logger LOGGER = LoggerFactory.getLogger(McpConnectionsAccessEnd.class);

    private final McpConnections connections;

    McpConnectionsAccessEnd(McpConnections connections) {
        this.connections = connections;
    }

    @Override
    public void accessEnded(String tenantId, String by) {
        int ended = connections.endAllInTenant(tenantId, by);
        LOGGER.info("Ended [{}] connection(s) of assistants of tenant [{}]: assistant access was turned off.", ended,
                LogSanitizer.sanitize(tenantId));
    }
}
