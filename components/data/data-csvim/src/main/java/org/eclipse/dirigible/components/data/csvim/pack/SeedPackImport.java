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
import jakarta.persistence.Version;

/**
 * A tenant's choice of an optional seed pack, and where its import stands (#9275). One row per
 * tenant and pack: the row is the choice, and its status says whether the pack is imported. The
 * tenant id is a plain column - the row lives in the system database and is deleted with the tenant
 * by {@link SeedPackTenantTeardown}.
 *
 * <p>
 * The version makes a claim of the row exclusive across nodes: two imports of the same pack of one
 * tenant never run at once.
 */
@Entity
@Table(name = "DIRIGIBLE_CSV_PACK_IMPORTS", uniqueConstraints = @UniqueConstraint(name = "UK_DIRIGIBLE_CSV_PACK_IMPORTS_TENANT_PACK",
        columnNames = {"CSVPACK_TENANT_ID", "CSVPACK_PACK"}))
public class SeedPackImport {

    /** The row's key. */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "CSVPACK_ID", columnDefinition = "BIGINT", nullable = false)
    private Long id;

    /** The tenant that chose the pack. */
    @Column(name = "CSVPACK_TENANT_ID", columnDefinition = "VARCHAR", nullable = false, length = 255)
    private String tenantId;

    /** The pack's id, as the .csvim names it. */
    @Column(name = "CSVPACK_PACK", columnDefinition = "VARCHAR", nullable = false, length = 255)
    private String pack;

    /** Where the import stands. */
    @Enumerated(EnumType.STRING)
    @Column(name = "CSVPACK_STATUS", columnDefinition = "VARCHAR", nullable = false, length = 50)
    private SeedPackImportStatus status;

    /** The records the import has gone through. */
    @Column(name = "CSVPACK_ROWS_DONE", columnDefinition = "BIGINT", nullable = false)
    private long rowsDone;

    /** The records of the pack; null until the import has counted them. */
    @Column(name = "CSVPACK_ROWS_TOTAL", columnDefinition = "BIGINT")
    private Long rowsTotal;

    /** When the import was started. */
    @Column(name = "CSVPACK_REQUESTED_AT", columnDefinition = "TIMESTAMP", nullable = false)
    private Instant requestedAt;

    /** When the import last reported - a running import that stops reporting was interrupted. */
    @Column(name = "CSVPACK_UPDATED_AT", columnDefinition = "TIMESTAMP", nullable = false)
    private Instant updatedAt;

    /** When the import ended, completed or failed. */
    @Column(name = "CSVPACK_COMPLETED_AT", columnDefinition = "TIMESTAMP")
    private Instant completedAt;

    /** The optimistic lock. */
    @Version
    @Column(name = "CSVPACK_VERSION", columnDefinition = "BIGINT", nullable = false)
    private long version;

    /**
     * Instantiates a row for JPA.
     */
    SeedPackImport() {}

    /**
     * Instantiates the choice of a pack, its import running.
     *
     * @param tenantId the tenant
     * @param pack the pack
     * @param now when
     */
    SeedPackImport(String tenantId, String pack, Instant now) {
        this.tenantId = tenantId;
        this.pack = pack;
        start(now);
    }

    /**
     * Starts the import, from no record done.
     *
     * @param now when
     */
    void start(Instant now) {
        this.status = SeedPackImportStatus.RUNNING;
        this.rowsDone = 0;
        this.rowsTotal = null;
        this.requestedAt = now;
        this.updatedAt = now;
        this.completedAt = null;
    }

    /**
     * Records the progress of the running import.
     *
     * @param done the records gone through
     * @param total the records of the pack
     * @param now when
     */
    void progress(long done, long total, Instant now) {
        this.rowsDone = done;
        this.rowsTotal = total;
        this.updatedAt = now;
    }

    /**
     * Ends the import.
     *
     * @param outcome completed or failed
     * @param now when
     */
    void end(SeedPackImportStatus outcome, Instant now) {
        this.status = outcome;
        this.updatedAt = now;
        this.completedAt = now;
    }

    /**
     * Whether the import runs: it is running and has reported since the moment.
     *
     * @param staleBefore the moment before which a running import that has not reported was interrupted
     * @return true while it runs
     */
    boolean isRunningSince(Instant staleBefore) {
        return status == SeedPackImportStatus.RUNNING && !updatedAt.isBefore(staleBefore);
    }

    public Long getId() {
        return id;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getPack() {
        return pack;
    }

    public SeedPackImportStatus getStatus() {
        return status;
    }

    public long getRowsDone() {
        return rowsDone;
    }

    public Long getRowsTotal() {
        return rowsTotal;
    }

    public Instant getRequestedAt() {
        return requestedAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }
}
