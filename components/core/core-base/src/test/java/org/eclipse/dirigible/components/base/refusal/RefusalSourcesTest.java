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
import static org.junit.jupiter.api.Assertions.assertTrue;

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
 * catalog in every language, word for word in the default one, and no module answers a refusal with
 * an English literal or an exception's message - every module and Java template, what is left out
 * of the rule listed with its reason (#9157).
 */
class RefusalSourcesTest {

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

    /**
     * Out of the rule by decision (conventions.md, "A refusal a person reads"), each with its reason: a
     * path prefix or a file name. An addition here is a reviewed decision, not silence (#9157).
     */
    private static final Map<String, String> OUT_OF_SCOPE = Map.ofEntries(
            Map.entry("components/ide/", "the IDE is English by decision and shows a failure's real cause (#8793, #9121)"),
            Map.entry("components/core/core-tenants-provisioning/", "machine-facing: the tenant provisioning API"),
            Map.entry("components/core/core-tenants-clients/", "machine-facing: the integration clients API"),
            Map.entry("components/core/core-tenants-webhooks/", "machine-facing: webhooks"),
            Map.entry("TenantUserReplicaService.java", "machine-facing: the provisioning system's user snapshot sync"),
            Map.entry("TenantExportProvisioningEndpoint.java",
                    "machine-facing: the tenant provisioning API's export of a named tenant (#9508)"),
            Map.entry("TenantExportProvisioningService.java",
                    "machine-facing: the tenant provisioning API's export of a named tenant (#9508)"),
            Map.entry("TenantImportProvisioningEndpoint.java", "machine-facing: the tenant provisioning API's tenant import (#9509)"),
            Map.entry("TenantImportProvisioningService.java", "machine-facing: the tenant provisioning API's tenant import (#9509)"),
            Map.entry("TenantImportService.java",
                    "machine-facing: the tenant import's rows, answered by the tenant provisioning API alone (#9509)"),
            Map.entry("TenantEndpoint.java", "the IDE's Security perspective - its tenants view (view-security)"),
            Map.entry("UserService.java", "the IDE's Security perspective - its users dialog (view-security)"),
            Map.entry("ClientRegistrationEndpoint.java", "the IDE's Security perspective - its client registrations view (view-security)"),
            Map.entry("DependenciesEndpoint.java", "the IDE's Dependencies view (view-dependencies)"),
            Map.entry("DataSourceEndpoint.java", "the IDE's Databases view (view-databases)"),
            Map.entry("RequiredFields.java", "the IDE endpoints' required-field check - the four above are its only callers"),
            Map.entry("ExtensionModuleScriptEndpoint.java", "a module script request a page's loader makes - developer-facing"));

    /**
     * An IDE endpoint, English by decision wherever its module lives: mapped under
     * {@code /services/ide/} or as an IDE view's backend ({@code /services/js/view-...}).
     */
    private static final Pattern IDE_MAPPING =
            Pattern.compile("@RequestMapping\\(\\s*(?:BaseEndpoint\\.PREFIX_ENDPOINT_IDE|\"/services/ide/|\"/services/js/view-)");

    /** Developer-facing, by conventions.md: the generated controller's filter syntax and multipart. */
    private static final String DEVELOPER_FACING =
            "developer-facing: the generated controller's filter syntax and multipart (conventions.md)";

    /** Out of the rule by decision, one form of one file each, with the reason. */
    private static final List<OutOfScopeForm> OUT_OF_SCOPE_FORMS = List.of(
            new OutOfScopeForm("ControllerInvoker.java", "cause.getMessage()",
                    "the SDK's refusals of a generated application: their message IS the catalog sentence the SDK resolved (#7611, #8775)"),
            new OutOfScopeForm("TenantUsersExceptionHandler.java", "ex.getMessage(), ex.reason()",
                    "the tenant users endpoints' statuses that are no refusal (403, 404, 5xx): the Owner's page shows a sentence of its"
                            + " own and reads only the reason (#9093)"),
            new OutOfScopeForm("ShellBootstrapEndpoint.java", "NOT_FOUND, e.getMessage()",
                    "the shells' locale loader asked for a language no locale stands for (#8159) - read by code, not by a person"),
            new OutOfScopeForm("EntityController.java.template", "multipart/form-data", DEVELOPER_FACING),
            new OutOfScopeForm("EntityController.java.template", "\"Invalid \" + key", DEVELOPER_FACING),
            new OutOfScopeForm("EntityController.java.template", "Invalid filter condition", DEVELOPER_FACING),
            new OutOfScopeForm("EntityController.java.template", "IN value must be a list", DEVELOPER_FACING),
            new OutOfScopeForm("EntityController.java.template", "Unsupported operator", DEVELOPER_FACING),
            new OutOfScopeForm("EntityController.java.template", "CONTAINS needs a text field", DEVELOPER_FACING),
            new OutOfScopeForm("EntityController.java.template", "Unknown filter field", DEVELOPER_FACING),
            new OutOfScopeForm("reportFileEntity.java.template", "e.getMessage()",
                    "developer-facing: a report parameter's syntax (conventions.md)"),
            new OutOfScopeForm("Export.java.template", "ex.getMessage()",
                    "developer-facing: a report source's parameter, refused by the report's own repository (conventions.md)"));

    /**
     * Files still answering a refusal in English, each with the issue that moves it to the catalog. An
     * entry whose file answers none any more fails the test, so the set can only shrink (#9157).
     */
    private static final Map<String, String> PENDING = Map.of();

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
    private static final Pattern LITERAL_REASON =
            Pattern.compile("new\\s+(?:[\\w.]+\\.)?ResponseStatusException\\(([^;]*?)\\)\\s*;", Pattern.DOTALL);

    /**
     * A refusal answered as a body of its own: {@code ResponseEntity.badRequest()} or a
     * {@code status(...)} of 400 / 409, then {@code .body(...)} - group 1 is the body.
     */
    private static final Pattern REFUSAL_BODY =
            Pattern.compile("ResponseEntity\\s*\\.\\s*(?:badRequest\\(\\s*\\)|status\\(\\s*(?:HttpStatus\\.)?"
                    + "(?:BAD_REQUEST|CONFLICT|400|409)\\s*\\))[^;]*?\\.body\\(([^;]*)\\)\\s*;", Pattern.DOTALL);

    /** Any body built from an exception's {@code getMessage()} - group 1 is the body. */
    private static final Pattern MESSAGE_BODY = Pattern.compile("\\.body\\(([^;]*?getMessage\\(\\)[^;]*)\\)\\s*;", Pattern.DOTALL);

    /** A refusal exception of the SDK built from text - group 1 is its arguments. */
    private static final Pattern REFUSAL_EXCEPTION =
            Pattern.compile("new\\s+(?:[\\w.]+\\.)?(?:Validation|Conflict)Exception\\(([^;]*)\\)\\s*;", Pattern.DOTALL);

    /**
     * A string literal that is a sentence for a person - capitalised, or words with a space between -
     * rather than a key, a map entry's name or punctuation ({@code "field"}, {@code " ("}).
     */
    private static final Pattern SENTENCE = Pattern.compile("\"(?:[A-Z][^\"\\\\]*|[^\"\\\\]*[A-Za-z]\\s+[A-Za-z][^\"\\\\]*)\"");

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{?\\s*([\\w.]+)");

    private static final String PREFIX = "application-core:refusals.";

    /** The language the code's default texts are written in. */
    private static final String DEFAULT_LOCALE = "en-US";

    @Test
    void everyRefusalSentenceIsInTheCatalogInEveryLanguage() {
        Path root = repositoryRoot();
        Map<String, String> used = refusalsInSources(root);
        assertFalse(used.isEmpty(), "no refusal sentence found - the source pattern stopped matching");
        // Every shipped language, whichever locale folders there are (#9590); English is the one whose
        // text must equal the code's.
        List<String> locales = locales(root);
        assertTrue(locales.contains(DEFAULT_LOCALE) && locales.size() > 1,
                "the platform catalog's locale folders stopped being found: " + locales);
        List<String> problems = new ArrayList<>();
        for (String locale : locales) {
            Map<String, String> catalog = catalog(root, locale);
            used.forEach((key, text) -> {
                String path = key.substring(PREFIX.length());
                String translated = catalog.getOrDefault(path, catalog.get(path + "_other"));
                if (translated == null) {
                    problems.add(locale + ": " + key + " missing");
                } else if (DEFAULT_LOCALE.equals(locale) && catalog.get(path) != null && !catalog.get(path)
                                                                                                 .equals(unescape(text))) {
                    problems.add(locale + ": " + key + " reads [" + catalog.get(path) + "], the code's [" + unescape(text) + "]");
                } else if (!placeholders(translated).equals(placeholders(unescape(text)))) {
                    problems.add(locale + ": " + key + " placeholders " + placeholders(translated) + " != " + placeholders(unescape(text)));
                }
            });
        }
        assertEquals(List.of(), problems, "refusal sentences out of step with the platform catalog");
    }

    @Test
    void noModuleAnswersARefusalWithALiteralOrAnExceptionsText() {
        Path root = repositoryRoot();
        List<String> problems = new ArrayList<>();
        Set<String> pendingSeen = new TreeSet<>();
        int scanned = 0;
        for (String tree : List.of("components", "modules")) {
            for (Path source : refusalSources(root.resolve(tree))) {
                String relative = root.relativize(source)
                                      .toString()
                                      .replace('\\', '/');
                String file = source.getFileName()
                                    .toString();
                String content = read(source);
                if (outOfScope(relative, file) || IDE_MAPPING.matcher(content)
                                                             .find()) {
                    continue;
                }
                scanned++;
                for (Violation violation : violations(content, isStaff(relative, file))) {
                    if (PENDING.containsKey(file)) {
                        pendingSeen.add(file);
                    } else if (OUT_OF_SCOPE_FORMS.stream()
                                                 .noneMatch(form -> form.covers(file, violation.text()))) {
                        problems.add(relative + ":" + violation.line() + " " + violation.text());
                    }
                }
            }
        }
        assertTrue(scanned > 500, "only " + scanned + " sources scanned - the source walk stopped matching");
        PENDING.keySet()
               .stream()
               .filter(file -> !pendingSeen.contains(file))
               .forEach(file -> problems.add(
                       file + " answers no refusal in English any more - remove it from PENDING (" + PENDING.get(file) + ")"));
        assertEquals(List.of(), problems,
                "a refusal a person reads is a Refusal with a catalog key, and an exception's text reaches the body only in a staff"
                        + " shell's 500 (#8856, #9124, #9125, #9157)");
    }

    @Test
    void aSentenceInARefusalsBodyIsCaught() {
        assertCaught("ResponseEntity.badRequest()\n        .body(\"The name is required\");");
        assertCaught(
                "ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(\"error\", \"Required '\" + input + \"'\", \"field\", input));");
        assertEquals(List.of(), violations("ResponseEntity.badRequest().body(Map.of(\"field\", input));", false),
                "a map entry's name is no sentence");
    }

    @Test
    void anExceptionsTextInABodyIsCaughtButARefusalsKeyedMessageIsNot() {
        assertCaught("return ResponseEntity.ok().body(Map.of(\"error\", e.getMessage()));");
        assertEquals(List.of(),
                violations(
                        "return ResponseEntity.status(409).body(RefusalBody.of(HttpStatus.CONFLICT, ex.getMessage(), ex.getMessageKey()));",
                        false));
        assertEquals(List.of(),
                violations("return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(\"Export failed: \" + e.getMessage());",
                        true),
                "a staff shell's 500 carries the failure's text");
    }

    @Test
    void aStatusExceptionSpanningLinesIsCaught() {
        assertCaught("throw new ResponseStatusException(\n        HttpStatus.BAD_REQUEST,\n        \"Unknown tenant [\" + id + \"]\");");
        assertCaught("throw new ResponseStatusException(HttpStatus.NOT_FOUND, ex.getMessage(), ex);");
        assertCaught("throw new org.springframework.web.server.ResponseStatusException(HttpStatus.CONFLICT, \"Locked \" + id);");
        assertEquals(List.of(), violations("throw new ResponseStatusException(HttpStatus.NOT_FOUND, \"No such file\");", false),
                "a 404 is no refusal");
    }

    @Test
    void aJavaTemplatesRefusalIsCaught() {
        assertEquals(1, violations("throw new ValidationException(\"The name of a ${entity} is required\");", false).size());
        assertEquals(1, violations("throw new ConflictException(\n    \"Locked: \" + ${name});", false).size());
        assertEquals(1,
                violations("throw new org.eclipse.dirigible.sdk.db.ValidationException(\"The ${property} is required\");", false).size(),
                "a fully qualified exception, as the templates write it");
        assertEquals(List.of(), violations("throw new ValidationException(refusal + \" (\" + rows + \")\", key, params);", false),
                "punctuation glued to a catalog sentence is no sentence");
    }

    private static void assertCaught(String code) {
        assertEquals(1, violations(code, false).size(), "not caught: " + code);
    }

    /** A refusal in English, or an exception's text in a body, found in one source. */
    record Violation(int line, String text) {
    }

    /** One form of one file the rule leaves alone, with the reason. */
    record OutOfScopeForm(String file, String fragment, String reason) {

        boolean covers(String name, String text) {
            return file.equals(name) && text.contains(fragment);
        }
    }

    /**
     * The refusals of one source that a person would read in English or with an exception's text:
     * <ul>
     * <li>a {@code ResponseStatusException} of 400 / 409 whose reason is a literal or concatenation, or
     * any whose reason reads {@code getMessage()} - but a staff shell's 500;</li>
     * <li>a 400 / 409 {@code ResponseEntity} body carrying a sentence or an exception's text;</li>
     * <li>any body built from {@code getMessage()} - but a keyed refusal's or a staff shell's 500;</li>
     * <li>an SDK {@code ValidationException} / {@code ConflictException} built from a sentence.</li>
     * </ul>
     *
     * @param content the source
     * @param staff whether the source serves a staff shell, whose 500s carry the failure's text
     * @return the violations, one per line
     */
    static List<Violation> violations(String content, boolean staff) {
        Map<Integer, String> found = new TreeMap<>();
        Matcher status = LITERAL_REASON.matcher(content);
        while (status.find()) {
            String arguments = status.group(1);
            String[] parts = arguments.split(",", 2);
            String reason = parts.length > 1 ? parts[1].trim() : "";
            boolean refusalStatus = parts[0].contains("BAD_REQUEST") || parts[0].contains("CONFLICT");
            boolean literal = reason.startsWith("\"") || reason.contains("+ \"");
            boolean staffFailure = staff && parts[0].contains("INTERNAL_SERVER_ERROR");
            if (refusalStatus && literal || arguments.contains("getMessage()") && !staffFailure) {
                found.putIfAbsent(line(content, status.start()), compact(arguments));
            }
        }
        Matcher body = REFUSAL_BODY.matcher(content);
        while (body.find()) {
            String text = body.group(1);
            if (SENTENCE.matcher(text)
                        .find()
                    || text.contains("getMessage()") && !text.contains("getMessageKey()")) {
                found.putIfAbsent(line(content, body.start()), compact(text));
            }
        }
        Matcher message = MESSAGE_BODY.matcher(content);
        while (message.find()) {
            String text = message.group(1);
            String statement = content.substring(Math.max(0, content.lastIndexOf(';', message.start()) + 1), message.end());
            boolean staffFailure = staff && statement.contains("INTERNAL_SERVER_ERROR");
            if (!text.contains("getMessageKey()") && !staffFailure) {
                found.putIfAbsent(line(content, message.start()), compact(text));
            }
        }
        Matcher exception = REFUSAL_EXCEPTION.matcher(content);
        while (exception.find()) {
            String first = exception.group(1)
                                    .split(",", 2)[0];
            if (SENTENCE.matcher(first)
                        .find()) {
                found.putIfAbsent(line(content, exception.start()), compact(exception.group(1)));
            }
        }
        List<Violation> violations = new ArrayList<>();
        found.forEach((line, text) -> violations.add(new Violation(line, text)));
        return violations;
    }

    private static boolean outOfScope(String relative, String file) {
        return OUT_OF_SCOPE.keySet()
                           .stream()
                           .anyMatch(scope -> scope.endsWith("/") ? relative.startsWith(scope) : scope.equals(file));
    }

    private static boolean isStaff(String relative, String file) {
        return STAFF_MODULES.stream()
                            .anyMatch(module -> relative.startsWith("components/" + module + "/"))
                || STAFF_SOURCES.contains(file);
    }

    private static String compact(String text) {
        return text.replaceAll("\\s+", " ")
                   .trim();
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
    /** The platform catalog's locale folders that carry a {@code refusals.json}, by name. */
    private static List<String> locales(Path root) {
        try (Stream<Path> folders = Files.list(root.resolve(CATALOG))) {
            return folders.filter(folder -> Files.isRegularFile(folder.resolve("refusals.json")))
                          .map(folder -> folder.getFileName()
                                               .toString())
                          .sorted()
                          .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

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

    /** Production Java sources and the Java templates generated code is rendered from. */
    private static List<Path> refusalSources(Path tree) {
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
