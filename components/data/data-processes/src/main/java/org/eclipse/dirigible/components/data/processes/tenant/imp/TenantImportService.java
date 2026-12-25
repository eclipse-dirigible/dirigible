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

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.base.tenant.TenantNotFoundException;
import org.eclipse.dirigible.components.data.processes.tenant.export.TenantExportEnabledCondition;
import org.eclipse.dirigible.components.engine.share.ShareTokens;
import org.eclipse.dirigible.components.tenants.provisioning.external.TenantProvisioningApiEnabledCondition;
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
 * The imports of tenants' data: asking for one, where it stands, and what its process writes on it.
 * <p>
 * One import of a tenant runs at a time. A failed one is asked for again with the request it was
 * asked for with, and then starts from its first step with the archive it has fetched: the link is
 * good for one fetch. Every write is a transaction of its own, so that a step's failure does not
 * take back what the import says of itself.
 */
@Service
@Conditional({TenantProvisioningApiEnabledCondition.class, TenantExportEnabledCondition.class})
class TenantImportService {

    private static final Logger LOGGER = LoggerFactory.getLogger(TenantImportService.class);

    /** The statuses of an import that is not over. */
    static final List<TenantImportStatus> ACTIVE = List.of(TenantImportStatus.REQUESTED, TenantImportStatus.RUNNING);

    /** How long an import may stay without a process before it counts as not started. */
    static final Duration START_GRACE = Duration.ofMinutes(10);

    private final TenantImportRepository imports;
    private final TenantImportProcess process;
    private final TenantImportFiles files;
    private final TenantContext tenantContext;
    private final TransactionTemplate writes;
    private final Supplier<Instant> clock;

    @Autowired
    TenantImportService(TenantImportRepository imports, TenantImportProcess process, TenantImportFiles files, TenantContext tenantContext,
            @Qualifier("transactionManager") PlatformTransactionManager transactionManager) {
        this(imports, process, files, tenantContext, transactionManager, Instant::now);
    }

    TenantImportService(TenantImportRepository imports, TenantImportProcess process, TenantImportFiles files, TenantContext tenantContext,
            PlatformTransactionManager transactionManager, Supplier<Instant> clock) {
        this.imports = imports;
        this.process = process;
        this.files = files;
        this.tenantContext = tenantContext;
        this.writes = new TransactionTemplate(transactionManager);
        this.writes.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
    }

    /**
     * Where an import's archive comes from.
     *
     * @param tenantId the tenant the archive is of
     * @param link the link it is fetched through, null when it is in the tenant's documents
     * @param path its path in the tenant's documents, null when it is fetched
     */
    record Source(String tenantId, String link, String path) {

        /**
         * What a request repeated after a failure is recognised by. The link itself is not kept.
         *
         * @return a hash of the tenant and of the link or the path
         */
        String hash() {
            return ShareTokens.hash(tenantId + "|" + (link != null ? "link:" + link : "path:" + path));
        }

        @Override
        public String toString() {
            // the link is the way to a tenant's whole data: it is in no text
            return "Source[tenantId=" + tenantId + ", " + (link != null ? "a link" : "path=" + path) + "]";
        }
    }

    private record Asked(TenantImport tenantImport, boolean start) {
    }

