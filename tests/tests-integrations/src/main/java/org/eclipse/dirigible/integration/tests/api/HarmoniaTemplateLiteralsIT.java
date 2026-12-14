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
 *
 * <p>
 * A screen reader reads what nobody sees, so three shapes are refused too (#9149): a static
 * {@code aria-label} in lower case (an icon announced "image, error" before a Bulgarian message - a
 * decorative icon is {@code role="presentation" aria-hidden="true"}), a select's search input
 * without a name of its own (Harmonia then names it "Search"), and an English literal beside the
 * translator in a bound label ({@code $store.currentUser.name || 'Account'}).
 */
class HarmoniaTemplateLiteralsIT {

    private static final List<String> TEMPLATES =
            List.of("classpath*:META-INF/dirigible/template-application-ui-harmonia-java/**/*.template",
                    "classpath*:META-INF/dirigible/template-form-builder-harmonia/**/*.template");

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

    /** A static {@code aria-label} in lower case, which a screen reader speaks as written (#9149). */
    static final Pattern STATIC_LOWERCASE_LABEL = Pattern.compile("(?<![:\\w.-])aria-label=\"([a-z][^\"]*)\"");

    /**
     * A select's search input without an {@code aria-label} of its own in its tag, which Harmonia then
     * names "Search" (#9149). The tag is read up to the next {@code <}, which no attribute here
     * carries.
     */
    static final Pattern UNLABELLED_SELECT_SEARCH =
            Pattern.compile("<[a-zA-Z][\\w-]*\\s(?:[^<>]*?\\s)?(x-h-select-search)\\b(?![^<]*?aria-label)");

    /**
     * A bound label, title or placeholder, whose expression may hold a literal only inside the
     * translator.
     */
    static final Pattern BOUND_ATTRIBUTE = Pattern.compile("(?<![\\w.-]):(?:aria-label|title|placeholder)=\"([^\"]*)\"");

    /**
     * A translator call's key and English fallback - the one place a literal belongs in a bound label.
     */
    static final Pattern TRANSLATOR_CALL =
            Pattern.compile("\\b(?:T|t|shellT)\\(\\s*'(?:[^'\\\\]|\\\\.)*'\\s*(?:,\\s*'(?:[^'\\\\]|\\\\.)*')?");

    /** An English word in quotes. */
    static final Pattern QUOTED_WORDS = Pattern.compile("'([A-Z][a-z][^']*)'");

    /** A page's own title element, which no one reads in a shell (see the class comment). */
    private static final Pattern PAGE_TITLE = Pattern.compile("<title>[^<]*</title>");

    /** The shells' scripts: the stores and pages that build text in JavaScript. */
    private static final List<String> SHELL_SCRIPTS =
            List.of("classpath*:META-INF/dirigible/application-core/shell/js/**/*.js", "classpath*:META-INF/dirigible/application/**/*.js",
                    "classpath*:META-INF/dirigible/admin/**/*.js", "classpath*:META-INF/dirigible/partner/**/*.js",
                    "classpath*:META-INF/dirigible/personal/**/*.js", "classpath*:META-INF/dirigible/builder/**/*.js",
                    "classpath*:META-INF/dirigible/database/**/*.js", "classpath*:META-INF/dirigible/monitoring/**/*.js");

    /**
     * The About store's clipboard report: "Label: value" lines, each a label and its value rather than
     * a sentence, which #9150 leaves as they are.
     */
    private static final String LABEL_VALUE_SCRIPT = "about.js";

    /**
     * A check whether the translator exists - {@code window.T ?} (across a line break too) or
     * {@code typeof window.T} - but not one quoted in a comment's backticks.
     */
    static final Pattern TRANSLATOR_CHECK = Pattern.compile("(?<!`)window\\.T\\s*\\?|typeof\\s+window\\.T\\b");

    /**
     * The one shell script that still checks for {@code T} (#8943): a task form and a report page
     * generated before #6706 / #6531 load it without the translator until their next Generate.
     */
    private static final String TRANSLATOR_OPTIONAL_SCRIPT = "format.js";

    /** The catalogs of the Harmonia shells and of the generated applications' shared chrome. */
    private static final List<String> SHELL_CATALOGS = List.of("classpath*:META-INF/dirigible/application-core/i18n/**/*.json",
            "classpath*:META-INF/dirigible/application/i18n/**/*.json", "classpath*:META-INF/dirigible/admin/i18n/**/*.json",
            "classpath*:META-INF/dirigible/partner/i18n/**/*.json", "classpath*:META-INF/dirigible/personal/i18n/**/*.json",
            "classpath*:META-INF/dirigible/builder/i18n/**/*.json", "classpath*:META-INF/dirigible/database/i18n/**/*.json",
            "classpath*:META-INF/dirigible/monitoring/i18n/**/*.json");

    /**
     * A literal glued in front of a translated piece - the sentence then follows English word order
     * (#9150).
     */
    static final Pattern GLUED_BEFORE = Pattern.compile("'(?:[^'\\\\\\n]|\\\\.)*'\\s*\\+\\s*(?:T|t|shellT)\\(");

    /** A translated piece with a literal glued after it, "Delete" + "?" (#9150). */
    static final Pattern GLUED_AFTER =
            Pattern.compile("\\b(?:T|t|shellT)\\(\\s*'[^']*'\\s*,\\s*'(?:[^'\\\\\\n]|\\\\.)*'\\s*\\)\\s*\\+\\s*'");

    /**
     * A catalog text phrased for every number at once, "{{count}} record(s)" - a count takes _one /
     * _other (#9150).
     */
    static final Pattern EVERY_NUMBER_AT_ONCE = Pattern.compile("\"[^\"]*\\w\\(s\\)[^\"]*\"");

    @Test
    void noTemplateCarriesAnUntranslatedLiteral() {
        List<String> problems = new ArrayList<>();
        for (String location : TEMPLATES) {
            List<Resource> templates = resources(location);
            assertFalse(templates.isEmpty(), "no Harmonia template found on the classpath: " + location);
            for (Resource template : templates) {
                String path = template.getFilename();
                String content = read(template);
                collect(problems, path, content, STATIC_ATTRIBUTE, 2);
                collect(problems, path, content, STATIC_LOWERCASE_LABEL, 1);
                if (path != null && path.endsWith(".html.template")) {
                    collect(problems, path, content, VISIBLE_TEXT, 1);
                    collectScreenReaderShapes(problems, path, content);
                }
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
                collect(problems, path, content, STATIC_LOWERCASE_LABEL, 1);
                collectScreenReaderShapes(problems, path, content);
            }
        }
        if (!problems.isEmpty()) {
            fail(problems.size() + " untranslated literal(s) in the shells - bind them through T():\n  " + String.join("\n  ", problems));
        }
    }

    /**
     * A sentence is one key with placeholders, never translated pieces joined in English word order
     * (#9150): "Спри да действаш като" with a name stuck on the end, "Изтриване" + "?".
     */
    @Test
    void noSentenceIsGluedAroundTheTranslator() {
        List<String> problems = new ArrayList<>();
        List<String> locations = new ArrayList<>(TEMPLATES);
        locations.addAll(SHELL_PAGES);
        locations.addAll(SHELL_SCRIPTS);
        for (String location : locations) {
            for (Resource source : resources(location)) {
                String path = source.getFilename();
                if (LABEL_VALUE_SCRIPT.equals(path)) {
                    continue;
                }
                String content = read(source);
                collect(problems, path, content, GLUED_BEFORE, 0);
                collect(problems, path, content, GLUED_AFTER, 0);
            }
        }
        if (!problems.isEmpty()) {
            fail(problems.size() + " sentence(s) glued around a translated piece - make each one key with placeholders:\n  "
                    + String.join("\n  ", problems));
        }
    }

    /** A count takes _one / _other, so "1 запис" and "5 записа" can differ (#9150). */
    @Test
    void noCountIsPhrasedForEveryNumberAtOnce() {
        List<String> problems = new ArrayList<>();
        for (String location : SHELL_CATALOGS) {
            for (Resource catalog : resources(location)) {
                collect(problems, catalog.getFilename(), read(catalog), EVERY_NUMBER_AT_ONCE, 0);
            }
        }
        if (!problems.isEmpty()) {
            fail(problems.size() + " count text(s) with \"(s)\" - give the key _one / _other forms:\n  " + String.join("\n  ", problems));
        }
    }

    /**
     * {@code T()} is always there in a shell and a generated page, so it is called directly (#8943,
     * #9360): a {@code window.T ?} check only keeps an English fallback alive, and such fallbacks grew
     * a sentence glued in English ("My " + a label).
     */
    @Test
    void noScriptAsksWhetherTheTranslatorExists() {
        List<String> problems = new ArrayList<>();
        List<String> locations = new ArrayList<>(TEMPLATES);
        locations.addAll(SHELL_PAGES);
        locations.addAll(SHELL_SCRIPTS);
        for (String location : locations) {
            for (Resource source : resources(location)) {
                String path = source.getFilename();
                if (!TRANSLATOR_OPTIONAL_SCRIPT.equals(path)) {
                    collect(problems, path, read(source), TRANSLATOR_CHECK, 0);
                }
            }
        }
        if (!problems.isEmpty()) {
            fail(problems.size() + " check(s) whether T exists - call T() directly:\n  " + String.join("\n  ", problems));
        }
    }

    /** The translator checks are caught in each shape #9360 found, across a line break too. */
    @Test
    void aTranslatorCheckIsCaught() {
        List<String> problems = new ArrayList<>();
        collect(problems, "sample", """
                label: window.T ? T(key, fallback) : fallback,
                const label = window.T
                        ? T(key, 'My {{name}}') : 'My ' + name;
                (text && typeof window.T === 'function') ? window.T(key, text) : text
                // never behind a `window.T ?` check
                """, TRANSLATOR_CHECK, 0);
        assertEquals(List.of("sample:1 window.T ?", "sample:2 window.T\n        ?", "sample:4 typeof window.T"), problems);
    }

    /** The glue and the "(s)" are caught in each shape #9150 found. */
    @Test
    void aGluedSentenceIsCaught() {
        List<String> problems = new ArrayList<>();
        String sample = """
                <span x-text="T('app:defaults.delete', 'Delete') + '?'"></span>
                <span x-text="T('app:actAs.stop', 'Stop acting as') + ' ' + name"></span>
                <span x-text="' ' + T('app:workflowWaiting', 'is waiting for you')"></span>
                <span x-text="T('app:actAs.stopActing', 'Stop acting as {{name}}', { name: name })"></span>
                <span x-text="count === 1 ? T('app:one', '{{count}} row', { count }) : ''"></span>
                """;
        collect(problems, "sample", sample, GLUED_BEFORE, 0);
        collect(problems, "sample", sample, GLUED_AFTER, 0);
        collect(problems, "catalog", "{ \"records\": \"{{count}} record(s)\", \"rows_one\": \"{{count}} row\" }", EVERY_NUMBER_AT_ONCE, 0);
        assertEquals(List.of("sample:3 ' ' + T(", "sample:1 T('app:defaults.delete', 'Delete') + '",
                "sample:2 T('app:actAs.stop', 'Stop acting as') + '", "catalog:1 \"{{count}} record(s)\""), problems);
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

    /**
     * The screen reader's shapes a page carries: an unnamed select search, a literal in a bound label.
     */
    @Test
    void aScreenReadersEnglishIsCaught() {
        List<String> problems = new ArrayList<>();
        String sample = """
                <svg x-h-icon data-icon="circle-error" role="img" aria-label="error"></svg>
                <svg x-h-icon data-icon="circle-error" aria-hidden="true"></svg>
                <div x-h-select-search data-filter="contains"></div>
                <div x-h-select-search :aria-label="T('app:defaults.search', 'Search')" data-filter="contains"></div>
                <!-- x-h-select-search adds the search input -->
                <button :aria-label="$store.currentUser.name || 'Account'"></button>
                <button :aria-label="on ? 'Pause auto-refresh' : 'Resume auto-refresh'"></button>
                <button :aria-label="on ? T('app:pause', 'Pause') : T('app:resume', 'Resume')"></button>
                <button :title="$store.currentUser.name || T('application-core:shell.user.menu', 'User menu')"></button>
                """;
        collect(problems, "sample", sample, STATIC_LOWERCASE_LABEL, 1);
        collectScreenReaderShapes(problems, "sample", sample);
        assertEquals(List.of("sample:1 error", "sample:3 x-h-select-search", "sample:6 Account", "sample:7 Pause auto-refresh",
                "sample:7 Resume auto-refresh"), problems);
    }

    private static void collectScreenReaderShapes(List<String> problems, String path, String content) {
        collect(problems, path, content, UNLABELLED_SELECT_SEARCH, 1);
        Matcher bound = BOUND_ATTRIBUTE.matcher(content);
        while (bound.find()) {
            Matcher literal = QUOTED_WORDS.matcher(TRANSLATOR_CALL.matcher(bound.group(1))
                                                                  .replaceAll(""));
            while (literal.find()) {
                problems.add(path + ":" + lineOf(content, bound.start()) + " " + literal.group(1));
            }
        }
    }

    private static int lineOf(String content, int offset) {
        int line = 1;
        for (int index = 0; index < offset; index++) {
            if (content.charAt(index) == '\n') {
                line++;
            }
        }
        return line;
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
