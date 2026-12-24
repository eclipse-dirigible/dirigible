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

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * The assistant access of the tenants.
 */
@Repository("mcpTenantAccessRepository")
public interface McpTenantAccessRepository extends JpaRepository<McpTenantAccess, String> {

    /**
     * Whether any tenant has assistant access on.
     *
     * @return {@code true} when one has
     */
    boolean existsByEnabledTrue();
}
