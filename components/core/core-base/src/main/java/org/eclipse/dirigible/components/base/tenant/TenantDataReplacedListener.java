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

/**
 * Told when the rows of a tenant's tables were written by something else than the component that
 * owns them - a tenant's import replaces them all.
 *
 * <p>
 * A component that keeps in memory what it read from a tenant's table (its access grants, its
 * settings) is the only writer of that table as far as its cache knows. Whatever writes the table
 * directly calls every listener bean afterwards, so the module that writes depends on none of the
 * modules that cache. A listener forgets what it holds of the tenant and reads it again on the next
 * use; it does not read the tables itself, which may still be between two copies.
 *
 * <p>
 * The call may come more than once for one replacement and for a tenant the listener holds nothing
 * of. It reaches the listeners of this instance only: like the caches themselves, it is per node.
 */
public interface TenantDataReplacedListener {

    /**
     * Forgets what this component holds in memory of the tenant's tables.
     *
     * @param tenantId the id of the tenant whose tables were written
     */
    void tenantDataReplaced(String tenantId);
}
