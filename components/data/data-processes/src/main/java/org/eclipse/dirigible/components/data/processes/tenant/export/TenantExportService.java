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

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.base.tenant.TenantNotFoundException;
import org.eclipse.dirigible.components.engine.share.ShareTokens;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * The exports of a tenant: one at a time and no more archives kept than the limit, each a row that
 * its process moves from {@code REQUESTED} through {@code RUNNING} to {@code COMPLETED} or
 * {@code FAILED}.
 *
 * <p>
 * Every method that takes a tenant acts on that tenant only - a row of another tenant is "not
 * found" - and, where it starts a process or touches the CMS, must be called in that tenant's
 * context: the owners' routes are, and the provisioning system's enter it first. The process steps
 * report through {@link #markRunning}, {@link #complete} and the housekeeping through
 * {@link #failStuck} and {@link #expire}. Every write is a transaction of its own, so a row says
 * where the export stands whatever becomes of the process step that wrote it.
 */
@Service
@Conditional(TenantExportEnabledCondition.class)
class TenantExportService {

    private static final Logger LOGGER = LoggerFactory.getLogger(TenantExportService.class);


    /** The statuses of an export that still runs or waits to. */
    static final List<TenantExportStatus> ACTIVE = List.of(TenantExportStatus.REQUESTED, TenantExportStatus.RUNNING);

    /**
     * How long a requested export may be without a process before it is taken to have never started.
     */
    static final Duration START_GRACE = Duration.ofMinutes(10);

    private final TenantExportRepository exports;
    private final TenantExportProcess process;
    private final TenantExportArchives archives;
    private final TenantContext tenantContext;
    private final TransactionTemplate writes;
    private final Supplier<Instant> clock;

    @Autowired
    TenantExportService(TenantExportRepository exports, TenantExportProcess process, TenantExportArchives archives,
            TenantContext tenantContext, @Qualifier("transactionManager") PlatformTransactionManager transactionManager) {
        this(exports, process, archives, tenantContext, transactionManager, Instant::now);
    }

    TenantExportService(TenantExportRepository exports, TenantExportProcess process, TenantExportArchives archives,
            TenantContext tenantContext, PlatformTransactionManager transactionManager, Supplier<Instant> clock) {
        this.exports = exports;
        this.process = process;
        this.archives = archives;
        this.tenantContext = tenantContext;
        this.writes = new TransactionTemplate(transactionManager);
        this.writes.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    /**
     * How many days an archive is kept.
     *
     * @return the days, at least one
     */
    static int retentionDays() {
        return Math.max(1, DirigibleConfig.TENANT_EXPORT_RETENTION_DAYS.getIntValue());
    }

    /**
     * How many archives a tenant may keep at a time.
     *
     * @return the limit, at least one
     */
    static int maxArchives() {
        return Math.max(1, DirigibleConfig.TENANT_EXPORT_MAX_ARCHIVES.getIntValue());
    }

    /**
     * How long a link to an archive answers.
     *
     * @return the time, at least a minute
     */
    static Duration linkLife() {
        return Duration.ofMinutes(Math.max(1, DirigibleConfig.TENANT_EXPORT_LINK_MINUTES.getIntValue()));
    }

    /**
     * Starts an owner's export of the tenant, which must be the current one. It is refused while
     * another one runs, and while the tenant keeps as many archives as it may - one has to be deleted
     * first.
     *
     * @param tenantId the tenant
     * @param requestedBy who asks
     * @return the new export
     */
    TenantExportView request(String tenantId, String requestedBy) {
        return TenantExportView.of(start(tenantId, requestedBy, TenantExportProfile.APPLICATION, false));
    }

    /**
     * Starts a complete export of the tenant, which must be the current one, for the system that
     * provisions it. Asked again while that export still runs, it answers the one that runs - a caller
     * that did not get the first answer repeats the request and starts nothing twice. Otherwise it is
     * refused as an owner's is.
     *
     * @param tenantId the tenant
     * @param requestedBy who asks
     * @return the export, new or still running
     */
    TenantExport requestComplete(String tenantId, String requestedBy) {
        return start(tenantId, requestedBy, TenantExportProfile.COMPLETE, true);
    }

    /**
     * What a request was answered with.
     *
     * @param export the export
     * @param created whether the request created it
     */
    private record Asked(TenantExport export, boolean created) {
    }

    private TenantExport start(String tenantId, String requestedBy, TenantExportProfile profile, boolean answerTheOneThatRuns) {
        Asked asked;
        synchronized (this) {
            asked = writes.execute(status -> {
                if (exports.existsByTenantIdAndStatusIn(tenantId, ACTIVE)) {
                    Optional<TenantExport> same = answerTheOneThatRuns ? running(tenantId, profile) : Optional.empty();
                    return new Asked(same.orElseThrow(TenantExportService::stillRunning), false);
                }
                int limit = maxArchives();
                if (exports.countByTenantIdAndStatus(tenantId, TenantExportStatus.COMPLETED) >= limit) {
                    throw Refusal.conflict("application-core:refusals.tenantExport.limitReached",
                            "This tenant already keeps as many exports as it may. Delete one to start another.");
                }
                return new Asked(exports.save(new TenantExport(tenantId, requestedBy, clock.get(), profile)), true);
            });
        }
        TenantExport export = asked.export();
        if (!asked.created()) {
            return export;
        }
        long exportId = export.getId();
        try {
            String processInstanceId = process.start(exportId);
            writes.executeWithoutResult(status -> exports.findById(exportId)
                                                         .ifPresent(started -> {
                                                             started.setProcessInstanceId(processInstanceId);
                                                             exports.save(started);
                                                         }));
        } catch (RuntimeException ex) {
            LOGGER.error("Could not start export [{}] of tenant [{}]", exportId, LogSanitizer.sanitize(tenantId), ex);
            fail(exportId, "The export could not be started: " + ex.getMessage());
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "The export could not be started", ex);
        }
        LOGGER.info("Started export [{}] ({}) of tenant [{}]", exportId, profile, LogSanitizer.sanitize(tenantId));
        return exports.findById(exportId)
                      .orElse(export);
    }

    private Optional<TenantExport> running(String tenantId, TenantExportProfile profile) {
        return exports.findByTenantIdOrderByRequestedAtDescIdDesc(tenantId)
                      .stream()
                      .filter(TenantExport::isActive)
                      .filter(export -> export.getProfile() == profile)
                      .findFirst();
    }

    /**
     * One export of a tenant, as its row.
     *
     * @param tenantId the tenant
     * @param id the export
     * @return the export
     */
    TenantExport find(String tenantId, long id) {
        return require(tenantId, id);
    }

    /**
     * The manifest of an export's archive, which must be the current tenant's.
     *
     * @param export the export
     * @return the manifest, or empty while the export has no archive
     */
    Optional<String> manifest(TenantExport export) {
        if (export.getStatus() != TenantExportStatus.COMPLETED) {
            return Optional.empty();
        }
        try {
            return archives.manifest(export.getId());
        } catch (IOException ex) {
            LOGGER.error("Could not read the manifest of export [{}] of tenant [{}]", export.getId(),
                    LogSanitizer.sanitize(export.getTenantId()), ex);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "The export's manifest could not be read", ex);
        }
    }

    /**
     * A link to an archive, as it is answered once.
     *
     * @param token what the link ends with; kept nowhere
     * @param expiresAt until when it answers
     */
    record Link(String token, Instant expiresAt) {
    }

    /**
     * Makes the one link an export's archive can be fetched with: without a session, once, within
     * {@link #linkLife()}. A link the export had no longer answers. Only the link's hash is stored.
     *
     * @param tenantId the tenant
     * @param id the export
     * @return the link
     */
    Link link(String tenantId, long id) {
        TenantExport export = downloadable(tenantId, id);
        String token = ShareTokens.newSecret();
        Instant expiresAt = clock.get()
                                 .plus(linkLife());
        writes.executeWithoutResult(status -> exports.findById(export.getId())
                                                     .ifPresent(linked -> {
                                                         linked.setLink(ShareTokens.hash(token), expiresAt);
                                                         exports.save(linked);
                                                     }));
        LOGGER.info("Export [{}] of tenant [{}] can be fetched through a link until [{}]", id, LogSanitizer.sanitize(tenantId), expiresAt);
        return new Link(token, expiresAt);
    }

    /**
     * Uses a link up: the export whose archive the caller may fetch now, this once. Whatever keeps a
     * link from answering - it was never made, it expired, it was used, a newer one replaced it, the
     * export is gone or expired - the answer is the same: empty.
     *
     * @param token what was presented
     * @return the export, or empty
     */
    Optional<TenantExport> useLink(String token) {
        if (token == null || token.isBlank() || token.length() > ShareTokens.MAX_LENGTH) {
            return Optional.empty();
        }
        String hash = ShareTokens.hash(token);
        Instant now = clock.get();
        return exports.findByLinkHash(hash)
                      .filter(export -> export.getStatus() == TenantExportStatus.COMPLETED)
                      .filter(export -> export.getExpiresAt() == null || now.isBefore(export.getExpiresAt()))
                      .filter(export -> exports.useLinkUp(export.getId(), hash, now) == 1);
    }

    /**
     * The exports of a tenant, newest first.
     *
     * @param tenantId the tenant
     * @return the exports
     */
    List<TenantExportView> list(String tenantId) {
        return exports.findByTenantIdOrderByRequestedAtDescIdDesc(tenantId)
                      .stream()
                      .map(TenantExportView::of)
                      .toList();
    }

    /**
     * One export of a tenant.
     *
     * @param tenantId the tenant
     * @param id the export
     * @return the export
     */
    TenantExportView get(String tenantId, long id) {
        return TenantExportView.of(require(tenantId, id));
    }

    /**
     * The export whose archive may be downloaded now.
     *
     * @param tenantId the tenant
     * @param id the export
     * @return the export, completed and not expired
     */
    TenantExport downloadable(String tenantId, long id) {
        TenantExport export = require(tenantId, id);
        if (export.getStatus() != TenantExportStatus.COMPLETED) {
            throw export.isActive() ? stillRunning()
                    : Refusal.conflict("application-core:refusals.tenantExport.failed",
                            "This export failed and has no archive. Start a new one.");
        }
        if (export.getExpiresAt() != null && !clock.get()
                                                   .isBefore(export.getExpiresAt())) {
            throw new ResponseStatusException(HttpStatus.GONE, "The export has expired");
        }
        return export;
    }

    /**
     * Opens the archive of a downloadable export. The row and the archive can part - the CMS storage of
     * a replaced instance, a restore from an older backup, a file removed by hand - and an archive that
     * is gone is the caller's answer, not a server fault: the export is expired now, so it is no longer
     * offered and the housekeeping removes it.
     *
     * @param export the export, as {@link #downloadable} returned it
     * @return the archive's content
     * @throws IOException when the CMS cannot be read
     */
    InputStream openArchive(TenantExport export) throws IOException {
        Optional<InputStream> content = archives.open(export.getArchivePath());
        if (content.isPresent()) {
            return content.get();
        }
        Instant now = clock.get();
        writes.executeWithoutResult(status -> exports.findById(export.getId())
                                                     .ifPresent(missing -> {
                                                         missing.setExpiresAt(now);
                                                         exports.save(missing);
                                                     }));
        LOGGER.warn("The archive [{}] of export [{}] of tenant [{}] is no longer in the CMS - the export is expired",
                export.getArchivePath(), export.getId(), LogSanitizer.sanitize(export.getTenantId()));
        throw new ResponseStatusException(HttpStatus.GONE, "The export's archive is no longer available");
    }

    /**
     * Deletes an export of the tenant, which must be the current one, with its archive.
     *
     * @param tenantId the tenant
     * @param id the export
     */
    void delete(String tenantId, long id) {
        TenantExport export = require(tenantId, id);
        if (export.isActive()) {
            throw stillRunning();
        }
        try {
            archives.deleteExportFolder(id);
        } catch (IOException ex) {
            LOGGER.error("Could not delete the archive of export [{}] of tenant [{}]", id, LogSanitizer.sanitize(tenantId), ex);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR);
        }
        writes.executeWithoutResult(status -> exports.deleteById(id));
        LOGGER.info("Deleted export [{}] of tenant [{}]", id, LogSanitizer.sanitize(tenantId));
    }

    private static Refusal stillRunning() {
        return Refusal.conflict("application-core:refusals.tenantExport.running",
                "An export of this tenant is still running. Wait for it to finish.");
    }

    private TenantExport require(String tenantId, long id) {
        return exports.findByIdAndTenantId(id, tenantId)
                      .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no export [" + id + "]"));
    }

    // ---- what the process reports ----

    /**
     * The process took the export up.
     *
     * @param id the export
     * @return the export
     */
    TenantExport markRunning(long id) {
        return writes.execute(status -> {
            TenantExport export = exports.findById(id)
                                         .orElseThrow(() -> new IllegalStateException("There is no export [" + id + "]"));
            if (!export.isActive()) {
                throw new IllegalStateException("Export [" + id + "] is " + export.getStatus() + " - it cannot run");
            }
            export.setStatus(TenantExportStatus.RUNNING);
            return exports.save(export);
        });
    }

    /**
     * The archive is stored.
     *
     * @param id the export
     * @param archivePath where the archive is
     * @param sizeBytes its size
     */
    void complete(long id, String archivePath, long sizeBytes) {
        writes.executeWithoutResult(status -> {
            TenantExport export = exports.findById(id)
                                         .orElseThrow(() -> new IllegalStateException("There is no export [" + id + "]"));
            Instant now = clock.get();
            export.setStatus(TenantExportStatus.COMPLETED);
            export.setArchivePath(archivePath);
            export.setSizeBytes(sizeBytes);
            export.setCompletedAt(now);
            export.setExpiresAt(now.plus(Duration.ofDays(retentionDays())));
            export.setError(null);
            exports.save(export);
        });
        LOGGER.info("Export [{}] completed: [{}] bytes at [{}]", id, sizeBytes, archivePath);
    }

    /**
     * Ends an export that still runs as failed; an export that already ended is left as it is.
     *
     * @param id the export
     * @param error why
     * @return whether the export was failed by this call
     */
    boolean fail(long id, String error) {
        return Boolean.TRUE.equals(writes.execute(status -> {
            Optional<TenantExport> found = exports.findById(id);
            if (found.isEmpty() || !found.get()
                                         .isActive()) {
                return false;
            }
            TenantExport export = found.get();
            Instant now = clock.get();
            export.setStatus(TenantExportStatus.FAILED);
            export.setError(error);
            export.setCompletedAt(now);
            export.setExpiresAt(now.plus(Duration.ofDays(retentionDays())));
            exports.save(export);
            return true;
        }));
    }

    // ---- the housekeeping ----

    /**
     * Ends as failed every export whose process will not complete it: one of its steps ran out of
     * retries, the process is gone, or it never started. The process is stopped and what it wrote is
     * deleted.
     */
    void failStuck() {
        for (TenantExport export : exports.findByStatusIn(ACTIVE)) {
            inTenant(export, () -> failIfStuck(export));
        }
    }

    private void failIfStuck(TenantExport export) {
        String processInstanceId = export.getProcessInstanceId();
        Optional<String> failure;
        if (processInstanceId == null) {
            boolean overdue = export.getRequestedAt()
                                    .plus(START_GRACE)
                                    .isBefore(clock.get());
            failure = overdue ? Optional.of("The export did not start") : Optional.empty();
        } else {
            failure = process.failure(processInstanceId);
        }
        if (failure.isEmpty()) {
            return;
        }
        if (!fail(export.getId(), failure.get())) {
            return;
        }
        LOGGER.warn("Export [{}] of tenant [{}] failed: {}", export.getId(), LogSanitizer.sanitize(export.getTenantId()), failure.get());
        if (processInstanceId != null) {
            process.cancel(processInstanceId);
        }
        deleteFiles(export);
    }

    /**
     * Deletes every export past its expiry, with its archive.
     */
    void expire() {
        for (TenantExport export : exports.findByExpiresAtBefore(clock.get())) {
            if (export.isActive()) {
                continue;
            }
            inTenant(export, () -> {
                deleteFiles(export);
                writes.executeWithoutResult(status -> exports.deleteById(export.getId()));
                LOGGER.info("Deleted the expired export [{}] of tenant [{}]", export.getId(), LogSanitizer.sanitize(export.getTenantId()));
            });
        }
    }

    private void deleteFiles(TenantExport export) {
        try {
            archives.deleteExportFolder(export.getId());
        } catch (IOException | RuntimeException ex) {
            LOGGER.error("Could not delete the files of export [{}] of tenant [{}]", export.getId(),
                    LogSanitizer.sanitize(export.getTenantId()), ex);
        }
    }

    /**
     * Runs the housekeeping of one export in its tenant; a failure is logged and leaves the others
     * their turn. An export whose tenant is gone is deleted.
     */
    private void inTenant(TenantExport export, Runnable action) {
        try {
            tenantContext.execute(export.getTenantId(), () -> {
                action.run();
                return null;
            });
        } catch (TenantNotFoundException ex) {
            writes.executeWithoutResult(status -> exports.deleteById(export.getId()));
            LOGGER.info("Deleted export [{}]: its tenant [{}] is gone", export.getId(), LogSanitizer.sanitize(export.getTenantId()));
        } catch (RuntimeException ex) {
            LOGGER.error("The housekeeping of export [{}] of tenant [{}] failed", export.getId(),
                    LogSanitizer.sanitize(export.getTenantId()), ex);
        }
    }
}
