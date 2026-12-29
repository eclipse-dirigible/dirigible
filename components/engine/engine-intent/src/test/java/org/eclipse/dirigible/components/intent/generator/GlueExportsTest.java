/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.ide.template.service.model.JavaExpressions;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.junit.jupiter.api.Test;

/**
 * The {@code exports} glue collection (#7855): the facts and readings a declared export is
 * generated from, asserted as the Java the template layer renders them into.
 */
class GlueExportsTest {

    private static final String INTENT = """
            name: vat
            entities:
              - name: Supplier
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: vatNumber, type: string }
              - name: PurchaseInvoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: documentDate, type: date }
                  - { name: taxBase, type: decimal }
                relations:
                  - { name: supplier, kind: manyToOne, to: Supplier }
              - name: ExportRun
            reports:
              - name: PurchasesBySupplier
                source: PurchaseInvoice
                dimensions: [supplier.vatNumber]
                measures: [sum(taxBase)]
                parameters:
                  - { name: fromDate, target: documentDate, op: ge }
            permissions:
              - { role: Accountant, can: ["VatPurchaseLedger:read"] }
            exports:
              - name: VatPurchaseLedger
                source: PurchaseInvoice
                format: fixedWidth
                lineEnding: lf
                ledger: ExportRun
                fileName: "VAT-{fromDate}.txt"
                parameters:
                  - { name: fromDate, field: documentDate, op: ge, required: true }
                records:
                  - type: header
                    fields: [{ param: fromDate, width: 8, pattern: ddMMyyyy }]
                  - type: line
                    fields:
                      - { from: supplier.vatNumber, width: 15, truncate: true }
                      - { from: taxBase, width: 12, scale: 2, align: right, pad: '0' }
                  - type: trailer
                    fields: [{ from: count(), width: 4 }, { from: sum(taxBase), width: 12, scale: 2 }]
              - name: SupplierTotals
                source: PurchasesBySupplier
                format: xml
                ledger: ExportRun
                parameters: [{ name: fromDate }]
                records:
                  - type: line
                    element: Supplier
                    fields: [{ from: sum(taxBase), name: TaxBase, scale: 2 }]
            """;

    /**
     * #9797: a filter by a relation reads the key as its target's type, or a long key is cut to an int.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aRelationParameterIsReadAsTheKeyOfItsTarget() {
        String byRelation = INTENT.replace("- { name: fromDate, field: documentDate, op: ge, required: true }",
                "- { name: fromDate, field: documentDate, op: ge, required: true }\n      - { name: supplier }");
        String supplier = "- name: Supplier\n    fields:\n      - { name: id, type: ";
        assertTrue(byRelation.contains(supplier + "integer"), "the fixture's supplier");

        for (Map.Entry<String, String> read : Map.of("integer", "Integer.valueOf(", "long", "Long.valueOf(")
                                                 .entrySet()) {
            IntentModel model = IntentParser.parse(byRelation.replace(supplier + "integer", supplier + read.getKey()));
            Map<String, Object> parameter = ((List<Map<String, Object>>) GlueIntentGenerator.buildExportsForTest(model)
                                                                                            .get(0)
                                                                                            .get("parameters")).get(1);
            assertTrue(JavaExpressions.expression(parameter.get("convert"))
                                      .startsWith(read.getValue()),
                    read.getKey());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void anEntityExportCarriesItsLayoutLoadsTotalsAndFilters() {
        IntentModel model = IntentParser.parse(INTENT);
        Map<String, Object> export = GlueIntentGenerator.buildExportsForTest(model)
                                                        .get(0);

        assertEquals("VatPurchaseLedger", export.get("className"));
        assertEquals("entity", export.get("sourceKind"));
        assertEquals("\n", export.get("lineEnding"));
        assertEquals("ExportRun", export.get("ledger"));
        assertEquals(List.of("Id"), export.get("orderBy"), "the primary key orders the rows when nothing else does");
        assertEquals("Accountant", export.get("roles"));

        Map<String, Object> line = ((List<Map<String, Object>>) export.get("lineRecords")).get(0);
        List<Map<String, Object>> fields = (List<Map<String, Object>>) line.get("fields");
        assertEquals("(hopSupplier == null ? null : hopSupplier.VatNumber)", JavaExpressions.expression(fields.get(0)
                                                                                                              .get("reading")));
        assertEquals("15", fields.get(0)
                                 .get("width"));
        assertEquals(Boolean.TRUE, fields.get(0)
                                         .get("truncate"));
        assertEquals("row.TaxBase", JavaExpressions.expression(fields.get(1)
                                                                     .get("reading")));
        assertEquals("0", fields.get(1)
                                .get("pad"));

        Map<String, Object> load = ((List<Map<String, Object>>) export.get("loads")).get(0);
        assertEquals("hopSupplier", load.get("local"));
        assertEquals("Supplier", load.get("fkProperty"));

        List<Map<String, Object>> totals = (List<Map<String, Object>>) export.get("aggregates");
        assertEquals("count", totals.get(0)
                                    .get("kind"));
        assertEquals("row.TaxBase", JavaExpressions.expression(totals.get(1)
                                                                     .get("reading")));

        Map<String, Object> parameter = ((List<Map<String, Object>>) export.get("parameters")).get(0);
        assertEquals("paramFromDate", parameter.get("local"));
        assertEquals("ge", parameter.get("op"));
        assertEquals("DocumentDate", parameter.get("property"));
        assertEquals("java.time.LocalDate.parse(String.valueOf(raw))", JavaExpressions.expression(parameter.get("convert")));

        assertEquals("\"VAT-\" + org.eclipse.dirigible.sdk.print.FileNames.part(paramFromDate) + \".txt\"",
                JavaExpressions.expression(export.get("fileNameReading")));
    }

    /**
     * An export has no convention role to keep, so an {@code additive: true} token (issue #8852) gates
     * it exactly as a plain one does - beside the roles of the other entries naming it.
     */
    @Test
    void anAdditiveGrantOnAnExportIsItsGateLikeAnyOther() {
        String additive = INTENT.replace("- { role: Accountant, can: [\"VatPurchaseLedger:read\"] }", """
                - { role: Accountant, can: ["VatPurchaseLedger:read"] }
                  - { role: Auditor, can: ["VatPurchaseLedger:read", "SupplierTotals:read"], additive: true }""");
        List<Map<String, Object>> exports = GlueIntentGenerator.buildExportsForTest(IntentParser.parse(additive));

        assertEquals("Accountant,Auditor", exports.get(0)
                                                  .get("roles"));
        assertEquals("Auditor", exports.get(1)
                                       .get("roles"));
    }

