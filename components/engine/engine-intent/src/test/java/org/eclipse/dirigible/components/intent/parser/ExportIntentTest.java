/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.dirigible.components.intent.model.ExportIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.junit.jupiter.api.Test;

/**
 * The parse-time rules of the {@code exports:} construct (#7855): every reference a field, a
 * parameter, the ordering and the file name make is resolved before anything is generated.
 */
class ExportIntentTest {

    private static final String MODEL = """
            name: vat
            entities:
              - name: Supplier
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                  - { name: vatNumber, type: string }
              - name: PurchaseInvoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string }
                  - { name: documentDate, type: date }
                  - { name: postedAt, type: timestamp }
                  - { name: taxBase, type: decimal }
                relations:
                  - { name: supplier, kind: manyToOne, to: Supplier }
              - name: ExportRun
            reports:
              - name: PurchasesBySupplier
                source: PurchaseInvoice
                dimensions: [supplier.name]
                measures: [sum(taxBase), count(*)]
                parameters:
                  - { name: fromDate, target: documentDate, op: ge }
            """;

    private static final String VALID = MODEL + """
            exports:
              - name: VatPurchaseLedger
                source: PurchaseInvoice
                format: fixedWidth
                encoding: windows-1251
                ledger: ExportRun
                fileName: "VAT-{fromDate}.txt"
                orderBy: [documentDate]
                parameters:
                  - { name: fromDate, field: documentDate, op: ge, required: true }
                  - { name: supplier }
                records:
                  - type: header
                    fields: [{ literal: H, width: 1 }, { param: fromDate, width: 8, pattern: ddMMyyyy }]
                  - type: line
                    fields:
                      - { from: supplier.vatNumber, width: 15 }
                      - { from: taxBase, width: 15, scale: 2, align: right, pad: '0' }
                  - type: trailer
                    fields: [{ from: count(), width: 5 }, { from: sum(taxBase), width: 15, scale: 2 }]
              - name: SupplierPurchases
                source: PurchasesBySupplier
                format: xml
                ledger: ExportRun
                parameters: [{ name: fromDate }]
                records:
                  - type: line
                    element: Supplier
                    fields:
                      - { from: supplier.name, name: Name, attribute: true }
                      - { from: count(*), name: Invoices }
                  - type: trailer
                    fields: [{ from: sum(sum(taxBase)), name: TaxBase, scale: 2 }]
              - name: Notes
                source: PurchaseInvoice
                format: delimited
                delimiter: ';'
                quoting: all
                ledger: ExportRun
                records:
                  - type: line
                    fields: [{ from: number }]
            """;

    @Test
    void aWellFormedExportParses() {
        IntentModel model = IntentParser.parse(VALID);

        assertEquals(3, model.getExports()
                             .size());
        ExportIntent ledger = model.getExports()
                                   .get(0);
        assertEquals("windows-1251", ledger.getEncoding());
        assertEquals(3, ledger.getRecords()
                              .size());
        assertEquals(15, ledger.getRecords()
                               .get(1)
                               .getFields()
                               .get(1)
                               .getWidth());
    }

    @Test
    void anUnknownFieldOrHopIsRefused() {
        assertRefused(replace("{ from: supplier.vatNumber, width: 15 }", "{ from: supplier.iban, width: 15 }"),
                "[iban] is not a field of [Supplier]");
        assertRefused(replace("{ from: supplier.vatNumber, width: 15 }", "{ from: amount, width: 15 }"),
                "[amount] is not a field of [PurchaseInvoice]");
    }

    @Test
    void aReportFieldMustBeOneOfItsColumns() {
        assertRefused(replace("{ from: count(*), name: Invoices }", "{ from: supplier.vatNumber, name: Vat }"),
                "[supplier.vatNumber] is not a dimension or measure of report [PurchasesBySupplier]");
    }

    @Test
    void aHeaderCannotReadARow() {
        assertRefused(replace("{ literal: H, width: 1 }", "{ from: number, width: 1 }"), "a header or trailer is written once");
    }

    @Test
    void aSumMustAddANumber() {
        assertRefused(replace("{ from: sum(taxBase), width: 15, scale: 2 }", "{ from: sum(number), width: 15, scale: 2 }"),
                "sums [number], which is a string field, not a number");
    }

    @Test
    void aPositionalFieldNeedsAWidthAndOnlyItMayHaveOne() {
        assertRefused(replace("{ from: supplier.vatNumber, width: 15 }", "{ from: supplier.vatNumber }"), "needs a width of at least 1");
        assertRefused(replace("fields: [{ from: number }]", "fields: [{ from: number, width: 4 }]"),
                "declares width, which only a fixedWidth export has");
    }

