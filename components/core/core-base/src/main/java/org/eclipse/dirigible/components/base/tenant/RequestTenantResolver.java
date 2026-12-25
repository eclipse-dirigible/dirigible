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

import java.util.Optional;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Tells the tenant a request is for, also before the request runs in it: a filter early in the
 * security chain, ahead of the one that opens the tenant's scope, can ask.
 */
public interface RequestTenantResolver {

    /**
     * The tenant a request is for, by the rules that open its scope.
     *
     * @param request the request
     * @return the id of the tenant, empty when the request names no tenant this instance serves
     */
    Optional<String> tenantIdOf(HttpServletRequest request);
}
