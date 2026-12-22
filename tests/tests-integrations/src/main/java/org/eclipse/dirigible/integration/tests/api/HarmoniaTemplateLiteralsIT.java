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
 *
 * <p>
 * Harmonia words more of its controls itself, in English, unless the page hands it the words: a
 * number input's step buttons and refusal, the pickers' refusals, navigation and time fields, what
 * a calendar and a slot picker tell a screen reader, the pagination and breadcrumb landmarks, a
 * spinner, a split panel's resize handle, and a chart's empty message, table headers and name. Each
 * such control, the select search among them, must carry its labels ({@link #LABELLED_CONTROLS}).
 */
class HarmoniaTemplateLiteralsIT {

    private static final List<String> TEMPLATES =
            List.of("classpath*:META-INF/dirigible/template-application-ui-harmonia-java/**/*.template",
                    "classpath*:META-INF/dirigible/template-form-builder-harmonia/**/*.template");

    /**
     * The shells' pages: the shared views, every Harmonia platform shell, Home, the tenant picker and
     * the consent page of an assistant's connection.
     */
    private static final List<String> SHELL_PAGES = List.of("classpath*:META-INF/dirigible/application-core/shell/views/*.html",
            "classpath*:META-INF/dirigible/application/**/*.html", "classpath*:META-INF/dirigible/admin/**/*.html",
            "classpath*:META-INF/dirigible/partner/**/*.html", "classpath*:META-INF/dirigible/personal/**/*.html",
            "classpath*:META-INF/dirigible/builder/**/*.html", "classpath*:META-INF/dirigible/database/**/*.html",
            "classpath*:META-INF/dirigible/monitoring/**/*.html", "classpath*:META-INF/dirigible/home/**/*.html",
            "classpath*:static/tenant-selection.html", "classpath*:static/mcp-consent.html");

    /** A static attribute a screen reader speaks or a tooltip shows; a bound one is preceded by ':'. */
    static final Pattern STATIC_ATTRIBUTE = Pattern.compile("(?<![:\\w.-])(aria-label|title|placeholder)=\"([A-Z][^\"]*)\"");

    /** English words written between two tags of a page. */
    static final Pattern VISIBLE_TEXT = Pattern.compile(">\\s*([A-Z][A-Za-z]*(?:[ ',.:!?-]+[A-Za-z]+)*[.!?]?)\\s*</");

    /** A static {@code aria-label} in lower case, which a screen reader speaks as written (#9149). */
    static final Pattern STATIC_LOWERCASE_LABEL = Pattern.compile("(?<![:\\w.-])aria-label=\"([a-z][^\"]*)\"");

    /** The labels of the month and year navigation a date dialog carries. */
    private static final String NAVIGATION =
            "data-aria-prev-year data-aria-prev-month data-aria-next-month data-aria-next-year data-aria-choose-month data-aria-choose-year";

    /**
     * The controls Harmonia words in English unless the page hands it the words, each with the labels
     * its own tag must carry. A select's search input is named "Search" (#9149); a number input's step
     * buttons "Decrease" and "Increase"; the pickers refuse a typed value, name their navigation and
     * their time fields, and the time picker labels its Now and OK buttons, in English; a calendar, a
     * slot picker, a pagination, its ellipsis and a breadcrumb speak English to a screen reader; a
     * spinner is a status named "Loading" (one hidden from screen readers by a static
     * {@code aria-hidden="true"} needs no name); a split panel's handle is "Resize panel"; a chart says
     * "No data", heads its hidden table "Category" and calls itself "Line chart". A label is an
     * attribute of the tag ({@code :data-invalid-label="T(...)"}) or a key of the directive's
     * configuration ({@code emptyLabel: T(...)}); {@code |} separates labels that serve alike; a report
     * template writes its chart directive as {@code ${chartDirective}}.
     */
    private static final List<LabelledControl> LABELLED_CONTROLS = List.of(new LabelledControl("x-h-select-search", "aria-label"),
            new LabelledControl("x-h-date-picker-popup", NAVIGATION + " data-invalid-label"),
            new LabelledControl("x-h-datetime-picker-popup",
                    NAVIGATION + " data-label-time data-label-hours data-label-minutes data-label-seconds data-label-meridiem"
                            + " data-label-now data-label-empty"),
            new LabelledControl("x-h-time-picker-popup",
                    "data-label-hours data-label-minutes data-label-seconds data-label-meridiem data-label-now data-label-ok"),
            new LabelledControl("x-h-month-picker-popup", "data-invalid-label data-aria-prev-year data-aria-next-year"),
            new LabelledControl("x-h-week-picker-popup",
                    "data-invalid-label data-aria-prev-month data-aria-next-month data-week-label data-week-column-label"),
            new LabelledControl("x-h-input-number", "data-decrease-label data-increase-label data-invalid-label"),
            new LabelledControl("x-h-calendar",
                    "aria-label data-today-label data-day-label data-week-label data-month-label data-year-label data-aria-prev"
                            + " data-aria-next data-aria-views data-more-label data-all-day-label data-time-range-label"
                            + " data-unconfirmed-label data-rejected-label data-event-count-label data-has-events-label"),
            new LabelledControl("x-h-slot-picker", "aria-label data-unavailable-label data-time-range-label data-tile-label " + NAVIGATION),
            new LabelledControl("x-h-pagination|x-h-pagination-ellipsis|x-h-breadcrumb", "aria-label"),
            new LabelledControl("x-h-spinner", "aria-label|aria-hidden=\"true\""),
            new LabelledControl("x-h-split-panel", "data-gutter-label"),
            new LabelledControl("x-h-chart-(?:line|bar|area|pie|doughnut|polar-area|radar|scatter)|\\$\\{chartDirective\\}",
                    "emptyLabel tableLabels aria-label|aria-labelledby"));

    /**
     * What a page holds besides its markup - comments and script bodies - which may name a control
     * without being one.
     */
    private static final Pattern NOT_MARKUP = Pattern.compile("(?s)<!--.*?-->|<script\\b.*?</script>");

    /**
     * An attribute's value, dropped where a control is looked for so that only attribute names are
     * read.
     */
    private static final Pattern QUOTED_VALUE = Pattern.compile("\"[^\"]*\"");

    /**
     * A control Harmonia words in English unless it is handed the words, and the labels that hand them.
     *
     * @param directive the control's directive, as an attribute name of a tag
     * @param labels the labels its tag must carry, each one name or several that serve alike
     *        ({@code aria-label|aria-hidden="true"}); a name written with its value counts only as that
     *        static attribute
     */
    private record LabelledControl(Pattern directive, List<String> labels) {

        LabelledControl(String directives, String labels) {
            this(Pattern.compile("(?<=\\s)(?:" + directives + ")(?=[\\s=./>]|$)"), List.of(labels.split(" ")));
        }
    }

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

    /**
     * A word written after a reference in a generated page's own title - {@code <title>${appTitle} -
     * Administration</title>} - which {@link #VISIBLE_TEXT} misses, the text not starting with a
     * capital (#9495).
     */
    static final Pattern TITLE_WORD_AFTER_REFERENCE = Pattern.compile("<title>[^<]*\\}[^<A-Za-z]*([A-Za-z]{2,}[^<]*)</title>");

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
                    collect(problems, path, content, TITLE_WORD_AFTER_REFERENCE, 1);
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
        collect(problems, "sample", "<title>${appTitle} - Administration</title>\n<title>${appTitle}</title>", TITLE_WORD_AFTER_REFERENCE,
                1);
        assertEquals(List.of("sample:1 Choose date", "sample:2 Report preview", "sample:6 Language", "sample:1 Cancel",
                "sample:1 Administration"), problems);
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
        assertEquals(List.of("sample:1 error", "sample:3 x-h-select-search aria-label", "sample:6 Account", "sample:7 Pause auto-refresh",
                "sample:7 Resume auto-refresh"), problems);
    }

    /** A control left with Harmonia's English words is named, with each label its tag lacks. */
    @Test
    void anUnlabelledControlIsCaught() {
        List<String> problems = new ArrayList<>();
        collectUnlabelledControls(problems, "sample", """
                <div x-h-input-number><input type="number" /></div>
                <nav x-h-pagination class="w-fit!" x-show="totalPages > 1">
                <span x-h-pagination-ellipsis :aria-label="T('k.morePages', 'More pages')"></span>
                <div x-h-month-picker-popup x-model="form.Month"
                     :data-invalid-label="T('k.invalidMonth', 'Enter a valid month.')"
                     :data-aria-prev-year="T('k.previousYear', 'Previous year')"
                     :data-aria-next-year="T('k.nextYear', 'Next year')"></div>
                <div x-h-week-picker-popup x-model="form.Week" :data-invalid-label="T('k.invalidWeek', 'Enter a valid week.')"></div>
                <!-- <div x-h-calendar="cfg"> draws its own toolbar -->
                <div x-ref="chartEl" ${chartDirective}="chartConfig" class="size-full"></div>
                <div x-h-chart-line="{ ...history, emptyLabel: T('k.noData', 'No data'), tableLabels: { category: T('k.time', 'Time') } }"
                     aria-labelledby="heap-title"></div>
                <span x-show="busy" x-h-spinner aria-hidden="true"></span>
                <div x-h-spinner></div>
                <div x-h-split-panel data-size="25%"></div>
                <div x-h-time-picker-popup :data-label-now="T('k.now', 'Now')"></div>
                <span x-h-spinner aria-hidden="false"></span>
                <span x-h-spinner :aria-hidden="!busy"></span>
                <div x-h-chart-scatter="points" aria-label="x"></div>
                """);
        assertEquals(List.of("sample:1 x-h-input-number data-decrease-label data-increase-label data-invalid-label",
                "sample:2 x-h-pagination aria-label",
                "sample:8 x-h-week-picker-popup data-aria-prev-month data-aria-next-month data-week-label data-week-column-label",
                "sample:10 ${chartDirective} emptyLabel tableLabels aria-label|aria-labelledby",
                "sample:14 x-h-spinner aria-label|aria-hidden=\"true\"", "sample:15 x-h-split-panel data-gutter-label",
                "sample:16 x-h-time-picker-popup data-label-hours data-label-minutes data-label-seconds data-label-meridiem data-label-ok",
                "sample:17 x-h-spinner aria-label|aria-hidden=\"true\"", "sample:18 x-h-spinner aria-label|aria-hidden=\"true\"",
                "sample:19 x-h-chart-scatter emptyLabel tableLabels"), problems);
    }

    private static void collectScreenReaderShapes(List<String> problems, String path, String content) {
        collectUnlabelledControls(problems, path, content);
        Matcher bound = BOUND_ATTRIBUTE.matcher(content);
        while (bound.find()) {
            Matcher literal = QUOTED_WORDS.matcher(TRANSLATOR_CALL.matcher(bound.group(1))
                                                                  .replaceAll(""));
            while (literal.find()) {
                problems.add(path + ":" + lineOf(content, bound.start()) + " " + literal.group(1));
            }
        }
    }

    /**
     * Every opening tag that carries a control of {@link #LABELLED_CONTROLS} without all of its labels.
     * A tag is read to its first {@code >} outside a quoted value, since a bound expression may hold
     * one ({@code x-show="totalPages > 1"}).
     */
    private static void collectUnlabelledControls(List<String> problems, String path, String content) {
        String markup = blanked(content, NOT_MARKUP);
        for (int start = markup.indexOf('<'); start >= 0; start = markup.indexOf('<', start + 1)) {
            if (start + 1 == markup.length() || !Character.isLetter(markup.charAt(start + 1))) {
                continue;
            }
            String tag = markup.substring(start, tagEnd(markup, start));
            String attributeNames = QUOTED_VALUE.matcher(tag)
                                                .replaceAll("\"\"");
            for (LabelledControl control : LABELLED_CONTROLS) {
                Matcher directive = control.directive()
                                           .matcher(attributeNames);
                if (!directive.find()) {
                    continue;
                }
                List<String> missing = control.labels()
                                              .stream()
                                              .filter(label -> !handsLabel(tag, label))
                                              .toList();
                if (!missing.isEmpty()) {
                    problems.add(path + ":" + lineOf(markup, start) + " " + directive.group() + " " + String.join(" ", missing));
                }
            }
        }
    }

    /**
     * Whether a tag hands its control a label, or one of the names that serve alike: as an attribute,
     * or as a key of the directive's configuration.
     */
    private static boolean handsLabel(String tag, String label) {
        for (String alike : label.split("\\|")) {
            String name = Pattern.quote(alike);
            Pattern handed = alike.contains("=") ? Pattern.compile("(?<=\\s)" + name)
                    : Pattern.compile("(?<=[\\s:])" + name + "=|[{,]\\s*" + name + "\\s*:");
            if (handed.matcher(tag)
                      .find()) {
                return true;
            }
        }
        return false;
    }

    /** The offset just past a tag's closing {@code >}, read outside quoted values. */
    private static int tagEnd(String markup, int start) {
        boolean quoted = false;
        for (int index = start + 1; index < markup.length(); index++) {
            char character = markup.charAt(index);
            if (character == '"') {
                quoted = !quoted;
            } else if (character == '>' && !quoted) {
                return index + 1;
            }
        }
        return markup.length();
    }

    /**
     * The content with every match of the pattern turned into blanks, keeping its offsets and lines.
     */
    private static String blanked(String content, Pattern pattern) {
        Matcher matcher = pattern.matcher(content);
        StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(result, Matcher.quoteReplacement(matcher.group()
                                                                              .replaceAll("[^\\n]", " ")));
        }
        matcher.appendTail(result);
        return result.toString();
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
