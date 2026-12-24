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

import org.hibernate.annotations.DynamicUpdate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * One import of a tenant's data from an exported archive: who asked for it, from which tenant's
 * archive, how far it got and why it stopped.
 * <p>
 * The link an archive is fetched through is kept here only until it is fetched, and is in no answer
 * and no log line: it is the way to another tenant's whole data. What stays is its hash, by which a
 * repeated request is recognised.
 * <p>
 * Several threads write one row at the same time: the request puts the process's id on it while the
 * process already runs its first step. An update therefore writes the columns its writer changed
 * and no other ({@link DynamicUpdate}) - one that wrote the whole row as it had read it would put
 * back what another writer had just changed.
 */
@Entity
@DynamicUpdate
@Table(name = "DIRIGIBLE_TENANT_IMPORTS",
        indexes = {@Index(name = "IX_DIRIGIBLE_TENANT_IMPORTS_TENIMPORT_TENANT_ID", columnList = "TENIMPORT_TENANT_ID")})
public class TenantImport {

    /** The longest error that is kept. */
    static final int ERROR_LENGTH = 2000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "TENIMPORT_ID", columnDefinition = "BIGINT", nullable = false)
    private Long id;

    @Column(name = "TENIMPORT_TENANT_ID", columnDefinition = "VARCHAR", nullable = false, length = 255)
    private String tenantId;

    @Enumerated(EnumType.STRING)
    @Column(name = "TENIMPORT_STATUS", columnDefinition = "VARCHAR", nullable = false, length = 50)
    private TenantImportStatus status;

    @Column(name = "TENIMPORT_REQUESTED_BY", columnDefinition = "VARCHAR", length = 320)
    private String requestedBy;

    @Column(name = "TENIMPORT_REQUESTED_AT", columnDefinition = "TIMESTAMP", nullable = false)
    private Instant requestedAt;

    @Column(name = "TENIMPORT_COMPLETED_AT", columnDefinition = "TIMESTAMP")
    private Instant completedAt;

    @Column(name = "TENIMPORT_PROCESS_INSTANCE_ID", columnDefinition = "VARCHAR", length = 255)
    private String processInstanceId;

    @Column(name = "TENIMPORT_SOURCE_TENANT_ID", columnDefinition = "VARCHAR", nullable = false, length = 255)
    private String sourceTenantId;

    @Column(name = "TENIMPORT_SOURCE_HASH", columnDefinition = "VARCHAR", nullable = false, length = 64)
    private String sourceHash;

    @Column(name = "TENIMPORT_LINK", columnDefinition = "VARCHAR", length = 2000)
    private String link;

    @Column(name = "TENIMPORT_SOURCE_PATH", columnDefinition = "VARCHAR", length = 1000)
    private String sourcePath;

    @Column(name = "TENIMPORT_ARCHIVE_PATH", columnDefinition = "VARCHAR", length = 1000)
    private String archivePath;

    @Enumerated(EnumType.STRING)
    @Column(name = "TENIMPORT_STEP", columnDefinition = "VARCHAR", length = 50)
    private TenantImportStep step;

    @Column(name = "TENIMPORT_TABLE_NAME", columnDefinition = "VARCHAR", length = 255)
    private String tableName;

    @Column(name = "TENIMPORT_TOUCHED", columnDefinition = "BOOLEAN", nullable = false)
    private boolean touched;

    @Column(name = "TENIMPORT_ERROR", columnDefinition = "VARCHAR", length = ERROR_LENGTH)
    private String error;

    /** For JPA. */
    TenantImport() {}

    /**
     * A new import, asked for and not started.
     *
     * @param tenantId the tenant that is imported into
     * @param requestedBy who asked for it
     * @param requestedAt when
     * @param sourceTenantId the tenant whose archive it is
     * @param sourceHash the hash of where the archive comes from
     * @param link the link the archive is fetched through, null for an archive in the tenant's
     *        documents
     * @param sourcePath the archive in the tenant's documents, null for one that is fetched
     */
    TenantImport(String tenantId, String requestedBy, Instant requestedAt, String sourceTenantId, String sourceHash, String link,
            String sourcePath) {
        this.tenantId = tenantId;
        this.requestedBy = requestedBy;
        this.requestedAt = requestedAt;
        this.sourceTenantId = sourceTenantId;
        this.sourceHash = sourceHash;
        this.link = link;
        this.sourcePath = sourcePath;
        this.status = TenantImportStatus.REQUESTED;
    }

    /**
     * Asks for a failed import again: it starts from its first step, with the archive it has fetched.
     *
     * @param by who asked
     * @param at when
     * @param newLink the link of this request - used only when the archive was not fetched before
     */
    void askAgain(String by, Instant at, String newLink) {
        this.requestedBy = by;
        this.requestedAt = at;
        this.link = archivePath == null ? newLink : null;
        this.status = TenantImportStatus.REQUESTED;
        this.completedAt = null;
        this.processInstanceId = null;
        this.step = null;
        this.tableName = null;
        this.error = null;
    }

    /** @return the id */
    public Long getId() {
        return id;
    }

    void setId(Long id) {
        this.id = id;
    }

    /** @return the tenant that is imported into */
    public String getTenantId() {
        return tenantId;
    }

    /** @return where the import stands */
    public TenantImportStatus getStatus() {
        return status;
    }

    void setStatus(TenantImportStatus status) {
        this.status = status;
    }

    /**
     * Takes the link of a request that asks again while this import has not fetched its archive: asking
     * the export for a new link ended the one this import was asked with.
     *
     * @param newHash what the request is recognised by
     * @param newLink its link, null for a request that names a path
     */
    void renewLink(String newHash, String newLink) {
        if (archivePath == null && link != null && newLink != null) {
            this.link = newLink;
            this.sourceHash = newHash;
        }
    }

    /** @return whether it is asked for or running */
    public boolean isActive() {
        return status == TenantImportStatus.REQUESTED || status == TenantImportStatus.RUNNING;
    }

    /**
     * Whether the tenant's data is between two copies because of this import: it failed after it
     * started to change the tenant.
     *
     * @return true for a failed import that reached a step which changes the tenant
     */
    public boolean leftTheTenantBetweenCopies() {
        return status == TenantImportStatus.FAILED && touched;
    }

    /** @return who asked for it */
    public String getRequestedBy() {
        return requestedBy;
    }

    /** @return when it was asked for */
    public Instant getRequestedAt() {
        return requestedAt;
    }

    /** @return when it completed or failed */
    public Instant getCompletedAt() {
        return completedAt;
    }

    void setCompletedAt(Instant completedAt) {
        this.completedAt = completedAt;
    }

    /** @return its process instance */
    public String getProcessInstanceId() {
        return processInstanceId;
    }

    void setProcessInstanceId(String processInstanceId) {
        this.processInstanceId = processInstanceId;
    }

    /** @return the tenant whose archive it is */
    public String getSourceTenantId() {
        return sourceTenantId;
    }

    /** @return the hash of where the archive comes from */
    String getSourceHash() {
        return sourceHash;
    }

    /** @return the link the archive is still to be fetched through */
    String getLink() {
        return link;
    }

    void forgetLink() {
        this.link = null;
    }

    /** @return the archive in the tenant's documents that was named, null for a fetched one */
    String getSourcePath() {
        return sourcePath;
    }

    /** @return where the archive is in the tenant's documents, once it is there */
    public String getArchivePath() {
        return archivePath;
    }

    void setArchivePath(String archivePath) {
        this.archivePath = archivePath;
    }

    /** @return the step it is at, or stopped at */
    public TenantImportStep getStep() {
        return step;
    }

    /** @return the table of its step, for the steps that work table by table */
    public String getTableName() {
        return tableName;
    }

    void at(TenantImportStep newStep, String table) {
        this.step = newStep;
        this.tableName = table;
        this.touched = this.touched || newStep.changesTheTenant();
    }

    /** @return whether it has changed the tenant's data */
    public boolean isTouched() {
        return touched;
    }

    /** @return why it failed */
    public String getError() {
        return error;
    }

    void setError(String error) {
        this.error = error == null || error.length() <= ERROR_LENGTH ? error : error.substring(0, ERROR_LENGTH);
    }

    void clearRequestedBy() {
        this.requestedBy = null;
    }

}
