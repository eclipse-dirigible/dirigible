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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/** What an import reads of an archive's manifest, and what it says of the result. */
class TenantImportManifestTest {

    private static final String MANIFEST = """
            {
              "format": 2,
              "profile": "COMPLETE",
              "tenantId": "acme",
              "createdAt": "2026-12-18T10:00:00Z",
              "platformVersion": "16.0.0",
              "applicationVersion": "3.1.0",
              "tables": [
                { "name": "INVOICE", "rows": 2, "checksum": "aa", "counters": [ { "column": "INVOICE_ID", "next": 41 } ] },
                { "name": "CUSTOMER", "rows": 1, "checksum": "bb", "counters": [] },
                { "name": "ORPHAN", "rows": 0, "checksum": "cc" }
              ],
              "tableOrder": ["CUSTOMER", "NOT_IN_THE_ARCHIVE", "INVOICE"],
              "sequences": [ { "name": "DOCUMENT_SEQ", "next": 7 } ],
              "files": { "count": 3, "bytes": 1024 }
            }
            """;

    @Test
    void aManifestIsReadAsTheExportWritesIt() {
        TenantImportManifest manifest = TenantImportManifest.parse(MANIFEST);

        assertEquals(2, manifest.format());
        assertEquals("COMPLETE", manifest.profile());
        assertEquals("acme", manifest.tenantId());
        assertEquals("16.0.0", manifest.platformVersion());
        assertEquals("3.1.0", manifest.applicationVersion());
        assertEquals(3, manifest.documents());
        assertEquals(List.of(new TenantImportManifest.Sequence("DOCUMENT_SEQ", 7)), manifest.sequences());
        TenantImportManifest.Table invoice = manifest.table("INVOICE")
                                                     .orElseThrow();
        assertEquals(2, invoice.rows());
        assertEquals("aa", invoice.checksum());
        assertEquals(List.of(new TenantImportManifest.Counter("INVOICE_ID", 41)), invoice.counters());
        assertTrue(manifest.table("NOT_IN_THE_ARCHIVE")
                           .isEmpty());
    }

    @Test
    void theTablesAreLoadedInTheOrderOfTheirDependenciesAndEveryOneOnce() {
        TenantImportManifest manifest = TenantImportManifest.parse(MANIFEST);

        assertEquals(List.of("CUSTOMER", "INVOICE", "ORPHAN"), manifest.loadOrder(),
                "a referenced table first, a table the order does not name after them, and no table the archive has no file of");
    }

    @Test
    void anArchiveOfTheFirstFormatSaysSoAndWhatIsNotAManifestIsRefused() {
        assertEquals(1, TenantImportManifest.parse("{\"tenantId\":\"acme\",\"tables\":[]}")
                                            .format(),
                "the first format did not name itself");
        assertThrows(IllegalArgumentException.class, () -> TenantImportManifest.parse("not json"));
        assertThrows(IllegalArgumentException.class, () -> TenantImportManifest.parse("[]"));
        assertThrows(IllegalArgumentException.class, () -> TenantImportManifest.parse("{\"tables\":[{\"name\":\"A\"}]}"));
    }

    /** An archive is somebody else's file: only a plain name below database/ is a table's file. */
    @Test
    void anEntryWhoseNameIsAPathIsNotATablesFile() {
        assertEquals(Optional.of("INVOICE.csv"), TenantImportFiles.plainName("INVOICE.csv"));
        assertEquals(Optional.of("CODBEX_SALES INVOICE.csv"), TenantImportFiles.plainName("CODBEX_SALES INVOICE.csv"));
        for (String path : List.of("", " ", ".", "..", "../INVOICE.csv", "sub/INVOICE.csv", "..\\INVOICE.csv", "/INVOICE.csv",
                "sub/../../INVOICE.csv")) {
            assertEquals(Optional.empty(), TenantImportFiles.plainName(path), "[" + path + "]");
        }
    }

    @Test
    void aReportMatchesWhenEveryTableEveryCounterAndTheDocumentsDo() {
        TenantImportReport report = new TenantImportReport(
                List.of(new TenantImportReport.Table("CUSTOMER", 1, 1, true), new TenantImportReport.Table("INVOICE", 2, 2, true)),
                List.of("ONLY_HERE"), 2, List.of(), 3, 3, 1024);

        assertTrue(report.matches());
        assertTrue(report.firstDifference()
                         .isEmpty());
        String json = report.toJson();
        assertTrue(json.contains("\"matches\": true"), json);
        assertTrue(json.contains("\"tablesLeftAsTheyWere\""), json);
        assertTrue(json.contains("ONLY_HERE"), json);
    }

    @Test
    void aDifferenceIsNamedByItsTableItsCounterOrTheDocuments() {
        TenantImportReport rows =
                new TenantImportReport(List.of(new TenantImportReport.Table("INVOICE", 2, 1, true)), List.of(), 0, List.of(), 0, 0, 0);
        assertFalse(rows.matches());
        assertTrue(rows.firstDifference()
                       .orElseThrow()
                       .contains("[INVOICE]"));

        TenantImportReport checksum =
                new TenantImportReport(List.of(new TenantImportReport.Table("INVOICE", 2, 2, false)), List.of(), 0, List.of(), 0, 0, 0);
        assertFalse(checksum.matches());
        assertTrue(checksum.firstDifference()
                           .orElseThrow()
                           .contains("checksum"));

        TenantImportReport counter = new TenantImportReport(List.of(new TenantImportReport.Table("INVOICE", 2, 2, true)), List.of(), 1,
                List.of("INVOICE.INVOICE_ID"), 0, 0, 0);
        assertFalse(counter.matches());
        assertTrue(counter.firstDifference()
                          .orElseThrow()
                          .contains("INVOICE.INVOICE_ID"));

        TenantImportReport documents = new TenantImportReport(List.of(), List.of(), 0, List.of(), 3, 2, 10);
        assertFalse(documents.matches());
        assertTrue(documents.firstDifference()
                            .orElseThrow()
                            .contains("document"));
        assertTrue(documents.toJson()
                            .contains("\"matches\": false"));
    }

}
