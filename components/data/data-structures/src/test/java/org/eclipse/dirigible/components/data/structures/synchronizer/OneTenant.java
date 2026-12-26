/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;

/** The tenant context of a test over one database. */
final class OneTenant {

    private OneTenant() {}

    static TenantContext context() {
        Tenant tenant = mock(Tenant.class);
        when(tenant.getId()).thenReturn("default-tenant");
        TenantContext context = mock(TenantContext.class);
        when(context.getCurrentTenant()).thenReturn(tenant);
        return context;
    }

}
