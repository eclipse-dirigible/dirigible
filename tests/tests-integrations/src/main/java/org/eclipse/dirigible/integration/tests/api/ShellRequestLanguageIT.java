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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * A request whose answer carries text a person reads goes out in the language chosen in Settings
 * (dirigible #9357).
 *
 * <p>
 * The server answers a refusal, a label it writes and the multilingual data overlay in the
 * request's {@code Accept-Language}. {@code App.services.api} sends the Region & Language setting
 * there, from {@code request()} and from {@code fetch()} for a caller that reads the response
 * itself. A plain {@code fetch} sends the browser's language instead: the report page did, so a
 * user who chose Bulgarian under an English browser read the report's rows in English.
 *
 * <p>
 * This reads the shells' scripts and pages and the Harmonia templates and fails on a plain
 * {@code fetch(} that is not listed below, file by file, with the reason the language does not
 * matter to its answer. A new call either goes through {@code App.services.api} or joins the list
 * with its reason; a list that counts more calls than a file has is stale and fails too.
 */
class ShellRequestLanguageIT {

    private static final List<String> SOURCES = List.of("classpath*:META-INF/dirigible/application-core/shell/js/**/*.js",
            "classpath*:META-INF/dirigible/application-core/shell/views/*.html", "classpath*:META-INF/dirigible/application/**/*.js",
            "classpath*:META-INF/dirigible/application/**/*.html", "classpath*:META-INF/dirigible/admin/**/*.js",
            "classpath*:META-INF/dirigible/admin/**/*.html", "classpath*:META-INF/dirigible/partner/**/*.js",
            "classpath*:META-INF/dirigible/partner/**/*.html", "classpath*:META-INF/dirigible/personal/**/*.js",
            "classpath*:META-INF/dirigible/personal/**/*.html", "classpath*:META-INF/dirigible/builder/**/*.js",
            "classpath*:META-INF/dirigible/builder/**/*.html", "classpath*:META-INF/dirigible/database/**/*.js",
            "classpath*:META-INF/dirigible/database/**/*.html", "classpath*:META-INF/dirigible/monitoring/**/*.js",
            "classpath*:META-INF/dirigible/monitoring/**/*.html", "classpath*:META-INF/dirigible/home/**/*.js",
            "classpath*:META-INF/dirigible/home/**/*.html", "classpath*:static/tenant-selection.html",
            "classpath*:META-INF/dirigible/template-application-ui-harmonia-java/**/*.template",
            "classpath*:META-INF/dirigible/template-form-builder-harmonia/**/*.template");

    /** A call of the browser's own fetch - not App.services.api.fetch, not the method's definition. */
    static final Pattern RAW_FETCH = Pattern.compile("(?<![\\w.$])(?<!async )fetch\\(");

    private static final String SHELL_STATE =
            "ids and values the shell labels itself through T() - configuration descriptors, numbering series, the act-as state, "
                    + "perspectives and projections; a failure shows the shell's own sentence";

    /** The plain fetches left as they are, per file: how many, and why the language does not matter. */
    private static final Map<String, Allowed> ALLOWED = Map.ofEntries(
            Map.entry("application-core/shell/js/services/api.js",
                    new Allowed(2, "the client itself: request() and fetch() add the chosen language")),
            Map.entry("application-core/shell/js/services/i18n.js",
                    new Allowed(2, "the catalogs name their language as a parameter; the tenant's country is a code")),
            Map.entry("application-core/shell/js/stores/locale.js",
                    new Allowed(1, "the offered languages, read to settle the chosen one itself")),
            Map.entry("application-core/shell/js/stores/about.js", new Allowed(2, "the dialog's markup and the version numbers")),
            Map.entry("application-core/shell/js/stores/shells.js", new Allowed(1, "the shells' ids and paths, labelled here through T()")),
            Map.entry("application-core/shell/js/stores/currentUser.js", new Allowed(1, "the user's name")),
            Map.entry("application-core/shell/js/stores/printTemplates.js", new Allowed(3,
                    "the section's markup, the document types' entity names, and the configuration read only for whether it may be managed")),
            Map.entry("application-core/shell/js/stores/issues.js", new Allowed(2, "the dialog's markup and the build's version")),
            Map.entry("application-core/shell/js/stores/tenantUsers.js",
                    new Allowed(2, "the section's markup and its context: flags, limits and role ids, labelled here")),
            Map.entry("application-core/shell/js/stores/seedPacks.js", new Allowed(1, "the section's markup")),
            Map.entry("application-core/shell/js/stores/assistants.js", new Allowed(1, "the section's markup")),
            Map.entry("application-core/shell/js/stores/languageCoverage.js",
                    new Allowed(3, "the applications' config.js, counts of untranslated rows, and every language's catalogs at once")),
            Map.entry("application-core/shell/js/stores/tenant.js",
                    new Allowed(2, "the current tenant's ids and names, and the menu's markup")),
            Map.entry("application-core/shell/js/stores/tenantExport.js",
                    new Allowed(3, "the section's markup, its context flags, and the exports' dates, sizes and states, labelled here")),
            Map.entry("application-core/shell/js/stores/reports.js",
                    new Allowed(4, "the reports' names and the generated folders and .report files, read as files")),
            Map.entry("application-core/shell/js/components/layout/appShell.js", new Allowed(1, "the offered perspectives' ids")),
            Map.entry("application-core/shell/js/components/pages/inboxPage.js",
                    new Allowed(1, "ends the act-as and reloads; no answer is read")),
            Map.entry("application-core/shell/js/components/pages/settingsPage.js", new Allowed(1, "a setting view's markup")),
            Map.entry("application/js/appShell.js", new Allowed(11, SHELL_STATE)),
            Map.entry("admin/js/appShell.js", new Allowed(5, SHELL_STATE)),
            Map.entry("partner/js/appShell.js", new Allowed(5, SHELL_STATE)),
            Map.entry("personal/js/appShell.js", new Allowed(8, SHELL_STATE)),
            Map.entry("builder/js/services/intentApi.js",
                    new Allowed(1, "the Builder calls /services/ide/, which answers in English by rule (#9121)")),
            Map.entry("monitoring/js/services/processDiagram.js", new Allowed(1, "a process definition's BPMN XML")),
            Map.entry("home/js/home.js", new Allowed(1, "the user's name")), Map.entry("static/tenant-selection.html", new Allowed(3,
                    "the tenant picker loads no api.js and sends its language itself (requestHeaders, #9154); the third call reads the user's name")));

    @Test
    void everyPlainFetchIsListedWithItsReason() {
        Map<String, Integer> found = new TreeMap<>();
        for (String location : SOURCES) {
            List<Resource> sources = resources(location);
            assertFalse(sources.isEmpty(), "no source found on the classpath: " + location);
            for (Resource source : sources) {
                Matcher matcher = RAW_FETCH.matcher(read(source));
                int count = 0;
                while (matcher.find()) {
                    count++;
                }
                if (count > 0) {
                    found.merge(pathOf(source), count, Integer::sum);
                }
            }
        }
        List<String> problems = new ArrayList<>();
        found.forEach((path, count) -> {
            Allowed allowed = ALLOWED.get(path);
            if (allowed == null || count > allowed.count()) {
                problems.add(path + ": " + count + " plain fetch(es), "
                        + (allowed == null ? "none listed" : allowed.count() + " listed for " + allowed.reason())
                        + " - send the chosen language through App.services.api, or list the call with its reason");
            }
        });
        ALLOWED.forEach((path, allowed) -> {
            int count = found.getOrDefault(path, 0);
            if (count < allowed.count()) {
                problems.add(path + ": " + allowed.count() + " plain fetch(es) listed, " + count + " found - lower the list");
            }
        });
        if (!problems.isEmpty()) {
            fail(String.join("\n  ", problems));
        }
    }

    private record Allowed(int count, String reason) {
    }

    private static List<Resource> resources(String location) {
        try {
            return List.of(new PathMatchingResourcePatternResolver().getResources(location));
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot resolve " + location, ex);
        }
    }

    /**
     * A source by its path under {@code META-INF/dirigible/}, or under the classpath for a static page.
     */
    private static String pathOf(Resource source) {
        try {
            String url = source.getURL()
                               .toString();
            int dirigible = url.lastIndexOf("META-INF/dirigible/");
            return dirigible >= 0 ? url.substring(dirigible + "META-INF/dirigible/".length()) : url.substring(url.lastIndexOf("static/"));
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot locate " + source, ex);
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
