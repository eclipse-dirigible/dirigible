/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.tenant;

import java.util.List;

/**
 * Counts what runs for a tenant in one process engine.
 *
 * <p>
 * The tenant provisioning API's {@code GET tenants/{id}/inventory} asks every bean of this type, so
 * the module that owns the route depends on no engine. It is asked before a tenant is deprovisioned
 * or copied elsewhere: a tenant's process instances are the engine's rows, they are in no export,
 * and somebody has to be told how many of them end with the tenant.
 *
 * <p>
 * An implementation <b>reads</b>: it changes and locks nothing, and its numbers are those of the
 * moment. A suspended tenant's instances are suspended and still the tenant's - they are counted
 * exactly as they were before the suspension. The platform's own system processes are not the
 * tenant's work and are left out.
 */
public interface TenantProcessInventory {

    /**
     * Counts the tenant's running process instances and what they wait on, by process.
     *
     * @param tenantId the tenant
     * @return one entry for every process the tenant has a running instance of, by the process's key;
     *         empty when nothing runs
     */
    List<TenantProcessCount> count(String tenantId);
}
