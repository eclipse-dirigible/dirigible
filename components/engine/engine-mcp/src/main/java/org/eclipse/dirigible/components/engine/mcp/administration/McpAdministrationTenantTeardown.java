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

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.tenant.TenantTeardownParticipant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Deprovisioning: deletes the assistant access of the tenant and the record of the tool calls made
 * in it. Both are kept by a plain tenant id column, so a tenant registered again under the same id
 * would otherwise find them.
 */
@Component
class McpAdministrationTenantTeardown implements TenantTeardownParticipant {

    private static final Logger LOGGER = LoggerFactory.getLogger(McpAdministrationTenantTeardown.class);

    /** The order of this participant: right after the connections of assistants (355). */
    private static final int ORDER = 356;

    private final McpTenantAccessService access;

    private final McpCallRecord record;

    McpAdministrationTenantTeardown(McpTenantAccessService access, McpCallRecord record) {
        this.access = access;
        this.record = record;
    }

    @Override
    public int order() {
        return ORDER;
    }

    @Override
    public void teardown(String tenantId) {
        access.delete(tenantId);
        int deleted = record.deleteOfTenant(tenantId);
        LOGGER.info("Deleted the assistant access and [{}] recorded tool call(s) of tenant [{}].", deleted,
                LogSanitizer.sanitize(tenantId));
    }
}
