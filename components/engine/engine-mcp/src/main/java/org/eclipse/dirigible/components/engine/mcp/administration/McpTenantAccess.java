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

import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Whether assistants may use the MCP endpoints of a tenant, and for which roles. A tenant without a
 * row has assistant access off.
 */
@Entity
@Table(name = "DIRIGIBLE_MCP_TENANT_ACCESS")
public class McpTenantAccess {

    /** Roles are kept one per line: a role name may carry a comma, never a line break. */
    private static final String ROLE_SEPARATOR = "\n";

    /** The most characters the roles column holds. */
    static final int ROLES_LENGTH = 4000;

    @Id
    @Column(name = "MCPACC_TENANT_ID", columnDefinition = "VARCHAR", nullable = false, length = 255)
    private String tenantId;

    @Column(name = "MCPACC_ENABLED", columnDefinition = "BOOLEAN", nullable = false)
    private boolean enabled;

    @Column(name = "MCPACC_ROLES", columnDefinition = "VARCHAR", length = ROLES_LENGTH)
    private String roles;

    @Column(name = "MCPACC_CHANGED_BY", columnDefinition = "VARCHAR", nullable = false, length = 320)
    private String changedBy;

    @Column(name = "MCPACC_CHANGED_AT", columnDefinition = "TIMESTAMP", nullable = false)
    private Instant changedAt;

    /**
     * For JPA.
     */
    McpTenantAccess() {}

    /**
     * The access of a tenant as somebody has just set it.
     *
     * @param tenantId the tenant
     */
    McpTenantAccess(String tenantId) {
        this.tenantId = tenantId;
    }

    /**
     * The roles as the row keeps them.
     *
     * @param roles the role names
     * @return one role per line, sorted
     */
    static String joined(Collection<String> roles) {
        return String.join(ROLE_SEPARATOR, new TreeSet<>(roles));
    }

    public String getTenantId() {
        return tenantId;
    }

    public boolean isEnabled() {
        return enabled;
    }

    /**
     * The roles one of which a person must hold to use an assistant.
     *
     * @return the role names, none when every signed-in person may
     */
    public List<String> getRoles() {
        return roles == null || roles.isEmpty() ? List.of() : Arrays.asList(roles.split(ROLE_SEPARATOR));
    }

    public String getChangedBy() {
        return changedBy;
    }

    public Instant getChangedAt() {
        return changedAt;
    }

    void set(boolean enabled, Collection<String> roles, String by, Instant now) {
        this.enabled = enabled;
        String joined = joined(roles);
        this.roles = joined.isEmpty() ? null : joined;
        this.changedBy = by;
        this.changedAt = now;
    }
}
