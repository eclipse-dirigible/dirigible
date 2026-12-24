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

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * The decision of a guarded csvim for one tenant (#9323), and for any csvim the checksum of its
 * last completed import (#9570, #9631); a csvim without the guard reads IMPORTED. One row per
 * tenant and csvim; the tenant id is a plain column - the row lives in the system database and is
 * deleted with the tenant by {@link CsvimImportGuardTenantTeardown}.
 */
@Entity
@Table(name = "DIRIGIBLE_CSVIM_IMPORT_GUARDS", uniqueConstraints = @UniqueConstraint(name = "UK_DIRIGIBLE_CSVIM_IMPORT_GUARDS_TENANT_CSVIM",
        columnNames = {"CSVGUARD_TENANT_ID", "CSVGUARD_CSVIM_KEY"}))
public class CsvimImportGuardRecord {

    /** The row's key. */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "CSVGUARD_ID", columnDefinition = "BIGINT", nullable = false)
    private Long id;

    /** The tenant the decision is for. */
    @Column(name = "CSVGUARD_TENANT_ID", columnDefinition = "VARCHAR", nullable = false, length = 255)
    private String tenantId;

    /** The key of the guarded csvim. */
    @Column(name = "CSVGUARD_CSVIM_KEY", columnDefinition = "VARCHAR", nullable = false, length = 255)
    private String csvimKey;

    /** What was decided. */
    @Enumerated(EnumType.STRING)
    @Column(name = "CSVGUARD_DECISION", columnDefinition = "VARCHAR", nullable = false, length = 50)
    private CsvimImportDecision decision;

    /** When it was decided. */
    @Column(name = "CSVGUARD_DECIDED_AT", columnDefinition = "TIMESTAMP", nullable = false)
    private Instant decidedAt;

    /**
     * The checksum of what the last completed import of the csvim brought the tenant (#9570). Null
     * while no import has completed since the checksum is recorded: the first import still runs, failed
     * or was interrupted, or the decision was made by a version that did not record it.
     */
    @Column(name = "CSVGUARD_IMPORTED_CHECKSUM", columnDefinition = "VARCHAR", length = 64)
    private String importedChecksum;

    /**
     * Instantiates a row for JPA.
     */
    CsvimImportGuardRecord() {}

    /**
     * Instantiates a decision.
     *
     * @param tenantId the tenant
     * @param csvimKey the csvim's key
     * @param decision what was decided
     * @param decidedAt when
     */
    CsvimImportGuardRecord(String tenantId, String csvimKey, CsvimImportDecision decision, Instant decidedAt) {
        this.tenantId = tenantId;
        this.csvimKey = csvimKey;
        this.decision = decision;
        this.decidedAt = decidedAt;
    }

    public Long getId() {
        return id;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getCsvimKey() {
        return csvimKey;
    }

    public CsvimImportDecision getDecision() {
        return decision;
    }

    public Instant getDecidedAt() {
        return decidedAt;
    }

    public String getImportedChecksum() {
        return importedChecksum;
    }

    void setImportedChecksum(String importedChecksum) {
        this.importedChecksum = importedChecksum;
    }
}
