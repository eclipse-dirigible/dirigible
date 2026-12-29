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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.eclipse.dirigible.components.engine.template.velocity.VelocityGenerationEngine;
import org.graalvm.polyglot.Context;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * An entity label with a quote in it no longer breaks the generated page (#10007).
 *
 * <p>
 * The Harmonia templates named an entity by {@code '${entityLabel}'}: the label as authored, inside
 * a single-quoted JavaScript string - in a page script, or in a bound attribute of the page's
 * markup. {@code Currency's code} ended the string at its apostrophe, and the script did not parse;
 * a double quote ended the attribute. The label is now written as {@code ${entityLabelJs}}, and the
 * repository names the entity by {@code ${entityLabelJavaLiteral}}. Every template that names the
 * entity is rendered here with an awkward label, and each call naming it is evaluated: it parses,
 * inside its attribute where it has one, and answers the label as written when the catalog has no
 * translation.
 */
class EntityLabelLiteralsIT {

    /** An apostrophe, double quotes, a comma and an ampersand: every character that ended something. */
    private static final String LABEL = "Currency's \"main\" code, A&B";

    /** The plural, as awkward: the entity's menu label. */
    private static final String PLURAL = "Currencies' \"main\" codes, A&B";

    private static final String DATA_NAME = "CUR_CURRENCY";

    /** The calls that name the entity by its catalog label, the label as their English fallback. */
    private static final Map<String, String> CALLS =
            Map.of("T('cur:cur-model.t." + DATA_NAME + "', ", LABEL, "T('cur:cur-model.t." + DATA_NAME + "_plural', ", PLURAL);

    private static final String UI_TEMPLATES = "classpath*:META-INF/dirigible/template-application-ui-harmonia-java/ui/**/*.template";

    /**
     * An authored label written raw - {@code ${entityLabel}}, {@code ${entity.menuLabel}},
     * {@code $!menuLabel} anywhere, and a document's, a register's, a panel's or a scoped calendar's
     * label in a JavaScript string ({@code '${register.label}'}) - in a template.
     */
    private static final Pattern RAW_LABEL = Pattern.compile("\\$!?\\{?(?:\\w+\\.)?(?:entityLabel|menuLabel)(?![\\w])\\}?"
            + "|'\\$!?\\{(?:documentLabel|documentItemsLabel|(?:register|column|col|child|scopedCalendar)\\.label)\\}'");

    @Test
    void everyPageNamingTheEntityParsesAndShowsItsLabelAsWritten() throws IOException {
        Map<String, Object> velocity = parameters();
        List<String> checked = new ArrayList<>();
        try (Context context = context()) {
            for (Resource template : templates()) {
                String source = read(template);
                if (!source.contains("${entityLabelJs}") && !source.contains("${menuLabelJs}")) {
                    continue;
                }
                String path = template.getFilename();
                String rendered =
                        new String(new VelocityGenerationEngine().generate(velocity, path, source.getBytes(StandardCharsets.UTF_8)),
                                StandardCharsets.UTF_8);
                boolean markup = path.endsWith(".html.template");
                int found = 0;
                for (Map.Entry<String, String> expected : CALLS.entrySet()) {
                    String prefix = expected.getKey();
                    for (int at = rendered.indexOf(prefix); at >= 0; at = rendered.indexOf(prefix, at + 1)) {
                        String call = markup ? callInAttribute(rendered, at, path) : call(rendered, at, rendered.length(), path);
                        assertEquals(expected.getValue(), context.eval("js", call)
                                                                 .asString(),
                                path + ": the label is shown as written - " + call);
                        found++;
                    }
                }
                // a label handed on as a value ({ label: '...' }) is a literal of its own
                for (String expected : List.of(LABEL, PLURAL)) {
                    String literal = "'" + JsLiterals.attributeSafe(expected) + "'";
                    for (int at = rendered.indexOf(literal); at >= 0; at = rendered.indexOf(literal, at + 1)) {
                        assertEquals(expected, context.eval("js", literal)
                                                      .asString(),
                                path + ": the label is written as " + literal);
                        found++;
                    }
                }
                assertTrue(found > 0, path + " names the entity by its label but renders it nowhere");
                checked.add(path);
            }
        }
        assertTrue(checked.size() >= 10, "the templates naming the entity: " + checked);
    }

    /**
     * The shell's breadcrumb labels ({@code window.__harmoniaNav}) are a double-quoted JavaScript
     * string in a script element: the plural reads back as written there too.
     */
    @Test
    void theShellNamesTheEntityAsWritten() throws IOException {
        Map<String, Object> velocity = parameters();
        Map<String, Object> entity = new HashMap<>(velocity);
        velocity.put("models", List.of(entity));
        String path = "/META-INF/dirigible/template-application-ui-harmonia-java/ui/shell/index.html.template";
        String rendered;
        try (InputStream in = EntityLabelLiteralsIT.class.getResourceAsStream(path)) {
            assertTrue(in != null, "the shell template is not on the classpath");
            rendered = new String(new VelocityGenerationEngine().generate(velocity, path, in.readAllBytes()), StandardCharsets.UTF_8);
        }
        int start = rendered.indexOf("window.__harmoniaNav = {");
        assertTrue(start >= 0, "the shell names its entities in window.__harmoniaNav");
        String nav = rendered.substring(start, rendered.indexOf("};", start) + 2);
        try (Context context = context()) {
            context.eval("js", "var window = {};");
            context.eval("js", nav);
            assertEquals(PLURAL, context.eval("js", "window.__harmoniaNav.Currency")
                                        .asString(),
                    nav);
        }
    }

    /** No template writes the label raw any more, so a new one cannot bring the defect back. */
    @Test
    void noTemplateWritesTheEntityLabelRaw() throws IOException {
        List<String> raw = new ArrayList<>();
        List<Resource> templates = new ArrayList<>(templates());
        templates.addAll(List.of(new PathMatchingResourcePatternResolver().getResources(
                "classpath*:META-INF/dirigible/template-application-dao-java/**/*.template")));
        for (Resource template : templates) {
            String source = read(template);
            var matcher = RAW_LABEL.matcher(source);
            while (matcher.find()) {
                raw.add(template.getFilename() + ": " + matcher.group());
            }
        }
        assertFalse(templates.isEmpty(), "no template found on the classpath");
        assertTrue(raw.isEmpty(),
                "a label written raw - use its *Js variant (${entityLabelJs}, ${register.labelJs}, ...) or ${entityLabelJavaLiteral}: "
                        + raw);
    }

    /**
     * The entity as the generation's parameter pass leaves it, merged over the generation parameters.
     */
    private static Map<String, Object> parameters() {
        Map<String, Object> id = new LinkedHashMap<>();
        id.put("name", "Id");
        id.put("dataName", "CURRENCY_ID");
        id.put("dataType", "INTEGER");
        id.put("dataPrimaryKey", true);
        Map<String, Object> entity = new LinkedHashMap<>();
        entity.put("name", "Currency");
        entity.put("dataName", DATA_NAME);
        entity.put("type", "PRIMARY");
        entity.put("layoutType", "MANAGE");
        entity.put("perspectiveName", "Settings");
        entity.put("entityLabel", LABEL);
        entity.put("menuLabel", PLURAL);
        entity.put("properties", List.of(id));
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("entities", List.of(entity));
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("projectName", "cur");
        parameters.put("genFolderName", "cur");
        parameters.put("tprefix", "cur-model");
        ModelParameterProcessor.process(model, parameters);
        Map<String, Object> velocity = new HashMap<>(parameters);
        velocity.putAll(entity);
        return velocity;
    }

    /**
     * The call at {@code at}, read inside the double-quoted attribute it sits in: a quote the label let
     * through ends the attribute before the call does.
     */
    private static String callInAttribute(String rendered, int at, String path) {
        int open = rendered.lastIndexOf("=\"", at);
        int close = rendered.indexOf('"', at);
        assertTrue(open >= 0 && close > at, path + ": the call is not inside an attribute");
        return call(rendered, at, close, path);
    }

    /**
     * The call at {@code at}, to its matching parenthesis before {@code end}, read outside literals.
     */
    private static String call(String text, int at, int end, String path) {
        int depth = 0;
        char quote = 0;
        for (int index = at; index < end; index++) {
            char character = text.charAt(index);
            if (quote != 0) {
                if (character == '\\') {
                    index++;
                } else if (character == quote) {
                    quote = 0;
                }
            } else if (character == '\'' || character == '"') {
                quote = character;
            } else if (character == '(') {
                depth++;
            } else if (character == ')' && --depth == 0) {
                return text.substring(at, index + 1);
            }
        }
        throw new AssertionError(path + ": the call naming the entity is cut short - the label ended its literal: "
                + text.substring(at, Math.min(end, at + 160)));
    }

    /** A context whose T() answers the English fallback, as it does for a key the catalog lacks. */
    private static Context context() {
        Context context = Context.newBuilder("js")
                                 // See ReportPageColumnLiteralsIT: the interpreter-only notice corrupts the forked JVM's channel.
                                 .option("engine.WarnInterpreterOnly", "false")
                                 .build();
        context.eval("js", "var T = function (key, fallback) { return fallback; };");
        return context;
    }

    private static List<Resource> templates() throws IOException {
        return List.of(new PathMatchingResourcePatternResolver().getResources(UI_TEMPLATES));
    }

    private static String read(Resource resource) throws IOException {
        try (InputStream in = resource.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
