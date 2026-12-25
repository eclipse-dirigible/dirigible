/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.proposal;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.tenant.TenantTeardownParticipant;
import org.eclipse.dirigible.components.base.tenant.TenantUserForgetParticipant;
import org.eclipse.dirigible.components.engine.mcp.administration.McpAccessEndParticipant;
import org.eclipse.dirigible.components.engine.mcp.authorization.McpConnectionEndParticipant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Removes the proposals that lost what they depended on: the connection of the assistant they came
 * through has ended, assistant access of their tenant was turned off, their tenant is
 * deprovisioned, or their person is forgotten. A confirmation that runs at that moment goes on, and
 * is recorded as it ends.
 */
@Component
class McpProposalsEnd
        implements McpConnectionEndParticipant, McpAccessEndParticipant, TenantTeardownParticipant, TenantUserForgetParticipant {

    private static final Logger LOGGER = LoggerFactory.getLogger(McpProposalsEnd.class);

    /** The order of this participant at deprovisioning: right after the record of tool calls (356). */
    private static final int ORDER = 357;

    private final McpProposals proposals;

    McpProposalsEnd(McpProposals proposals) {
        this.proposals = proposals;
    }

    @Override
    public void connectionEnded(long connectionId) {
        int removed = proposals.deleteOfConnection(connectionId);
        if (removed > 0) {
            LOGGER.info("Removed [{}] proposal(s) that came through the connection [{}] of an assistant, which has ended.", removed,
                    connectionId);
        }
    }

    @Override
    public void accessEnded(String tenantId, String by) {
        int removed = proposals.deleteOfTenant(tenantId);
        LOGGER.info("Removed [{}] proposal(s) of assistants of tenant [{}]: assistant access was turned off.", removed,
                LogSanitizer.sanitize(tenantId));
    }

    @Override
    public int order() {
        return ORDER;
    }

    @Override
    public void teardown(String tenantId) {
        int removed = proposals.deleteOfTenant(tenantId);
        LOGGER.info("Removed [{}] proposal(s) of assistants of tenant [{}].", removed, LogSanitizer.sanitize(tenantId));
    }

    @Override
    public void forget(String tenantId, String email) {
        int removed = proposals.deleteOfPerson(tenantId, email);
        LOGGER.info("Removed [{}] proposal(s) of assistants of a forgotten person of tenant [{}].", removed,
                LogSanitizer.sanitize(tenantId));
    }
}
