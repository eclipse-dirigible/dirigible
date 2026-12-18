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

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonRawValue;

/**
 * An import as the provisioning API answers it.
 *
 * @param id the import
 * @param tenantId the tenant that is imported into
 * @param sourceTenantId the tenant whose archive it is
 * @param status where it stands
 * @param step the step it is at, or stopped at
 * @param table the table of that step, for the steps that work table by table
 * @param tenantChanged whether it has changed the tenant's data: a failed import that has, left the
 *        tenant between two copies
 * @param requestedBy who asked for it
 * @param requestedAt when
 * @param completedAt when it completed or failed
 * @param error why it failed
 * @param report what it verified, once it has: per table the rows and whether the checksum matches,
 *        the counters, the documents
 */
record TenantImportState(long id, String tenantId, String sourceTenantId, TenantImportStatus status, TenantImportStep step, String table,
        boolean tenantChanged, String requestedBy, Instant requestedAt, Instant completedAt, String error, @JsonRawValue String report) {

    static TenantImportState of(TenantImport tenantImport, String report) {
        return new TenantImportState(tenantImport.getId(), tenantImport.getTenantId(), tenantImport.getSourceTenantId(),
                tenantImport.getStatus(), tenantImport.getStep(), tenantImport.getTableName(), tenantImport.isTouched(),
                tenantImport.getRequestedBy(), tenantImport.getRequestedAt(), tenantImport.getCompletedAt(), tenantImport.getError(),
                report);
    }

}
