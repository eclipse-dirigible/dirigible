/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.guard;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * The decisions of guarded csvim files, per tenant.
 */
@Repository("csvimImportGuardRepository")
public interface CsvimImportGuardRepository extends JpaRepository<CsvimImportGuardRecord, Long> {

    /**
     * A tenant's decision on a csvim.
     *
     * @param tenantId the tenant id
     * @param csvimKey the csvim's key
     * @return the decision, when one was made
     */
    Optional<CsvimImportGuardRecord> findByTenantIdAndCsvimKey(String tenantId, String csvimKey);

    /**
     * Deletes every decision of the tenant - the tenant's deprovisioning.
     *
     * @param tenantId the tenant id
     * @return how many rows were deleted
     */
    @Transactional
    long deleteByTenantId(String tenantId);
}