    @Test
    void anXmlFieldNeedsAName() {
        assertRefused(replace("{ from: sum(sum(taxBase)), name: TaxBase, scale: 2 }", "{ from: sum(sum(taxBase)), scale: 2 }"),
                "needs a name - the XML element it is written as");
    }

    @Test
    void aParameterMustNameWhatItFilters() {
        assertRefused(replace("- { name: supplier }", "- { name: buyer }"),
                "filters [buyer], which is neither a field nor a to-one relation of [PurchaseInvoice]");
        assertRefused(replace("- { name: supplier }", "- { name: postedAt }"), "filters the timestamp [postedAt]");
        assertRefused(replace("parameters: [{ name: fromDate }]", "parameters: [{ name: toDate }]"),
                "parameter [toDate] is not a parameter of report [PurchasesBySupplier]");
    }

    @Test
    void aFileNameTokenMustBeADeclaredParameter() {
        assertRefused(replace("VAT-{fromDate}.txt", "VAT-{period}.txt"), "token {period} is not a declared parameter of the export");
        assertRefused(replace("VAT-{fromDate}.txt", "out/VAT.txt"), "carries a path separator");
    }

    @Test
    void theLedgerIsADeclaredEntityWithNoFieldsOfItsOwn() {
        assertRefused(VALID.replaceFirst("ledger: ExportRun", "ledger: Missing"), "ledger [Missing] is not a declared entity");
        assertRefused(VALID.replaceFirst("ledger: ExportRun", "ledger: Supplier"),
                "entity [Supplier] is the ledger of export [VatPurchaseLedger] and must declare no fields and no relations");
    }

    @Test
    void anUnsupportedEncodingIsRefused() {
        assertRefused(replace("encoding: windows-1251", "encoding: no-such-charset"), "encoding [no-such-charset] is not supported");
    }

    @Test
    void theSigningStepIsReservedForNow() {
        assertRefused(replace("    format: delimited\n", "    format: delimited\n    submit: { kind: https }\n"),
                "declares submit:, the signed-submission step, which is not implemented yet");
    }

    @Test
    void anExportCannotShareItsNameWithAnEntity() {
        assertRefused(replace("- name: Notes", "- name: Supplier"), "shares its name with an entity, report, process or form");
    }

    /** A regulator field normalised for a narrow character set (#7925). */
    @Test
    void aNormalisedFieldParses() {
        IntentModel model = IntentParser.parse(replace("{ from: number }",
                "{ from: number, case: upper, replace: { \"/\": \" \" }, allowed: \"A-Z0-9 -\", onDisallowed: strip,"
                        + " collapseSpaces: true, onLoss: fail }"));

        var field = model.getExports()
                         .get(2)
                         .getRecords()
                         .get(0)
                         .getFields()
                         .get(0);
        assertEquals("upper", field.getTextCase());
        assertEquals(" ", field.getReplace()
                               .get("/"));
        assertEquals("strip", field.getOnDisallowed());
    }

    @Test
    void aNormalisationThatCannotActIsRefused() {
        assertRefused(replace("{ from: number }", "{ from: number, case: title }"), "case [title] must be upper or lower");
        assertRefused(replace("{ from: number }", "{ from: number, allowed: \"Z-A\" }"),
                "allows [Z-A], which runs the range Z-A backwards");
        assertRefused(replace("{ from: number }", "{ from: number, onDisallowed: strip }"),
                "declares onDisallowed without the allowed characters");
        assertRefused(replace("{ from: number }", "{ from: number, allowed: \"A-Z\", onDisallowed: drop }"),
                "onDisallowed [drop] must be strip, space or fail");
        assertRefused(replace("{ from: number }", "{ from: number, case: upper, onLoss: fail }"),
                "declares onLoss, but only replace or allowed can change a letter or a digit");
        assertRefused(replace("{ from: number }", "{ from: number, allowed: \"A-Z\", onLoss: warn }"), "onLoss [warn] must be fail");
        assertRefused(
                replace("{ from: taxBase, width: 15, scale: 2, align: right, pad: '0' }",
                        "{ from: taxBase, width: 15, scale: 2, align: right, pad: '0', case: upper }"),
                "normalises its text, but it writes a number");
    }

