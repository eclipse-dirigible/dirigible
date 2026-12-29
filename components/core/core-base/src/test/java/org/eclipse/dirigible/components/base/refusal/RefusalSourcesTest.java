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
            Map.entry("ExtensionModuleScriptEndpoint.java", "a module script request a page's loader makes - developer-facing"),
            Map.entry("RepositoryEndpoint.java", "the IDE editors' repository API (/services/core/repository, ADMINISTRATOR / OPERATOR):"
                    + " its writes are made by editor-monaco and service-repository only, English by decision (#8793, #9540)"));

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
    private static final List<OutOfScopeForm> OUT_OF_SCOPE_FORMS = List.of(new OutOfScopeForm("ControllerInvoker.java",
            "cause.getMessage()",
            "the SDK's refusals of a generated application: their message IS the catalog sentence the SDK resolved (#7611, #8775, #9539)"),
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
                    "developer-facing: an unknown report column or operator, or a pattern on a number column - what only a hand-made"
                            + " request sends; a value that does not read as its type is a keyed refusal (#9542)"));

    /**
     * Files still answering a refusal in English, each with the issue that moves it to the catalog. An
     * entry whose file answers none any more fails the test, so the set can only shrink (#9157).
     */
    private static final Map<String, String> PENDING = Map.of();

    private static final String CATALOG =
            "components/resources/application-core/src/main/resources/META-INF/dirigible/application-core/i18n/";

    /**
     * A key and the English text after it, as arguments of any call - {@code Refusal.badRequest(KEY,
     * "text"}, {@code Refusal.conflict("key", "text"}, or a helper that passes them on, such as
     * {@code conflict(reason, "key", "text")} (#9540). Only a key of the platform's refusals counts.
     */
    private static final Pattern REFUSAL =
            Pattern.compile("[(,]\\s*(\"[^\"]+\"|[A-Z][A-Z0-9_]*)\\s*,\\s*\"([^\"\\\\]*(?:\\\\.[^\"\\\\]*)*)\"");

    /**
     * One character of a statement's arguments. A {@code ;} inside a string literal does not end the
     * statement: {@link #maskLiteralSemicolons} replaces it before the patterns run (#9540) - a linear
     * scan, where a pattern skipping literals recurses once per character and overflows the stack on a
     * long literal.
     */
    private static final String ARGUMENTS = "[^;]";

    /** {@code static final String NAME = "value";} - a key held in a constant. */
    private static final Pattern CONSTANT = Pattern.compile("static\\s+final\\s+String\\s+([A-Z][A-Z0-9_]*)\\s*=\\s*\"([^\"]*)\"\\s*;");

    /**
     * A status exception: a 400 / 409 whose reason is a literal or a concatenation (it must be a
     * {@link Refusal}), or any whose reason reads an exception's {@code getMessage()}. A 403 / 404 /
     * 500 with a fixed sentence for a developer is not a refusal, and no person reads it.
     */
    private static final Pattern LITERAL_REASON =
            Pattern.compile("new\\s+(?:[\\w.]+\\.)?ResponseStatusException\\((" + ARGUMENTS + "*?)\\)\\s*;", Pattern.DOTALL);

    /**
     * A refusal answered as a body of its own: {@code ResponseEntity.badRequest()} or a
     * {@code status(...)} of 400 / 409, then {@code .body(...)} - group 1 is the body.
     */
    private static final Pattern REFUSAL_BODY =
            Pattern.compile(
                    "ResponseEntity\\s*\\.\\s*(?:badRequest\\(\\s*\\)|status\\(\\s*(?:HttpStatus\\.)?"
                            + "(?:BAD_REQUEST|CONFLICT|400|409)\\s*\\))" + ARGUMENTS + "*?\\.body\\((" + ARGUMENTS + "*)\\)\\s*;",
                    Pattern.DOTALL);

    /** Any body built from an exception's {@code getMessage()} - group 1 is the body. */
    private static final Pattern MESSAGE_BODY =
            Pattern.compile("\\.body\\((" + ARGUMENTS + "*?getMessage\\(\\)" + ARGUMENTS + "*)\\)\\s*;", Pattern.DOTALL);

    /** A refusal exception of the SDK built from text - group 1 is its arguments. */
    private static final Pattern REFUSAL_EXCEPTION =
            Pattern.compile("new\\s+(?:[\\w.]+\\.)?" + "(?:Validation|Conflict|DuplicateKey|DeleteRestriction|ConcurrentWrite)Exception\\(("
                    + ARGUMENTS + "*)\\)\\s*;", Pattern.DOTALL);

    /**
     * A string literal that is a sentence for a person - capitalised, or words with a space between -
     * rather than a key, a map entry's name or punctuation ({@code "field"}, {@code " ("}).
     */
    private static final Pattern SENTENCE = Pattern.compile("\"(?:[A-Z][^\"\\\\]*|[^\"\\\\]*[A-Za-z]\\s+[A-Za-z][^\"\\\\]*)\"");

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{?\\s*([\\w.]+)");

    private static final String PREFIX = "application-core:refusals.";

    /**
     * A refusal key in a string literal, with the namespace or without - group 1, up to the closing
     * quote, or up to a {@code ${} that builds the rest, or a {@code " +} that appends it.
     */
    private static final Pattern ASKED_REFUSAL_KEY =
            Pattern.compile("[\"'`](?:application-core:)?(refusals\\.[A-Za-z0-9_.]*)(?:[\"'`]|\\$\\{)");

    /** An i18next plural form's suffix. */
    private static final Pattern PLURAL_FORM = Pattern.compile("_(?:zero|one|two|few|many|other)$");

    /** A source file that may name a catalog key. */
    private static final Pattern KEY_SOURCE = Pattern.compile("\\.(?:java|js|mjs|ts|html|template)$");

    /** The language the code's default texts are written in. */
    private static final String DEFAULT_LOCALE = "en-US";

    @Test
    void everyRefusalSentenceIsInTheCatalogInEveryLanguage() {
        Path root = repositoryRoot();
        List<String> problems = new ArrayList<>();
        Map<String, String> used = refusalsInSources(root, problems);
        assertFalse(used.isEmpty(), "no refusal sentence found - the source pattern stopped matching");
        // Every shipped language, whichever locale folders there are (#9590); English is the one whose
        // text must equal the code's.
        List<String> locales = locales(root);
        assertTrue(locales.contains(DEFAULT_LOCALE) && locales.size() > 1,
                "the platform catalog's locale folders stopped being found: " + locales);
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

    /** #9540: the holes the guard had - each is caught now. */
    @Test
    void aSemicolonAVariableReasonAndEverySdkRefusalExceptionAreCaught() {
        assertCaught(
                "throw new ResponseStatusException(HttpStatus.CONFLICT, \"Read per tenant - select one first; the default has none\");");
        assertCaught("String message = format(\"Resource at {0} already exists\", path);\n"
                + "throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);");
        assertCaught("throw new DuplicateKeyException(\"A record with this code already exists\", cause);");
        assertCaught("throw new ConcurrentWriteException(\"The record was changed by another write\", failure);");
        assertCaught("throw new org.eclipse.dirigible.sdk.db.DeleteRestrictionException(\"Referenced by \" + count);");
        assertEquals(List.of(), violations("throw new ResponseStatusException(HttpStatus.BAD_REQUEST);", false),
                "no reason, nothing to read");
        assertEquals(List.of(), violations("throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, null, e);", false),
                "a fault without its text");
    }

    /** #9540: a key a helper passes on is held to the catalog, and one key has one English text. */
    @Test
    void aKeyPassedThroughAHelperIsCollectedAndOneKeyHasOneText() {
        List<String> problems = new ArrayList<>();
        Map<String, String> used = refusals(
                List.of("throw conflict(\"LAST_OWNER\", \"application-core:refusals.tenantUsers.lastOwner\", \"Keep one owner.\");",
                        "throw Refusal.conflict(\"application-core:refusals.cms.nameTaken\", \"The name is taken.\");",
                        "throw Refusal.conflict(\"application-core:refusals.cms.nameTaken\", \"That name is taken.\");"),
                problems);
        assertEquals("Keep one owner.", used.get("application-core:refusals.tenantUsers.lastOwner"));
        assertEquals(List.of("application-core:refusals.cms.nameTaken is passed as [The name is taken.] and as [That name is taken.]"),
                problems);
    }

    /**
     * #10004: the platform refusals carry no dead entry, as the shells' catalogs do not (#9458). Every
     * key of the default language's {@code refusals.json} is asked for by a main source - literally,
     * through the key its plural form is asked for by, or under a prefix a source builds keys from
     * ({@code "application-core:refusals.tenantUsers.outcome." + code}). Otherwise a renamed or removed
     * refusal stays translated in every language and nothing reads it.
     */
    @Test
    void everyPlatformRefusalKeyIsAskedFor() {
        Path root = repositoryRoot();
        Set<String> asked = new TreeSet<>();
        int scanned = 0;
        for (String tree : List.of("components", "modules")) {
            for (Path source : keySources(root.resolve(tree))) {
                asked.addAll(askedRefusalKeys(read(source)));
                scanned++;
            }
        }
        assertTrue(scanned > 1000, "only " + scanned + " sources scanned - the source walk stopped matching");
        assertTrue(asked.size() > 100, "only " + asked.size() + " refusal keys found asked for - the key pattern stopped matching");
        assertEquals(List.of(), unaskedRefusalKeys(catalog(root, DEFAULT_LOCALE).keySet(), asked),
                "refusal keys nothing asks for, literally or under a built prefix - remove them from every language's refusals.json");
    }

    /**
     * The check itself: a key asked for literally, with the namespace or without, through its plural
     * forms or under a built prefix is left alone, and a key nothing asks for is reported. A bare
     * {@code refusals.} is no prefix: it would ask for every key.
     */
    @Test
    void theUnaskedRefusalCheckCatchesAKeyNothingAsksFor() {
        Set<String> asked = askedRefusalKeys("""
                throw Refusal.conflict("application-core:refusals.cms.nameTaken", "The name is taken.");
                T('application-core:refusals.cms.count', 'Deleted {{count}}');
                messages.message("refusals.mcp.started", language);
                String key = "application-core:refusals.tenantUsers.outcome." + code;
                const PREFIX = 'application-core:refusals.';
                const reason = `application-core:refusals.bpm.reason.${code}`;
                """);
        assertEquals(Set.of("refusals.cms.nameTaken", "refusals.cms.count", "refusals.mcp.started", "refusals.tenantUsers.outcome.",
                "refusals.", "refusals.bpm.reason."), asked);
        Set<String> catalog = Set.of("cms.nameTaken", "cms.count_one", "cms.count_other", "mcp.started", "tenantUsers.outcome.LAST_OWNER",
                "bpm.reason.TIMEOUT", "cms.renamed");
        assertEquals(List.of("refusals.cms.renamed"), unaskedRefusalKeys(catalog, asked));
    }

    /**
     * The refusal keys a source asks for, each with the {@code refusals.} section and without the
     * namespace; a key a source builds is the prefix it builds it under, ending with a dot.
     */
    static Set<String> askedRefusalKeys(String content) {
        Set<String> asked = new TreeSet<>();
        Matcher matcher = ASKED_REFUSAL_KEY.matcher(content);
        while (matcher.find()) {
            asked.add(matcher.group(1));
        }
        return asked;
    }

    /**
     * The keys of the {@code refusals} section nothing asks for.
     *
     * @param catalog the section's keys, without the {@code refusals.} prefix
     * @param asked the keys and built prefixes the sources ask for, with it
     * @return each unasked key, with the prefix
     */
    static List<String> unaskedRefusalKeys(Set<String> catalog, Set<String> asked) {
        List<String> prefixes = asked.stream()
                                     .filter(key -> key.endsWith(".") && key.indexOf('.') < key.length() - 1)
                                     .toList();
        return catalog.stream()
                      .map(key -> "refusals." + key)
                      .filter(key -> !asked.contains(key) && !asked.contains(PLURAL_FORM.matcher(key)
                                                                                        .replaceFirst("")))
                      .filter(key -> prefixes.stream()
                                             .noneMatch(key::startsWith))
                      .sorted()
                      .toList();
    }

    /** The main sources that may name a catalog key: Java, the shells' scripts and pages, templates. */
    private static List<Path> keySources(Path tree) {
        if (!Files.isDirectory(tree)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(tree)) {
            return files.filter(Files::isRegularFile)
                        .filter(path -> {
                            String normalized = path.toString()
                                                    .replace('\\', '/');
                            return normalized.contains("/src/main/") && !normalized.contains("/target/")
                                    && !normalized.contains("/node_modules/") && !normalized.contains("/i18n/")
                                    && KEY_SOURCE.matcher(normalized)
                                                 .find();
                        })
                        .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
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
     * <li>an SDK {@code ValidationException} / {@code ConflictException} /
     * {@code DuplicateKeyException} / {@code DeleteRestrictionException} /
     * {@code ConcurrentWriteException} built from a sentence.</li>
     * </ul>
     *
     * @param content the source
     * @param staff whether the source serves a staff shell, whose 500s carry the failure's text
     * @return the violations, one per line
     */
    static List<Violation> violations(String source, boolean staff) {
        String content = maskLiteralSemicolons(source);
        Map<Integer, String> found = new TreeMap<>();
        Matcher status = LITERAL_REASON.matcher(content);
        while (status.find()) {
            String arguments = status.group(1);
            String[] parts = arguments.split(",", 2);
            String reason = parts.length > 1 ? parts[1].trim() : "";
            boolean refusalStatus = parts[0].contains("BAD_REQUEST") || parts[0].contains("CONFLICT");
            // Any reason at all - a literal, a variable, a helper's text: a 400 / 409 a person reads is a
            // Refusal with a catalog key (#9540).
            boolean reasoned = !reason.isEmpty() && !reason.startsWith("null");
            boolean staffFailure = staff && parts[0].contains("INTERNAL_SERVER_ERROR");
            if (refusalStatus && reasoned || arguments.contains("getMessage()") && !staffFailure) {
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

    /**
     * What a masked semicolon reads as - a full-width one, so the text a violation quotes still reads.
     */
    private static final char MASKED_SEMICOLON = '\uFF1B';

    /**
     * The source with every {@code ;} inside a string literal or text block replaced by a full-width
     * one, so a statement ends at its own {@code ;} only. Comments and char literals are skipped, and
     * the length - so every line number - is kept.
     */
    static String maskLiteralSemicolons(String source) {
        StringBuilder out = new StringBuilder(source);
        int length = source.length();
        int i = 0;
        while (i < length) {
            char c = source.charAt(i);
            if (source.startsWith("//", i)) {
                i = indexOrEnd(source, "\n", i);
            } else if (source.startsWith("/*", i)) {
                i = indexOrEnd(source, "*/", i + 2) + 2;
            } else if (source.startsWith("\"\"\"", i)) {
                int end = indexOrEnd(source, "\"\"\"", i + 3);
                mask(out, i + 3, end);
                i = end + 3;
            } else if (c == '"' || c == '\'') {
                int j = i + 1;
                while (j < length && source.charAt(j) != c && source.charAt(j) != '\n') {
                    j += source.charAt(j) == '\\' ? 2 : 1;
                }
                if (c == '"') {
                    mask(out, i + 1, Math.min(j, length));
                }
                i = j + 1;
            } else {
                i++;
            }
        }
        return out.toString();
    }

    private static void mask(StringBuilder out, int from, int to) {
        for (int k = from; k < to; k++) {
            if (out.charAt(k) == ';') {
                out.setCharAt(k, MASKED_SEMICOLON);
            }
        }
    }

    private static int indexOrEnd(String source, String token, int from) {
        int index = source.indexOf(token, from);
        return index < 0 ? source.length() : index;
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

    /**
     * Every refusal key the sources name, with the English text the code passes; a key passed with two
     * different texts is a problem, since the catalog holds one (#9540).
     */
    private static Map<String, String> refusalsInSources(Path root, List<String> problems) {
        List<String> contents = new ArrayList<>();
        for (String tree : List.of("components", "modules")) {
            for (Path source : mainSources(root.resolve(tree))) {
                contents.add(read(source));
            }
        }
        return refusals(contents, problems);
    }

    /** The refusal keys the given sources name, with their English text. */
    static Map<String, String> refusals(List<String> contents, List<String> problems) {
        Map<String, String> used = new TreeMap<>();
        for (String content : contents) {
            Map<String, String> constants = new HashMap<>();
            Matcher constant = CONSTANT.matcher(content);
            while (constant.find()) {
                constants.put(constant.group(1), constant.group(2));
            }
            Matcher refusal = REFUSAL.matcher(content);
            // Resumed after the first argument, not after the match: in conflict(reason, "key", "text")
            // the pair is the second and third argument (#9540).
            for (int from = 0; refusal.find(from); from = refusal.end(1)) {
                String token = refusal.group(1);
                String key = token.startsWith("\"") ? token.substring(1, token.length() - 1) : constants.get(token);
                if (key != null && key.startsWith(PREFIX)) {
                    String text = refusal.group(2);
                    String earlier = used.putIfAbsent(key, text);
                    if (earlier != null && !earlier.equals(text)) {
                        problems.add(key + " is passed as [" + earlier + "] and as [" + text + "]");
                    }
                }
            }
        }
        return used;
    }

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
