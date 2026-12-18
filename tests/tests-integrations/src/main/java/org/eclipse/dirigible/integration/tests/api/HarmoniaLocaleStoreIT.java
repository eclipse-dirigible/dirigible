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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.graalvm.polyglot.Context;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * The language a data request carries is the one the locale store settles on, never the saved
 * candidate it starts from (dirigible #7558).
 *
 * <p>
 * The store starts from the saved {@code codbex.harmonia.language} and only learns the platform's
 * supported set from a fetch; a saved code the instance does not offer then falls back to the first
 * entry. A request the fetch client sent in between carried the saved code, so on an instance
 * serving only {@code en} the same multilingual list rendered translated on one load and
 * untranslated on the next, depending on which response arrived first.
 *
 * <p>
 * The race is made deterministic by evaluating the shipped {@code locale.js} and {@code api.js} in
 * a polyglot context over stubs of what they touch, with the languages response held back until the
 * test releases it: a data request issued before that must not leave before it, and must then carry
 * the settled language. The labels {@code i18n.js} renders wait for the same settled language
 * (#8632).
 */
class HarmoniaLocaleStoreIT {

    private static final String SHELL_JS = "/META-INF/dirigible/application-core/shell/js/";

    private static final String I18N_SCRIPT = "src=\"/services/web/application-core/shell/js/services/i18n.js\"";

    private static final String LOCALE_SCRIPT = "src=\"/services/web/application-core/shell/js/stores/locale.js\"";

    private static final String ALPINE_SCRIPT = "src=\"/webjars/alpinejs/dist/cdn.min.js\"";

    @Test
    void aSavedLanguageTheInstanceDoesNotOfferIsNeverSent() {
        try (Context context = load("bg")) {
            eval(context, "App.services.api.request('GET', '/Items');");
            assertEquals(0, count(context), "a data request left before the supported set was known");

            eval(context, "__releaseLanguages(['en']);");
            assertEquals(1, count(context));
            assertEquals("en", eval(context, "__requests[0].language"));
            assertEquals("en", eval(context, "Alpine.store('locale').value"));
        }
    }

    @Test
    void aSavedLanguageTheInstanceOffersIsKept() {
        try (Context context = load("bg")) {
            eval(context, "App.services.api.request('GET', '/Items');");
            eval(context, "__releaseLanguages(['en', 'bg']);");
            assertEquals(1, count(context));
            assertEquals("bg", eval(context, "__requests[0].language"));
        }
    }

    /**
     * A first visit, with nothing saved, opens in the instance's first language (#9153): the store
     * started from {@code en} and kept it whenever the instance offered it, so an instance offering
     * {@code bg,en} opened in English for everyone who had not picked a language yet.
     */
    @Test
    void nothingSavedSettlesOnTheInstancesFirstLanguage() {
        try (Context context = load("")) {
            eval(context, "App.services.api.request('GET', '/Items');");
            eval(context, "__releaseLanguages(['bg', 'en']);");
            assertEquals(1, count(context));
            assertEquals("bg", eval(context, "__requests[0].language"));
            assertEquals("bg", eval(context, "Alpine.store('locale').value"));
        }
    }

    @Test
    void anUnreachableLanguageServiceDoesNotHoldRequestsBack() {
        try (Context context = load("bg")) {
            eval(context, "App.services.api.request('GET', '/Items');");
            eval(context, "__failLanguages();");
            assertEquals(1, count(context));
            assertEquals("bg", eval(context, "__requests[0].language"));
        }
    }

    @Test
    void anExplicitRequestLanguageIsSentWithoutWaiting() {
        try (Context context = load("bg")) {
            eval(context, "App.services.api.request('GET', '/Print', null, { language: 'de' });");
            assertEquals(1, count(context));
            assertEquals("de", eval(context, "__requests[0].language"));
        }
    }

    /**
     * The picker names each language in that language, whatever the UI speaks (#8133): a Bulgarian user
     * looks for "Български", not "Bulgarian".
     */
    @Test
    void aLanguageIsNamedInItself() {
        try (Context context = load("en")) {
            assertEquals("Български", eval(context, "Alpine.store('locale').displayName('bg')"));
            assertEquals("English", eval(context, "Alpine.store('locale').displayName('en')"));
            assertEquals("Deutsch", eval(context, "Alpine.store('locale').displayName('de')"));
        }
    }

    /**
     * A saved language is the same language whatever its spelling (#9377): {@code en} saved before the
     * instance was configured {@code bg-BG,en-US} stays English, in the offered spelling, instead of
     * falling back to the first offered language.
     */
    @Test
    void aSavedLanguageIsKeptWhateverTheOfferedSpelling() {
        try (Context context = load("en")) {
            eval(context, "App.services.api.request('GET', '/Items');");
            eval(context, "__releaseLanguages(['bg-BG', 'en-US']);");
            assertEquals("en-US", eval(context, "Alpine.store('locale').value"));
            assertEquals("en-US", eval(context, "__requests[0].language"));
            assertEquals("en-US", eval(context, "__stored['codbex.harmonia.language']"), "the offered spelling is kept");
        }
    }

    /**
     * Between offered languages of one primary subtag the administrator's order decides, as on the
     * server (#9376): {@code pt} saved on {@code pt-PT,pt-BR} is {@code pt-PT}, not the alphabetically
     * first.
     */
    @Test
    void aSavedLanguageFindsTheFirstOfferedOneOfItsSubtag() {
        try (Context context = load("pt")) {
            eval(context, "__releaseLanguages(['pt-PT', 'pt-BR']);");
            assertEquals("pt-PT", eval(context, "Alpine.store('locale').value"));
        }
    }

    /** An instance whose languages cannot be read offers the server's default, English only (#9377). */
    @Test
    void anInstanceWhoseLanguagesCannotBeReadOffersEnglishOnly() {
        try (Context context = load("")) {
            eval(context, "__failLanguages();");
            assertEquals("en", eval(context, "Alpine.store('locale').languages().join(',')"));
            assertEquals("en", eval(context, "Alpine.store('locale').value"));
        }
    }

    /**
     * A saved language stays chosen - and offered - when the languages cannot be read (#9377): a failed
     * answer during a deploy must not turn a Bulgarian user's page English for one load.
     */
    @Test
    void aSavedLanguageStaysWhenTheLanguagesCannotBeRead() {
        try (Context context = load("bg")) {
            eval(context, "__refuseLanguages(500);");
            assertEquals("bg", eval(context, "Alpine.store('locale').value"));
            assertEquals("en,bg", eval(context, "Alpine.store('locale').languages().join(',')"));
        }
        try (Context context = load("bg")) {
            eval(context, "__failLanguages();");
            assertEquals("bg", eval(context, "Alpine.store('locale').value"));
            assertEquals("en,bg", eval(context, "Alpine.store('locale').languages().join(',')"));
        }
    }

    /**
     * A Settings picker shows the language once it is final (#9377): on a first visit to a
     * {@code bg,en} instance the page renders in Bulgarian, and a picker that copied the store's
     * initial {@code en} showed English - choosing English then changed nothing. Every Settings picker
     * binds through {@code mirror}.
     */
    @Test
    void aSettingsPickerShowsTheLanguageOnceItIsFinal() {
        try (Context context = load("")) {
            eval(context, """
                    var picker = { language: null, $watch: function (property, listener) { picker.chosen = listener; } };
                    Alpine.store('locale').mirror(picker, 'language');
                    """);
            eval(context, "__releaseLanguages(['bg', 'en']);");
            assertEquals("bg", eval(context, "picker.language"));

            eval(context, "picker.chosen('en');");
            assertEquals("en", eval(context, "Alpine.store('locale').value"));
            assertEquals("en", eval(context, "__stored['codbex.harmonia.language']"));
            assertEquals("1", eval(context, "__reloads"));
        }
    }

    /**
     * The shared Settings page and the four shells' own Settings all bind their picker through mirror.
     */
    @Test
    void everySettingsPickerBindsThroughTheStore() {
        List<String> problems = new ArrayList<>();
        for (String script : List.of("/META-INF/dirigible/application-core/shell/js/components/pages/settingsPage.js",
                "/META-INF/dirigible/application/js/appShell.js", "/META-INF/dirigible/admin/js/appShell.js",
                "/META-INF/dirigible/partner/js/appShell.js", "/META-INF/dirigible/personal/js/appShell.js")) {
            String source = read(script);
            if (!source.contains("locale.mirror(this, 'language')") || source.contains("this.language = locale.value")) {
                problems.add(script);
            }
        }
        assertTrue(problems.isEmpty(), "copy the language into the picker instead of mirroring the store: " + problems);
    }

    /**
     * The catalogs are the locale the locales service chose (#9377): {@code de-AT} with only a
     * {@code de-DE} catalog renders German labels, not English ones beside German data.
     */
    @Test
    void labelsAreInTheLocaleTheServiceChose() {
        try (Context context = load("de-AT", "stores/locale.js", "services/i18n.js")) {
            eval(context, "__releaseLanguages(['en', 'de-AT']);");
            assertEquals("de-DE", eval(context, "i18next.language"));
            assertEquals("Erstellen", eval(context, "T('application-core:shell.nav.create', 'Create')"));
        }
    }

    /** English is English in any spelling: an {@code en-US} user renders the baked literals (#9377). */
    @Test
    void anEnglishUserOfAnEnUsInstanceRendersTheBakedLabels() {
        try (Context context = load("en-US", "stores/locale.js", "services/i18n.js")) {
            eval(context, "__releaseLanguages(['en-US', 'bg']);");
            assertEquals(0, catalogRequests(context), "no catalog is read for the default language");
            assertEquals("false", eval(context, "Alpine.store('i18n').ready"));
            assertEquals("Create", eval(context, "T('application-core:shell.nav.create', 'Create')"));
        }
    }

    /**
     * An issue report records the language the application rendered, not the browser's (#9377): a
     * Bulgarian user in an English browser is reproduced in Bulgarian.
     */
    @Test
    void anIssueReportRecordsTheChosenLanguage() {
        try (Context context = load("bg", "stores/locale.js", "stores/issues.js")) {
            eval(context, "__releaseLanguages(['en', 'bg']);");
            eval(context, "Alpine.store('issues').report();");
            assertEquals("bg", eval(context, "Alpine.store('issues').context.language"));
        }
    }

    /**
     * The labels follow the language the store settles on, not the saved code (#8632): the shipped
     * catalogs carry a language whether or not the instance offers it, so {@code i18n.js} resolving the
     * saved code against them rendered Bulgarian labels over English data and messages.
     */
    @Test
    void labelsIgnoreASavedLanguageTheInstanceDoesNotOffer() {
        try (Context context = load("bg", "stores/locale.js", "services/i18n.js")) {
            assertEquals(0, catalogRequests(context), "the catalogs were requested before the supported set was known");

            eval(context, "__releaseLanguages(['en']);");
            assertEquals(0, catalogRequests(context), "the default language renders from the baked labels");
            assertEquals("false", eval(context, "Alpine.store('i18n').ready"));
            assertEquals("Create", eval(context, "T('application-core:shell.nav.create', 'Create')"));
        }
    }

    @Test
    void labelsFollowASavedLanguageTheInstanceOffers() {
        try (Context context = load("bg", "stores/locale.js", "services/i18n.js")) {
            eval(context, "__releaseLanguages(['en', 'bg']);");
            assertEquals(1, catalogRequests(context));
            assertTrue(eval(context, "__catalogUrl").contains("&langs=bg&"),
                    "the first load asks for the settled language's catalogs only (#8784): " + eval(context, "__catalogUrl"));
            assertEquals("bg-BG", eval(context, "i18next.language"));
            assertEquals("Създаване", eval(context, "T('application-core:shell.nav.create', 'Create')"));
        }
    }

    /**
     * A label missing in the chosen language reads the installation's default language - the first it
     * offers - before the English literal (#9373): a new language starts partial, and a Romanian user
     * of a Bulgarian company reads Bulgarian where Romanian is missing, not English.
     */
    @Test
    void aLabelMissingInTheChosenLanguageReadsTheDefaultLanguage() {
        try (Context context = loadForProject("ro", "shop", "stores/locale.js", "services/i18n.js")) {
            eval(context, "__releaseLanguages(['bg', 'en', 'ro']);");

            assertEquals(2, catalogRequests(context));
            String urls = eval(context, "__catalogUrls.join(' | ')");
            assertTrue(eval(context, "__catalogUrls[0]").contains("&langs=ro&") && !eval(context, "__catalogUrls[0]").contains("langs=bg"),
                    "the chosen language's catalogs come in a request of their own: " + urls);
            assertTrue(eval(context, "__catalogUrls[1]").contains("&langs=bg&") && !eval(context, "__catalogUrls[1]").contains("langs=ro"),
                    "the default language's catalogs come in a request of their own: " + urls);
            assertTrue(
                    eval(context, "__catalogUrls[1]").endsWith("&missingIn=ro") && !eval(context, "__catalogUrls[0]").contains("missingIn"),
                    "only the default language's request asks for what the chosen one lacks (#9462): " + urls);
            assertEquals("undefined", eval(context, "typeof i18next.catalogs['bg-BG'].shop['labels.translated']"),
                    "a key the chosen language carries is not loaded in the default one");
            assertEquals("ro-RO", eval(context, "i18next.language"));
            assertEquals("Tradus", eval(context, "T('shop:labels.translated', 'Translated')"));
            assertEquals("Само на български", eval(context, "T('shop:labels.onlyBulgarian', 'Only Bulgarian')"));
            assertEquals("Запазване", eval(context, "T('shop:shop-model.defaults.save', 'Save')"),
                    "a chrome key resolves in the default language's shared catalog too");
            assertEquals("Missing", eval(context, "T('shop:labels.missing', 'Missing')"));
        }
    }

    /**
     * The namespaces a shell adds later ask the default language only for what the chosen one lacks too
     * (#9462), and read each key in the language that has it.
     */
    @Test
    void anAddedNamespaceAsksTheDefaultLanguageOnlyForWhatTheChosenOneLacks() {
        try (Context context = load("ro", "stores/locale.js", "services/i18n.js")) {
            eval(context, "__releaseLanguages(['bg', 'en', 'ro']);");
            eval(context, "AppI18nAddNamespaces(['shop']);");

            assertEquals(4, catalogRequests(context));
            String fallback = eval(context, "__catalogUrls[3]");
            assertTrue(fallback.contains("&langs=bg-BG&") && fallback.contains("namespaces=shop") && fallback.endsWith("&missingIn=ro-RO"),
                    fallback);
            assertEquals("Tradus", eval(context, "T('shop:labels.translated', 'Translated')"));
            assertEquals("Само на български", eval(context, "T('shop:labels.onlyBulgarian', 'Only Bulgarian')"));
        }
    }

    /**
     * The default language's catalogs cannot be read - a broken catalog of a module, an error of the
     * service: only the fallback is lost, the chosen language still renders its own text (#9373).
     */
    @Test
    void theChosenLanguageRendersWhenTheDefaultLanguageCannotBeRead() {
        try (Context context = loadForProject("ro", "shop", "stores/locale.js", "services/i18n.js")) {
            eval(context, "__failCatalogLanguage = 'bg';");
            eval(context, "__releaseLanguages(['bg', 'en', 'ro']);");

            assertEquals(2, catalogRequests(context));
            assertEquals("true", eval(context, "Alpine.store('i18n').ready"));
            assertEquals("Tradus", eval(context, "T('shop:labels.translated', 'Translated')"));
            assertEquals("Only Bulgarian", eval(context, "T('shop:labels.onlyBulgarian', 'Only Bulgarian')"),
                    "a key the chosen language lacks reads the English literal");
        }
    }

    /**
     * A namespace whose catalogs could not be read is asked for again by the next call that names it
     * (#9461): it used to stay marked loaded, and the hosted application's labels read English until
     * the page was reloaded.
     */
    @Test
    void aNamespaceWhoseCatalogsFailedIsRequestedAgain() {
        try (Context context = load("bg", "stores/locale.js", "services/i18n.js")) {
            eval(context, "__releaseLanguages(['en', 'bg']);");
            eval(context, "__failCatalogRequests = 1; AppI18nAddNamespaces(['shop']);");
            assertEquals(2, catalogRequests(context));
            assertEquals("Translated", eval(context, "T('shop:labels.translated', 'Translated')"));

            eval(context, "AppI18nAddNamespaces(['shop']);");

            assertEquals(3, catalogRequests(context), "the second call asks for the failed namespace again");
            assertTrue(eval(context, "__catalogUrl").contains("namespaces=shop"), eval(context, "__catalogUrl"));
            assertEquals("Преведено", eval(context, "T('shop:labels.translated', 'Translated')"));
        }
    }

    /**
     * A first load that failed is run again by the next {@code AppI18nAddNamespaces} (#9461): its
     * failure used to read as the default language's "nothing to load", so one failed request at page
     * load left the page and every catalog added later English for the session.
     */
    @Test
    void aFailedFirstLoadIsRunAgainByTheNextCall() {
        try (Context context = load("bg", "stores/locale.js", "services/i18n.js")) {
            eval(context, "__failCatalogRequests = 1;");
            eval(context, "__releaseLanguages(['en', 'bg']);");
            assertEquals(1, catalogRequests(context));
            assertEquals("false", eval(context, "Alpine.store('i18n').ready"));
            assertEquals("Create", eval(context, "T('application-core:shell.nav.create', 'Create')"));

            eval(context, "AppI18nAddNamespaces(['shop']);");

            assertEquals(3, catalogRequests(context), "the first load again, then the added namespace");
            assertEquals("true", eval(context, "Alpine.store('i18n').ready"));
            assertEquals("Създаване", eval(context, "T('application-core:shell.nav.create', 'Create')"));
            assertEquals("Преведено", eval(context, "T('shop:labels.translated', 'Translated')"));
        }
    }

    /**
     * The default language is unchanged by the retry (#9461): its first load is no failure, so an added
     * namespace reads only its chrome overrides, in one request.
     */
    @Test
    void anAddedNamespaceInTheDefaultLanguageReadsOnlyItsOverrides() {
        try (Context context = load("en", "stores/locale.js", "services/i18n.js")) {
            eval(context, "__releaseLanguages(['en', 'bg']);");
            assertEquals(0, catalogRequests(context), "the shared shell asks nothing in the default language");

            eval(context, "AppI18nAddNamespaces(['shop']);");

            assertEquals(1, catalogRequests(context));
            String url = eval(context, "__catalogUrl");
            assertTrue(url.contains("&langs=en&") && url.contains("namespaces=shop") && !url.contains("application-core"), url);
            assertEquals("false", eval(context, "Alpine.store('i18n').ready"));
        }
    }

    /**
     * The chosen language is the default one, or the default is English: no second catalog is read
     * (#9373).
     */
    @Test
    void noSecondCatalogIsReadWhenTheDefaultLanguageIsChosenOrEnglish() {
        try (Context context = loadForProject("bg", "shop", "stores/locale.js", "services/i18n.js")) {
            eval(context, "__releaseLanguages(['bg', 'en', 'ro']);");
            assertEquals(1, catalogRequests(context));
            String url = eval(context, "__catalogUrl");
            assertTrue(url.contains("&langs=bg&") && !url.contains("langs=en") && !url.contains("langs=ro"), url);
            assertEquals("Missing", eval(context, "T('shop:labels.missing', 'Missing')"));
        }
        try (Context context = loadForProject("ro", "shop", "stores/locale.js", "services/i18n.js")) {
            eval(context, "__releaseLanguages(['en', 'bg', 'ro']);");
            assertEquals(1, catalogRequests(context));
            String url = eval(context, "__catalogUrl");
            assertTrue(url.contains("&langs=ro&") && !url.contains("langs=en") && !url.contains("langs=bg"), url);
            assertEquals("Only Bulgarian", eval(context, "T('shop:labels.onlyBulgarian', 'Only Bulgarian')"));
        }
    }

    /**
     * A module renames a chrome label in the default language too (#9325): its own en-US entry for a
     * {@code defaults}/{@code aria}/{@code state}/{@code messages} key wins over the baked literal,
     * while every other label keeps the baked literal and no i18next is loaded.
     */
    @Test
    void aModuleOverridesAChromeLabelInTheDefaultLanguage() {
        try (Context context = loadForProject("en", "accounts", "stores/locale.js", "services/i18n.js")) {
            assertEquals("Add child", eval(context, "T('accounts:accounts-model.defaults.addChild', 'Add child')"));

            eval(context, "__releaseLanguages(['en']);");

            assertEquals(1, catalogRequests(context));
            String url = eval(context, "__catalogUrl");
            assertTrue(url.contains("namespaces=accounts") && !url.contains("application-core"),
                    "only the app's own namespace is read: " + url);
            assertEquals("Add sub-account", eval(context, "T('accounts:accounts-model.defaults.addChild', 'Add child')"));
            assertEquals("Account", eval(context, "T('accounts:accounts-model.t.ACCOUNTS_ACCOUNT', 'Account')"),
                    "a label that is not chrome keeps the baked literal");
            assertEquals("Delete", eval(context, "T('accounts:other-model.defaults.delete', 'Delete')"));
            assertEquals("false", eval(context, "Alpine.store('i18n').ready"));
        }
    }

    /**
     * Every page that renders its labels through {@code i18n.js} also loads the locale store before
     * Alpine starts (#8632): without the store {@code i18n.js} can only take the saved code, and the
     * standalone pages (builder, capture, report file, form) rendered a language the instance no longer
     * offered.
     */
    @Test
    void everyPageTranslatingItsLabelsLoadsTheLocaleStore() {
        List<String> pages = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (Resource resource : resources("classpath*:META-INF/dirigible/**/*.html", "classpath*:META-INF/dirigible/**/*.html.template")) {
            String page = read(resource);
            int i18n = page.indexOf(I18N_SCRIPT);
            if (i18n < 0) {
                continue;
            }
            pages.add(resource.getFilename());
            int locale = page.indexOf(LOCALE_SCRIPT);
            int alpine = page.indexOf(ALPINE_SCRIPT);
            if (locale < 0 || alpine < 0 || locale > alpine) {
                problems.add(describe(resource));
            }
        }
        assertTrue(pages.size() >= 8, "found too few pages loading i18n.js to trust the scan: " + pages);
        assertTrue(problems.isEmpty(), "load i18n.js without the locale store before Alpine:\n  " + String.join("\n  ", problems));
    }

    private static int catalogRequests(Context context) {
        return context.eval("js", "__catalogRequests")
                      .asInt();
    }

    private static int count(Context context) {
        return context.eval("js", "__requests.length")
                      .asInt();
    }

    private static String eval(Context context, String expression) {
        return context.eval("js", expression)
                      .toString();
    }

    private static Context load(String savedLanguage) {
        return load(savedLanguage, "stores/locale.js", "services/api.js");
    }

    /**
     * Evaluate the given shipped shell scripts over the stubs they touch - a document that records the
     * {@code alpine:init} listeners and loads a script at once, an Alpine whose
     * {@code store(name, value)} calls {@code init()} as Alpine does, a localStorage holding the saved
     * language, an i18next serving flat catalogs, and a fetch that answers the locales service with one
     * Bulgarian label, records every data request and holds the languages response until released -
     * then fire {@code alpine:init}.
     */
    private static Context load(String savedLanguage, String... scripts) {
        return loadForProject(savedLanguage, null, scripts);
    }

    private static Context loadForProject(String savedLanguage, String project, String... scripts) {
        Context context = Context.newBuilder("js")
                                 .allowAllAccess(true)
                                 // See HarmoniaDateFormatIT: the interpreter-only notice corrupts the forked JVM's channel.
                                 .option("engine.WarnInterpreterOnly", "false")
                                 .build();
        context.eval("js",
                """
                        var window = this;
                        var __listeners = [];
                        var __reloads = 0;
                        var location = { href: 'http://localhost/app/', reload: function () { __reloads++; } };
                        var navigator = { language: 'en-US', userAgent: 'test' };
                        var top = {};
                        var document = {
                          title: 'App',
                          querySelector: function () { return null; },
                          querySelectorAll: function () { return []; },
                          documentElement: { lang: '' },
                          addEventListener: function (type, listener) { if (type === 'alpine:init') __listeners.push(listener); },
                          createElement: function () { return {}; },
                          head: { appendChild: function (script) { Promise.resolve().then(function () { script.onload(); }); } }
                        };
                        var __stored = { 'codbex.harmonia.language': '%s' };
                        var localStorage = {
                          getItem: function (key) { return __stored[key] || null; },
                          setItem: function (key, value) { __stored[key] = value; }
                        };
                        var __stores = {};
                        var Alpine = {
                          store: function (name, value) {
                            if (value === undefined) return __stores[name];
                            __stores[name] = value;
                            if (typeof value.init === 'function') value.init();
                          },
                          reactive: function (target) { return target; }
                        };
                        var App = { services: {}, config: { restBase: '/api'%s } };
                        var i18next = {
                          init: function (options) { i18next.language = options.lng; i18next.catalogs = options.resources; return Promise.resolve(); },
                          lookup: function (key, options) {
                            var parts = key.split(':');
                            var language = (options && options.lng) || i18next.language;
                            return ((i18next.catalogs[language] || {})[parts[0]] || {})[parts[1]];
                          },
                          exists: function (key, options) { return i18next.lookup(key, options) !== undefined; },
                          t: function (key, options) { return i18next.lookup(key, options); },
                          addResourceBundle: function (language, ns, resources) {
                            i18next.catalogs[language] = i18next.catalogs[language] || {};
                            i18next.catalogs[language][ns] = Object.assign({}, i18next.catalogs[language][ns], resources);
                          },
                          services: { formatter: { add: function () {} } }
                        };
                        var __catalogRequests = 0;
                        var __catalogUrl = null;
                        var __catalogUrls = [];
                        var __failCatalogLanguage = null;
                        // The next this many catalog requests fail, whatever they ask for (a restart, a dropped connection).
                        var __failCatalogRequests = 0;
                        var __requests = [];
                        var __releaseLanguages;
                        var __failLanguages;
                        var __refuseLanguages;
                        var fetch = function (url, init) {
                          if (url.indexOf('/services/platform/extensions/locales') >= 0) {
                            __catalogRequests++;
                            __catalogUrl = url;
                            __catalogUrls.push(url);
                            if (__failCatalogRequests > 0) {
                              __failCatalogRequests--;
                              return Promise.resolve({ ok: false, status: 503, json: function () { return Promise.resolve(null); } });
                            }
                            if (__failCatalogLanguage && url.indexOf('&langs=' + __failCatalogLanguage + '&') >= 0) {
                              return Promise.resolve({ ok: false, status: 500, json: function () { return Promise.resolve(null); } });
                            }
                            var catalogs = { locales: [{ id: 'en-US' }, { id: 'bg-BG' }, { id: 'de-DE' }, { id: 'ro-RO' }],
                              translations: {
                              'bg-BG': { 'application-core': { 'shell.nav.create': 'Създаване', 'generated.defaults.save': 'Запазване' },
                                'shop': { 'labels.translated': 'Преведено', 'labels.onlyBulgarian': 'Само на български' } },
                              'de-DE': { 'application-core': { 'shell.nav.create': 'Erstellen' } },
                              'ro-RO': { 'application-core': {}, 'shop': { 'labels.translated': 'Tradus' } },
                              'en-US': { 'accounts': { 'accounts-model': {
                                defaults: { addChild: 'Add sub-account' }, t: { ACCOUNTS_ACCOUNT: 'Raw account' } } } } } };
                            var asked = [];
                            url.replace(/[?&]langs=([^&]+)/g, function (match, code) { asked.push(decodeURIComponent(code)); });
                            var every = catalogs.translations;
                            var primary = function (code) { return code.split(/[-_]/)[0].toLowerCase(); };
                            if (asked.length) {
                              // As the real service answers: each requested language's locale, picked by the
                              // platform's one rule (exact, else the primary subtag both ways), keyed by the
                              // locale it chose, in the order asked.
                              var ids = Object.keys(catalogs.translations).sort();
                              var only = {};
                              asked.forEach(function (code) {
                                var id = ids.filter(function (candidate) { return candidate.toLowerCase() === code.toLowerCase(); })[0]
                                  || ids.filter(function (candidate) { return primary(candidate) === primary(code); })[0];
                                if (id) only[id] = catalogs.translations[id];
                              });
                              catalogs.translations = only;
                            }
                            // Only the namespaces asked for, as the service answers.
                            var namespaces = [];
                            url.replace(/[?&]namespaces=([^&]+)/g, function (match, ns) { namespaces.push(decodeURIComponent(ns)); });
                            Object.keys(catalogs.translations).forEach(function (id) {
                              var requested = {};
                              namespaces.forEach(function (ns) { if (catalogs.translations[id][ns]) requested[ns] = catalogs.translations[id][ns]; });
                              catalogs.translations[id] = requested;
                            });
                            // missingIn: only the keys that language's catalog of the namespace lacks (#9462).
                            var missingIn = /[?&]missingIn=([^&]+)/.exec(url);
                            if (missingIn) {
                              var reference = every[Object.keys(every).filter(function (id) {
                                return primary(id) === primary(decodeURIComponent(missingIn[1]));
                              })[0]] || {};
                              Object.keys(catalogs.translations).forEach(function (id) {
                                var narrowed = {};
                                Object.keys(catalogs.translations[id]).forEach(function (ns) {
                                  narrowed[ns] = {};
                                  Object.keys(catalogs.translations[id][ns]).forEach(function (key) {
                                    if (!(reference[ns] && key in reference[ns])) narrowed[ns][key] = catalogs.translations[id][ns][key];
                                  });
                                });
                                catalogs.translations[id] = narrowed;
                              });
                            }
                            return Promise.resolve({ ok: true, json: function () { return Promise.resolve(catalogs); } });
                          }
                          if (url.indexOf('/services/platform/languages') >= 0) {
                            return new Promise(function (resolve, reject) {
                              __releaseLanguages = function (codes) { resolve({ ok: true, json: function () { return Promise.resolve(codes); } }); };
                              __failLanguages = function () { reject(new TypeError('Failed to fetch')); };
                              __refuseLanguages = function (status) { resolve({ ok: false, status: status, json: function () { return Promise.resolve(null); } }); };
                            });
                          }
                          __requests.push({ url: url, language: (init.headers || {})['Accept-Language'] || null });
                          return Promise.resolve({ ok: true, status: 200, text: function () { return Promise.resolve('[]'); } });
                        };
                        """.formatted(
                        savedLanguage, project == null ? "" : ", projectName: '" + project + "'"));
        for (String script : scripts) {
            evalResource(context, SHELL_JS + script);
        }
        context.eval("js", "__listeners.forEach(function (listener) { listener(); });");
        return context;
    }

    private static void evalResource(Context context, String resource) {
        String source = read(resource);
        try {
            context.eval("js", source);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to evaluate " + resource, ex);
        }
    }

    private static List<Resource> resources(String... patterns) {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        List<Resource> resources = new ArrayList<>();
        for (String pattern : patterns) {
            try {
                resources.addAll(List.of(resolver.getResources(pattern)));
            } catch (IOException ex) {
                throw new UncheckedIOException("Cannot resolve " + pattern, ex);
            }
        }
        return resources;
    }

    private static String describe(Resource resource) {
        try {
            return resource.getURL()
                           .toString();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static String read(Resource resource) {
        try (InputStream in = resource.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to read " + describe(resource), ex);
        }
    }

    private static String read(String resource) {
        try (InputStream in = HarmoniaLocaleStoreIT.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing classpath resource: " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Failed to read " + resource, ex);
        }
    }
}