    /** A statutory text file: a field's own quoting and CTRL+Z after the last record (#7912). */
    @Test
    void aFieldMayQuoteOnItsOwnAndAFileMayEndInAMarker() {
        String yaml = replace("    quoting: all\n", "    quoting: all\n    endOfFile: \"\\x1A\"\n");
        IntentModel model = IntentParser.parse(yaml.replace("{ from: number }", "{ from: number, quote: false }"));

        ExportIntent notes = model.getExports()
                                  .get(2);
        assertEquals("\u001A", notes.getEndOfFile());
        assertEquals(Boolean.FALSE, notes.getRecords()
                                         .get(0)
                                         .getFields()
                                         .get(0)
                                         .getQuote());
    }

    @Test
    void aQuoteOrMarkerThatCannotActIsRefused() {
        assertRefused(replace("{ from: supplier.vatNumber, width: 15 }", "{ from: supplier.vatNumber, width: 15, quote: true }"),
                "declares quote, which only a delimited export has");
        assertRefused(replace("    quoting: all\n", "    quote: ''\n").replace("{ from: number }", "{ from: number, quote: true }"),
                "declares quote: true, but the export's quote is empty");
        assertRefused(replace("    format: xml\n", "    format: xml\n    endOfFile: \"\\x1A\"\n"),
                "declares endOfFile, which only a fixedWidth or delimited file has");
        assertRefused(replace("    quoting: all\n", "    quoting: all\n    endOfFile: ''\n"), "endOfFile must not be empty");
        assertRefused(replace("encoding: windows-1251", "encoding: windows-1251\n    endOfFile: \"中\""),
                "endOfFile cannot be written in windows-1251");
    }

    @Test
    void anExportReadingATranslatedValueMayDeclareTheLanguagesItsFileIsWrittenIn() {
        IntentModel model = IntentParser.parse(multilingual("    ledger: ExportRun\n    fileName: \"VAT-{fromDate}.txt\"",
                "    ledger: ExportRun\n    languages: [bg, en]\n    fileName: \"VAT-{fromDate}-{language}.txt\""));

        assertEquals(java.util.List.of("bg", "en"), model.getExports()
                                                         .get(0)
                                                         .getLanguages());
    }

    @Test
    void anExportLanguageMustBeOneOfTheIntentsOnceAndNotShadowAParameter() {
        String ledger = "    ledger: ExportRun\n    fileName: \"VAT-{fromDate}.txt\"";
        assertRefused(multilingual(ledger, "    ledger: ExportRun\n    languages: [bg, de]\n    fileName: \"VAT-{fromDate}.txt\""),
                "language [de] is not one of the intent's languages [en, bg]");
        assertRefused(multilingual(ledger, "    ledger: ExportRun\n    languages: [bg, bg]\n    fileName: \"VAT-{fromDate}.txt\""),
                "declares language [bg] twice");
        assertRefused(
                multilingual(ledger, "    ledger: ExportRun\n    languages: [bg]\n    fileName: \"VAT-{fromDate}.txt\"").replace(
                        "{ name: supplier }", "{ name: language, field: supplier }"),
                "declares parameter [language], which names the run's language");
    }

    @Test
    void languagesOnAnExportThatReadsNothingTranslatedAreRefused() {
        assertRefused(
                multilingual("    quoting: all\n    ledger: ExportRun", "    quoting: all\n    ledger: ExportRun\n    languages: [bg]"),
                "export [Notes] declares languages:, but nothing it writes is translated");
    }

    @Test
    void theLanguageTokenNeedsDeclaredLanguages() {
        assertRefused(replace("VAT-{fromDate}.txt", "VAT-{language}.txt"), "token {language} is not a declared parameter of the export");
    }

    /**
     * The fixture with a multilingual supplier, in an intent offering English and Bulgarian (#9159).
     */
    private static String multilingual(String target, String replacement) {
        String yaml = replace(target, replacement);
        assertTrue(yaml.contains("  - name: Supplier\n    fields:"), "the fixture must declare the supplier");
        return yaml.replace("name: vat\n", "name: vat\nlanguages: [en, bg]\n")
                   .replace("  - name: Supplier\n    fields:", "  - name: Supplier\n    multilingual: true\n    fields:");
    }

    private static String replace(String target, String replacement) {
        assertTrue(VALID.contains(target), "the fixture must contain [" + target + "]");
        return VALID.replace(target, replacement);
    }

    private static void assertRefused(String yaml, String expected) {
        IntentValidationException refused = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(refused.getMessage()
                          .contains(expected),
                "expected [" + expected + "] in: " + refused.getMessage());
    }
}
