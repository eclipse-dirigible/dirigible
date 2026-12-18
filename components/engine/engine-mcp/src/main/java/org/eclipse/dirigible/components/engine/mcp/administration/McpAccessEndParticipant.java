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

/**
 * Takes part when assistant access of a tenant is turned off: what an assistant was allowed in that
 * tenant ends.
 */
public interface McpAccessEndParticipant {

    /**
     * Assistant access of a tenant was turned off.
     *
     * @param tenantId the tenant
     * @param by who turned it off
     */
    void accessEnded(String tenantId, String by);
}
