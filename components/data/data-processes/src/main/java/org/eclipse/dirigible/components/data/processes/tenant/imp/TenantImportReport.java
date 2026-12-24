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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.google.gson.GsonBuilder;

/**
 * What an import verified: per table the rows the archive has and the tenant has now and whether
 * the table, written again as the export writes it, is the same file; the counters; the documents.
 * <p>
 * A difference is named by its table or its counter. No value of a row is in a report.
 *
 * @param tables the archive's tables
 * @param tablesLeftAsTheyWere the tenant's tables the archive does not have
 * @param countersExpected how many counters the archive has
 * @param countersThatDiffer the counters that are not at the archive's value
 * @param documentsExpected how many documents the archive has
 * @param documentsRestored how many were written
 * @param documentBytes their size together
 */
record TenantImportReport(List<Table> tables, List<String> tablesLeftAsTheyWere, int countersExpected, List<String> countersThatDiffer,
        long documentsExpected, long documentsRestored, long documentBytes) {

    /**
     * A table's comparison.
     *
     * @param name the table
     * @param expectedRows the rows of the archive's file
     * @param loadedRows the rows the table gives now
     * @param checksumMatches whether the table gives the archive's file again
     */
    record Table(String name, long expectedRows, long loadedRows, boolean checksumMatches) {

        boolean matches() {
            return checksumMatches && expectedRows == loadedRows;
        }
    }

    /**
     * Whether the tenant holds what the archive holds.
     *
     * @return true when every table, every counter and the documents match
     */
    boolean matches() {
        return tables.stream()
                     .allMatch(Table::matches)
                && countersThatDiffer.isEmpty() && documentsExpected == documentsRestored;
    }

    /**
     * The first thing that differs, for the import's error.
     *
     * @return a sentence that names a table, a counter or the documents; empty when everything matches
     */
    Optional<String> firstDifference() {
        for (Table table : tables) {
            if (table.expectedRows() != table.loadedRows()) {
                return Optional.of("table [" + table.name() + "] has [" + table.loadedRows() + "] row(s), and the archive ["
                        + table.expectedRows() + "]");
            }
            if (!table.checksumMatches()) {
                return Optional.of("table [" + table.name() + "] is not what the archive holds: its checksum differs");
            }
        }
        if (!countersThatDiffer.isEmpty()) {
            return Optional.of("the counter [" + countersThatDiffer.get(0) + "] is not at the archive's value");
        }
        if (documentsExpected != documentsRestored) {
            return Optional.of("[" + documentsRestored + "] document(s) were written, and the archive holds [" + documentsExpected + "]");
        }
        return Optional.empty();
    }

    /**
     * The report as the import's route answers it.
     *
     * @return JSON
     */
    String toJson() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("matches", matches());
        List<Map<String, Object>> tableEntries = new ArrayList<>();
        for (Table table : tables) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", table.name());
            entry.put("expectedRows", table.expectedRows());
            entry.put("loadedRows", table.loadedRows());
            entry.put("checksumMatches", table.checksumMatches());
            tableEntries.add(entry);
        }
        report.put("tables", tableEntries);
        report.put("tablesLeftAsTheyWere", tablesLeftAsTheyWere);
        Map<String, Object> counters = new LinkedHashMap<>();
        counters.put("expected", countersExpected);
        counters.put("differing", countersThatDiffer);
        counters.put("matches", countersThatDiffer.isEmpty());
        report.put("counters", counters);
        Map<String, Object> documents = new LinkedHashMap<>();
        documents.put("expected", documentsExpected);
        documents.put("restored", documentsRestored);
        documents.put("bytes", documentBytes);
        documents.put("matches", documentsExpected == documentsRestored);
        report.put("documents", documents);
        return new GsonBuilder().setPrettyPrinting()
                                .create()
                                .toJson(report);
    }

}
