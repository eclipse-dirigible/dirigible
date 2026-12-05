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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * No English literal reaches the screen or a screen reader from the generated pages (dirigible
 * #8778).
 *
 * <p>
 * A generated application shown in Bulgarian used to read out "Close", "Choose date" and "Row
 * actions": the names of its icon buttons were static {@code aria-label} / {@code title}
 * attributes, written straight into the Harmonia templates, so they never went through {@code T()}.
 * This reads every template of {@code template-application-ui-harmonia-java} and fails on a static
 * {@code aria-label}, {@code title} or {@code placeholder} that starts with a capital letter, and
 * on visible text written between two tags - each must be bound
 * ({@code :aria-label="T('<key>', 'English')"}, {@code x-text="T(...)"}).
 *
 * <p>
 * The shells a generated application runs in carry the same words, so their pages are read too
 * (#8941, #8942): the shared views of {@code application-core}, and the index and views of the
 * Harmonia platform shells, of Home (#9153) and of the tenant picker (#9154). A page's own
 * {@code <title>} is exempt there: {@code branding.js} replaces it with the brand name
 * ({@code data-brand-title}), and a page opened in a dialog's frame is named by its host's
 * {@code <iframe title>}, which is bound.
 */
class HarmoniaTemplateLiteralsIT {

    private static final String TEMPLATES = "classpath*:META-INF/dirigible/template-application-ui-harmonia-java/**/*.template";

    /**
     * The shells' pages: the shared views, every Harmonia platform shell, Home and the tenant picker.
     */
    private static final List<String> SHELL_PAGES = List.of("classpath*:META-INF/dirigible/application-core/shell/views/*.html",
            "classpath*:META-INF/dirigible/application/**/*.html", "classpath*:META-INF/dirigible/admin/**/*.html",
            "classpath*:META-INF/dirigible/partner/**/*.html", "classpath*:META-INF/dirigible/personal/**/*.html",
            "classpath*:META-INF/dirigible/builder/**/*.html", "classpath*:META-INF/dirigible/database/**/*.html",
            "classpath*:META-INF/dirigible/monitoring/**/*.html", "classpath*:META-INF/dirigible/home/**/*.html",
            "classpath*:static/tenant-selection.html");

    /** A static attribute a screen reader speaks or a tooltip shows; a bound one is preceded by ':'. */
    static final Pattern STATIC_ATTRIBUTE = Pattern.compile("(?<![:\\w.-])(aria-label|title|placeholder)=\"([A-Z][^\"]*)\"");

    /** English words written between two tags of a page. */
    static final Pattern VISIBLE_TEXT = Pattern.compile(">\\s*([A-Z][A-Za-z]*(?:[ ',.:!?-]+[A-Za-z]+)*[.!?]?)\\s*</");

    /** A page's own title element, which no one reads in a shell (see the class comment). */
    private static final Pattern PAGE_TITLE = Pattern.compile("<title>[^<]*</title>");

    @Test
    void noTemplateCarriesAnUntranslatedLiteral() {
        List<String> problems = new ArrayList<>();
        List<Resource> templates = resources(TEMPLATES);
        assertFalse(templates.isEmpty(), "no Harmonia template found on the classpath: " + TEMPLATES);
        for (Resource template : templates) {
            String path = template.getFilename();
            String content = read(template);
            collect(problems, path, content, STATIC_ATTRIBUTE, 2);
            if (path != null && path.endsWith(".html.template")) {
                collect(problems, path, content, VISIBLE_TEXT, 1);
            }
        }
        if (!problems.isEmpty()) {
            fail(problems.size() + " untranslated literal(s) - bind them through T():\n  " + String.join("\n  ", problems));
        }
    }

    @Test
    void noShellPageCarriesAnUntranslatedLiteral() {
        List<String> problems = new ArrayList<>();
        for (String location : SHELL_PAGES) {
            List<Resource> pages = resources(location);
            assertFalse(pages.isEmpty(), "no shell page found on the classpath: " + location);
            for (Resource page : pages) {
                String path = shellPath(page);
                // a title sits on one line, so dropping it keeps the line numbers
                String content = PAGE_TITLE.matcher(read(page))
                                           .replaceAll("");
                collect(problems, path, content, STATIC_ATTRIBUTE, 2);
                collect(problems, path, content, VISIBLE_TEXT, 1);
            }
        }
        if (!problems.isEmpty()) {
            fail(problems.size() + " untranslated literal(s) in the shells - bind them through T():\n  " + String.join("\n  ", problems));
        }
    }

    /** The guard is only worth its name if it catches the shapes it was written against. */
    @Test
    void aReintroducedLiteralIsCaught() {
        List<String> problems = new ArrayList<>();
        collect(problems, "sample", """
                <button x-h-date-picker-trigger aria-label="Choose date"></button>
                <iframe title="Report preview"></iframe>
                <button type="button">Cancel</button>
                <button :aria-label="T('app:defaults.close', 'Close')"></button>
                <span x-text="T('app:defaults.new', 'New')"></span>
                <input x-h-select-input placeholder="Language" />
                """, STATIC_ATTRIBUTE, 2);
        collect(problems, "sample", "<button type=\"button\">Cancel</button>\n<span x-text=\"T('k', 'Fine')\"></span>", VISIBLE_TEXT, 1);
        assertEquals(List.of("sample:1 Choose date", "sample:2 Report preview", "sample:6 Language", "sample:1 Cancel"), problems);
    }

    private static void collect(List<String> problems, String path, String content, Pattern pattern, int group) {
        Matcher matcher = pattern.matcher(content);
        while (matcher.find()) {
            int line = 1;
            for (int index = 0; index < matcher.start(); index++) {
                if (content.charAt(index) == '\n') {
                    line++;
                }
            }
            problems.add(path + ":" + line + " " + matcher.group(group));
        }
    }

    private static List<Resource> resources(String location) {
        try {
            return List.of(new PathMatchingResourcePatternResolver().getResources(location));
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot resolve " + location, ex);
        }
    }

    /** A shell page by its path under {@code META-INF/dirigible/}, so two index.html read apart. */
    private static String shellPath(Resource page) {
        try {
            String url = page.getURL()
                             .toString();
            return url.substring(url.lastIndexOf("META-INF/dirigible/") + "META-INF/dirigible/".length());
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot locate " + page, ex);
        }
    }

    private static String read(Resource resource) {
        try (InputStream in = resource.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot read " + resource, ex);
        }
    }
}
