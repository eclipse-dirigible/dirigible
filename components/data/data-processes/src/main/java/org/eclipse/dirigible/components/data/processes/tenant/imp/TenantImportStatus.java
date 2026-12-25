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

/** Where an import of a tenant's data stands. */
public enum TenantImportStatus {

    /** Asked for; its process has not taken it yet. */
    REQUESTED,

    /** Its process is running. */
    RUNNING,

    /** The tenant holds the archive's data, and the report says so. */
    COMPLETED,

    /** It stopped. Its step says how far it got, and whether the tenant's data was touched. */
    FAILED

}