    /**
     * An entity export no {@code can:} token names hands out the entity's rows, so it demands what the
     * entity's controller does on a read - its read gate or its write gate - never no gate at all.
     */
    @Test
    void anEntityExportNoTokenNamesDemandsTheEntitysReadAccess() {
        List<Map<String, Object>> exports = GlueIntentGenerator.buildExportsForTest(
                IntentParser.parse(INTENT.replace("permissions:\n  - { role: Accountant, can: [\"VatPurchaseLedger:read\"] }\n", "")));

        assertEquals("vat.PurchaseInvoice.PurchaseInvoiceReadOnly,vat.PurchaseInvoice.PurchaseInvoiceFullAccess", exports.get(0)
                                                                                                                         .get("roles"));
    }

    /** An export of an entity an authored role reads demands that role, not the convention one. */
    @Test
    void anEntityExportFollowsItsSourcesAuthoredReadGate() {
        List<Map<String, Object>> exports = GlueIntentGenerator.buildExportsForTest(IntentParser.parse(INTENT.replace(
                "- { role: Accountant, can: [\"VatPurchaseLedger:read\"] }", "- { role: Clerk, can: [\"PurchaseInvoice:read\"] }")));

        assertEquals("Clerk,vat.PurchaseInvoice.PurchaseInvoiceFullAccess", exports.get(0)
                                                                                   .get("roles"));
    }

