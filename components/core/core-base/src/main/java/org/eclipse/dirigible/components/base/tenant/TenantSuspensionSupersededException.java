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
 * Ends the suspension of a tenant that is not to be suspended any more: it was resumed, or is being
 * deprovisioned, while its suspension was still running.
 */
public class TenantSuspensionSupersededException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Instantiates a new exception.
     *
     * @param tenantId the id of the tenant
     */
    public TenantSuspensionSupersededException(String tenantId) {
        super("The suspension of tenant [" + tenantId + "] was given up: the tenant was resumed or is being removed");
    }
}
