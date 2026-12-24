/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.export;

/**
 * What a tenant export takes of the tenant's schema.
 */
public enum TenantExportProfile {

    /**
     * The tables the published applications declare - what a tenant's owner downloads. The platform's
     * own tables stay out.
     */
    APPLICATION,

    /**
     * Every table of the tenant's schema but the few whose rows are bound to the tenant's id - what a
     * provisioning system copies the tenant to another instance with.
     */
    COMPLETE
}
