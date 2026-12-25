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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.dirigible.components.base.http.roles.ApplicationRoles;
import org.eclipse.dirigible.components.base.http.roles.Roles.RoleNames;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import jakarta.annotation.security.RolesAllowed;

/**
 * The record of the tool calls assistants made in the tenant the request is in, for the people who
 * administer assistant access there: by person, by application, or all of them, the newest first.
 */
@RestController
@RolesAllowed({ApplicationRoles.OWNER, RoleNames.ADMINISTRATOR, RoleNames.OPERATOR})
class McpCallsEndpoint {

    /** How many calls a page has when the reader does not say. */
    private static final int DEFAULT_PAGE = 50;

    private final McpCallRecord record;

    private final TenantContext tenantContext;

    McpCallsEndpoint(McpCallRecord record, TenantContext tenantContext) {
        this.record = record;
        this.tenantContext = tenantContext;
    }

    /**
     * Reads a page of the record.
     *
     * @param person only the calls of this person, matched ignoring case
     * @param application only the calls of tools of this application
     * @param before only the calls before the call of this id: the next page
     * @param limit the most calls answered, 50 by default and 200 at most
     * @return {@code calls}, the newest first, and {@code next}, the id to read the next page before,
     *         {@code null} after the last page
     */
    @GetMapping(McpAdministration.CALLS)
    Map<String, Object> read(@RequestParam(name = "person", required = false) String person,
            @RequestParam(name = "application", required = false) String application,
            @RequestParam(name = "before", required = false) Long before,
            @RequestParam(name = "limit", required = false, defaultValue = "" + DEFAULT_PAGE) int limit) {
        List<McpCall> calls = record.find(tenantContext.getCurrentTenant()
                                                       .getId(),
                blankToNull(person), blankToNull(application), before, limit);
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("calls", calls.stream()
                               .map(McpCallsEndpoint::shown)
                               .toList());
        page.put("next", calls.size() < Math.clamp(limit, 1, McpCallRecord.MAX_PAGE) ? null
                : calls.getLast()
                       .getId());
        return page;
    }

    private static Map<String, Object> shown(McpCall call) {
        Map<String, Object> shown = new LinkedHashMap<>();
        shown.put("id", call.getId());
        shown.put("calledAt", call.getCalledAt()
                                  .toString());
        shown.put("person", call.getUsername());
        shown.put("signIn", call.getSignIn()
                                .name());
        shown.put("connectionId", call.getConnectionId());
        shown.put("clientName", call.getClientName());
        shown.put("clientId", call.getClientId());
        shown.put("groupEndpoint", call.isGroupEndpoint());
        shown.put("application", call.getApplication());
        shown.put("tool", call.getTool());
        shown.put("outcome", call.getOutcome()
                                 .name());
        shown.put("resultBytes", call.getResultBytes());
        shown.put("durationMillis", call.getDurationMillis());
        shown.put("proposalId", call.getProposalId());
        return shown;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
