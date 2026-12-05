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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.engine.template.velocity.VelocityGenerationEngine;
import org.graalvm.polyglot.Context;
import org.junit.jupiter.api.Test;

/**
 * An empty report names itself by its translated label, not its technical name (dirigible #8784).
 *
 * <p>
 * The no-rows sentence of a model's report page was handed the report's entity name
 * ({@code SalesByOwner}), in every language. The page now asks for the label the breadcrumb names
 * the report by - its catalog entry, with the menu label as the English fallback. The entity is
 * prepared by the generation's own parameter pass (hence this package), the shipped page templates
 * are rendered and evaluated in a polyglot context, and the name the page hands the sentence is
 * read back - with an apostrophe in the label, which must not end the string.
 */
class ReportPageNameIT {

    private static final String PERSPECTIVE = "/META-INF/dirigible/template-application-ui-harmonia-java/ui/perspective/report/";

    @Test
    void anEmptyReportNamesItselfByItsTranslatedLabel() throws IOException {
        Map<String, Object> velocity = reportParameters();
        for (String page : List.of("table", "chart")) {
            try (Context context = page(render(velocity, page + "-page.js.template"))) {
                assertEquals("sales:sales-model.t.SALES_BY_OWNER_plural|Owner's sales", context.eval("js", "__page.reportLabel()")
                                                                                               .asString(),
                        "the " + page + " page names the report by its catalog label, the menu label in English");
            }
            String view = render(velocity, page + "-view.html.template");
            assertTrue(view.contains("messages.reportNoRows', 'The {{name}} report returned no rows.', { name: reportLabel() })"),
                    "the " + page + " view hands the no-rows sentence the report's label: " + view);
        }
        assertTrue(render(velocity, "chart-view.html.template").contains("class=\"size-full\" :aria-label=\"reportLabel()\""),
                "the chart is named for assistive technology by the report's label");
    }

    /**
     * The printout is headed by the same label, and counts its rows in the user's language, in the
     * right number.
     */
    @Test
    void aPrintedReportIsHeadedByItsTranslatedLabel() throws IOException {
        try (Context context = page(render(reportParameters(), "table-page.js.template"))) {
            context.eval("js", "__page.printReport();");
            String html = context.eval("js", "__printed")
                                 .asString();
            assertTrue(html.contains("<title>sales:sales-model.t.SALES_BY_OWNER_plural|Owner's sales</title>"), html);
            assertTrue(html.contains("<h1>sales:sales-model.t.SALES_BY_OWNER_plural|Owner's sales</h1>"), html);
            // one row, so the singular form: a count picks _one / _other, and English its own fallback (#9150)
            assertTrue(html.contains("<p class=\"meta\">application-core:shell.report.rows|{{count}} row - "), html);
        }
    }

    /** The report entity as the parameter pass leaves it, merged over the generation parameters. */
    private static Map<String, Object> reportParameters() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("name", "SalesByOwner");
        report.put("dataName", "SALES_BY_OWNER");
        report.put("type", "REPORT");
        report.put("layoutType", "REPORT_TABLE");
        report.put("perspectiveName", "Reports");
        report.put("menuLabel", "Owner's sales");
        report.put("properties", List.of(property("Owner", "VARCHAR", true), property("Total", "DECIMAL", false)));
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("entities", List.of(report));
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("projectName", "sales");
        parameters.put("genFolderName", "sales");
        parameters.put("tprefix", "sales-model");
        ModelParameterProcessor.process(model, parameters);
        Map<String, Object> velocity = new HashMap<>(parameters);
        velocity.putAll(report);
        return velocity;
    }

    private static Map<String, Object> property(String name, String dataType, boolean primaryKey) {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("name", name);
        property.put("dataName", name.toUpperCase());
        property.put("dataType", dataType);
        property.put("dataPrimaryKey", primaryKey);
        return property;
    }

    private static String render(Map<String, Object> velocity, String template) throws IOException {
        String path = PERSPECTIVE + template;
        try (InputStream in = ReportPageNameIT.class.getResourceAsStream(path)) {
            assertNotNull(in, "template resource not found on classpath: " + path);
            return new String(new VelocityGenerationEngine().generate(velocity, path, in.readAllBytes()), StandardCharsets.UTF_8);
        }
    }

    /**
     * The page's component, built by its Alpine factory, with a T() that answers key|fallback, an
     * export answering one row and a print window that keeps what is written to it.
     */
    private static Context page(String rendered) {
        Context context = Context.newBuilder("js")
                                 .allowAllAccess(true)
                                 // See ReportPageColumnLiteralsIT: the interpreter-only notice corrupts the forked JVM's channel.
                                 .option("engine.WarnInterpreterOnly", "false")
                                 .build();
        context.eval("js", """
                var __init;
                var __page;
                var document = { addEventListener: function (type, fn) { if (type === 'alpine:init') __init = fn; } };
                var Alpine = { data: function (name, factory) { __page = factory(); } };
                var basePage = function () { return {}; };
                var T = function (key, fallback) { return key + '|' + fallback; };
                var __printed;
                var window = { open: function () { return {
                  document: { write: function (html) { __printed = html; }, close: function () {} },
                  focus: function () {}, print: function () {}
                }; } };
                var App = { services: { api: { post: function () { return Promise.resolve([{ Owner: 'Ann', Total: 3 }]); } } } };
                var HarmoniaFormat = { value: function () { return '28.11.2026'; }, number: function (v) { return String(v); } };
                window.HarmoniaFormat = HarmoniaFormat;
                """);
        context.eval("js", rendered);
        context.eval("js", "__init();");
        return context;
    }
}
