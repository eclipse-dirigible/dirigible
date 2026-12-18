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

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonRawValue;

/**
 * A tenant export as the provisioning system's routes answer it: where it stands, why it failed,
 * and - once its archive is stored - the archive's manifest, so that the caller knows what the
 * archive holds without opening it.
 *
 * @param id the export
 * @param tenantId the tenant
 * @param profile what it takes of the tenant's schema
 * @param status where it stands
 * @param requestedBy who asked for it
 * @param requestedAt when it was asked for
 * @param completedAt when it ended, completed or failed
 * @param expiresAt when it is deleted
 * @param sizeBytes the archive's size
 * @param archiveName the archive's file name
 * @param error why it failed
 * @param manifest the archive's {@code manifest.json}, as it is in the archive
 */
record TenantExportState(long id, String tenantId, TenantExportProfile profile, TenantExportStatus status, String requestedBy,
        Instant requestedAt, Instant completedAt, Instant expiresAt, Long sizeBytes, String archiveName, String error,
        @JsonRawValue String manifest) {

    /**
     * The state of an export.
     *
     * @param export the export
     * @param manifest its archive's manifest, or {@code null} while it has none
     * @return its state
     */
    static TenantExportState of(TenantExport export, String manifest) {
        TenantExportView view = TenantExportView.of(export);
        return new TenantExportState(view.id(), export.getTenantId(), export.getProfile(), view.status(), view.requestedBy(),
                view.requestedAt(), view.completedAt(), view.expiresAt(), view.sizeBytes(), view.archiveName(), export.getError(),
                manifest);
    }
}
