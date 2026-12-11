/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.refusal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Holds the platform's refusals to the rule of dirigible #8856, over the source tree (the precedent
 * is {@code MethodSecurityConfigTest}): every sentence a {@link Refusal} names is in the platform
 * catalog in every language, word for word in the default one, and a module whose refusals moved to
 * the catalog answers none with an English literal or an exception's message.
 */
class RefusalSourcesTest {

    /**
     * The modules whose refusals a person reads were moved to the catalog - each module's own issue of
     * #8856 adds it here.
     */
    private static final List<String> MIGRATED_MODULES = List.of("engine/engine-java", "engine/engine-cms", "engine/engine-bpm-flowable",
            "engine/engine-issues", "engine/engine-numbering", "engine/engine-document", "engine/engine-jobs", "engine/engine-native-apps",
            "data/data-import", "data/data-export", "data/data-management", "data/data-migrations", "core/core-tenants-users",
            "core/core-configurations", "security/security-oauth2", "data/data-processes");

    /**
     * The modules of a staff shell, whose 500s carry the failure's message for the staff to
     * troubleshoot from (#9124) - a refusal there still comes from the catalog.
     */
    private static final List<String> STAFF_MODULES =
            List.of("data/data-import", "data/data-export", "data/data-management", "data/data-migrations");

    /**
     * The staff shell endpoints in a module that also serves others, whose 500s carry the failure's
     * message: the Monitoring shell's process restart (#9125), beside the generated applications'
     * controllers in engine-java.
     */
    private static final List<String> STAFF_SOURCES = List.of("ProcessTriggerRestartEndpoint.java");

    /** Files still answering literals, each with the issue that migrates them. */
    private static final Map<String, String> PENDING = Map.of(
            // the SDK's refusals of a generated application: their message IS the sentence the SDK
            // resolved from the catalog (#7611, #8775), not a fault's text
            "ControllerInvoker.java", "SDK refusals",
            // the provisioning system's sync (TenantUserSnapshotEndpoint) - machine-facing, no person
            // reads its answers; the one refusal an Owner's list can meet there is a Refusal
            "TenantUserReplicaService.java", "machine-facing sync");

    private static final String CATALOG =
            "components/resources/application-core/src/main/resources/META-INF/dirigible/application-core/i18n/";

