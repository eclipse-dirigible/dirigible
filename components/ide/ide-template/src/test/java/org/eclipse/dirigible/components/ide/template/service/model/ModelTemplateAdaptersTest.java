/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.template.service.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * The outputs a regeneration removes because the template no longer writes them there (#7889).
 */
class ModelTemplateAdaptersTest {

    private static final String REPORT_FILE_TEMPLATE = "template-application-ui-harmonia-java/template/template-report-file.js";

    @Test
    void aReportsCasePreservedPageFolderIsRetired() {
        Map<String, Object> parameters =
                Map.of("genFolderName", "OverdueInvoices", "javaGenFolderName", "overdueinvoices", "name", "OverdueInvoices");
        assertEquals(List.of("OverdueInvoices/reports/OverdueInvoices"),
                ModelTemplateAdapters.retiredOutputs(REPORT_FILE_TEMPLATE, parameters));
    }

    @Test
    void aReportWhoseFolderNeedsNoSanitizingRetiresNothing() {
        Map<String, Object> parameters = Map.of("genFolderName", "revenue", "javaGenFolderName", "revenue", "name", "Revenue");
        assertTrue(ModelTemplateAdapters.retiredOutputs(REPORT_FILE_TEMPLATE, parameters)
                                        .isEmpty());
    }

    @Test
    void anotherTemplateRetiresNothing() {
        Map<String, Object> parameters = Map.of("genFolderName", "Sales", "javaGenFolderName", "sales", "name", "Sales");
        assertTrue(ModelTemplateAdapters.retiredOutputs("template-application-ui-harmonia-java/template/template.js", parameters)
                                        .isEmpty());
    }

    /**
     * A relative moment as a DATE parameter's initial (#8506) is handed to the repository template for
     * per-request resolution, in its canonical spelling; a fixed date, a bare CURRENT_DATE (its own
     * template branch), a non-date parameter and a malformed moment are not.
     */
    @Test
    void aRelativeMomentInitialIsResolvedByTheRepository() {
        assertEquals("CURRENT_DATE-P30D", ModelTemplateAdapters.reportMoment("DATE", "CURRENT_DATE-P30D"));
        assertEquals("START_OF_MONTH+P1M-P1D", ModelTemplateAdapters.reportMoment("DATE", "start_of_month + P1M - P1D"));
        assertEquals("START_OF_YEAR", ModelTemplateAdapters.reportMoment("DATE", "START_OF_YEAR"));
        assertEquals("START_OF_QUARTER-P1M2W", ModelTemplateAdapters.reportMoment("DATE", "START_OF_QUARTER-P1M2W"));
        assertNull(ModelTemplateAdapters.reportMoment("DATE", "CURRENT_DATE"));
        assertNull(ModelTemplateAdapters.reportMoment("DATE", "2026-01-01"));
        assertNull(ModelTemplateAdapters.reportMoment("INTEGER", "START_OF_YEAR"));
        assertNull(ModelTemplateAdapters.reportMoment("DATE", "CURRENT_DATE-PT1H"));
        assertNull(ModelTemplateAdapters.reportMoment("DATE", "START_OF_WEEK"));
        assertNull(ModelTemplateAdapters.reportMoment("DATE", "CURRENT_DATE-P"));
    }

    /**
     * A report's period (#8506) reaches the report page as a JS literal - only while both of its
     * parameters are still declared (the report editor may have dropped one).
     */
    @Test
    void aPeriodReachesTheReportPageWhileItsParametersStand() {
        String report = """
                { "name": "Sales", "query": "SELECT 1", "columns": [],
                  "parameters": [ { "name": "fromDate", "type": "DATE", "initial": "CURRENT_DATE-P29D" },
                                  { "name": "toDate", "type": "DATE", "initial": "CURRENT_DATE" } ],
                  "period": { "from": "fromDate", "to": "toDate", "default": "last30Days",
                              "presets": [ { "name": "last30Days", "from": "CURRENT_DATE-P29D", "to": "CURRENT_DATE" } ] } }
                """;
        Map<String, Object> model = ModelTemplateAdapters.prepare(REPORT_FILE_TEMPLATE, "report", report, new java.util.HashMap<>())
                                                         .model();
        String period = String.valueOf(model.get("periodJs"));
        assertTrue(period.contains("last30Days") && period.contains("CURRENT_DATE-P29D") && period.contains("fromDate"), period);
        assertEquals(Boolean.TRUE, model.get("hasMomentParameters"));

        Map<String, Object> orphaned = ModelTemplateAdapters.prepare(REPORT_FILE_TEMPLATE, "report",
                report.replace("\"toDate\", \"type\"", "\"until\", \"type\""), new java.util.HashMap<>())
                                                            .model();
        assertNull(orphaned.get("periodJs"));
    }

    /**
     * A report column reaches the page with its catalog id and its caption as JS literals (#8671): an
     * authored caption is escaped, and a column from before the translation ids falls back to its alias
     * for both.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aColumnReachesTheReportPageWithItsCaption() {
        String report = """
                { "name": "Assets", "query": "SELECT 1", "parameters": [],
                  "columns": [ { "alias": "Sum Residual", "type": "DECIMAL", "tId": "SumResidual", "label": "Owner's amount" },
                               { "alias": "Count", "type": "INTEGER" } ] }
                """;
        Map<String, Object> model = ModelTemplateAdapters.prepare(REPORT_FILE_TEMPLATE, "report", report, new java.util.HashMap<>())
                                                         .model();
        List<Map<String, Object>> columns = (List<Map<String, Object>>) model.get("columns");
        assertEquals("SumResidual", columns.get(0)
                                           .get("tIdJs"));
        assertEquals("Owner\\'s amount", columns.get(0)
                                                .get("labelJs"));
        assertEquals("Count", columns.get(1)
                                     .get("tIdJs"));
        assertEquals("Count", columns.get(1)
                                     .get("labelJs"));
    }

    /**
     * A tool over a report (#9351) reaches the controller with its Java names and the report's read
     * roles, and every column with the name and the type it has in the typed row a tool answers: an
     * alias becomes a Java identifier, told apart from the ones before it, and a value is a whole
     * number, a number, a truth value or text.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aReportToolReachesTheControllerWithATypedRow() {
        String report = """
                { "name": "Assets", "query": "SELECT 1", "parameters": [ { "name": "fromDate", "type": "DATE" } ],
                  "security": { "generateDefaultRoles": "true", "roleRead": "shop.Report.AssetsReadOnly,Owner" },
                  "tools": [ { "name": "assets_by_owner", "description": "The assets of each owner." } ],
                  "columns": [ { "alias": "Owner Name", "type": "VARCHAR" }, { "alias": "Count", "type": "INTEGER" },
                               { "alias": "Sum Residual", "type": "DECIMAL", "label": "Residual \\"value\\"" },
                               { "alias": "Owner-Name", "type": "VARCHAR" }, { "alias": "class", "type": "BOOLEAN" },
                               { "alias": "2024", "type": "DATE" } ] }
                """;
        Map<String, Object> model = ModelTemplateAdapters.prepare(REPORT_FILE_TEMPLATE, "report", report, new java.util.HashMap<>())
                                                         .model();

        Map<String, Object> tool = ((List<Map<String, Object>>) model.get("tools")).get(0);
        assertEquals("AssetsByOwner", tool.get("javaName"));
        assertEquals("The assets of each owner.", tool.get("descriptionJava"));
        assertEquals("\"shop.Report.AssetsReadOnly\", \"Owner\"", tool.get("rolesJava"));
        List<Map<String, Object>> columns = (List<Map<String, Object>>) model.get("columns");
        assertEquals(List.of("OwnerName", "Count", "SumResidual", "OwnerName2", "classValue", "Column2024"), columns.stream()
                                                                                                                    .map(column -> column.get(
                                                                                                                            "toolProperty"))
                                                                                                                    .toList());
        assertEquals(List.of("String", "Long", "java.math.BigDecimal", "String", "Boolean", "String"), columns.stream()
                                                                                                              .map(column -> column.get(
                                                                                                                      "toolJavaClass"))
                                                                                                              .toList());
        assertEquals("Residual \\\"value\\\"", columns.get(2)
                                                      .get("labelJava"));
    }

    /**
     * A report offered as no tool (#9351) is prepared as before: nothing of a tool reaches its columns.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aReportWithoutToolsCarriesNothingOfATool() {
        String report = """
                { "name": "Assets", "query": "SELECT 1", "parameters": [], "columns": [ { "alias": "Count", "type": "INTEGER" } ] }
                """;
        Map<String, Object> model = ModelTemplateAdapters.prepare(REPORT_FILE_TEMPLATE, "report", report, new java.util.HashMap<>())
                                                         .model();

        assertFalse(((List<Map<String, Object>>) model.get("columns")).get(0)
                                                                      .containsKey("toolProperty"));
    }

    /**
     * Every authored value of a report column's page entry reaches it as a JS literal (#8748): an
     * apostrophe or a backslash in an alias, aggregate, alignment or pattern - or in a drill link's
     * alias - no longer ends the single-quoted string.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aColumnReachesTheReportPageWithItsAliasAggregateAndPatternEscaped() {
        String report = """
                { "name": "Assets", "query": "SELECT 1", "parameters": [],
                  "columns": [ { "alias": "Owner's \\\\ amount", "type": "DECIMAL", "aggregate": "SU'M", "pattern": "#'##0.00",
                                 "align": "ri'ght" },
                               { "alias": "Count", "type": "INTEGER", "aggregate": "NONE" } ],
                  "drill": { "app": "assets", "route": "/Asset",
                             "columns": [ { "alias": "Owner's \\\\ amount", "property": "Owner", "by": "id" } ] } }
                """;
        Map<String, Object> model = ModelTemplateAdapters.prepare(REPORT_FILE_TEMPLATE, "report", report, new java.util.HashMap<>())
                                                         .model();
        List<Map<String, Object>> columns = (List<Map<String, Object>>) model.get("columns");
        assertEquals("Owner\\'s \\\\ amount", columns.get(0)
                                                     .get("aliasJs"));
        assertEquals("SU\\'M", columns.get(0)
                                      .get("aggregateJs"));
        assertEquals("#\\'##0.00", columns.get(0)
                                          .get("patternJs"));
        assertEquals("ri\\'ght", columns.get(0)
                                        .get("alignJs"));
        assertEquals("Count", columns.get(1)
                                     .get("aliasJs"));
        assertEquals("right", columns.get(1)
                                     .get("alignJs"));
        assertNull(columns.get(1)
                          .get("patternJs"),
                "a column without a pattern carries none");
        Map<String, Object> drill = (Map<String, Object>) model.get("drill");
        assertEquals("Owner\\'s \\\\ amount", ((List<Map<String, Object>>) drill.get("columns")).get(0)
                                                                                                .get("aliasJs"));
    }

    /**
     * #9542: the generated report repository names a refused value's column and parameter by the label
     * the page shows, under the report's catalog.
     */
    @Test
    void aReportsColumnsAndParametersCarryTheLabelsARefusalNamesThemBy() {
        String report = """
                { "name": "Sales", "query": "SELECT 1",
                  "columns": [ { "alias": "Total Qty", "type": "INTEGER", "label": "Quantity" },
                               { "alias": "Amount", "type": "DECIMAL" } ],
                  "parameters": [ { "name": "fromId", "type": "BIGINT" },
                                  { "name": "toDate", "type": "DATE", "tId": "periodEnd", "label": "Until" } ] }
                """;
        Map<String, Object> parameters = new java.util.HashMap<>();
        parameters.put("projectName", "shop");
        parameters.put("filePath", "Sales.report");
        Map<String, Object> model = ModelTemplateAdapters.prepare(REPORT_FILE_TEMPLATE, "report", report, parameters)
                                                         .model();

        assertEquals("shop:Sales-report", model.get("catalogJava"));
        List<?> columns = (List<?>) model.get("columns");
        Map<?, ?> quantity = (Map<?, ?>) columns.get(0);
        assertEquals("Quantity", quantity.get("labelJava"));
        assertEquals("TotalQty", quantity.get("tIdJava"));
        assertEquals(Boolean.TRUE, quantity.get("whole"));
        assertEquals(Boolean.FALSE, ((Map<?, ?>) columns.get(1)).get("whole"));
        Map<?, ?> fromId = (Map<?, ?>) ((List<?>) model.get("parameters")).get(0);
        assertEquals("From Id", fromId.get("labelJava"));
        assertEquals("paramFromId", fromId.get("tIdJava"), "keyed as the page and the catalog key it (#9617)");
        Map<?, ?> authored = (Map<?, ?>) ((List<?>) model.get("parameters")).get(1);
        assertEquals("Until", authored.get("labelJava"));
        assertEquals("periodEnd", authored.get("tIdJava"), "an authored id is kept");
        assertEquals(Boolean.TRUE, fromId.get("whole"));
    }

    @Test
    void aTemplateIsPreparedAsItsDescriptorNamesWhateverItsId() {
        Map<String, Object> model = ModelTemplateAdapters.prepare("probe/tpl/template.js", "entity", """
                {"model": {"entities": [{"name": "Book", "dataName": "BOOK", "properties": []}]}}""",
                new java.util.HashMap<>(Map.of("projectName", "probe", "filePath", "probe.model", "genFolderName", "probe")))
                                                         .model();

        assertEquals("Book", ModelValues.asMaps(model.get("entities"))
                                        .get(0)
                                        .get("name"));
    }

    @Test
    void aTemplateNamingNoKnownPreparationIsRefusedWithTheKnownOnes() {
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
                () -> ModelTemplateAdapters.prepare("probe/tpl/template.js", null, "{}", new java.util.HashMap<>()));
        IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
                () -> ModelTemplateAdapters.prepare("probe/tpl/template.js", "entities", "{}", new java.util.HashMap<>()));

        String known = "[application, entity, entity-java, form, glue, mapping, mapping-source, report]";
        assertTrue(missing.getMessage()
                          .contains("probe/tpl/template.js")
                && missing.getMessage()
                          .contains("has no \"model\"")
                && missing.getMessage()
                          .contains(known),
                missing.getMessage());
        assertTrue(unknown.getMessage()
                          .contains("[entities]")
                && unknown.getMessage()
                          .contains(known),
                unknown.getMessage());
    }
}
