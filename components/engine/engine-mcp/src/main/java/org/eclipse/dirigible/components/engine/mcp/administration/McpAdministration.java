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

import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.base.http.roles.ApplicationRoles;
import org.eclipse.dirigible.components.base.http.roles.Roles.RoleNames;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Where the administration of assistant access is answered, and who administers it: the tenant's
 * owner, and the instance's administrators and operators.
 */
public final class McpAdministration {

    private static final String BASE = "/" + BaseEndpoint.PREFIX_ENDPOINT_SECURED + "security/mcp";

    /** The assistant access of the tenant the request is in. */
    public static final String ACCESS = BASE + "/access";

    /** The connections of everybody in the tenant. */
    public static final String CONNECTIONS = BASE + "/administration/connections";

    /** The record of the tool calls made in the tenant. */
    public static final String CALLS = BASE + "/administration/calls";

    private McpAdministration() {}

    /**
     * Whether the caller of a request administers assistant access in its tenant.
     *
     * @param request the request
     * @return {@code true} for the tenant's owner, an administrator or an operator
     */
    public static boolean canManage(HttpServletRequest request) {
        return request.isUserInRole(ApplicationRoles.OWNER) || request.isUserInRole(RoleNames.ADMINISTRATOR)
                || request.isUserInRole(RoleNames.OPERATOR);
    }
}