    /**
     * Asks for an import into a tenant, in that tenant's context.
     *
     * @param tenantId the tenant
     * @param requestedBy who asks
     * @param source where the archive comes from
     * @return the import: the one that runs when it is from the same tenant's archive (whatever the
     *         link of this request - a repeat brings a new one), the failed one of this very request
     *         started again, or a new one
     * @throws ResponseStatusException 409 while an import from another tenant's archive runs
     */
    TenantImport request(String tenantId, String requestedBy, Source source) {
        String hash = source.hash();
        Asked asked;
        synchronized (this) {
            asked = writes.execute(status -> {
                List<TenantImport> all = imports.findByTenantIdOrderByIdDesc(tenantId);
                Optional<TenantImport> active = all.stream()
                                                   .filter(TenantImport::isActive)
                                                   .findFirst();
                if (active.isPresent()) {
                    // a caller that asks again does so with a new link - an export's link is good once -
                    // so the import that runs is recognised by the tenant its archive is of
                    if (source.tenantId()
                              .equals(active.get()
                                            .getSourceTenantId())) {
                        TenantImport running = active.get();
                        // the link it was asked with may have been ended by the new one
                        running.renewLink(hash, source.link());
                        return new Asked(imports.save(running), false);
                    }
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Import [" + active.get()
                                                                                              .getId()
                            + "] of tenant [" + tenantId + "] is still running, from the archive of another tenant");
                }
                Optional<TenantImport> failed = all.stream()
                                                   .filter(earlier -> earlier.getStatus() == TenantImportStatus.FAILED)
                                                   .filter(earlier -> hash.equals(earlier.getSourceHash()))
                                                   .findFirst();
                if (failed.isPresent()) {
                    TenantImport again = failed.get();
                    again.askAgain(requestedBy, clock.get(), source.link());
                    return new Asked(imports.save(again), true);
                }
                return new Asked(imports.save(
                        new TenantImport(tenantId, requestedBy, clock.get(), source.tenantId(), hash, source.link(), source.path())), true);
            });
        }
        TenantImport tenantImport = asked.tenantImport();
        if (!asked.start()) {
            return tenantImport;
        }
        long importId = tenantImport.getId();
        try {
            String processInstanceId = process.start(importId);
            writes.executeWithoutResult(status -> imports.findById(importId)
                                                         .ifPresent(started -> {
                                                             started.setProcessInstanceId(processInstanceId);
                                                             imports.save(started);
                                                         }));
        } catch (RuntimeException ex) {
            LOGGER.error("Could not start import [{}] of tenant [{}]", importId, LogSanitizer.sanitize(tenantId), ex);
            fail(importId, "The import could not be started");
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "The import could not be started", ex);
        }
        LOGGER.info("Started import [{}] of tenant [{}] from an archive of tenant [{}]", importId, LogSanitizer.sanitize(tenantId),
                LogSanitizer.sanitize(source.tenantId()));
        return imports.findById(importId)
                      .orElse(tenantImport);
    }

    /**
     * One import of a tenant.
     *
     * @param tenantId the tenant
     * @param id the import
     * @return the import
     * @throws ResponseStatusException 404 when the tenant has no such import
     */
    TenantImport find(String tenantId, long id) {
        return imports.findByIdAndTenantId(id, tenantId)
                      .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no import [" + id + "]"));
    }

    /**
     * An import as its process reads it.
     *
     * @param id the import
     * @return the import
     */
    TenantImport get(long id) {
        return imports.findById(id)
                      .orElseThrow(() -> new IllegalStateException("There is no import [" + id + "]"));
    }

    /**
     * An import's report, in the tenant's context.
     *
     * @param tenantImport the import
     * @return the report, empty when the import has not written one
     */
    Optional<String> report(TenantImport tenantImport) {
        try {
            return files.report(tenantImport.getId());
        } catch (IOException ex) {
            LOGGER.error("Could not read the report of import [{}] of tenant [{}]", tenantImport.getId(),
                    LogSanitizer.sanitize(tenantImport.getTenantId()), ex);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "The import's report could not be read", ex);
        }
    }

    /**
     * Removes an import with everything it keeps, in the tenant's context.
     *
     * @param tenantId the tenant
     * @param id the import
     * @throws ResponseStatusException 409 while it runs, and for the failed import that left the
     *         tenant's data between two copies
     */
    void delete(String tenantId, long id) {
        TenantImport tenantImport = find(tenantId, id);
        if (tenantImport.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Import [" + id + "] is still running");
        }
        Optional<TenantImport> inTheWay = TenantImportResumeGuard.inTheWay(imports.findByTenantIdOrderByIdDesc(tenantId));
        if (inTheWay.isPresent() && inTheWay.get()
                                            .getId()
                                            .equals(tenantImport.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Import [" + id + "] failed at [" + tenantImport.getStep()
                    + "] and left the tenant's data between two copies - repeat the import, or deprovision the tenant");
        }
        try {
            files.delete(id);
        } catch (IOException ex) {
            LOGGER.error("Could not delete the files of import [{}] of tenant [{}]", id, LogSanitizer.sanitize(tenantId), ex);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "The import's files could not be deleted", ex);
        }
        writes.executeWithoutResult(status -> imports.deleteById(id));
        LOGGER.info("Deleted import [{}] of tenant [{}]", id, LogSanitizer.sanitize(tenantId));
    }

    /**
     * Says that an import's process has taken it.
     *
     * @param id the import
     * @return the import, running and at its first step
     */
    TenantImport markRunning(long id) {
        return writes.execute(status -> {
            TenantImport tenantImport = get(id);
            if (!tenantImport.isActive()) {
                throw new IllegalStateException("Import [" + id + "] is " + tenantImport.getStatus() + " - it cannot run");
            }
            tenantImport.setStatus(TenantImportStatus.RUNNING);
            tenantImport.at(TenantImportStep.FETCH, null);
            return imports.save(tenantImport);
        });
    }

    /**
     * Says which step an import is at, before the step does anything.
     *
     * @param id the import
     * @param step the step
     * @param table the table the step works on, null for a step that is not table by table
     * @return the import
     */
    TenantImport at(long id, TenantImportStep step, String table) {
        return writes.execute(status -> {
            TenantImport tenantImport = get(id);
            if (!tenantImport.isActive()) {
                throw new IllegalStateException("Import [" + id + "] is " + tenantImport.getStatus() + " - it cannot run");
            }
            tenantImport.at(step, table);
            return imports.save(tenantImport);
        });
    }

    /**
     * Says where an import's archive is in the tenant's documents. The link it came through is
     * forgotten: it is used up.
     *
     * @param id the import
     * @param archivePath the archive's path
     */
    void archived(long id, String archivePath) {
        writes.executeWithoutResult(status -> {
            TenantImport tenantImport = get(id);
            tenantImport.setArchivePath(archivePath);
            tenantImport.forgetLink();
            imports.save(tenantImport);
        });
    }

    /**
     * Completes an import.
     *
     * @param id the import
     */
    void complete(long id) {
        writes.executeWithoutResult(status -> {
            TenantImport tenantImport = get(id);
            tenantImport.setStatus(TenantImportStatus.COMPLETED);
            tenantImport.setCompletedAt(clock.get());
            tenantImport.setError(null);
            tenantImport.forgetLink();
            imports.save(tenantImport);
        });
        LOGGER.info("Import [{}] completed", id);
    }

    /**
     * Fails an import that is not over.
     *
     * @param id the import
     * @param error why - a sentence that names a step, a table or a column, never a row's value
     * @return false when the import is over already
     */
    boolean fail(long id, String error) {
        return Boolean.TRUE.equals(writes.execute(status -> {
            Optional<TenantImport> found = imports.findById(id);
            if (found.isEmpty() || !found.get()
                                         .isActive()) {
                return false;
            }
            TenantImport tenantImport = found.get();
            tenantImport.setStatus(TenantImportStatus.FAILED);
            tenantImport.setError(error);
            tenantImport.setCompletedAt(clock.get());
            tenantImport.forgetLink();
            imports.save(tenantImport);
            return true;
        }));
    }

    /** Fails the imports whose process gave up or is gone, each in its tenant's context. */
    void failStuck() {
        for (TenantImport tenantImport : imports.findByStatusIn(ACTIVE)) {
            try {
                tenantContext.execute(tenantImport.getTenantId(), () -> {
                    failIfStuck(tenantImport);
                    return null;
                });
            } catch (TenantNotFoundException ex) {
                writes.executeWithoutResult(status -> imports.deleteById(tenantImport.getId()));
                LOGGER.info("Deleted import [{}]: its tenant [{}] is gone", tenantImport.getId(),
                        LogSanitizer.sanitize(tenantImport.getTenantId()));
            } catch (RuntimeException ex) {
                LOGGER.error("Looking at import [{}] of tenant [{}] failed", tenantImport.getId(),
                        LogSanitizer.sanitize(tenantImport.getTenantId()), ex);
            }
        }
    }

    private void failIfStuck(TenantImport tenantImport) {
        String processInstanceId = tenantImport.getProcessInstanceId();
        Optional<String> failure;
        if (processInstanceId == null) {
            boolean overdue = tenantImport.getRequestedAt()
                                          .plus(START_GRACE)
                                          .isBefore(clock.get());
            failure = overdue ? Optional.of("The import did not start") : Optional.empty();
        } else {
            failure = process.failure(processInstanceId);
        }
        if (failure.isEmpty() || !fail(tenantImport.getId(), failure.get())) {
            return;
        }
        LOGGER.warn("Import [{}] of tenant [{}] failed: {}", tenantImport.getId(), LogSanitizer.sanitize(tenantImport.getTenantId()),
                LogSanitizer.sanitize(failure.get()));
        if (processInstanceId != null) {
            process.cancel(processInstanceId);
        }
    }

}
