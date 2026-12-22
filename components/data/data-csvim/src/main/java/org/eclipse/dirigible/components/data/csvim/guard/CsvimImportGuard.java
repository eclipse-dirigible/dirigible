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
import java.util.List;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.csvim.domain.CsvFile;
import org.eclipse.dirigible.components.data.csvim.domain.Csvim;
import org.eclipse.dirigible.components.data.csvim.processor.CsvimProcessor;
import org.eclipse.dirigible.components.data.csvim.service.CsvimService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The guard of a csvim that declares {@code "importInto": "emptyTables"} (#9323): a demo seed that
 * reaches only a tenant that holds no data in its tables yet. Create-if-absent (#6980) would
 * otherwise insert a demo child row, whose own id is free, under a parent id that belongs to the
 * tenant's own record.
 *
 * <p>
 * The first synchronization of the csvim for a tenant decides, once and for good: when any target
 * table already holds rows the csvim is skipped for the tenant and stays skipped, even when its
 * content changes; otherwise it is imported, and later changes re-import create-if-absent as for
 * any csvim - from then on the rows are the tenant's own. The decision is recorded BEFORE the
 * import starts, so a retry of a failed import is not mistaken for a tenant that holds data.
 *
 * <p>
 * A child demo whose own tables are empty but whose parent csvim was skipped lists the parent
 * tables in {@code alsoEmpty} (#9480): a listed table that holds rows skips the child too. The one
 * exception is a listed table another guarded csvim imports into and was itself admitted to for the
 * tenant - its rows are the demo parents the child refers to. Without it the outcome would depend
 * on the order the two csvim files are synchronized in: the parent first, and the child would find
 * the parent demo's own rows in a tenant that was empty a moment ago.
 */
@Component
public class CsvimImportGuard {

    /** The {@code importInto} value that limits a csvim to tenants whose target tables are empty. */
    public static final String EMPTY_TABLES = "emptyTables";

    private static final Logger LOGGER = LoggerFactory.getLogger(CsvimImportGuard.class);

    /** The tenant id of an instance that is not multitenant. */
    private static final String NO_TENANT = "-";

    private final CsvimImportGuardRepository decisions;
    private final CsvimProcessor csvimProcessor;
    private final CsvimService csvimService;
    private final TenantContext tenantContext;

    /**
     * Instantiates the guard.
     *
     * @param decisions the recorded decisions
     * @param csvimProcessor the processor that looks into the target tables
     * @param csvimService the synchronized csvim files, for the ones that import into a listed table
     * @param tenantContext the tenant context
     */
    public CsvimImportGuard(CsvimImportGuardRepository decisions, CsvimProcessor csvimProcessor, CsvimService csvimService,
            TenantContext tenantContext) {
        this.decisions = decisions;
        this.csvimProcessor = csvimProcessor;
        this.csvimService = csvimService;
        this.tenantContext = tenantContext;
    }

    /**
     * Whether the csvim is to be imported for the current tenant.
     *
     * @param csvim the csvim
     * @return true when it is imported, false when it is skipped for the tenant
     * @throws Exception when the target tables cannot be looked into
     */
    public boolean admits(Csvim csvim) throws Exception {
        if (!EMPTY_TABLES.equals(csvim.getImportInto())) {
            return true;
        }
        String tenantId = tenantContext.isInitialized() ? tenantContext.getCurrentTenant()
                                                                       .getId()
                : NO_TENANT;
        CsvimImportDecision decision = decisions.findByTenantIdAndCsvimKey(tenantId, csvim.getKey())
                                                .map(CsvimImportGuardRecord::getDecision)
                                                .orElse(null);
        if (decision == null) {
            decision = decide(csvim, tenantId);
            decisions.save(new CsvimImportGuardRecord(tenantId, csvim.getKey(), decision, Instant.now()));
            if (decision == CsvimImportDecision.SKIPPED) {
                LOGGER.info("SKIPPED csvim [{}] for tenant [{}]: its importInto is [{}] and a target table already holds rows.",
                        LogSanitizer.sanitize(csvim.getKey()), LogSanitizer.sanitize(tenantId), EMPTY_TABLES);
            }
        }
        return decision == CsvimImportDecision.IMPORTED;
    }

    private CsvimImportDecision decide(Csvim csvim, String tenantId) throws Exception {
        List<CsvFile> files = csvim.getFiles();
        if (files == null) {
            return CsvimImportDecision.IMPORTED;
        }
        if (!csvimProcessor.allTablesEmpty(files, csvim.getDatasource())) {
            return CsvimImportDecision.SKIPPED;
        }
        for (String table : csvimProcessor.listedTablesWithRows(files, csvim.getAlsoEmpty(), csvim.getDatasource())) {
            if (!isFilledByAnAdmittedCsvim(table, csvim, tenantId)) {
                return CsvimImportDecision.SKIPPED;
            }
        }
        return CsvimImportDecision.IMPORTED;
    }

    /**
     * Whether the rows of a listed table are a demo's own: another guarded csvim imports into the
     * table, in the same data source, and was admitted for the tenant.
     */
    private boolean isFilledByAnAdmittedCsvim(String table, Csvim csvim, String tenantId) {
        for (Csvim other : csvimService.getAll()) {
            if (EMPTY_TABLES.equals(other.getImportInto()) && !other.getKey()
                                                                    .equals(csvim.getKey())
                    && csvimProcessor.isSameDataSource(csvim.getDatasource(), other.getDatasource()) && importsInto(other, table)
                    && decisions.findByTenantIdAndCsvimKey(tenantId, other.getKey())
                                .map(CsvimImportGuardRecord::getDecision)
                                .orElse(null) == CsvimImportDecision.IMPORTED) {
                return true;
            }
        }
        return false;
    }

    private static boolean importsInto(Csvim csvim, String table) {
        List<CsvFile> files = csvim.getFiles();
        return files != null && files.stream()
                                     .anyMatch(file -> table.equals(file.getTable()));
    }
}