    /** {@code Refusal.badRequest(KEY, "text"} or {@code Refusal.conflict("key", "text"}. */
    private static final Pattern REFUSAL = Pattern.compile(
            "Refusal\\s*\\.\\s*(?:badRequest|conflict)\\(\\s*(\"[^\"]+\"|[A-Z][A-Z0-9_]*)\\s*,\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    /** {@code static final String NAME = "value";} - a key held in a constant. */
    private static final Pattern CONSTANT = Pattern.compile("static\\s+final\\s+String\\s+([A-Z][A-Z0-9_]*)\\s*=\\s*\"([^\"]*)\"\\s*;");

    /**
     * A status exception: a 400 / 409 whose reason is a literal or a concatenation (it must be a
     * {@link Refusal}), or any whose reason reads an exception's {@code getMessage()}. A 403 / 404 /
     * 500 with a fixed sentence for a developer is not a refusal, and no person reads it.
     */
    private static final Pattern LITERAL_REASON = Pattern.compile("new\\s+ResponseStatusException\\(([^;]*?)\\)\\s*;", Pattern.DOTALL);

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{?\\s*([\\w.]+)");

    private static final String PREFIX = "application-core:refusals.";

    @Test
    void everyRefusalSentenceIsInTheCatalogInEveryLanguage() {
        Path root = repositoryRoot();
        Map<String, String> used = refusalsInSources(root);
        assertFalse(used.isEmpty(), "no refusal sentence found - the source pattern stopped matching");
        Map<String, String> english = catalog(root, "en-US");
        Map<String, String> bulgarian = catalog(root, "bg-BG");
        List<String> problems = new ArrayList<>();
        used.forEach((key, text) -> {
            String path = key.substring(PREFIX.length());
            String en = english.get(path);
            if (en == null && english.get(path + "_other") == null) {
                problems.add("en-US: " + key + " missing");
            } else if (en != null && !en.equals(unescape(text))) {
                problems.add("en-US: " + key + " reads [" + en + "], the code's [" + unescape(text) + "]");
            }
            String bg = bulgarian.getOrDefault(path, bulgarian.get(path + "_other"));
            if (bg == null) {
                problems.add("bg-BG: " + key + " missing");
            } else if (!placeholders(bg).equals(placeholders(unescape(text)))) {
                problems.add("bg-BG: " + key + " placeholders " + placeholders(bg) + " != " + placeholders(unescape(text)));
            }
        });
        assertEquals(List.of(), problems, "refusal sentences out of step with the platform catalog");
    }

    @Test
    void aMigratedModuleAnswersNoRefusalWithALiteralOrAnExceptionsText() {
        Path root = repositoryRoot();
        List<String> problems = new ArrayList<>();
        for (String module : MIGRATED_MODULES) {
            for (Path source : mainSources(root.resolve("components/" + module))) {
                if (PENDING.containsKey(source.getFileName()
                                              .toString())) {
                    continue;
                }
                String content = read(source);
                Matcher matcher = LITERAL_REASON.matcher(content);
                while (matcher.find()) {
                    String arguments = matcher.group(1);
                    String[] parts = arguments.split(",", 2);
                    String reason = parts.length > 1 ? parts[1].trim() : "";
                    boolean refusalStatus = parts[0].contains("BAD_REQUEST") || parts[0].contains("CONFLICT");
                    boolean literal = reason.startsWith("\"") || reason.contains("+ \"");
                    boolean staffFailure = (STAFF_MODULES.contains(module) || STAFF_SOURCES.contains(source.getFileName()
                                                                                                           .toString()))
                            && parts[0].contains("INTERNAL_SERVER_ERROR");
                    if (refusalStatus && literal || arguments.contains("getMessage()") && !staffFailure) {
                        problems.add(
                                root.relativize(source) + ":" + line(content, matcher.start()) + " " + arguments.replaceAll("\\s+", " "));
                    }
                }
            }
        }
        assertEquals(List.of(), problems,
                "a refusal a person reads is a Refusal with a catalog key, and an exception's text reaches the body only in a staff"
                        + " shell's 500 (#8856, #9124, #9125)");
    }

    /** Every refusal key the sources name, with the English text the code passes. */
    private static Map<String, String> refusalsInSources(Path root) {
        Map<String, String> used = new TreeMap<>();
        for (String tree : List.of("components", "modules")) {
            for (Path source : mainSources(root.resolve(tree))) {
                String content = read(source);
                Map<String, String> constants = new HashMap<>();
                Matcher constant = CONSTANT.matcher(content);
                while (constant.find()) {
                    constants.put(constant.group(1), constant.group(2));
                }
                Matcher refusal = REFUSAL.matcher(content);
                while (refusal.find()) {
                    String token = refusal.group(1);
                    String key = token.startsWith("\"") ? token.substring(1, token.length() - 1) : constants.get(token);
                    if (key != null && key.startsWith(PREFIX)) {
                        used.put(key, refusal.group(2));
                    }
                }
            }
        }
        return used;
    }

    /** The {@code refusals} section of a language's platform catalog, flattened. */
    private static Map<String, String> catalog(Path root, String locale) {
        JsonObject refusals = JsonParser.parseString(read(root.resolve(CATALOG + locale + "/refusals.json")))
                                        .getAsJsonObject()
                                        .getAsJsonObject("refusals");
        Map<String, String> flat = new TreeMap<>();
        flatten("", refusals, flat);
        return flat;
    }

    private static void flatten(String prefix, JsonObject node, Map<String, String> flat) {
        for (Map.Entry<String, JsonElement> entry : node.entrySet()) {
            String key = prefix + entry.getKey();
            if (entry.getValue()
                     .isJsonObject()) {
                flatten(key + ".", entry.getValue()
                                        .getAsJsonObject(),
                        flat);
            } else {
                flat.put(key, entry.getValue()
                                   .getAsString());
            }
        }
    }

    private static Set<String> placeholders(String text) {
        Set<String> names = new TreeSet<>();
        Matcher matcher = PLACEHOLDER.matcher(text);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    /** A Java string literal's body as the running code holds it. */
    private static String unescape(String literal) {
        return literal.replace("\\\"", "\"")
                      .replace("\\'", "'")
                      .replace("\\\\", "\\");
    }

    private static List<Path> mainSources(Path tree) {
        if (!Files.isDirectory(tree)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(tree)) {
            return files.filter(Files::isRegularFile)
                        .filter(path -> {
                            String normalized = path.toString()
                                                    .replace('\\', '/');
                            return normalized.endsWith(".java") && normalized.contains("/src/main/java/")
                                    && !normalized.contains("/target/");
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
}
