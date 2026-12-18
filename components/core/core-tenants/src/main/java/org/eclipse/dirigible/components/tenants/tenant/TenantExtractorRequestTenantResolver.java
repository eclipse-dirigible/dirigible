/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.tenants.tenant;

import java.util.Optional;
import org.eclipse.dirigible.components.base.tenant.RequestTenantResolver;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.springframework.stereotype.Component;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Tells the tenant of a request by the rules {@link TenantContextInitFilter} opens its scope by.
 */
@Component
class TenantExtractorRequestTenantResolver implements RequestTenantResolver {

    private final TenantExtractor tenantExtractor;

    TenantExtractorRequestTenantResolver(TenantExtractor tenantExtractor) {
        this.tenantExtractor = tenantExtractor;
    }

    @Override
    public Optional<String> tenantIdOf(HttpServletRequest request) {
        return tenantExtractor.determineTenant(request)
                              .map(Tenant::getId);
    }
}
