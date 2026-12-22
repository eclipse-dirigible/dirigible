/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * Accessibility rules of the Harmonia templates that the axe-core scan of a generated application
 * ({@code AccessibilityHarmoniaIT}) cannot reach, because no intent application renders the markup
 * - the perspective list view exists only for hand-authored models (#7645).
 *
 * <p>
 * One layout rule of the table markup besides: a table body ends with a row that is in the page, so
 * Harmonia can drop the last row's line under the table's frame.
 */
class HarmoniaAccessibilityMarkupIT {

    private static final List<String> TEMPLATE_PATTERNS =
            List.of("classpath*:META-INF/dirigible/template-application-ui-harmonia-java/**/*.template",
                    "classpath*:META-INF/dirigible/template-form-builder-harmonia/**/*.template",
                    "classpath*:META-INF/dirigible/template-html/**/*.template");

    /** The opening tag of a table header cell. */
    private static final Pattern TABLE_HEAD = Pattern.compile("<th\\b[^>]*>");

    /**
     * The opening tag of an element that sorts a column on click, or that is a header cell's button.
     */
    private static final Pattern SORT_CONTROL =
            Pattern.compile("<[a-z]+\\b[^>]*(?:@click=\"cycleSort\\(|\\bx-h-table-head-button\\b)[^>]*>");

    /** The opening tag of a header cell's button. */
    private static final Pattern HEAD_BUTTON = Pattern.compile("<button\\b[^>]*\\bx-h-table-head-button\\b[^>]*>");

    /** The opening tag of a Harmonia header cell. */
    private static final Pattern HARMONIA_TABLE_HEAD = Pattern.compile("<th\\b[^>]*\\bx-h-table-head\\b[^>]*>");

    /** An HTML comment. */
    private static final Pattern HTML_COMMENT = Pattern.compile("<!--.*?-->", Pattern.DOTALL);

    /** A line that holds only a Velocity comment or directive, which renders no markup of its own. */
    private static final Pattern VELOCITY_LINE = Pattern.compile("(?m)^[ \\t]*#.*$");

    /** A Harmonia table body with its content. */
    private static final Pattern TABLE_BODY = Pattern.compile("<tbody\\b[^>]*\\bx-h-table-body\\b[^>]*>(.*?)</tbody>", Pattern.DOTALL);

    /** The opening tag of a table row. */
    private static final Pattern TABLE_ROW = Pattern.compile("<tr\\b[^>]*>");

    /** An {@code x-show} attribute. */
    private static final Pattern X_SHOW = Pattern.compile("(?<![\\w:.-])x-show=");

    @Test
    void aSortableHeaderSortsThroughAButton() throws IOException {
        List<String> problems = scan(TABLE_HEAD, tag -> tag.contains("@click"));
        assertTrue(problems.isEmpty(), "a header cell that sorts on click is neither focusable nor operable from the keyboard - "
                + "put an x-h-table-head-button inside it and bind :aria-sort on the cell:\n" + String.join("\n", problems));
    }

    /**
     * Harmonia throws for an {@code x-h-table-head-button} that is not a {@code <button>}, which stops
     * Alpine's walk and leaves the rest of the page unbound - a list whose header sorts some other way
     * also misses the header's hover, focus and full-cell click area.
     */
    @Test
    void aSortableHeaderSortsThroughTheHeadButton() throws IOException {
        List<String> problems = scan(SORT_CONTROL, tag -> !tag.contains("x-h-table-head-button") || !tag.startsWith("<button"));
        assertTrue(problems.isEmpty(),
                "a column sorts through an x-h-table-head-button, which must be a <button>:\n" + String.join("\n", problems));
    }

    /**
     * Harmonia throws for an {@code x-h-table-head-button} that is not a direct child of an
     * {@code x-h-table-head}, which leaves the whole list page unbound; no other test renders a sort
     * header.
     */
    @Test
    void theHeadButtonIsTheHeaderCellsDirectChild() throws IOException {
        List<String> problems = new ArrayList<>();
        int buttons = 0;
        for (Template template : templates()) {
            String markup = VELOCITY_LINE.matcher(HTML_COMMENT.matcher(template.content())
                                                              .replaceAll(""))
                                         .replaceAll("");
            Matcher button = HEAD_BUTTON.matcher(markup);
            while (button.find()) {
                buttons++;
                String before = markup.substring(0, button.start())
                                      .stripTrailing();
                String previousTag = before.substring(Math.max(0, before.lastIndexOf('<')));
                if (!HARMONIA_TABLE_HEAD.matcher(previousTag)
                                        .matches()) {
                    problems.add(template.name() + ": " + button.group());
                }
            }
        }
        assertTrue(buttons > 0, "no template carries an x-h-table-head-button - has the sort header moved?");
        assertTrue(problems.isEmpty(),
                "an x-h-table-head-button must be the direct child of its x-h-table-head:\n" + String.join("\n", problems));
    }

    /**
     * Harmonia drops the last row's line through {@code tr:last-of-type}, which a row hidden with
     * {@code x-show} still matches: the last visible row then keeps its line, and under a framed table
     * ({@code data-border="true"}) that line doubles the frame. An empty-state row is rendered with
     * {@code x-if}, so it is in the page only while it is shown.
     */
    @Test
    void aTableBodyEndsWithARowThatIsThere() throws IOException {
        List<String> problems = new ArrayList<>();
        int bodies = 0;
        for (Template template : templates()) {
            String markup = VELOCITY_LINE.matcher(HTML_COMMENT.matcher(template.content())
                                                              .replaceAll(""))
                                         .replaceAll("");
            Matcher body = TABLE_BODY.matcher(markup);
            while (body.find()) {
                bodies++;
                Matcher row = TABLE_ROW.matcher(body.group(1));
                String lastRow = null;
                while (row.find()) {
                    lastRow = row.group();
                }
                if (lastRow != null && X_SHOW.matcher(lastRow)
                                             .find()) {
                    problems.add(template.name() + ": " + lastRow);
                }
            }
        }
        assertTrue(bodies > 0, "no template carries an x-h-table-body - has the table markup moved?");
        assertTrue(problems.isEmpty(),
                "a table body ends with a row hidden with x-show, so Harmonia drops the line of that hidden row and the last visible"
                        + " row's line doubles the table's frame - render the row with <template x-if>:\n" + String.join("\n", problems));
    }

    private static List<String> scan(Pattern tags, Predicate<String> isProblem) throws IOException {
        List<String> problems = new ArrayList<>();
        for (Template template : templates()) {
            Matcher tag = tags.matcher(template.content());
            while (tag.find()) {
                if (isProblem.test(tag.group())) {
                    problems.add(template.name() + ": " + tag.group());
                }
            }
        }
        return problems;
    }

    private static List<Template> templates() throws IOException {
        List<Template> templates = new ArrayList<>();
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        for (String pattern : TEMPLATE_PATTERNS) {
            for (Resource template : resolver.getResources(pattern)) {
                templates.add(new Template(template.getFilename(), template.getContentAsString(StandardCharsets.UTF_8)));
            }
        }
        assertTrue(templates.size() > 20, "only " + templates.size() + " Harmonia templates found on the classpath");
        return templates;
    }

    /** A template's file name and content. */
    private record Template(String name, String content) {
    }
}
