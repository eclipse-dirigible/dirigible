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

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.csvim.domain.CsvFile;
import org.eclipse.dirigible.components.data.csvim.processor.CsvimProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import jakarta.annotation.PreDestroy;

/**
 * The optional seed packs of a tenant (#9275): which ones it chose, and their imports.
 *
 * <p>
 * A tenant's Owner chooses a pack by importing it. The import runs in the background, for that
 * tenant only, create-if-absent like every seed (#6980), and reports how many records it has gone
 * through. A completed import is the tenant's choice: from then on every synchronization imports
 * the pack for the tenant like a seed that is not optional ({@link #isChosenByCurrentTenant}), so
 * rows a later release adds to the pack reach it, and rows the tenant edited are left alone. There
 * is no removal: the rows are referenced from business data.
 *
 * <p>
 * Two imports of the same pack of one tenant never run at once: the choice is one row per tenant
 * and pack, claimed under its version, and a running import is refused. An import whose node
 * stopped reports nothing more; after {@link #STALE_AFTER} it reads failed and may be started
 * again.
 */
@Service
public class SeedPackImportService {

    private static final Logger LOGGER = LoggerFactory.getLogger(SeedPackImportService.class);

    /** How long a running import may go without reporting before it reads as interrupted. */
    static final Duration STALE_AFTER = Duration.ofMinutes(15);

    /** How often a running import records its progress at most. */
    private static final Duration PROGRESS_INTERVAL = Duration.ofSeconds(1);

    private final SeedPackImportRepository imports;
    private final SeedPacks packs;
    private final CsvimProcessor csvimProcessor;
    private final TenantContext tenantContext;
    private final ExecutorService executor;

