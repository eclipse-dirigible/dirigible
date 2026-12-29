/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.i18n;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Holds the rule of dirigible #9162 over the source tree: the language the work is in is read
 * through {@link EffectiveLanguage}, and no other module or Java template reads the thread's
 * language, the request's {@code Accept-Language} or Spring's locale - the few readers that may are
 * listed with the one read each may do and the reason (#10002).
 */
class LanguageReadersSourcesTest {

    private static final String I18N = "components/core/core-base/src/main/java/org/eclipse/dirigible/components/base/i18n/";

    private static final String HTTP_REQUEST_FACADE =
            "components/api/api-http/src/main/java/org/eclipse/dirigible/components/api/http/HttpRequestFacade.java";

    /** The language of the thread, which only {@link EffectiveLanguage} weighs against the request. */
    private static final Read THREAD_LANGUAGE = new Read("ThreadLanguage.get()", "\\bThreadLanguage\\s*(?:\\.\\s*get\\s*\\(|::\\s*get\\b)");

    /** The servlet request's locales, which the servlet container parses from the header. */
    private static final Read REQUEST_LOCALE =
            new Read("request.getLocale()", "\\b\\w*(?:[Rr]equest|req)\\s*(?:\\(\\s*\\))?\\s*\\.\\s*getLocales?\\s*\\(");

    /** The header itself, by its name or by a constant of it. */
    private static final Read HEADER = new Read("Accept-Language",
            "(?i:\"accept-language\")|\\bHttpHeaders\\s*\\.\\s*ACCEPT_LANGUAGE\\b|\\bRequestLanguage\\s*\\.\\s*(?:HEADER|ranges)\\b");

    /** Spring's own view of the request's locale. */
    private static final Read SPRING_LOCALE =
            new Read("Spring locale", "\\bLocaleContextHolder\\b|\\bLocaleResolver\\b|\\bRequestContextUtils\\s*\\.\\s*getLocale\\b");

    /** A {@code Locale} parameter of a handler method, which Spring MVC fills from the header. */
    private static final Read CONTROLLER_LOCALE = new Read("Locale parameter of a handler method",
            "[(,]\\s*(?:@[\\w.]+(?:\\([^)]*\\))?\\s+)*(?:final\\s+)?(?:java\\.util\\.)?Locale\\s+\\w+\\s*[,)]");

    private static final List<Read> READS = List.of(THREAD_LANGUAGE, REQUEST_LOCALE, HEADER, SPRING_LOCALE, CONTROLLER_LOCALE);

    /** A handler method's signature: from its mapping annotation to the brace that opens its body. */
    private static final Pattern HANDLER = Pattern.compile("@\\w*Mapping\\b.*?\\)\\s*(?:throws\\s+[\\w.,\\s]+)?\\{", Pattern.DOTALL);

    /** The readers the rule allows, each to its one read. */
    private static final List<Reader> READERS = List.of(//
            new Reader(I18N + "EffectiveLanguage.java", THREAD_LANGUAGE, "it is the rule: the thread's language comes first (#9162)"),
            new Reader(I18N + "EffectiveLanguage.java", HEADER, "it is the rule: else the request's languages, negotiated (#9162)"),
            new Reader(I18N + "RequestLanguage.java", HEADER, "EffectiveLanguage's helper: the header's name and its parsing (#9162)"),
            new Reader(
                    "components/core/core-base/src/main/java/org/eclipse/dirigible/components/base/http/request/AcceptLanguageFilter.java",
                    REQUEST_LOCALE, "reads the request's languages only to refuse more than 10 of them with a 400 (#8709)"),
            new Reader(HTTP_REQUEST_FACADE, REQUEST_LOCALE,
                    "mirrors the servlet request for client code like its other getters, not a decision about the language;"
                            + " deprecated in the SDK (#9696)"));

    /** Fewer files than this means a broken path pattern, not a clean tree. */
    private static final int MIN_JAVA_SOURCES = 2000;

    private static final int MIN_JAVA_TEMPLATES = 50;

    @Test
    void onlyTheListedReadersReadTheLanguage() {
        Path root = repositoryRoot();
        List<Path> sources = new ArrayList<>();
        sources.addAll(sources(root.resolve("components")));
        sources.addAll(sources(root.resolve("modules")));
        long templates = sources.stream()
                                .filter(path -> path.toString()
                                                    .endsWith(".java.template"))
                                .count();
        assertTrue(sources.size() - templates >= MIN_JAVA_SOURCES, "scanned only " + (sources.size() - templates) + " Java sources");
        assertTrue(templates >= MIN_JAVA_TEMPLATES, "scanned only " + templates + " Java templates");

        List<String> problems = new ArrayList<>();
        Set<Reader> used = new HashSet<>();
        for (Path source : sources) {
            String relative = root.relativize(source)
                                  .toString()
                                  .replace('\\', '/');
            for (Violation violation : violations(relative, read(source), used)) {
                problems.add(
                        relative + ":" + violation.line() + " reads " + violation.read() + " - take the language from EffectiveLanguage");
            }
        }
        for (Reader reader : READERS) {
            if (!used.contains(reader)) {
                problems.add(reader.file() + " no longer reads " + reader.read()
                                                                         .name()
                        + " - remove it from READERS");
            }
        }
        assertEquals(List.of(), problems);
    }

    @Test
    void aPlantedRequestLocaleAndThreadLanguageAreCaught() {
        String planted = """
                package org.eclipse.dirigible.components.planted;

                class Planted {
                    String language(jakarta.servlet.http.HttpServletRequest request) {
                        return request.getLocale() + "/" + ThreadLanguage.get();
                    }
                }
                """;
        assertEquals(List.of(REQUEST_LOCALE.name(), THREAD_LANGUAGE.name()), names(violations("components/planted/Planted.java", planted)));
    }

    @Test
    void everyOtherRouteToTheLanguageIsCaught() {
        assertCaught(HEADER, "String language = request.getHeader(\"accept-language\");");
        assertCaught(HEADER, "String language = request.getHeader(HttpHeaders.ACCEPT_LANGUAGE);");
        assertCaught(HEADER, "String header = request.getHeader(RequestLanguage.HEADER);");
        assertCaught(HEADER, "var ranges = RequestLanguage.ranges(header);");
        assertCaught(SPRING_LOCALE, "Locale locale = LocaleContextHolder.getLocale();");
        assertCaught(SPRING_LOCALE, "Locale locale = RequestContextUtils.getLocale(request);");
        assertCaught(REQUEST_LOCALE, "Locale locale = getRequest().getLocales().nextElement();");
        assertCaught(THREAD_LANGUAGE, "Optional<String> language = Optional.<String>empty().or(ThreadLanguage::get);");
        assertEquals(List.of(CONTROLLER_LOCALE.name()), names(violations("components/x/Endpoint.java", """
                @RestController
                class Endpoint {
                    @GetMapping("/{id}")
                    @PreAuthorize("hasRole('ADMINISTRATOR')")
                    String get(@PathVariable("id") String id,
                            final Locale locale) throws IOException {
                        return id;
                    }

                    private static String displayName(String code, Locale uiLocale) {
                        return code;
                    }
                }
                """)));
    }

    @Test
    void aMentionInACommentOrAnotherTypesGetLocaleIsNotARead() {
        assertEquals(List.of(), violations("components/x/Csv.java", """
                /** Not {@link ThreadLanguage#get()}, nor ThreadLanguage.get() or "Accept-Language". */
                class Csv {
                    // request.getLocale() would be the request's
                    Optional<Locale> locale() {
                        return record.getLocale(); /* LocaleContextHolder */
                    }
                    String url() {
                        return "http://example.com/a";
                    }
                    Locale parse(Locale locale) {
                        return locale;
                    }
                }
                """));
    }

    @Test
    void aReaderIsAllowedOnlyItsOwnRead() {
        assertEquals(List.of(), violations(HTTP_REQUEST_FACADE, "return GsonHelper.toJson(request.getLocale());"));
        assertEquals(List.of(THREAD_LANGUAGE.name()), names(violations(HTTP_REQUEST_FACADE, "return ThreadLanguage.get().orElse(null);")));
    }

    private static void assertCaught(Read read, String code) {
        assertEquals(List.of(read.name()), names(violations("components/x/X.java", code)), "not caught: " + code);
    }

    private static List<String> names(List<Violation> violations) {
        return violations.stream()
                         .map(Violation::read)
                         .toList();
    }

    private static List<Violation> violations(String relative, String content) {
        return violations(relative, content, new HashSet<>());
    }

    /**
     * The reads of one source its allowances do not cover, in the order of the source; marks the used
     * allowances.
     */
    private static List<Violation> violations(String relative, String content, Set<Reader> used) {
        String code = withoutComments(content);
        List<Found> found = new ArrayList<>();
        List<int[]> handlers = new ArrayList<>();
        Matcher handler = HANDLER.matcher(code);
        while (handler.find()) {
            handlers.add(new int[] {handler.start(), handler.end()});
        }
        for (Read read : READS) {
            Matcher matcher = read.pattern()
                                  .matcher(code);
            while (matcher.find()) {
                int offset = matcher.start();
                if (read != CONTROLLER_LOCALE || handlers.stream()
                                                         .anyMatch(span -> span[0] <= offset && offset < span[1])) {
                    found.add(new Found(offset, read));
                }
            }
        }
        found.sort((a, b) -> Integer.compare(a.offset(), b.offset()));
        List<Violation> violations = new ArrayList<>();
        for (Found each : found) {
            Reader allowed = READERS.stream()
                                    .filter(reader -> reader.file()
                                                            .equals(relative)
                                            && reader.read() == each.read())
                                    .findFirst()
                                    .orElse(null);
            if (allowed != null) {
                used.add(allowed);
            } else {
                violations.add(new Violation(line(code, each.offset()), each.read()
                                                                            .name()));
            }
        }
        return violations;
    }

    /**
     * The source with its comments blanked and its line breaks kept, so a line number still points at
     * the source; string literals, text blocks included, stay as they are.
     */
    private static String withoutComments(String source) {
        StringBuilder out = new StringBuilder(source);
        int i = 0;
        while (i < source.length()) {
            if (source.startsWith("//", i)) {
                int end = source.indexOf('\n', i);
                end = end < 0 ? source.length() : end;
                blank(out, i, end);
                i = end;
            } else if (source.startsWith("/*", i)) {
                int end = source.indexOf("*/", i + 2);
                end = end < 0 ? source.length() : end + 2;
                blank(out, i, end);
                i = end;
            } else if (source.startsWith("\"\"\"", i)) {
                int end = source.indexOf("\"\"\"", i + 3);
                i = end < 0 ? source.length() : end + 3;
            } else if (source.charAt(i) == '"' || source.charAt(i) == '\'') {
                i = literalEnd(source, i);
            } else {
                i++;
            }
        }
        return out.toString();
    }

    private static int literalEnd(String source, int start) {
        char quote = source.charAt(start);
        int i = start + 1;
        while (i < source.length() && source.charAt(i) != quote && source.charAt(i) != '\n') {
            i += source.charAt(i) == '\\' ? 2 : 1;
        }
        return Math.min(i + 1, source.length());
    }

    private static void blank(StringBuilder out, int from, int to) {
        for (int i = from; i < to; i++) {
            if (out.charAt(i) != '\n') {
                out.setCharAt(i, ' ');
            }
        }
    }

    private static List<Path> sources(Path tree) {
        if (!Files.isDirectory(tree)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(tree)) {
            return files.filter(Files::isRegularFile)
                        .filter(path -> {
                            String normalized = path.toString()
                                                    .replace('\\', '/');
                            return !normalized.contains("/target/")
                                    && (normalized.endsWith(".java") && normalized.contains("/src/main/java/")
                                            || normalized.endsWith(".java.template") && normalized.contains("/src/main/resources/"));
                        })
                        .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static int line(String content, int offset) {
        int line = 1;
        for (int i = 0; i < offset; i++) {
            if (content.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private static String read(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The checkout root; the test is skipped when it does not run from a source checkout. */
    private static Path repositoryRoot() {
        Path current = Path.of(System.getProperty("user.dir"))
                           .toAbsolutePath();
        while (current != null) {
            if (Files.isDirectory(current.resolve("components")) && Files.isRegularFile(current.resolve("pom.xml"))) {
                return current;
            }
            current = current.getParent();
        }
        Assumptions.abort("not running from a source checkout");
        return null;
    }

    /** One way of reading the language, by its name in a failure. */
    record Read(String name, Pattern pattern) {

        Read(String name, String regex) {
            this(name, Pattern.compile(regex));
        }
    }

    /** A file the rule allows one read, with the reason. */
    record Reader(String file, Read read, String reason) {
    }

    record Found(int offset, Read read) {
    }

    record Violation(int line, String read) {
    }
}
