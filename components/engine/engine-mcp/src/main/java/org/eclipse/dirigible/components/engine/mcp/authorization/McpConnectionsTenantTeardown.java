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
import org.eclipse.dirigible.components.base.tenant.TenantTeardownParticipant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Deprovisioning: deletes the connections assistants have in the tenant, their tokens with them.
 * The tenant id of a connection is a plain column, so a tenant registered again under the same id
 * would otherwise find them.
 */
@Component
class McpConnectionsTenantTeardown implements TenantTeardownParticipant {

    private static final Logger LOGGER = LoggerFactory.getLogger(McpConnectionsTenantTeardown.class);

    /** The order of this participant: rows describing what the tenant's users allowed, next to them. */
    private static final int ORDER = 355;

    private final McpConnections connections;

    McpConnectionsTenantTeardown(McpConnections connections) {
        this.connections = connections;
    }

    @Override
    public int order() {
        return ORDER;
    }

    @Override
    public void teardown(String tenantId) {
        int deleted = connections.deleteOfTenant(tenantId);
        LOGGER.info("Deleted [{}] connection(s) of assistants of tenant [{}].", deleted, LogSanitizer.sanitize(tenantId));
    }
}
