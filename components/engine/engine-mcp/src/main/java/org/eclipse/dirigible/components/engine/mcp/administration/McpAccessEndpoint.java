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

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.http.roles.ApplicationRoles;
import org.eclipse.dirigible.components.base.http.roles.Roles;
import org.eclipse.dirigible.components.base.http.roles.Roles.RoleNames;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import jakarta.annotation.security.RolesAllowed;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The assistant access of the tenant the request is in: whether assistants may use its MCP
 * endpoints, and for which roles. Everybody signed in reads whether it is on and whether they may
 * use an assistant; the tenant's owner, an administrator and an operator read the rest and change
 * it.
 */
@RestController
class McpAccessEndpoint {

    /** The longest role name taken. */
    private static final int ROLE_NAME_LENGTH = 255;

    /** The roles of the instance, which an assistant's sign-in never carries. */
    private static final Set<String> PLATFORM_ROLES = Arrays.stream(Roles.values())
                                                            .map(Roles::getRoleName)
                                                            .collect(Collectors.toUnmodifiableSet());

    /**
     * A change of the access.
     *
     * @param enabled whether it is on
     * @param roles the roles one of which a person must hold, none for every signed-in person; absent
     *        or {@code null} to keep the roles as they are
     */
    record Change(Boolean enabled, List<String> roles) {
    }

    private final McpTenantAccessService access;

    private final TenantContext tenantContext;

    McpAccessEndpoint(McpTenantAccessService access, TenantContext tenantContext) {
        this.access = access;
        this.tenantContext = tenantContext;
    }

    /**
     * The assistant access of the tenant, as the caller may read it.
     *
     * @param request the request
     * @return whether it is on and whether the caller may use an assistant; for the people who
     *         administer it also the roles, who changed it last, and the limits
     */
    @GetMapping(McpAdministration.ACCESS)
    Map<String, Object> read(HttpServletRequest request) {
        return shown(request);
    }

    /**
     * Sets the assistant access of the tenant. Turning it off ends every connection of an assistant in
     * the tenant. A change that names no roles keeps the roles the access is limited to; only an
     * explicit list, the empty one included, changes them.
     *
     * @param change the new access
     * @param request the request of the person who changes it
     * @return the access as it is now
     */
    @PutMapping(path = McpAdministration.ACCESS, consumes = MediaType.APPLICATION_JSON_VALUE)
    @RolesAllowed({ApplicationRoles.OWNER, RoleNames.ADMINISTRATOR, RoleNames.OPERATOR})
    Map<String, Object> change(@RequestBody Change change, HttpServletRequest request) {
        if (change == null || change.enabled() == null) {
            throw Refusal.badRequest("application-core:refusals.mcp.enabledRequired", "Say whether assistant access is on.")
                         .about("enabled");
        }
        access.set(tenantId(), change.enabled(), checkedRoles(change.roles()), request.getRemoteUser());
        return shown(request);
    }

    private Map<String, Object> shown(HttpServletRequest request) {
        String tenantId = tenantId();
        McpTenantAccessService.Policy policy = access.policyOf(tenantId);
        Authentication authentication = SecurityContextHolder.getContext()
                                                             .getAuthentication();
        boolean canManage = McpAdministration.canManage(request);
        Map<String, Object> shown = new LinkedHashMap<>();
        shown.put("enabled", policy.enabled());
        shown.put("admitted",
                authentication != null && access.admission(tenantId, authentication) == McpTenantAccessService.Admission.ADMITTED);
        shown.put("oauth", DirigibleConfig.MCP_OAUTH_ENABLED.getBooleanValue());
        shown.put("canManage", canManage);
        if (canManage) {
            shown.put("roles", policy.roles());
            shown.put("changedBy", policy.changedBy());
            shown.put("changedAt", policy.changedAt() == null ? null
                    : policy.changedAt()
                            .toString());
            Map<String, Object> limits = new LinkedHashMap<>();
            limits.put("callsPerPersonPerMinute", DirigibleConfig.MCP_CALLS_PER_PERSON_PER_MINUTE.getIntValue());
            limits.put("callsPerTenantPerMinute", DirigibleConfig.MCP_CALLS_PER_TENANT_PER_MINUTE.getIntValue());
            limits.put("maxResultBytes", DirigibleConfig.MCP_MAX_RESULT_BYTES.getIntValue());
            limits.put("recordRetentionDays", DirigibleConfig.MCP_CALL_RECORD_RETENTION_DAYS.getIntValue());
            shown.put("limits", limits);
        }
        return shown;
    }

    private String tenantId() {
        return tenantContext.getCurrentTenant()
                            .getId();
    }

    private static Set<String> checkedRoles(List<String> roles) {
        if (roles == null) {
            // not said: the service keeps what is stored
            return null;
        }
        Set<String> checked = new TreeSet<>();
        for (String role : roles) {
            String name = role == null ? "" : role.trim();
            if (name.isEmpty() || name.length() > ROLE_NAME_LENGTH || name.contains("\n") || name.contains("\r")) {
                throw Refusal.badRequest("application-core:refusals.mcp.roleInvalid",
                        "A role name is empty, longer than 255 characters or spans more than one line.")
                             .about("roles");
            }
            if (PLATFORM_ROLES.contains(name)) {
                throw Refusal.badRequest("application-core:refusals.mcp.platformRole",
                        "{role} is a role of the instance, which an assistant never carries. Choose a role of the application.", "role",
                        name)
                             .about("roles");
            }
            checked.add(name);
        }
        if (McpTenantAccess.joined(checked)
                           .length() > McpTenantAccess.ROLES_LENGTH) {
            throw Refusal.badRequest("application-core:refusals.mcp.rolesTooLong", "These are more roles than can be kept. Choose fewer.")
                         .about("roles");
        }
        return checked;
    }
}
