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
import org.eclipse.dirigible.components.base.tenant.TenantUserForgetParticipant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Forgetting a person: deletes the record of the tool calls assistants made on the person's behalf.
 * The tenant's other people and its record of everybody else are left as they are.
 */
@Component
class McpCallRecordForgetParticipant implements TenantUserForgetParticipant {

    private static final Logger LOGGER = LoggerFactory.getLogger(McpCallRecordForgetParticipant.class);

    private final McpCallRecord record;

    McpCallRecordForgetParticipant(McpCallRecord record) {
        this.record = record;
    }

    @Override
    public void forget(String tenantId, String email) {
        int deleted = record.deleteOfPerson(tenantId, email);
        LOGGER.info("Deleted [{}] recorded tool call(s) of a forgotten person of tenant [{}].", deleted, LogSanitizer.sanitize(tenantId));
    }
}
