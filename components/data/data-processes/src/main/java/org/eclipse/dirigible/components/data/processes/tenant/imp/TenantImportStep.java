/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.imp;

/**
 * The steps of an import, in the order they run. A failed import names the one it stopped at.
 */
public enum TenantImportStep {

    /** The archive is fetched into the tenant's documents. */
    FETCH(false),

    /** The archive is compared with the tenant: whose it is, its versions, its tables and columns. */
    CHECK(false),

    /** The tenant's documents are replaced by the archive's. The first step that changes the tenant. */
    DOCUMENTS(true),

    /** The archive's tables are emptied in the tenant. */
    EMPTY(true),

    /** A table is loaded. */
    LOAD(true),

    /** The counters are set to the archive's values. */
    COUNTERS(true),

    /** The loaded tables and the counters are compared with the archive. */
    VERIFY(true),

    /** The columns that name the tenant get this tenant's id, and the import is completed. */
    COMPLETE(true);

    private final boolean changesTheTenant;

    TenantImportStep(boolean changesTheTenant) {
        this.changesTheTenant = changesTheTenant;
    }

    /**
     * Whether an import that reached this step has changed the tenant's data.
     *
     * @return false for the steps that only read the archive and the tenant
     */
    public boolean changesTheTenant() {
        return changesTheTenant;
    }

}