    /**
     * Instantiates the service with its own background threads.
     *
     * @param imports the tenants' choices
     * @param packs the packs of the installed projects
     * @param csvimProcessor the processor that imports a csv file
     * @param tenantContext the tenant context
     */
    @Autowired
    SeedPackImportService(SeedPackImportRepository imports, SeedPacks packs, CsvimProcessor csvimProcessor, TenantContext tenantContext) {
        this(imports, packs, csvimProcessor, tenantContext, Executors.newFixedThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "seed-pack-import");
            thread.setDaemon(true);
            return thread;
        }));
    }

    /**
     * Instantiates the service with the threads the imports run on.
     *
     * @param imports the tenants' choices
     * @param packs the packs of the installed projects
     * @param csvimProcessor the processor that imports a csv file
     * @param tenantContext the tenant context
     * @param executor where the imports run
     */
    SeedPackImportService(SeedPackImportRepository imports, SeedPacks packs, CsvimProcessor csvimProcessor, TenantContext tenantContext,
            ExecutorService executor) {
        this.imports = imports;
        this.packs = packs;
        this.csvimProcessor = csvimProcessor;
        this.tenantContext = tenantContext;
        this.executor = executor;
    }

    /**
     * Whether the current tenant has chosen the pack - its import completed. The synchronization asks
     * this for every optional csv file, in the scope of the tenant it imports for.
     *
     * @param pack the pack
     * @return true when the pack is imported for the current tenant
     */
    public boolean isChosenByCurrentTenant(String pack) {
        if (pack == null || !tenantContext.isInitialized()) {
            return false;
        }
        return imports.existsByTenantIdAndPackAndStatus(tenantContext.getCurrentTenant()
                                                                     .getId(),
                pack, SeedPackImportStatus.COMPLETED);
    }

    /**
     * The packs of the installed projects, with where the tenant's import of each stands.
     *
     * @param tenantId the tenant
     * @return the packs
     */
    List<SeedPackView> list(String tenantId) {
        Map<String, SeedPackImport> chosen = imports.findByTenantId(tenantId)
                                                    .stream()
                                                    .collect(Collectors.toMap(SeedPackImport::getPack, Function.identity()));
        Instant staleBefore = staleBefore();
        List<SeedPackView> views = new ArrayList<>();
        for (SeedPack pack : packs.list()) {
            views.add(view(pack, chosen.get(pack.id()), staleBefore));
        }
        return views;
    }

    /**
     * Starts the import of a pack for the tenant.
     *
     * @param tenantId the tenant
     * @param packId the pack
     * @return the pack, its import running
     * @throws ResponseStatusException 404 when no installed project ships the pack
     * @throws Refusal 409 when the pack is imported or its import runs
     */
    synchronized SeedPackView request(String tenantId, String packId) {
        SeedPack pack = packs.find(packId)
                             .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        Instant now = Instant.now();
        Optional<SeedPackImport> existing = imports.findByTenantIdAndPack(tenantId, packId);
        SeedPackImport claim;
        if (existing.isPresent()) {
            claim = existing.get();
            if (claim.getStatus() == SeedPackImportStatus.COMPLETED) {
                throw Refusal.conflict("application-core:refusals.seedPacks.imported",
                        "This pack is already imported. Rows a later release adds to it arrive with that release.");
            }
            if (claim.isRunningSince(staleBefore())) {
                throw running();
            }
            claim.start(now);
        } else {
            claim = new SeedPackImport(tenantId, packId, now);
        }
        try {
            claim = imports.saveAndFlush(claim);
        } catch (DataIntegrityViolationException | ObjectOptimisticLockingFailureException ex) {
            // another node claimed the same pack of the same tenant in the meantime
            throw running().causedBy(ex);
        }
        LOGGER.info("Importing seed pack [{}] for tenant [{}].", LogSanitizer.sanitize(packId), LogSanitizer.sanitize(tenantId));
        SeedPackView view = view(pack, claim, staleBefore());
        SeedPackImport started = claim;
        executor.execute(() -> run(started, pack));
        return view;
    }

    /**
     * Stops the imports with the application: an interrupted import reads failed once it is stale.
     */
    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /**
     * Imports the pack's files for the claim's tenant, in their order, recording the progress and the
     * outcome on the claim.
     *
     * @param claim the claimed import
     * @param pack the pack
     */
    void run(SeedPackImport claim, SeedPack pack) {
        Progress progress = new Progress(claim);
        try {
            progress.total(packs.countRecords(pack));
            tenantContext.execute(claim.getTenantId(), () -> {
                importFiles(pack, progress);
                return null;
            });
            progress.end(SeedPackImportStatus.COMPLETED);
            LOGGER.info("Imported seed pack [{}] for tenant [{}]: [{}] record(s).", LogSanitizer.sanitize(pack.id()),
                    LogSanitizer.sanitize(claim.getTenantId()), progress.done);
        } catch (Exception ex) {
            LOGGER.error("Failed to import seed pack [{}] for tenant [{}] after [{}] record(s).", LogSanitizer.sanitize(pack.id()),
                    LogSanitizer.sanitize(claim.getTenantId()), progress.done, ex);
            try {
                progress.end(SeedPackImportStatus.FAILED);
            } catch (RuntimeException recordFailure) {
                LOGGER.error("Could not record the failed import of seed pack [{}] for tenant [{}].", LogSanitizer.sanitize(pack.id()),
                        LogSanitizer.sanitize(claim.getTenantId()), recordFailure);
            }
        }
    }

    private void importFiles(SeedPack pack, Progress progress) throws Exception {
        for (CsvFile file : pack.files()) {
            long before = progress.done;
            csvimProcessor.process(file, packs.content(file), file.getCsvim()
                                                                  .getDatasource(),
                    done -> progress.report(before + done));
        }
    }

    private SeedPackView view(SeedPack pack, SeedPackImport choice, Instant staleBefore) {
        Long rows = countRecords(pack);
        if (choice == null) {
            return new SeedPackView(pack.id(), pack.label(), rows, null, 0, null, null, null);
        }
        boolean interrupted = choice.getStatus() == SeedPackImportStatus.RUNNING && !choice.isRunningSince(staleBefore);
        return new SeedPackView(pack.id(), pack.label(), rows, interrupted ? SeedPackImportStatus.FAILED : choice.getStatus(),
                choice.getRowsDone(), choice.getRowsTotal(), choice.getRequestedAt(), choice.getCompletedAt());
    }

    /** The records of the pack; null when a file of it cannot be read, which its import reports. */
    private Long countRecords(SeedPack pack) {
        try {
            return packs.countRecords(pack);
        } catch (Exception ex) {
            LOGGER.warn("Could not count the records of seed pack [{}].", LogSanitizer.sanitize(pack.id()), ex);
            return null;
        }
    }

    private static Instant staleBefore() {
        return Instant.now()
                      .minus(STALE_AFTER);
    }

    private static Refusal running() {
        return Refusal.conflict("application-core:refusals.seedPacks.running", "This pack is being imported. Wait for it to finish.");
    }

    /**
     * The progress of one import, recorded on its claim - under the claim's version, so an import whose
     * claim was taken over after it went stale stops at its next report.
     */
    private final class Progress {

        private SeedPackImport claim;
        private long total;
        private long done;
        private Instant recordedAt = Instant.MIN;

        Progress(SeedPackImport claim) {
            this.claim = claim;
        }

        void total(long records) {
            this.total = records;
            record(Instant.now());
        }

        void report(long records) {
            this.done = records;
            Instant now = Instant.now();
            if (records >= total || !now.isBefore(recordedAt.plus(PROGRESS_INTERVAL))) {
                record(now);
            }
        }

        void end(SeedPackImportStatus outcome) {
            Instant now = Instant.now();
            claim.progress(done, total, now);
            claim.end(outcome, now);
            claim = imports.save(claim);
        }

        private void record(Instant now) {
            claim.progress(done, total, now);
            claim = imports.save(claim);
            recordedAt = now;
        }
    }
}
