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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.graalvm.polyglot.Context;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Every UI label key the generated pages and the shells ask for exists in every language the
 * platform ships (dirigible #7610).
 *
 * <p>
 * A missing key fails nowhere: {@code T(key, fallback)} renders the English fallback, so a page in
 * Bulgarian quietly shows "your step", "Save anyway" or "is waiting for you" in English and every
 * build stays green. Three keys were asked for by a template and existed in no catalog at all, and
 * a whole dialog asked for un-namespaced keys no catalog could ever hold. So this reads every
 * literal key out of the generated-application templates and the shells and requires it in:
 * <ul>
 * <li>the platform's shared chrome catalog, in every shipped language
 * ({@code application-core/i18n/<locale>/generated.json}), for a generated page's own key - a
 * module's catalog carries none of it (#8782), so this is the one place the key resolves;</li>
 * <li>the shell catalog in every shipped language, for an {@code application-core:} key.</li>
 * </ul>
 * The language files must also agree with each other key for key and placeholder for placeholder.
 * Then the shipped {@code i18n.js} is evaluated over the shipped Bulgarian catalogs to prove the
 * fallback is actually taken.
 */
class I18nKeyCoverageIT {

    private static final String DIRIGIBLE = "META-INF/dirigible/";

    private static final String CORE_I18N = DIRIGIBLE + "application-core/i18n/";

    /**
     * The platform catalog's section of the refusal sentences every model shares (#8775) - read by the
     * server, not a page's chrome.
     */
    private static final String SHARED_REFUSALS = "generated.checks.";

    /** The client SDK's package, whose classes define the refusal sentences (#10004). */
    private static final String SDK_PACKAGE = "org/eclipse/dirigible/sdk/";

    private static final String SDK_CLASSES = "classpath*:" + SDK_PACKAGE + "**/*.class";

    /**
     * The SDK classes that define refusal sentences today - field, delete, generate, record, event,
     * concurrent-write, import, export and field-value ones; fewer means the scan stopped finding them.
     */
    private static final int MIN_SENTENCE_CLASSES = 9;

    /**
     * A check message's placeholder: {@code {name}}, with the optional format the server's resolver
     * applies ({@code {name, lowercase}}) - a language that lower-cases a label mid-sentence writes it,
     * one that does not leaves it out.
     */
    private static final Pattern SINGLE_BRACE_PLACEHOLDER = Pattern.compile("(?<!\\{)\\{(\\w+)(?:\\s*,\\s*\\w+)?\\}(?!\\})");

    /**
     * The sections of a generated page's chrome keys - the ones {@code i18n.js} resolves through the
     * platform's shared {@code generated} catalog.
     */
    private static final Set<String> CHROME_SECTIONS = Set.of("aria", "state", "messages", "defaults");

    /** Where the form builder asks for its chrome keys (#8785). */
    private static final String FORM_TEMPLATES = "classpath*:" + DIRIGIBLE + "template-form-builder-harmonia/**/*.template";

    /** The application-core section holding the shared chrome. */
    private static final String GENERATED_SECTION = "generated.";

    /**
     * The tenant picker, a classpath static page of security-oauth2 rather than a registry resource.
     */
    private static final String TENANT_PICKER = "classpath*:static/tenant-selection.html";

    /** The consent page of an assistant's connection, a classpath static page of engine-mcp. */
    private static final String ASSISTANT_CONSENT = "classpath*:static/mcp-consent.html";

    /**
     * Where the keys are asked for: the generated-application templates, the shells, Home, the tenant
     * picker and the consent page of an assistant's connection.
     */
    private static final List<String> SOURCES = List.of("classpath*:" + DIRIGIBLE + "template-application-ui-harmonia-java/**/*.template",
            "classpath*:" + DIRIGIBLE + "template-application-ui-harmonia-java/**/*.js", FORM_TEMPLATES,
            "classpath*:" + DIRIGIBLE + "application-core/**/*.js", "classpath*:" + DIRIGIBLE + "application-core/**/*.html",
            "classpath*:" + DIRIGIBLE + "application/**/*.js", "classpath*:" + DIRIGIBLE + "application/**/*.html",
            "classpath*:" + DIRIGIBLE + "admin/**/*.js", "classpath*:" + DIRIGIBLE + "admin/**/*.html",
            "classpath*:" + DIRIGIBLE + "partner/**/*.js", "classpath*:" + DIRIGIBLE + "partner/**/*.html",
            "classpath*:" + DIRIGIBLE + "personal/**/*.js", "classpath*:" + DIRIGIBLE + "personal/**/*.html",
            "classpath*:" + DIRIGIBLE + "builder/**/*.js", "classpath*:" + DIRIGIBLE + "builder/**/*.html",
            "classpath*:" + DIRIGIBLE + "database/**/*.js", "classpath*:" + DIRIGIBLE + "database/**/*.html",
            "classpath*:" + DIRIGIBLE + "monitoring/**/*.js", "classpath*:" + DIRIGIBLE + "monitoring/**/*.html",
            "classpath*:" + DIRIGIBLE + "home/**/*.js", "classpath*:" + DIRIGIBLE + "home/**/*.html", TENANT_PICKER, ASSISTANT_CONSENT);

    /**
     * A generated page's own key: {@code T('$projectName:${tprefix}.<path>', ...)} with a literal path.
     */
    private static final Pattern GENERATED_KEY = Pattern.compile("\\bT\\(\\s*'\\$projectName:\\$\\{tprefix\\}\\.([A-Za-z0-9_.]+)'");

    /** A shell key, wherever it is written: {@code 'application-core:<path>'}. */
    private static final Pattern CORE_KEY = Pattern.compile("['\"]application-core:([A-Za-z0-9_.]+)['\"]");

    /**
     * The shell stores' helpers ({@code $store.tenant.t('shell...')}) and the one they delegate to
     * ({@code App.utils.shellT('shell...')}) prefix {@code application-core:} themselves.
     */
    private static final Pattern SHELL_HELPER_KEY = Pattern.compile("(?<![\\w$])(?:t|shellT)\\(\\s*'(shell\\.[A-Za-z0-9_.]+)'");

    /**
     * A placeholder's name, with or without the format a language applies to its value
     * ({@code name, lowercase}) - the format is the translation's business, the name is the contract.
     */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*(\\w+)\\s*(?:,[^}]*)?\\}\\}");

    /** The generated-application templates, whose {@code T(key, fallback)} pairs must agree. */
    private static final String HARMONIA_TEMPLATES = "classpath*:" + DIRIGIBLE + "template-application-ui-harmonia-java/**/*.template";

    /**
     * The fewest keys with a fallback the generated pages, the shared chrome and monitoring each have.
     */
    private static final int MANY_KEYS = 11;

    /** The Builder shell, whose {@code T(key, fallback)} pairs and catalogs must agree (#9152). */
    private static final List<String> BUILDER_SOURCES =
            List.of("classpath*:" + DIRIGIBLE + "builder/**/*.html", "classpath*:" + DIRIGIBLE + "builder/**/*.js");

    /**
     * A key of a shell's own namespace, wherever it is written: {@code '<namespace>:<path>'} - a
     * {@code monitoring:}, {@code database:}, {@code builder:} key (#9157).
     */
    private static final Pattern NAMESPACED_KEY = Pattern.compile("['\"]([a-z][a-z-]*):([A-Za-z0-9_.]+)['\"]");

    /** The namespace the shells share, which {@link #everyShellKeyShipsInEveryLanguage()} guards. */
    private static final String CORE_NAMESPACE = "application-core";

    /**
     * How an SDK constant names a platform catalog key in full, rather than under the shared checks.
     */
    private static final String CORE_KEY_PREFIX = CORE_NAMESPACE + ":";

    /** The application-core section the shells' own catalog, {@code shell.json}, holds. */
    private static final String SHELL_SECTION = "shell.";

    /**
     * A key prefix built in a template literal, {@code `<namespace>:<prefix>.${...}`}: group 1 is the
     * namespace and the prefix with its trailing dot.
     */
    private static final Pattern TEMPLATE_PREFIX = Pattern.compile("`([a-z][a-z-]*:[A-Za-z0-9_.]+\\.)\\$\\{");

    /**
     * The Harmonia shells' own namespaces, each of which must be found asked for. The {@code documents}
     * and {@code inbox} catalogs belong to BlimpKit IDE perspectives, which are English by decision and
     * not scanned.
     */
    private static final Set<String> SHELL_NAMESPACES = Set.of("monitoring", "database", "builder");

    /** The monitoring shell, whose {@code T(key, fallback)} pairs must agree. */
    private static final List<String> MONITORING_SOURCES =
            List.of("classpath*:" + DIRIGIBLE + "monitoring/**/*.html", "classpath*:" + DIRIGIBLE + "monitoring/**/*.js");

    /**
     * A {@code T()} call with a literal key after the given prefix and a literal single-quoted
     * fallback: group 1 is the key path, group 2 the fallback as written.
     */
    private static final String KEYED_FALLBACK = "\\bT\\(\\s*'%s([A-Za-z0-9_.]+)'\\s*,\\s*'((?:[^'\\\\]|\\\\.)*)'";

    /**
     * A Velocity reference in a fallback ({@code ${entityLabel}}, {@code $label}) - a run-time value.
     */
    private static final Pattern VELOCITY_REFERENCE = Pattern.compile("\\$!?\\{[^}]*}|\\$!?[A-Za-z][\\w.]*");

    /** A JavaScript string escape a fallback may carry: a unicode escape or an escaped character. */
    private static final Pattern JS_ESCAPE = Pattern.compile("\\\\(?:u([0-9a-fA-F]{4})|(.))");

    /**
     * Keys whose fallbacks still disagree, each with the change that settles it. Remove an entry once
     * that change is merged - the test then guards the key like every other.
     */
    private static final Map<String, String> KNOWN_DRIFT = Map.of();

    /** The i18next build the shells load, from its webjar. */
    private static final String I18NEXT = "classpath*:META-INF/resources/webjars/i18next/*/dist/umd/i18next.min.js";

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * A reader that refuses a key declared twice in one object; a plain one keeps the last copy without
     * a word.
     */
    private static final ObjectMapper STRICT_JSON = JsonMapper.builder()
                                                              .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                                                              .build();

    /** Every catalog the platform ships, whichever module carries it. */
    private static final String EVERY_CATALOG = "classpath*:" + DIRIGIBLE + "*/i18n/**/*.json";

    /** An i18next that resolves {@code ns:path} keys in its active language, and formats nothing. */
    private static final String STUB_I18NEXT = """
            var i18next = {
              services: { formatter: { add: function () {} } },
              init: function (options) { this.resources = options.resources; this.language = options.lng; return Promise.resolve(); },
              lookup: function (key) {
                var colon = key.indexOf(':');
                var node = (this.resources[this.language] || {})[key.substring(0, colon)];
                var path = key.substring(colon + 1).split('.');
                for (var i = 0; i < path.length; i++) {
                  if (node === null || typeof node !== 'object') return undefined;
                  node = node[path[i]];
                }
                return typeof node === 'string' ? node : undefined;
              },
              exists: function (key) { return this.lookup(key) !== undefined; },
              t: function (key) { return this.lookup(key); }
            };
            """;

    /**
     * Fewer languages than this means the pattern stopped matching, not that a language was dropped.
     */
    private static final int MIN_LANGUAGES = 2;

    @Test
    void everyGeneratedPageKeyIsInTheSharedChrome() {
        Map<String, String> catalog = generatedChrome("en-US");
        Map<String, Set<String>> used = usedKeys(GENERATED_KEY);
        // A key built at run time ('...t.' + entity - the app's own entity names) is not a key, and one
        // of the `t` section (`t.appTitle`, #9495) is the model's own catalog that Generate writes.
        used.keySet()
            .removeIf(key -> key.isEmpty() || key.endsWith(".") || key.startsWith("t."));
        assertTrue(used.size() > 50, "only " + used.size() + " generated-page keys found - a source pattern stopped matching");
        List<String> missing = new ArrayList<>();
        used.forEach((key, files) -> {
            // a key asked for with a count resolves to its plural forms; `_other` is the one every language has
            if (!isChrome(key) || !catalog.containsKey(key) && !catalog.containsKey(key + "_other")) {
                missing.add(key + "  (used in " + files + ")");
            }
        });
        assertNoneMissing(
                "keys a generated page asks for that the en-US generated.json does not ship in a chrome section " + CHROME_SECTIONS,
                missing);
    }

    /**
     * The shared chrome carries no dead entries (#8780): every key in it is asked for by a generated
     * page or a shell, literally - no chrome key is built at run time. An entry nothing reads is still
     * translated, in every language, for nothing.
     */
    @Test
    void everySharedChromeKeyIsAskedFor() {
        Map<String, Set<String>> used = usedKeys(GENERATED_KEY);
        List<String> unused = new ArrayList<>();
        generatedChrome("en-US").keySet()
                                .stream()
                                // a plural form is asked for through its key, with a count (#9150)
                                .filter(key -> !used.containsKey(key) && !used.containsKey(PLURAL_FORM.matcher(key)
                                                                                                      .replaceFirst("")))
                                .filter(key -> !GENERATED_ALIASES.contains(key))
                                .forEach(key -> unused.add(GENERATED_SECTION + key));
        assertNoneMissing("keys of the shared chrome no generated page or shell asks for - remove them from every generated.json", unused);
    }

    /** An i18next plural form's suffix. */
    private static final Pattern PLURAL_FORM = Pattern.compile("_(?:zero|one|two|few|many|other)$");

    /**
     * Shared chrome keys no current template asks for, kept for the pages generated before their
     * sentence became one key (#9150): a generated page calls the key it was generated with until it is
     * regenerated, so removing one would turn an older application's text back to English.
     */
    private static final Set<String> GENERATED_ALIASES =
            Set.of("defaults.for", "messages.workflowWaiting", "messages.workflowEditing", "messages.workflowAssignedAt");

    @Test
    void theSharedChromeShipsInEveryLanguage() {
        Map<String, String> chrome = generatedChrome("en-US");
        List<String> problems = new ArrayList<>();
        chrome.keySet()
              .stream()
              .filter(key -> !isChrome(key))
              .forEach(key -> problems.add("en-US: " + GENERATED_SECTION + key + " is in no chrome section " + CHROME_SECTIONS
                      + ", so i18n.js never resolves it"));
        for (String locale : languages()) {
            Map<String, String> catalog = generatedChrome(locale);
            for (Map.Entry<String, String> entry : chrome.entrySet()) {
                String translated = catalog.get(entry.getKey());
                if (translated == null || translated.isBlank()) {
                    problems.add(locale + ": " + GENERATED_SECTION + entry.getKey() + " missing");
                } else if (!placeholders(translated).equals(placeholders(entry.getValue()))) {
                    problems.add(locale + ": " + GENERATED_SECTION + entry.getKey() + " placeholders " + placeholders(translated) + " != "
                            + placeholders(entry.getValue()));
                }
            }
            for (String key : catalog.keySet()) {
                if (!chrome.containsKey(key)) {
                    problems.add(locale + ": " + GENERATED_SECTION + key + " is not in the en-US generated.json");
                }
            }
        }
        assertNoneMissing("generated.json out of step with the en-US one", problems);
    }

    /**
     * dirigible #8775: the refusal sentences every model shares - a required value, a status move, a
     * locked record - are translated once, in the platform catalog a model's own catalog falls back to
     * on the server. Each sentence the SDK defines ships there in every language with the SDK's own
     * placeholders, and the default language's text is the SDK's, word for word. The sentences that
     * carry a {@code {count}} ship in their plural forms too (dirigible #8777), so no language reads
     * "record(s)".
     * <p>
     * The SDK classes are found, not listed (#10004): a hand-written list left {@code FieldValues}
     * unchecked.
     */
    @Test
    void everySharedRefusalSentenceShipsInEveryLanguage() {
        List<Class<?>> classes = sentenceClasses();
        assertTrue(classes.size() >= MIN_SENTENCE_CLASSES,
                "only " + classes.size() + " SDK classes with refusal sentences found - the class scan stopped matching: " + classes);
        List<String> problems = new ArrayList<>();
        Map<String, String> sdk = sdkSentences(classes, problems);
        Map<String, Map<String, String>> catalogs = new LinkedHashMap<>();
        for (String locale : languages()) {
            catalogs.put(locale, coreCatalog(locale));
        }
        problems.addAll(sentenceProblems(sdk, catalogs));
        catalogs.forEach((locale, catalog) -> catalog.keySet()
                                                     .stream()
                                                     .filter(key -> key.startsWith(SHARED_REFUSALS) && !sdk.containsKey(key))
                                                     .forEach(key -> problems.add(locale + ": " + key + " is no refusal the SDK raises")));
        assertNoneMissing("shared refusal sentences out of step with the SDK", problems);
    }

    /**
     * The check itself (#10004): a text that differs from the catalog's, a key a language lacks, a
     * {@code _one} form that differs from its constant and a text no key claims are each caught.
     */
    @Test
    void theSdkSentenceCheckCatchesADifferentTextAMissingLanguageAndADifferentPluralForm() {
        List<String> scan = new ArrayList<>();
        Map<String, String> sdk = sdkSentences(List.of(PlantedSentences.class), scan);
        assertEquals(List.of(PlantedSentences.class.getName() + ".STRAY_ONE_TEXT is the text of no _KEY"), scan);

        Map<String, Map<String, String>> catalogs = new LinkedHashMap<>();
        catalogs.put("en-US", Map.of(SHARED_REFUSALS + "planted", "The value of {name} isn't valid, sorry", "refusals.planted.counted",
                "{count} records", "refusals.planted.counted_one", "{count} records", "refusals.planted.counted_other", "{count} records"));
        catalogs.put("bg-BG", Map.of(SHARED_REFUSALS + "planted", "Стойността на {name} не е валидна", "refusals.planted.counted_one",
                "{count} запис", "refusals.planted.counted_other", "{count} записа"));
        assertEquals(List.of(
                "en-US: " + SHARED_REFUSALS
                        + "planted reads [The value of {name} isn't valid, sorry], the SDK's [The value of {name} isn't valid, please]",
                "en-US: refusals.planted.counted_one reads [{count} records], the SDK's [{count} record]",
                "bg-BG: refusals.planted.counted missing"), sentenceProblems(sdk, catalogs));
    }

    /** A planted SDK class for the check of the check, in both key shapes and with a plural form. */
    public static final class PlantedSentences {

        public static final String PLANTED_KEY = "planted";

        public static final String PLANTED_TEXT = "The value of {name} isn't valid, please";

        public static final String COUNTED_KEY = CORE_NAMESPACE + ":refusals.planted.counted";

        public static final String COUNTED_TEXT = "{count} records";

        public static final String COUNTED_ONE_TEXT = "{count} record";

        public static final String STRAY_ONE_TEXT = "{count} stray";

        private PlantedSentences() {}
    }

    /**
     * The SDK classes that declare a refusal sentence: a public {@code X_KEY} with its {@code X_TEXT}.
     * A class that fails to load is reported, not skipped, so it cannot drop out of the check unseen.
     */
    private static List<Class<?>> sentenceClasses() {
        List<Class<?>> classes = new ArrayList<>();
        List<String> unloadable = new ArrayList<>();
        for (Resource resource : resources(SDK_CLASSES)) {
            String path = url(resource);
            // The constant pool names every field, so a class without "_KEY" declares no sentence.
            if (path.contains("$") || !read(resource).contains("_KEY")) {
                continue;
            }
            String name = path.substring(path.indexOf(SDK_PACKAGE), path.length() - ".class".length())
                              .replace('/', '.');
            try {
                Class<?> type = Class.forName(name, false, I18nKeyCoverageIT.class.getClassLoader());
                if (!sentenceConstants(type).isEmpty()) {
                    classes.add(type);
                }
            } catch (ClassNotFoundException | LinkageError ex) {
                unloadable.add(name + ": " + ex);
            }
        }
        assertNoneMissing("SDK classes the sentence scan cannot load", unloadable);
        return classes;
    }

    /**
     * The sentences the given classes define, by catalog key: {@code X_KEY} with {@code X_TEXT}, where
     * a short key lies under the shared checks and a full {@code application-core:} key in the platform
     * catalog. A sentence with a count names its plural forms by convention: {@code X_ONE_TEXT} is the
     * {@code _one} form of {@code X_KEY} and {@code X_TEXT} its {@code _other}, or - when
     * {@code X_TEXT} reads without a count - {@code X_COUNT_ONE_TEXT} and {@code X_COUNT_TEXT} are. A
     * {@code _TEXT} no key claims is a problem, so a plural form outside the convention is not dropped
     * unseen. A {@code _KEY} without a {@code _TEXT} is no sentence and is left alone, unless it is a
     * catalog key.
     */
    static Map<String, String> sdkSentences(List<Class<?>> classes, List<String> problems) {
        Map<String, String> sentences = new TreeMap<>();
        for (Class<?> type : classes) {
            Map<String, String> constants = sentenceConstants(type);
            Set<String> texts = new TreeSet<>(constants.keySet());
            texts.removeIf(name -> !name.endsWith("_TEXT"));
            constants.forEach((name, key) -> {
                if (!name.endsWith("_KEY")) {
                    return;
                }
                String base = name.substring(0, name.length() - "_KEY".length());
                String text = constants.get(base + "_TEXT");
                if (text == null) {
                    if (key.startsWith(CORE_KEY_PREFIX)) {
                        problems.add(type.getName() + "." + name + " has no " + base + "_TEXT");
                    }
                    return;
                }
                String catalogKey = key.startsWith(CORE_KEY_PREFIX) ? key.substring(CORE_KEY_PREFIX.length()) : SHARED_REFUSALS + key;
                putSentence(sentences, catalogKey, text, type, problems);
                texts.remove(base + "_TEXT");
                for (String counted : List.of(base, base + "_COUNT")) {
                    String one = constants.get(counted + "_ONE_TEXT");
                    String other = constants.get(counted + "_TEXT");
                    if (one != null && other != null) {
                        putSentence(sentences, catalogKey + "_one", one, type, problems);
                        putSentence(sentences, catalogKey + "_other", other, type, problems);
                        texts.remove(counted + "_ONE_TEXT");
                        texts.remove(counted + "_TEXT");
                    }
                }
            });
            texts.forEach(name -> problems.add(type.getName() + "." + name + " is the text of no _KEY"));
        }
        return sentences;
    }

    private static void putSentence(Map<String, String> sentences, String key, String text, Class<?> type, List<String> problems) {
        String earlier = sentences.putIfAbsent(key, text);
        if (earlier != null && !earlier.equals(text)) {
            problems.add(key + " is [" + earlier + "] and, in " + type.getName() + ", [" + text + "]");
        }
    }

    /** A class's public static final String constants ending in {@code _KEY} or {@code _TEXT}. */
    private static Map<String, String> sentenceConstants(Class<?> type) {
        Map<String, String> constants = new TreeMap<>();
        for (Field field : type.getFields()) {
            int modifiers = field.getModifiers();
            String name = field.getName();
            if (Modifier.isStatic(modifiers) && Modifier.isFinal(modifiers) && field.getType() == String.class
                    && (name.endsWith("_KEY") || name.endsWith("_TEXT"))) {
                try {
                    constants.put(name, (String) field.get(null));
                } catch (IllegalAccessException ex) {
                    throw new IllegalStateException("Cannot read " + type.getName() + "." + name, ex);
                }
            }
        }
        boolean declaresSentence = constants.keySet()
                                            .stream()
                                            .anyMatch(name -> name.endsWith("_KEY")
                                                    && constants.containsKey(name.substring(0, name.length() - "_KEY".length()) + "_TEXT"));
        return declaresSentence ? constants : Map.of();
    }

    /**
     * The problems of the SDK's sentences against the catalogs: each ships in every language with the
     * SDK's placeholders, and the default language's text is the SDK's, word for word.
     *
     * @param sdk the sentences by catalog key
     * @param catalogs the application-core catalog per language, the default one ({@code en-US}) first
     * @return one line per problem
     */
    static List<String> sentenceProblems(Map<String, String> sdk, Map<String, Map<String, String>> catalogs) {
        List<String> problems = new ArrayList<>();
        catalogs.forEach((locale, catalog) -> sdk.forEach((key, text) -> {
            String translated = catalog.get(key);
            if (translated == null || translated.isBlank()) {
                problems.add(locale + ": " + key + " missing");
            } else if (!singleBracePlaceholders(translated).equals(singleBracePlaceholders(text))) {
                problems.add(locale + ": " + key + " placeholders " + singleBracePlaceholders(translated) + " != "
                        + singleBracePlaceholders(text));
            } else if ("en-US".equals(locale) && !translated.equals(text)) {
                problems.add(locale + ": " + key + " reads [" + translated + "], the SDK's [" + text + "]");
            }
        }));
        return problems;
    }

    /**
     * dirigible #8856: the platform's refusals - the {@code refusals} section of the application-core
     * catalog, which the server translates - ship in every language with the same {@code {name}}
     * placeholders, so no language drops a value the sentence names. {@code RefusalSourcesTest}
     * (core-base) holds the en-US text to the code's.
     */
    @Test
    void everyPlatformRefusalShipsInEveryLanguageWithItsPlaceholders() {
        Map<String, String> reference = coreCatalog("en-US");
        List<String> problems = new ArrayList<>();
        long refusals = reference.keySet()
                                 .stream()
                                 .filter(key -> key.startsWith("refusals."))
                                 .count();
        assertTrue(refusals > 0, "no platform refusal found - the catalog stopped loading");
        for (String locale : languages()) {
            Map<String, String> catalog = coreCatalog(locale);
            reference.forEach((key, text) -> {
                if (!key.startsWith("refusals.")) {
                    return;
                }
                String translated = catalog.get(key);
                if (translated == null || translated.isBlank()) {
                    problems.add(locale + ": " + key + " missing");
                } else if (!singleBracePlaceholders(translated).equals(singleBracePlaceholders(text))) {
                    problems.add(locale + ": " + key + " placeholders " + singleBracePlaceholders(translated) + " != "
                            + singleBracePlaceholders(text));
                }
            });
        }
        assertNoneMissing("platform refusals out of step across languages", problems);
    }

    private static Set<String> singleBracePlaceholders(String text) {
        Set<String> names = new TreeSet<>();
        Matcher matcher = SINGLE_BRACE_PLACEHOLDER.matcher(text);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    @Test
    void everyShellKeyShipsInEveryLanguage() {
        Map<String, Set<String>> used = usedKeys(CORE_KEY);
        usedKeys(SHELL_HELPER_KEY).forEach((key, files) -> used.computeIfAbsent(key, k -> new TreeSet<>())
                                                               .addAll(files));
        // A key built at run time ('application-core:' + key, '...error.' + code) is not a key.
        used.keySet()
            .removeIf(key -> key.isEmpty() || key.endsWith("."));
        assertTrue(used.size() > 150, "only " + used.size() + " shell keys found - a source pattern stopped matching");
        Map<String, Map<String, String>> catalogs = new LinkedHashMap<>();
        for (String locale : languages()) {
            catalogs.put(locale, coreCatalog(locale));
        }
        assertNoneMissing("shell keys missing from a shipped language", keyProblems(CORE_NAMESPACE, catalogs, used));
    }

    /**
     * Every key a shell, Home or the tenant picker asks for in a namespace of its own - every namespace
     * that ships a catalog, {@code monitoring:}, {@code database:}, {@code builder:} - is in every
     * language's catalog with the placeholders of its default text, and the catalogs of a namespace
     * carry the same keys (#9157). Before it only {@code application-core} and the Builder were looked
     * at, so a {@code monitoring:} key missing in Bulgarian read English and failed nothing.
     */
    @Test
    void everyShellNamespaceKeyShipsInEveryLanguage() {
        Map<String, Map<String, Set<String>>> used = usedNamespacedKeys();
        assertTrue(used.keySet()
                       .containsAll(SHELL_NAMESPACES),
                "the shells' namespaces found asked for: " + used.keySet() + " - a source pattern stopped matching");
        List<String> problems = new ArrayList<>();
        used.forEach((namespace, keys) -> {
            Map<String, Map<String, String>> catalogs = new LinkedHashMap<>();
            for (String locale : languages()) {
                catalogs.put(locale, namespaceCatalog(namespace, locale));
            }
            problems.addAll(keyProblems(namespace, catalogs, keys));
            Map<String, String> english = catalogs.get("en-US");
            catalogs.forEach((locale, catalog) -> {
                catalog.keySet()
                       .stream()
                       .filter(key -> !english.containsKey(key))
                       .forEach(key -> problems.add(locale + ": " + namespace + ":" + key + " is in no en-US catalog"));
                english.keySet()
                       .stream()
                       .filter(key -> !catalog.containsKey(key))
                       .forEach(key -> problems.add(locale + ": " + namespace + ":" + key + " missing"));
            });
        });
        assertNoneMissing("shell namespace keys out of step with a shipped language", problems);
    }

    /**
     * The check itself catches a key a language lacks and a translation whose placeholders differ - in
     * a shell's own namespace and in the one Home shares with every shell (#9157).
     */
    @ParameterizedTest
    @ValueSource(strings = {"monitoring", "database", "builder", CORE_NAMESPACE})
    void theKeyCheckCatchesAMissingTranslationAndADifferentPlaceholder(String namespace) {
        Map<String, Set<String>> used = Map.of("jobs.triggered", Set.of("home/index.html"));
        Map<String, Map<String, String>> missing = new LinkedHashMap<>();
        missing.put("en-US", Map.of("jobs.triggered", "Triggered {{name}}"));
        missing.put("bg-BG", Map.of());
        assertEquals(List.of("bg-BG: " + namespace + ":jobs.triggered missing  (used in [home/index.html])"),
                keyProblems(namespace, missing, used));

        Map<String, Map<String, String>> drifted = new LinkedHashMap<>();
        drifted.put("en-US", Map.of("jobs.triggered", "Triggered {{name}}"));
        drifted.put("bg-BG", Map.of("jobs.triggered", "Стартиран {{job}}"));
        assertEquals(List.of("bg-BG: " + namespace + ":jobs.triggered placeholders [job] != [name]  (used in [home/index.html])"),
                keyProblems(namespace, drifted, used));

        Map<String, Map<String, String>> plural = new LinkedHashMap<>();
        plural.put("en-US", Map.of("jobs.triggered_other", "Triggered {{count}}"));
        plural.put("bg-BG", Map.of("jobs.triggered_other", "Стартирани {{count}}"));
        assertEquals(List.of(), keyProblems(namespace, plural, used), "a key asked for with a count resolves to its _other form");
    }

    /**
     * The shells' catalogs carry no dead entries either (#9458): every key of the application-core
     * {@code shell.json} and of the {@code monitoring}, {@code database} and {@code builder} catalogs
     * is asked for, literally or under a prefix a source builds keys from
     * ({@code 'monitoring:issues.status.'
     * + status}, {@code const KEY = 'application-core:shell.capture.'}). Only the shared chrome used to
     * be held to the code, so 32 shell entries no page read were still translated in every language.
     */
    @Test
    void everyShellCatalogKeyIsAskedFor() {
        Map<String, Set<String>> asked = new TreeMap<>();
        Set<String> core = asked.computeIfAbsent(CORE_NAMESPACE, namespace -> new TreeSet<>());
        core.addAll(usedKeys(CORE_KEY).keySet());
        core.addAll(usedKeys(SHELL_HELPER_KEY).keySet());
        usedNamespacedKeys().forEach((namespace, keys) -> asked.computeIfAbsent(namespace, n -> new TreeSet<>())
                                                               .addAll(keys.keySet()));
        usedKeys(TEMPLATE_PREFIX).keySet()
                                 .forEach(key -> asked.computeIfAbsent(key.substring(0, key.indexOf(':')), n -> new TreeSet<>())
                                                      .add(key.substring(key.indexOf(':') + 1)));
        List<String> unused = new ArrayList<>();
        Set<String> shell = new TreeSet<>(coreCatalog("en-US").keySet());
        shell.removeIf(key -> !key.startsWith(SHELL_SECTION));
        unused.addAll(unaskedKeys(CORE_NAMESPACE, shell, asked.get(CORE_NAMESPACE)));
        for (String namespace : SHELL_NAMESPACES) {
            unused.addAll(unaskedKeys(namespace, namespaceCatalog(namespace, "en-US").keySet(), asked.getOrDefault(namespace, Set.of())));
        }
        assertNoneMissing("keys of a shell catalog nothing asks for, literally or under a built prefix - remove them from every language",
                unused);
    }

    /**
     * The check itself reports a key nothing asks for, and leaves alone a key asked for literally,
     * through its plural forms or under a built prefix.
     */
    @Test
    void theUnaskedKeyCheckCatchesAKeyNothingAsksFor() {
        Set<String> catalog = new TreeSet<>(Set.of("issues.status.OPEN", "jobs.count_one", "jobs.count_other", "jobs.title", "jobs.stale"));
        Set<String> asked = Set.of("issues.status.", "jobs.count", "jobs.title");
        assertEquals(List.of("monitoring:jobs.stale"), unaskedKeys("monitoring", catalog, asked));
    }

    /**
     * The keys of one namespace's catalog nothing asks for: neither the key itself, nor - for a plural
     * form - the key it is asked for by, nor a prefix ending with a dot that a source builds keys from.
     *
     * @param namespace the namespace, for the message
     * @param catalog the namespace's keys in the default language
     * @param asked the keys and the built prefixes the sources ask for
     * @return each unasked key, with its namespace
     */
    static List<String> unaskedKeys(String namespace, Set<String> catalog, Set<String> asked) {
        List<String> prefixes = asked.stream()
                                     .filter(key -> key.endsWith("."))
                                     .toList();
        return catalog.stream()
                      .filter(key -> !asked.contains(key) && !asked.contains(PLURAL_FORM.matcher(key)
                                                                                        .replaceFirst("")))
                      .filter(key -> prefixes.stream()
                                             .noneMatch(key::startsWith))
                      .map(key -> namespace + ":" + key)
                      .toList();
    }

    /**
     * The problems of one namespace's keys: each key the sources ask for literally must be in every
     * language - as itself or, asked for with a count, as its {@code _other} plural form - with the
     * placeholders of its default-language text. A key built at run time ends with a dot here and is
     * left alone.
     *
     * @param namespace the namespace
     * @param catalogs the namespace's catalog per language, the default one ({@code en-US}) first
     * @param used each key asked for, with the files asking for it
     * @return one line per problem
     */
    static List<String> keyProblems(String namespace, Map<String, Map<String, String>> catalogs, Map<String, Set<String>> used) {
        Map<String, String> english = catalogs.get("en-US");
        List<String> problems = new ArrayList<>();
        catalogs.forEach((locale, catalog) -> used.forEach((key, files) -> {
            if (key.isEmpty() || key.endsWith(".")) {
                return;
            }
            String text = catalog.getOrDefault(key, catalog.get(key + "_other"));
            String at = locale + ": " + namespace + ":" + key;
            if (text == null) {
                problems.add(at + " missing  (used in " + files + ")");
                return;
            }
            String reference = english.getOrDefault(key, english.get(key + "_other"));
            if (reference != null && !placeholders(text).equals(placeholders(reference))) {
                problems.add(at + " placeholders " + placeholders(text) + " != " + placeholders(reference) + "  (used in " + files + ")");
            }
        }));
        return problems;
    }

    /**
     * One home per word (#8783): the standalone report page used to carry its own copy of the generated
     * pages' chrome under {@code shell.report.*}, translated twice and already disagreeing in
     * Bulgarian. It now asks for the generated pages' keys, and no current template or shell file asks
     * for a {@code shell.report} word the generated catalog also has. The aliases kept for report pages
     * generated before the change are gone (#9458) - the applications in use are regenerated - and a
     * {@code shell.report} word another shell still reads beside its generated twin must read, in every
     * language, exactly what its generated key reads.
     */
    @Test
    void aReportWordHasOneHome() {
        Map<String, String> english = coreCatalog("en-US");
        Map<String, String> bulgarian = coreCatalog("bg-BG");
        Map<String, String> generatedKeyOf = new TreeMap<>();
        english.forEach((key, value) -> {
            if (key.startsWith("generated.")) {
                generatedKeyOf.putIfAbsent(value, key);
            }
        });
        Map<String, String> aliases = new TreeMap<>();
        english.forEach((key, value) -> {
            if (key.startsWith("shell.report.") && generatedKeyOf.containsKey(value)) {
                aliases.put(key, generatedKeyOf.get(value));
            }
        });
        List<String> problems = new ArrayList<>();
        aliases.forEach((alias, generated) -> {
            if (!Objects.equals(bulgarian.get(alias), bulgarian.get(generated))) {
                problems.add(alias + " reads \"" + bulgarian.get(alias) + "\" in bg-BG, " + generated + " \"" + bulgarian.get(generated)
                        + "\" - an alias must read what its generated key reads");
            }
        });
        Pattern aliasUse = Pattern.compile("shell\\.report\\.([A-Za-z]+)\\b");
        for (String location : List.of("classpath*:" + DIRIGIBLE + "template-application-ui-harmonia-java/**/*.template",
                "classpath*:" + DIRIGIBLE + "application-core/shell/**/*.js",
                "classpath*:" + DIRIGIBLE + "application-core/shell/**/*.html")) {
            for (Resource resource : resources(location)) {
                Matcher matcher = aliasUse.matcher(read(resource));
                while (matcher.find()) {
                    if (aliases.containsKey("shell.report." + matcher.group(1))) {
                        problems.add(url(resource) + " asks for shell.report." + matcher.group(1) + " - ask for "
                                + aliases.get("shell.report." + matcher.group(1)) + " instead");
                    }
                }
            }
        }
        assertNoneMissing("report words with a second home in the generated pages' catalog", problems);
    }

    /**
     * The report page and a generated list read the same Bulgarian word for the controls they share
     * (#8783): each page's own {@code T()} call for the word, as its template writes it, resolved over
     * the shipped Bulgarian catalogs.
     */
    @Test
    void theReportPageAndAGeneratedListReadTheSameWords() {
        String reportPage = read(DIRIGIBLE + "template-application-ui-harmonia-java/ui/perspective/report-file/index.html.template");
        String list = read(DIRIGIBLE + "template-application-ui-harmonia-java/ui/perspective/manage/list-view.html.template");
        Map<String, String> words =
                Map.of("Refresh", "Опресни", "Previous", "Предишна", "Next", "Следваща", "Choose date", "Избор на дата");
        try (Context context = loadI18n("bg", JSON.createObjectNode(), STUB_I18NEXT)) {
            words.forEach((english, bulgarian) -> {
                assertEquals(bulgarian, t(context, keyFor(reportPage, english, "orders:SalesByMonth-report."), english),
                        "the report page's " + english);
                assertEquals(bulgarian, t(context, keyFor(list, english, "orders:orders-model."), english),
                        "a generated list's " + english);
            });
        }
    }

    /**
     * The key of a page's first {@code T()} call for the given English word, with a module's namespace
     * and catalog prefix in place of the template's Velocity references.
     */
    private static String keyFor(String page, String english, String modulePrefix) {
        Matcher matcher = Pattern.compile("\\bT\\(\\s*'([^']+)'\\s*,\\s*'" + Pattern.quote(english) + "'")
                                 .matcher(page);
        assertTrue(matcher.find(), "the page asks for no '" + english + "'");
        return matcher.group(1)
                      .replace("$projectName:${tprefix}.", modulePrefix);
    }

    @Test
    void theShippedLanguagesAgreeKeyForKey() {
        List<String> locales = languages();
        Map<String, String> reference = coreCatalog(locales.get(0));
        List<String> problems = new ArrayList<>();
        for (String locale : locales.subList(1, locales.size())) {
            Map<String, String> catalog = coreCatalog(locale);
            for (Map.Entry<String, String> entry : reference.entrySet()) {
                String other = catalog.get(entry.getKey());
                if (other == null) {
                    problems.add(locale + ": " + entry.getKey() + " missing (present in " + locales.get(0) + ")");
                } else if (!placeholders(other).equals(placeholders(entry.getValue()))) {
                    problems.add(locale + ": " + entry.getKey() + " placeholders " + placeholders(other) + " != " + locales.get(0) + " "
                            + placeholders(entry.getValue()));
                }
            }
            for (String key : catalog.keySet()) {
                if (!reference.containsKey(key)) {
                    problems.add(locale + ": " + key + " is in no " + locales.get(0) + " catalog");
                }
            }
        }
        assertNoneMissing("application-core catalogs disagree across languages", problems);
    }

    /**
     * A catalog declares each key once. JSON keeps the last of two copies silently, so a copy edited in
     * one place and read from the other shows nowhere but on screen; {@code generated.json} carried
     * three such copies of {@code defaults} keys in both languages.
     */
    @Test
    void everyCatalogDeclaresEachKeyOnce() {
        List<Resource> catalogs = resources(EVERY_CATALOG);
        assertFalse(catalogs.isEmpty(), "no catalog found on the classpath: " + EVERY_CATALOG);
        List<String> problems = new ArrayList<>();
        for (Resource catalog : catalogs) {
            duplicateKey(read(catalog)).ifPresent(problem -> problems.add(pagePath(url(catalog)) + ": " + problem));
        }
        assertNoneMissing("catalog(s) declare a key twice", problems);
    }

    /** The duplicate check names a key declared twice, and says nothing of a catalog without one. */
    @Test
    void theDuplicateCheckCatchesARepeatedKey() {
        assertEquals(Optional.empty(), duplicateKey("{ \"defaults\": { \"week\": \"Week\", \"month\": \"Month\" } }"));
        String problem = duplicateKey("{ \"defaults\": { \"week\": \"Week\", \"month\": \"Month\", \"week\": \"Week\" } }").orElseThrow();
        assertTrue(problem.contains("\"week\""), problem);
    }

    /** The parser's message naming the first key the catalog declares twice in one object, if any. */
    private static Optional<String> duplicateKey(String catalog) {
        try {
            STRICT_JSON.readTree(catalog);
            return Optional.empty();
        } catch (StreamReadException ex) {
            return Optional.of(ex.getOriginalMessage());
        }
    }

    /**
     * One key, one meaning (#8779). The default language renders a {@code T()} call's baked fallback
     * and every other language the catalog's text for the key, so a key used with two fallbacks - the
     * Save button on {@code defaults.update}, whose catalog text is "Update" - reads one thing in
     * English and another in Bulgarian, and the translator translates a text no English user sees.
     * Every literal fallback must therefore equal the en-US catalog text of its key, placeholders
     * aside: a Velocity reference and an i18next placeholder are both a value filled in at run time.
     */
    @Test
    void everyKeyKeepsTheFallbackItsCatalogSays() {
        List<String> problems = new ArrayList<>();
        problems.addAll(fallbackDrift("generated:", List.of(HARMONIA_TEMPLATES), "\\$projectName:\\$\\{tprefix\\}\\.",
                generatedChrome("en-US"), MANY_KEYS));
        // every page that asks for a shell key: the templates, the shared runtime, each shell, Home and
        // the tenant picker
        problems.addAll(fallbackDrift("application-core:", SOURCES, "application-core:", coreCatalog("en-US"), MANY_KEYS));
        Map<String, String> monitoring = new TreeMap<>();
        for (Resource resource : resources("classpath*:" + DIRIGIBLE + "monitoring/i18n/en-US/*.json")) {
            monitoring.putAll(flatten(json(resource)));
        }
        assertFalse(monitoring.isEmpty(), "the monitoring shell's en-US catalog was not found");
        problems.addAll(fallbackDrift("monitoring:", MONITORING_SOURCES, "monitoring:", monitoring, MANY_KEYS));
        problems.addAll(fallbackDrift("builder:", BUILDER_SOURCES, "builder:", builderCatalog("en-US"), MANY_KEYS));
        // the form builder's chrome (#8785) - a handful of keys, so a smaller floor
        problems.addAll(fallbackDrift("form:", List.of(FORM_TEMPLATES), "\\$projectName:\\$\\{tprefix\\}\\.", generatedChrome("en-US"), 5));
        assertNoneMissing("keys whose fallback is not their en-US catalog text", problems);
    }

    /** The Builder shell's namespace of one language. */
    private static Map<String, String> builderCatalog(String locale) {
        Map<String, String> catalog = new TreeMap<>();
        for (Resource resource : resources("classpath*:" + DIRIGIBLE + "builder/i18n/" + locale + "/*.json")) {
            catalog.putAll(flatten(json(resource)));
        }
        assertFalse(catalog.isEmpty(), "the Builder shell's " + locale + " catalog was not found");
        return catalog;
    }

    /**
     * The drift of one namespace: a key written with two different fallbacks, or with one that is not
     * its catalog text. A key the catalog lacks is the coverage tests' business, not this one's. Fewer
     * keys with a fallback than {@code minimumKeys} means a source pattern stopped matching.
     */
    private static List<String> fallbackDrift(String namespace, List<String> sources, String keyPrefix, Map<String, String> catalog,
            int minimumKeys) {
        Pattern pattern = Pattern.compile(KEYED_FALLBACK.formatted(keyPrefix));
        Map<String, Map<String, Set<String>>> fallbacks = new TreeMap<>();
        for (String location : sources) {
            for (Resource resource : resources(location)) {
                String path = url(resource);
                if (path.contains("/i18n/")) {
                    continue;
                }
                Matcher matcher = pattern.matcher(read(resource));
                while (matcher.find()) {
                    fallbacks.computeIfAbsent(matcher.group(1), key -> new TreeMap<>())
                             .computeIfAbsent(unescape(matcher.group(2)), fallback -> new TreeSet<>())
                             .add(pagePath(path));
                }
            }
        }
        assertTrue(fallbacks.size() >= minimumKeys,
                "only " + fallbacks.size() + " " + namespace + " keys with a fallback found - a source pattern stopped matching");
        List<String> problems = new ArrayList<>();
        fallbacks.forEach((key, written) -> {
            String expected = catalog.get(key);
            Set<String> normalized = new TreeSet<>();
            written.keySet()
                   .forEach(fallback -> normalized.add(withoutValues(fallback)));
            if (expected != null && !KNOWN_DRIFT.containsKey(namespace + key) && !normalized.equals(Set.of(withoutValues(expected)))) {
                problems.add(namespace + key + " is \"" + expected + "\" in the en-US catalog but written as " + written);
            }
        });
        return problems;
    }

    /**
     * A fallback as the page reads it: the JavaScript escapes and the HTML attribute's {@code &amp;}
     * decoded.
     */
    private static String unescape(String fallback) {
        return JS_ESCAPE.matcher(fallback.replace("&amp;", "&"))
                        .replaceAll(escape -> Matcher.quoteReplacement(
                                escape.group(1) != null ? String.valueOf((char) HexFormat.fromHexDigits(escape.group(1)))
                                        : controlCharacter(escape.group(2))));
    }

    /** What a single-character escape stands for: a line break or a tab, else the character itself. */
    private static String controlCharacter(String escaped) {
        return switch (escaped) {
            case "n" -> "\n";
            case "t" -> "\t";
            default -> escaped;
        };
    }

    /**
     * A text with every run-time value - a Velocity reference or an i18next placeholder - reduced to
     * one token.
     */
    private static String withoutValues(String text) {
        return PLACEHOLDER.matcher(VELOCITY_REFERENCE.matcher(text)
                                                     .replaceAll("{{value}}"))
                          .replaceAll("{{value}}");
    }

    /**
     * A form-builder form whose module has no Bulgarian catalog reports its outcome in Bulgarian, from
     * the platform's copy of the chrome (#8785).
     */
    @Test
    void aFormInBulgarianFallsBackToThePlatformChrome() {
        try (Context context = loadI18n("bg", JSON.createObjectNode(), STUB_I18NEXT)) {
            assertEquals("Изпратено успешно.", t(context, "orders:ApproveOrder-form.messages.submitted", "Submitted successfully."));
            assertEquals("Изпращането е неуспешно.", t(context, "orders:ApproveOrder-form.messages.submitFailed", "Submit failed."));
            assertEquals("Неуспешно изпращане", t(context, "orders:ApproveOrder-form.messages.taskSubmitFailed", "Submit failed"));
            assertEquals("Избор на седмица", t(context, "orders:ApproveOrder-form.defaults.chooseWeek", "Choose week"));
        }
    }

    /**
     * A count reads in the language's own plural form - "1 ред" / "5 реда", never "5 ред(а)" - and a
     * sentence carries its name inside it rather than glued to its end (#9150), for a shell's key and
     * for a generated page's chrome alike.
     */
    @Test
    void aCountAndASentenceReadAsOneBulgarianSentence() {
        try (Context context = loadI18n("bg", JSON.createObjectNode(), read(resources(I18NEXT).get(0)))) {
            assertEquals("1 ред", context.eval("js", "T('application-core:shell.report.rows', '{{count}} row', { count: 1 })")
                                         .asString());
            assertEquals("5 реда", context.eval("js", "T('application-core:shell.report.rows', '{{count}} rows', { count: 5 })")
                                          .asString());
            assertEquals("1 запис", context.eval("js", "T('application-core:shell.admin.records', '{{count}} record', { count: 1 })")
                                           .asString());
            assertEquals("5 записа", context.eval("js", "T('application-core:shell.admin.records', '{{count}} records', { count: 5 })")
                                            .asString());
            assertEquals("Максимум 1 символ",
                    context.eval("js", "T('orders:orders-model.messages.maxLengthReached', 'Maximum {{count}} character', { count: 1 })")
                           .asString());
            assertEquals("Максимум 5 символа",
                    context.eval("js", "T('orders:orders-model.messages.maxLengthReached', 'Maximum {{count}} characters', { count: 5 })")
                           .asString());
            assertEquals("Спри да действаш като Иван",
                    context.eval("js", "T('application-core:shell.actAs.stopActing', 'Stop acting as {{name}}', { name: 'Иван' })")
                           .asString());
            assertEquals("Одобрение очаква вашето действие",
                    context.eval("js",
                            "T('orders:orders-model.messages.taskWaiting', '{{task}} is waiting for you', { task: 'Одобрение' })")
                           .asString());
        }
    }

    /**
     * The fallback is real: with the shipped Bulgarian catalogs loaded, a generated page's chrome key
     * its module never translated renders in Bulgarian, the module's own entry still wins, a model
     * label never borrows from the platform, and the warnings dialog's keys resolve.
     */
    @Test
    void aGeneratedPageInBulgarianFallsBackToThePlatformChrome() {
        ObjectNode moduleCatalog = JSON.createObjectNode();
        moduleCatalog.putObject("orders-model")
                     .putObject("messages")
                     .put("saved", "Записано от модула");
        try (Context context = loadI18n("bg", moduleCatalog, STUB_I18NEXT)) {
            assertEquals("очаква вашето действие", t(context, "orders:orders-model.messages.workflowWaiting", "is waiting for you"));
            assertEquals("Запази", t(context, "orders:orders-model.defaults.save", "Save"));
            assertEquals("Записано от модула", t(context, "orders:orders-model.messages.saved", "Saved"),
                    "the module's own translation must win over the platform's");
            assertEquals("Customer", t(context, "orders:orders-model.t.Customer", "Customer"),
                    "a model label has no platform translation to fall back to");
            assertEquals("Моля, потвърдете", t(context, "application-core:shell.warnings.title", "Please confirm"));
            assertEquals("Запази въпреки това", t(context, "application-core:shell.warnings.confirm", "Save anyway"));
        }
        try (Context context = loadI18n("en", moduleCatalog, STUB_I18NEXT)) {
            assertEquals("is waiting for you", t(context, "orders:orders-model.messages.workflowWaiting", "is waiting for you"),
                    "the default language renders the baked English");
        }
    }

    /**
     * An empty report names itself in the user's language (#8784): the sentence is handed the report's
     * translated label - the module's catalog entry - never its technical name. Evaluated over the real
     * i18next, which interpolates the name.
     */
    @Test
    void anEmptyReportInBulgarianNamesItselfByItsLabel() {
        ObjectNode moduleCatalog = JSON.createObjectNode();
        moduleCatalog.putObject("orders-model")
                     .putObject("t")
                     .put("SALES_BY_REGION_plural", "Продажби по региони");
        String sentence = "T('orders:orders-model.messages.reportNoRows', 'The {{name}} report returned no rows.',"
                + " { name: T('orders:orders-model.t.SALES_BY_REGION_plural', 'Sales by Region') })";
        try (Context context = loadI18n("bg", moduleCatalog, read(resources(I18NEXT).get(0)))) {
            assertEquals("Справката Продажби по региони не върна редове.", context.eval("js", sentence)
                                                                                  .asString());
        }
        try (Context context = loadI18n("en", moduleCatalog, read(resources(I18NEXT).get(0)))) {
            assertEquals("The Sales by Region report returned no rows.", context.eval("js", sentence)
                                                                                .asString());
        }
    }

    /**
     * The first load asks for the active language's catalogs only (#8784) - the service resolves the
     * platform's 2-letter code to its locale (#8159) - and a page without the locale store stamps that
     * language on {@code <html lang>} itself, so a screen reader does not read Bulgarian as English.
     */
    @Test
    void theFirstLoadAsksForTheActiveLanguageOnlyAndStampsIt() {
        try (Context context = loadI18n("bg", JSON.createObjectNode(), STUB_I18NEXT)) {
            String request = context.eval("js", "__requests[0]")
                                    .asString();
            assertEquals(List.of("langs=bg"), Pattern.compile("langs=[^&]*")
                                                     .matcher(request)
                                                     .results()
                                                     .map(MatchResult::group)
                                                     .toList(),
                    "the first catalog request: " + request);
            assertEquals("bg", context.eval("js", "document.documentElement.lang")
                                      .asString());
        }
    }

    /**
     * A list phrase names the LIST, inside a sentence (#8133): the generated page hands it the plural
     * label, and the Bulgarian catalog lower-cases it there through the {@code lowercase} formatter
     * {@code i18n.js} registers - evaluated over the real i18next the shells load, since the format is
     * i18next's to apply. An acronym keeps its capitals, and English keeps the label as written.
     */
    @Test
    void aListPhraseInBulgarianNamesTheListMidSentence() {
        ObjectNode moduleCatalog = JSON.createObjectNode();
        try (Context context = loadI18n("bg", moduleCatalog, read(resources(I18NEXT).get(0)))) {
            assertEquals("Търсене в складови приходи...",
                    t(context, "orders:orders-model.messages.inputSearch", "Search Goods Receipts...", "Складови приходи"));
            assertEquals("Все още няма складови приходи",
                    t(context, "orders:orders-model.messages.noDataYet", "No Goods Receipts yet", "Складови приходи"));
            assertEquals("Няма съвпадения за складови приходи",
                    t(context, "orders:orders-model.messages.noMatch", "No matching Goods Receipts", "Складови приходи"));
            assertEquals("Търсене в ДДС ставки...",
                    t(context, "orders:orders-model.messages.inputSearch", "Search VAT Rates...", "ДДС ставки"),
                    "an acronym is not lower-cased");
        }
        try (Context context = loadI18n("en", moduleCatalog, read(resources(I18NEXT).get(0)))) {
            assertEquals("Search Goods Receipts...",
                    t(context, "orders:orders-model.messages.inputSearch", "Search {{name}}...", "Goods Receipts"),
                    "the default language keeps the label as written");
        }
    }

    /**
     * The Settings report of untranslated records (#8789) counts them in the user's language: the shell
     * catalog carries the plural forms and i18next picks the one the count asks for - evaluated over
     * the real i18next, whose plural rules decide.
     */
    @Test
    void anUntranslatedRecordCountInBulgarianPicksItsPluralForm() {
        String count = "T('application-core:shell.settings.untranslatedRecords', 'x', { entity: 'Валути', count: %d, total: 160,"
                + " language: 'български' })";
        try (Context context = loadI18n("bg", JSON.createObjectNode(), read(resources(I18NEXT).get(0)))) {
            assertEquals("Валути: 1 от 160 записа няма превод на български.", context.eval("js", count.formatted(1))
                                                                                     .asString());
            assertEquals("Валути: 3 от 160 записа нямат превод на български.", context.eval("js", count.formatted(3))
                                                                                      .asString());
        }
    }

    /**
     * The Documents delete confirmation (#8941) reads in the user's language for one item and for
     * several: one key, whose plural forms the shell catalog carries - evaluated over the real i18next,
     * whose plural rules decide.
     */
    @Test
    void aDocumentsDeleteInBulgarianPicksItsPluralForm() {
        String confirm = "T('application-core:shell.documents.deleteConfirm', 'x', { count: %d, name: 'offer.pdf' })";
        try (Context context = loadI18n("bg", JSON.createObjectNode(), read(resources(I18NEXT).get(0)))) {
            assertEquals("Да се изтрие ли offer.pdf? Това не може да бъде отменено.", context.eval("js", confirm.formatted(1))
                                                                                             .asString());
            assertEquals("Да се изтрият ли 3 елемента? Това не може да бъде отменено.", context.eval("js", confirm.formatted(3))
                                                                                               .asString());
        }
    }

    /**
     * A failed save that names causes no field of the form holds counts them in the user's language,
     * and so does a printed list's row count: one key each, whose plural forms the shell catalog
     * carries - evaluated over the real i18next, whose plural rules decide.
     */
    @Test
    void theErrorCountAndThePrintedRowCountInBulgarianPickTheirPluralForm() {
        String causes = "T('application-core:shell.apiErrors.additionalErrors', 'x', { count: %d })";
        String rows = "T('application-core:shell.print.rows', 'x', { count: %d, date: '16.12.2026 10:30' })";
        try (Context context = loadI18n("bg", JSON.createObjectNode(), read(resources(I18NEXT).get(0)))) {
            assertEquals("Възникна още 1 грешка.", context.eval("js", causes.formatted(1))
                                                          .asString());
            assertEquals("Възникнаха още 3 грешки.", context.eval("js", causes.formatted(3))
                                                            .asString());
            assertEquals("1 ред - 16.12.2026 10:30", context.eval("js", rows.formatted(1))
                                                            .asString());
            assertEquals("3 реда - 16.12.2026 10:30", context.eval("js", rows.formatted(3))
                                                             .asString());
        }
    }

    /**
     * A generated form's client-side validation speaks the user's language (#8350): the rule messages
     * and the summary of a failed save resolve through the platform's copy of the template catalog, and
     * the summary names the fields by the labels it is handed - evaluated over the real i18next, which
     * interpolates them.
     */
    @Test
    void aFormsValidationInBulgarianUsesThePlatformCatalog() {
        ObjectNode moduleCatalog = JSON.createObjectNode();
        try (Context context = loadI18n("bg", moduleCatalog, read(resources(I18NEXT).get(0)))) {
            assertEquals("Полето е задължително.", t(context, "orders:orders-model.messages.error.required", "This field is required."));
            assertEquals("Въведете валиден имейл адрес.",
                    t(context, "orders:orders-model.messages.error.email", "Enter a valid email address."));
            assertEquals("Полета, които изискват внимание: Дата, Клиент", context.eval("js",
                    "T('orders:orders-model.messages.error.fieldsNeedAttention', 'Fields that need attention: {{fields}}', { fields: 'Дата, Клиент' })")
                                                                                 .asString());
        }
        try (Context context = loadI18n("en", moduleCatalog, read(resources(I18NEXT).get(0)))) {
            assertEquals("Fields that need attention: Date, Customer", context.eval("js",
                    "T('orders:orders-model.messages.error.fieldsNeedAttention', 'Fields that need attention: {{fields}}', { fields: 'Date, Customer' })")
                                                                              .asString());
        }
    }

    /**
     * The generated form templates hand every validation message to T() and name the failing fields by
     * their labels (validationLabels), never by the bare English literal and the property names.
     */
    @Test
    void theFormTemplatesTranslateTheirValidation() {
        for (String page : List.of("manage/form-page.js.template", "document/document-page.js.template")) {
            String content = read(DIRIGIBLE + "template-application-ui-harmonia-java/ui/perspective/" + page);
            assertTrue(
                    !content.contains("message: 'This field is required.'") && !content.contains("message: 'Enter a valid email address.'"),
                    page + ": a validation message is still an English literal");
            assertTrue(content.contains("_failed.map(k => _labels[k] || k)"),
                    page + ": the summary does not name the fields by their labels");
            assertTrue(content.contains("validationLabels() {"), page + ": no validationLabels()");
        }
    }

    /**
     * The API error catalog renders in the user's language: apiError.js hands each line's shell key to
     * T(), so a fault or a mapped 422 cause is no longer English in a translated UI (#8350).
     */
    @Test
    void theApiErrorCatalogInBulgarianUsesTheShellCatalog() {
        try (Context context = loadI18n("bg", JSON.createObjectNode(), STUB_I18NEXT)) {
            context.eval("js", read(DIRIGIBLE + "application-core/shell/js/services/apiError.js"));
            assertEquals("Заявката не можа да бъде изпълнена. Моля, проверете въведените данни.",
                    context.eval("js", "App.services.apiErrors.messageFor({ errorType: 'BadRequest' })")
                           .asString());
            assertEquals("Полето е задължително.", context.eval("js", "App.services.apiErrors.fieldMessageFor({ errorType: 'NotNull' })")
                                                          .asString());
            assertEquals("Нещо се обърка. Моля, опитайте отново.",
                    context.eval("js", "App.services.apiErrors.messageFor({ errorType: 'Unknown' })")
                           .asString(),
                    "an unknown error type falls back to the translated default");
            assertEquals("Could not save.",
                    context.eval("js", "App.services.apiErrors.messageFor({ errorType: 'Unknown' }, 'Could not save.')")
                           .asString(),
                    "a caller's own fallback still wins over the default");
        }
        try (Context context = loadI18n("en", JSON.createObjectNode(), STUB_I18NEXT)) {
            context.eval("js", read(DIRIGIBLE + "application-core/shell/js/services/apiError.js"));
            assertEquals("The request could not be completed. Please review your input.",
                    context.eval("js", "App.services.apiErrors.messageFor({ errorType: 'BadRequest' })")
                           .asString());
        }
    }

    /**
     * A fault names what failed, in the user's language (#8781): a page hands the error helpers its own
     * translated sentence, which a 5xx or an unreachable server shows instead of the generic line; a
     * refusal still shows the server's text, a missing role the catalog's line, and a 428 the client
     * could not put to the user is translated too.
     */
    @Test
    void aFaultReadsTheCallersSentenceInBulgarian() {
        String documentPage = read(DIRIGIBLE + "template-application-ui-harmonia-java/ui/perspective/document/document-page.js.template");
        String key = keyFor(documentPage, "Could not load the line items.", "orders:orders-model.");
        try (Context context = loadI18n("bg", JSON.createObjectNode(), STUB_I18NEXT)) {
            context.eval("js", read(DIRIGIBLE + "application-core/shell/js/services/apiError.js"));
            context.getBindings("js")
                   .putMember("__sentence", t(context, key, "Could not load the line items."));
            assertEquals("Редовете не можаха да бъдат заредени.",
                    apiMessage(context, "{ httpStatus: 500, errorType: 'InternalServerError' }"));
            assertEquals("Редовете не можаха да бъдат заредени.", apiMessage(context, "{ httpStatus: 0, errorType: 'NetworkError' }"));
            assertEquals("Нямате право да извършите това действие.",
                    apiMessage(context, "{ httpStatus: 403, errorType: 'InsufficientPermission' }"));
            assertEquals("Фактура 12 вече е издадена.",
                    apiMessage(context, "{ httpStatus: 409, errorType: 'Conflict', errorMessage: 'Фактура 12 вече е издадена.' }"));
            assertEquals("Не е записано - тази промяна първо трябва да бъде потвърдена.",
                    apiMessage(context, "{ httpStatus: 428, errorType: 'ConfirmationRequired' }"));
        }
    }

    /**
     * No page hands the error helpers an English literal (#8781): a sentence naming what failed is a
     * catalog key, or it never reaches a reader of another language.
     */
    @Test
    void noErrorHelperIsHandedAnEnglishLiteral() {
        Pattern literal = Pattern.compile("(?:messageFor|refusalMessageFor|apply\\w*Error)\\(\\s*\\w+\\s*,\\s*['\"]"
                + "|fallbackMessage:\\s*(?:this\\.\\w+\\s*\\?\\s*)?['\"]");
        List<String> offenders = new ArrayList<>();
        for (String location : List.of(HARMONIA_TEMPLATES, "classpath*:" + DIRIGIBLE + "application-core/shell/**/*.js")) {
            for (Resource resource : resources(location)) {
                Matcher matcher = literal.matcher(read(resource));
                while (matcher.find()) {
                    offenders.add(resource.getFilename() + ": " + matcher.group());
                }
            }
        }
        assertTrue(offenders.isEmpty(), "English literals handed to the error helpers: " + offenders);
    }

    private static String apiMessage(Context context, String error) {
        return context.eval("js", "App.services.apiErrors.refusalMessageFor(" + error + ", __sentence)")
                      .asString();
    }

    private static String t(Context context, String key, String fallback) {
        context.getBindings("js")
               .putMember("__key", key);
        context.getBindings("js")
               .putMember("__fallback", fallback);
        return context.eval("js", "T(__key, __fallback)")
                      .asString();
    }

    private static String t(Context context, String key, String fallback, String name) {
        context.getBindings("js")
               .putMember("__key", key);
        context.getBindings("js")
               .putMember("__fallback", fallback);
        context.getBindings("js")
               .putMember("__name", name);
        return context.eval("js", "T(__key, __fallback, { name: __name })")
                      .asString();
    }

    /**
     * Evaluate the shipped {@code i18n.js} over stubs of what it touches - the {@code alpine:init}
     * listener, an Alpine store registry, localStorage holding the saved language, the locales service
     * answering with the SHIPPED application-core catalogs plus one module's - and the given i18next:
     * {@link #STUB_I18NEXT}, or the real build where i18next's own behaviour is under test.
     */
    private static Context loadI18n(String savedLanguage, ObjectNode moduleCatalog, String i18next) {
        ObjectNode translations = JSON.createObjectNode();
        for (String locale : languages()) {
            ObjectNode namespaces = translations.putObject(locale);
            ObjectNode core = namespaces.putObject("application-core");
            for (Resource resource : resources("classpath*:" + CORE_I18N + locale + "/*.json")) {
                core.setAll((ObjectNode) json(resource));
            }
            namespaces.set("orders", moduleCatalog);
        }
        Context context = Context.newBuilder("js")
                                 .allowAllAccess(true)
                                 // See HarmoniaDateFormatIT: the interpreter-only notice corrupts the forked JVM's channel.
                                 .option("engine.WarnInterpreterOnly", "false")
                                 .build();
        context.getBindings("js")
               .putMember("__translations", translations.toString());
        context.eval("js", """
                var window = this;
                var __listeners = [];
                var document = {
                  documentElement: { lang: 'en' },
                  addEventListener: function (type, listener) { if (type === 'alpine:init') __listeners.push(listener); },
                  createElement: function () { return {}; },
                  head: { appendChild: function (script) { Promise.resolve().then(function () { script.onload(); }); } }
                };
                var __stored = { 'codbex.harmonia.language': '%s' };
                var localStorage = { getItem: function (key) { return __stored[key] || null; } };
                var __stores = {};
                var Alpine = {
                  store: function (name, value) {
                    if (value === undefined) return __stores[name];
                    __stores[name] = value;
                  }
                };
                var App = { config: { projectName: 'orders' } };
                var __requests = [];
                // Answers as the locales service does: the translations of the locale it picks for the
                // requested language (the primary subtag), keyed by that locale.
                var fetch = function (url) {
                  __requests.push(url);
                  var asked = /[?&]langs=([^&]+)/.exec(url);
                  var all = JSON.parse(__translations);
                  var translations = {};
                  Object.keys(all).forEach(function (id) {
                    if (!asked || id.split('-')[0] === decodeURIComponent(asked[1]).split('-')[0]) translations[id] = all[id];
                  });
                  return Promise.resolve({ ok: true, json: function () {
                    return Promise.resolve({ locales: [{ id: 'en-US' }, { id: 'bg-BG' }], translations: translations });
                  } });
                };
                """.formatted(savedLanguage));
        context.eval("js", i18next);
        context.eval("js", read(DIRIGIBLE + "application-core/shell/js/services/i18n.js"));
        context.eval("js", "__listeners.forEach(function (listener) { listener(); });");
        return context;
    }

    /**
     * Where a source is, for a message: its path under {@code META-INF/dirigible/}, or the file name of
     * a page served from elsewhere (the tenant picker is a {@code static/} page).
     */
    private static String pagePath(String url) {
        int at = url.indexOf(DIRIGIBLE);
        return at >= 0 ? url.substring(at + DIRIGIBLE.length()) : url.substring(url.lastIndexOf('/') + 1);
    }

    /** The languages application-core ships a shell catalog for, the default one first. */
    private static List<String> languages() {
        List<String> locales = new ArrayList<>();
        for (Resource resource : resources("classpath*:" + CORE_I18N + "*/shell.json")) {
            String path = url(resource);
            String parent = path.substring(0, path.lastIndexOf('/'));
            locales.add(parent.substring(parent.lastIndexOf('/') + 1));
        }
        locales.sort((a, b) -> "en-US".equals(a) ? -1 : "en-US".equals(b) ? 1 : a.compareTo(b));
        assertTrue(locales.size() >= MIN_LANGUAGES && "en-US".equals(locales.get(0)), "application-core languages found: " + locales);
        return locales;
    }

    /** The application-core namespace of one language: every catalog file of it, merged. */
    private static Map<String, String> coreCatalog(String locale) {
        Map<String, String> catalog = new TreeMap<>();
        List<Resource> files = resources("classpath*:" + CORE_I18N + locale + "/*.json");
        for (Resource resource : files) {
            catalog.putAll(flatten(json(resource)));
        }
        assertTrue(catalog.keySet()
                          .stream()
                          .anyMatch(key -> key.startsWith("generated.")),
                locale + " ships no generated.json - the generated pages' chrome has no translation to fall back to");
        return catalog;
    }

    /**
     * The platform's shared chrome of one language - the {@code generated} section of its
     * application-core namespace - keyed as a generated page asks for it, without the section prefix.
     */
    private static Map<String, String> generatedChrome(String locale) {
        Map<String, String> chrome = new TreeMap<>();
        coreCatalog(locale).forEach((key, value) -> {
            // The shared refusal sentences (#8775) live beside the chrome, read by the server.
            if (key.startsWith(GENERATED_SECTION) && !key.startsWith(SHARED_REFUSALS)) {
                chrome.put(key.substring(GENERATED_SECTION.length()), value);
            }
        });
        return chrome;
    }

    /**
     * Whether a generated page's key lies in a section {@code i18n.js} resolves through the shared
     * chrome.
     */
    private static boolean isChrome(String key) {
        int dot = key.indexOf('.');
        return dot > 0 && CHROME_SECTIONS.contains(key.substring(0, dot));
    }

    /** Every literal key the pattern finds in the sources, with the files asking for it. */
    private static Map<String, Set<String>> usedKeys(Pattern pattern) {
        Map<String, Set<String>> used = new TreeMap<>();
        for (String location : SOURCES) {
            for (Resource resource : resources(location)) {
                String path = url(resource);
                if (path.contains("/i18n/")) {
                    continue;
                }
                Matcher matcher = pattern.matcher(read(resource));
                while (matcher.find()) {
                    used.computeIfAbsent(matcher.group(1), key -> new TreeSet<>())
                        .add(pagePath(path));
                }
            }
        }
        return used;
    }

    /**
     * Every literal key of a shell's own namespace the sources ask for - a namespace that ships a
     * catalog, other than {@code application-core} - by namespace, with the files asking for it.
     */
    private static Map<String, Map<String, Set<String>>> usedNamespacedKeys() {
        Set<String> namespaces = catalogNamespaces();
        Map<String, Map<String, Set<String>>> used = new TreeMap<>();
        for (String location : SOURCES) {
            for (Resource resource : resources(location)) {
                String path = url(resource);
                if (path.contains("/i18n/")) {
                    continue;
                }
                Matcher matcher = NAMESPACED_KEY.matcher(read(resource));
                while (matcher.find()) {
                    String namespace = matcher.group(1);
                    if (namespaces.contains(namespace) && !CORE_NAMESPACE.equals(namespace)) {
                        used.computeIfAbsent(namespace, n -> new TreeMap<>())
                            .computeIfAbsent(matcher.group(2), key -> new TreeSet<>())
                            .add(pagePath(path));
                    }
                }
            }
        }
        return used;
    }

    /** The namespaces that ship a default-language catalog: {@code <namespace>/i18n/en-US/*.json}. */
    private static Set<String> catalogNamespaces() {
        Set<String> namespaces = new TreeSet<>();
        for (Resource resource : resources("classpath*:" + DIRIGIBLE + "*/i18n/en-US/*.json")) {
            String path = url(resource);
            String folder = path.substring(0, path.indexOf("/i18n/"));
            namespaces.add(folder.substring(folder.lastIndexOf('/') + 1));
        }
        return namespaces;
    }

    /** One namespace's catalog of one language: every catalog file of it, merged. */
    private static Map<String, String> namespaceCatalog(String namespace, String locale) {
        Map<String, String> catalog = new TreeMap<>();
        for (Resource resource : resources("classpath*:" + DIRIGIBLE + namespace + "/i18n/" + locale + "/*.json")) {
            catalog.putAll(flatten(json(resource)));
        }
        return catalog;
    }

    /**
     * A text's placeholder names: i18next's {@code {{name}}} and the {@code {name}} a Harmonia label
     * template fills itself ({@code data-time-range-label}'s {@code {start}}, {@code data-more-label}'s
     * {@code {count}}), so a translation that drops either reads without its value.
     */
    private static Set<String> placeholders(String text) {
        Set<String> names = singleBracePlaceholders(text);
        Matcher matcher = PLACEHOLDER.matcher(text);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    private static Map<String, String> flatten(JsonNode node) {
        Map<String, String> flat = new TreeMap<>();
        flatten(node, "", flat);
        return flat;
    }

    private static void flatten(JsonNode node, String prefix, Map<String, String> flat) {
        // Jackson 3 renamed the field accessors to property ones and properties() is a Set.
        for (Map.Entry<String, JsonNode> field : node.properties()) {
            if (field.getValue()
                     .isObject()) {
                flatten(field.getValue(), prefix + field.getKey() + ".", flat);
            } else if (field.getValue()
                            .isTextual()) {
                flat.put(prefix + field.getKey(), field.getValue()
                                                       .asText());
            }
        }
    }

    private static void assertNoneMissing(String what, List<String> problems) {
        if (!problems.isEmpty()) {
            fail(problems.size() + " " + what + ":\n  " + String.join("\n  ", problems));
        }
    }

    private static List<Resource> resources(String pattern) {
        try {
            return List.of(new PathMatchingResourcePatternResolver().getResources(pattern));
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot resolve " + pattern, ex);
        }
    }

    private static String url(Resource resource) {
        try {
            return resource.getURL()
                           .toString();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static JsonNode json(Resource resource) {
        return JSON.readTree(read(resource));
    }

    private static String read(Resource resource) {
        try (InputStream in = resource.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to read " + url(resource), ex);
        }
    }

    private static String read(String resource) {
        try (InputStream in = I18nKeyCoverageIT.class.getClassLoader()
                                                     .getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing classpath resource: " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to read " + resource, ex);
        }
    }
}
