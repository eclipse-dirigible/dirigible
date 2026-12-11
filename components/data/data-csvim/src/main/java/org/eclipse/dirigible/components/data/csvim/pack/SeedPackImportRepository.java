/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.pack;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * The tenants' choices of optional seed packs.
 */
@Repository("seedPackImportRepository")
public interface SeedPackImportRepository extends JpaRepository<SeedPackImport, Long> {

    /**
     * The choices of a tenant.
     *
     * @param tenantId the tenant id
     * @return the choices
     */
    List<SeedPackImport> findByTenantId(String tenantId);

    /**
     * A tenant's choice of one pack.
     *
     * @param tenantId the tenant id
     * @param pack the pack
     * @return the choice
     */
    Optional<SeedPackImport> findByTenantIdAndPack(String tenantId, String pack);

    /**
     * Whether a tenant's import of a pack is in the status.
     *
     * @param tenantId the tenant id
     * @param pack the pack
     * @param status the status
     * @return whether it is
     */
    boolean existsByTenantIdAndPackAndStatus(String tenantId, String pack, SeedPackImportStatus status);

    /**
     * Deletes every choice of the tenant - the tenant's deprovisioning.
     *
     * @param tenantId the tenant id
     * @return how many rows were deleted
     */
    @Transactional
    long deleteByTenantId(String tenantId);
}
