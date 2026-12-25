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

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** The imports of tenants' data, in SystemDB. */
@Repository("tenantImportRepository")
public interface TenantImportRepository extends JpaRepository<TenantImport, Long> {

    /**
     * A tenant's imports, the newest first.
     *
     * @param tenantId the tenant
     * @return its imports
     */
    List<TenantImport> findByTenantIdOrderByIdDesc(String tenantId);

    /**
     * One import of a tenant.
     *
     * @param id the import
     * @param tenantId the tenant
     * @return the import, empty when it is not this tenant's
     */
    Optional<TenantImport> findByIdAndTenantId(Long id, String tenantId);

    /**
     * The imports in one of the statuses.
     *
     * @param statuses the statuses
     * @return the imports
     */
    List<TenantImport> findByStatusIn(Collection<TenantImportStatus> statuses);

    /**
     * Deletes a tenant's imports.
     *
     * @param tenantId the tenant
     * @return how many were deleted
     */
    @Transactional
    long deleteByTenantId(String tenantId);

    /**
     * Blanks a person as the requester of a tenant's imports.
     *
     * @param tenantId the tenant
     * @param email the person's address, in lower case
     * @return how many imports were changed
     */
    @Modifying
    @Transactional
    @Query("update TenantImport i set i.requestedBy = null where i.tenantId = :tenantId and lower(i.requestedBy) = :email")
    int clearRequestedBy(@Param("tenantId") String tenantId, @Param("email") String email);

}