    /**
     * A field whose {@code from:} reads a {@code visibleTo:} property - directly, in a total, or behind
     * a report column - carries the guard it is written behind, and the export declares each guard
     * once.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aFieldReadingAWithheldPropertyIsWrittenBehindItsGuard() {
        List<Map<String, Object>> exports = GlueIntentGenerator.buildExportsForTest(IntentParser.parse(
                INTENT.replace("- { name: taxBase, type: decimal }", "- { name: taxBase, type: decimal, visibleTo: [Accountant] }")));

        Map<String, Object> ledger = exports.get(0);
        List<Map<String, Object>> guards = (List<Map<String, Object>>) ledger.get("withheld");
        assertEquals(1, guards.size());
        assertEquals("withheldPurchaseInvoiceTaxBase", guards.get(0)
                                                             .get("local"));
        assertEquals("PurchaseInvoice", guards.get(0)
                                              .get("entity"));
        assertEquals("TaxBase", guards.get(0)
                                      .get("property"));
        assertEquals("PurchaseInvoice.taxBase", guards.get(0)
                                                      .get("label"));
        List<Map<String, Object>> line = (List<Map<String, Object>>) ((List<Map<String, Object>>) ledger.get("lineRecords")).get(0)
                                                                                                                            .get("fields");
        assertFalse(line.get(0)
                        .containsKey("withheldBy"),
                "the supplier's VAT number is not restricted");
        assertEquals(List.of("withheldPurchaseInvoiceTaxBase"), line.get(1)
                                                                    .get("withheldBy"));
        List<Map<String, Object>> trailer = (List<Map<String, Object>>) ((List<Map<String, Object>>) ledger.get("trailerRecords")).get(0)
                                                                                                                                  .get("fields");
        assertFalse(trailer.get(0)
                           .containsKey("withheldBy"),
                "a count reads no value");
        assertEquals(List.of("withheldPurchaseInvoiceTaxBase"), trailer.get(1)
                                                                       .get("withheldBy"),
                "a total of a withheld value is withheld");

        Map<String, Object> report = exports.get(1);
        Map<String, Object> reportField = ((List<Map<String, Object>>) ((List<Map<String, Object>>) report.get("lineRecords")).get(0)
                                                                                                                              .get("fields")).get(
                                                                                                                                      0);
        assertEquals(List.of("withheldPurchaseInvoiceTaxBase"), reportField.get("withheldBy"), "a report column summing it is withheld");
    }

    /**
     * A report column of a bare to-one shows its target's label (dirigible #9870), so an export field
     * taken from it is written behind the label's guard.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aReportColumnShowingARestrictedLabelIsWrittenBehindItsGuard() {
        List<Map<String, Object>> exports = GlueIntentGenerator.buildExportsForTest(IntentParser.parse(
                INTENT.replace("- { name: vatNumber, type: string }", "- { name: vatNumber, type: string, visibleTo: [Accountant] }")
                      .replace("dimensions: [supplier.vatNumber]", "dimensions: [supplier]")
                      .replace("fields: [{ from: sum(taxBase), name: TaxBase, scale: 2 }]",
                              "fields: [{ from: supplier, name: Supplier }, { from: sum(taxBase), name: TaxBase, scale: 2 }]")));

        List<Map<String, Object>> fields = (List<Map<String, Object>>) ((List<Map<String, Object>>) exports.get(1)
                                                                                                           .get("lineRecords")).get(0)
                                                                                                                               .get("fields");
        assertEquals(List.of("withheldSupplierVatNumber"), fields.get(0)
                                                                 .get("withheldBy"));
        assertFalse(fields.get(1)
                          .containsKey("withheldBy"),
                "the tax base is not restricted");
    }

    /** An export reading no restricted property declares no guard. */
    @Test
    @SuppressWarnings("unchecked")
    void anExportReadingNoRestrictedPropertyDeclaresNoGuard() {
        Map<String, Object> export = GlueIntentGenerator.buildExportsForTest(IntentParser.parse(INTENT))
                                                        .get(0);
        assertEquals(List.of(), export.get("withheld"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aReportExportReadsItsRowsByColumnAlias() {
        IntentModel model = IntentParser.parse(INTENT);
        Map<String, Object> export = GlueIntentGenerator.buildExportsForTest(model)
                                                        .get(1);

        assertEquals("report", export.get("sourceKind"));
        assertEquals("PurchasesBySupplier", export.get("report"));
        assertEquals("SupplierTotals.xml", JavaExpressions.expression(export.get("fileNameReading"))
                                                          .replace("\"", ""));
        assertEquals("vat.Report.PurchasesBySupplierReadOnly", export.get("roles"),
                "no can: token names it, so it demands the read gate of the report it reads");
        Map<String, Object> line = ((List<Map<String, Object>>) export.get("lineRecords")).get(0);
        assertEquals("Supplier", line.get("element"));
        Map<String, Object> field = ((List<Map<String, Object>>) line.get("fields")).get(0);
        assertEquals("row.get(\"Sum Tax Base\")", JavaExpressions.expression(field.get("reading")));
        Map<String, Object> parameter = ((List<Map<String, Object>>) export.get("parameters")).get(0);
        assertEquals("report", parameter.get("kind"));
    }

    /** A normalised field carries its normalisation in the order it applies (#7925). */
    @Test
    @SuppressWarnings("unchecked")
    void aNormalisedFieldCarriesItsNormalisationAndItsExportRecordsIt() {
        IntentModel model = IntentParser.parse(INTENT.replace("{ from: supplier.vatNumber, width: 15, truncate: true }",
                "{ from: supplier.vatNumber, width: 15, truncate: true, replace: { \"-\": \"\", \" \": \"\" }, case: upper,"
                        + " allowed: \"A-Z0-9\", onDisallowed: space, collapseSpaces: true, onLoss: fail }"));
        Map<String, Object> export = GlueIntentGenerator.buildExportsForTest(model)
                                                        .get(0);

        assertEquals(Boolean.TRUE, export.get("normalises"));
        Map<String, Object> field = ((List<Map<String, Object>>) ((List<Map<String, Object>>) export.get("lineRecords")).get(0)
                                                                                                                        .get("fields")).get(
                                                                                                                                0);
        assertEquals(List.of(Map.of("target", "-", "replacement", ""), Map.of("target", " ", "replacement", "")), field.get("replace"));
        assertEquals("upper", field.get("case"));
        assertEquals("A-Z0-9", field.get("allowed"));
        assertEquals("space", field.get("onDisallowed"));
        assertEquals(Boolean.TRUE, field.get("collapseSpaces"));
        assertEquals(Boolean.TRUE, field.get("failOnLoss"));
    }

    /** An export that normalises nothing has the glue it always had. */
    @Test
    @SuppressWarnings("unchecked")
    void anExportWithoutNormalisationCarriesNoneOfItsKeys() {
        Map<String, Object> export = GlueIntentGenerator.buildExportsForTest(IntentParser.parse(INTENT))
                                                        .get(0);

        assertFalse(export.containsKey("normalises"));
        assertFalse(export.containsKey("endOfFile"));
        Map<String, Object> field = ((List<Map<String, Object>>) ((List<Map<String, Object>>) export.get("lineRecords")).get(0)
                                                                                                                        .get("fields")).get(
                                                                                                                                0);
        for (String key : List.of("replace", "case", "allowed", "onDisallowed", "collapseSpaces", "failOnLoss", "quote")) {
            assertFalse(field.containsKey(key), key);
        }
    }

    /**
     * A field's own quoting and the file's end-of-file marker travel as declared, and only then
     * (#7912).
     */
    @Test
    @SuppressWarnings("unchecked")
    void aFieldsQuotingAndTheEndOfFileMarkerAreCarriedWhenDeclared() {
        IntentModel model = IntentParser.parse(INTENT + """
                  - name: Declaration
                    source: PurchaseInvoice
                    format: delimited
                    quoting: all
                    endOfFile: "\\x1A"
                    ledger: ExportRun
                    records:
                      - type: line
                        fields: [{ from: supplier.vatNumber }, { from: taxBase, scale: 2, quote: false }]
                """);
        Map<String, Object> export = GlueIntentGenerator.buildExportsForTest(model)
                                                        .get(2);

        assertEquals("\u001A", export.get("endOfFile"));
        List<Map<String, Object>> fields = (List<Map<String, Object>>) ((List<Map<String, Object>>) export.get("lineRecords")).get(0)
                                                                                                                              .get("fields");
        assertFalse(fields.get(0)
                          .containsKey("quote"));
        assertEquals(Boolean.FALSE, fields.get(1)
                                          .get("quote"));
    }

    /**
     * An export reading a translated value is read in its run's language - its file's languages when it
     * declares them, none otherwise - and never in the caller's (#9159).
     */
    @Test
    void anExportReadingATranslatedValueCarriesItsLanguagesAndIsReadUnderThem() {
        String multilingual = INTENT.replace("name: vat\n", "name: vat\nlanguages: [en, bg]\n")
                                    .replace("  - name: Supplier\n    fields:", "  - name: Supplier\n    multilingual: true\n    fields:");
        Map<String, Object> declared = GlueIntentGenerator.buildExportsForTest(
                IntentParser.parse(multilingual.replace("    ledger: ExportRun\n    fileName: \"VAT-{fromDate}.txt\"",
                        "    ledger: ExportRun\n    languages: [bg, en]\n    fileName: \"VAT-{fromDate}.txt\"")))
                                                          .get(0);
        assertEquals(List.of("bg", "en"), declared.get("languages"));
        assertEquals(Boolean.TRUE, declared.get("translates"));

        Map<String, Object> undeclared = GlueIntentGenerator.buildExportsForTest(IntentParser.parse(multilingual))
                                                            .get(0);
        assertFalse(undeclared.containsKey("languages"));
        assertEquals(Boolean.TRUE, undeclared.get("translates"), "read without a language - the base values - not in the caller's");
    }

    /** An export reading nothing translated has the glue it always had (#9159). */
    @Test
    void anExportReadingNothingTranslatedCarriesNoLanguageKeys() {
        Map<String, Object> export = GlueIntentGenerator.buildExportsForTest(IntentParser.parse(INTENT))
                                                        .get(0);

        assertFalse(export.containsKey("languages"));
        assertFalse(export.containsKey("translates"));
    }

    @Test
    void anOptedOutExportIsNotGenerated() {
        IntentModel model = IntentParser.parse(INTENT);

        List<Map<String, Object>> exports =
                ExportSupport.build(model, IntentEntities.byName(model), IntentEntities.compositionParents(model),
                        IntentSettings.parse("{\"overrides\": {\"exports\": {\"VatPurchaseLedger\": {\"generate\": false}}}}"), null);

        assertEquals(List.of("SupplierTotals"), exports.stream()
                                                       .map(export -> export.get("name"))
                                                       .toList());
    }
}
