/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors
 * SPDX-License-Identifier: EPL-2.0
 */
/*
 * i18n — UI-label translations for the Harmonia stack, REUSING the platform's existing i18next
 * machinery end-to-end: the i18next webjar (self-loaded below), the `locales.js` extension service
 * that aggregates every project's `i18n/<locale>/*.json` catalogs from the registry, the
 * `platform-locales` + `application-locales` extension points that register the available locales,
 * and the very same catalogs/keys the `translate` generation action emits for the AngularJS stack.
 *
 * Generated views bind labels as `T('<project>:<tprefix>.t.<KEY>', 'English fallback')`. T() is
 * reactive through the Alpine `i18n` store: pages render the English fallback instantly and swap
 * to the translated labels the moment the catalogs finish loading. The current language is the
 * locale store's (stores/locale.js), whose locale the locales service picks by the platform's one
 * rule (`en` -> `en-US`); anything a module has not translated in it reads the installation's default
 * language (the first of DIRIGIBLE_APPLICATION_LANGUAGES) when that is another language and not
 * English, else the English literal, so partial catalogs degrade gracefully (#9373).
 */
(() => {
  const I18NEXT_WEBJAR = '/webjars/i18next/dist/umd/i18next.min.js';
  const LOCALES_SERVICE = '/services/platform/extensions/locales';
  const COUNTRY_SERVICE = '/services/platform/country';
  const STORAGE_KEY = 'codbex.harmonia.language';
  const DEFAULT_LOCALE = 'en-US';

  let catalogsReady = false;

  // The tenant's country label overrides, once resolved: { <translation key>: <label> }. A label that
  // depends on JURISDICTION cannot ride the language catalogs - which term a national identifier goes
  // by follows the company's country, not the language its users read the UI in, so keying it off the
  // language gets it wrong for every user whose language and company disagree. The overrides are
  // generated into the app's config (App.config.countryLabels, per ISO 3166-1 alpha-2 code) and win
  // over BOTH a catalog entry and the baked fallback, in every language.
  let countryLabels = null;

  const countryLabel = (key) => (countryLabels && key ? countryLabels[key] : undefined);

  // Interpolate {{name}}-style placeholders into a baked fallback. The fallback path (default
  // language, catalogs not loaded, or an untranslated key) returns the authored English literal,
  // which for runtime values ("Updated {{time}}", "Page {{page}} / {{total}}") carries the same
  // placeholders the catalogs use - without this they rendered as literal braces in English.
  const interpolate = (text, options) => {
    if (!options) return text;
    return String(text).replace(/\{\{\s*(\w+)\s*\}\}/g, (match, name) =>
      options[name] !== undefined && options[name] !== null ? options[name] : match);
  };

  // The generated pages ask for their chrome labels (the aria / state / messages / defaults
  // sections) as '<project>:<prefix>.<section>.<path>', but a module's catalog does not carry them
  // (#8782): the platform ships them once, in every language it supports, as
  // 'application-core:generated.<section>.<path>' (i18n/<locale>/generated.json), and such a key
  // resolves there. A module that translates or overrides one in its own catalog keeps its entry -
  // the module's own entry always wins.
  const GENERATED_KEY = /^([^:]+):[^.:]+\.((?:aria|state|messages|defaults)\..+)$/;
  const generatedKey = (key) => {
    const match = GENERATED_KEY.exec(key);
    return match && match[1] !== 'application-core' ? 'application-core:generated.' + match[2] : null;
  };

  // The default language renders from the baked English literals and loads no i18next, yet a module
  // may rename a chrome label in it too (#9325: 'Add child' -> 'Add sub-account'). Its own catalog
  // entries for the chrome sections are collected here, flat, keyed '<ns>:<path>': the generator
  // never writes those sections into a module's catalog, so any entry there is a deliberate override
  // and wins over the baked literal. Every other entry of the catalog is dropped - the pretty baked
  // literal stays the authority for the rest of the page.
  const CHROME_PATH = /^[^.]+\.(?:aria|state|messages|defaults)\..+/;
  let defaultLanguage = false;
  const overrides = {};

  // The installation's default language - the first of DIRIGIBLE_APPLICATION_LANGUAGES, the one the
  // administrator put first - as an i18next locale id, when a key the active language lacks reads it
  // before the English literal (#9373). Null when it is the active language or English, whose text is
  // the literal itself: then no second catalog is loaded.
  let fallbackLanguage = null;

  const collectOverrides = (namespace, node, path) => {
    Object.keys(node || {}).forEach((name) => {
      const child = node[name];
      const next = path ? path + '.' + name : name;
      if (child !== null && typeof child === 'object') collectOverrides(namespace, child, next);
      else if (typeof child === 'string' && CHROME_PATH.test(next)) overrides[namespace + ':' + next] = child;
    });
  };

  const collectAllOverrides = (data, namespaces) => {
    const catalogs = Object.values((data && data.translations) || {})[0] || {};
    namespaces.filter(ns => ns !== 'application-core').forEach(ns => collectOverrides(ns, catalogs[ns], ''));
  };

  const markReady = () => {
    catalogsReady = true;
    if (window.Alpine && Alpine.store('i18n')) Alpine.store('i18n').ready = true;
  };

  document.addEventListener('alpine:init', () => {
    Alpine.store('i18n', {
      ready: catalogsReady,
      // Bumped whenever catalogs are added AFTER init (extra namespaces) so Alpine re-evaluates
      // every T() binding that already rendered its fallback.
      version: 0,
      // Translate a fully-qualified key ('ns:path'). In the DEFAULT language the baked English
      // fallback always wins (it is the same authored label, often prettier than the raw catalog
      // value); in any other language the key resolves against THAT language's own catalog, then the
      // installation's default language's (#9373), so an untranslated key degrades to the pretty
      // English literal - never to a raw name.
      t(key, fallback, options) {
        this.version; // reactive dependency - see above
        if (!key) return fallback !== undefined ? interpolate(fallback, options) : '';
        const local = countryLabel(key);
        if (local !== undefined) return interpolate(local, options);
        if (overrides[key] !== undefined) return interpolate(overrides[key], options);
        if (this.ready && window.i18next) {
          if (i18next.exists(key, options)) return i18next.t(key, options);
          // A generated page's chrome key the module's own catalog lacks (#7610, #8782) resolves
          // against the platform's shared chrome catalog.
          const shared = generatedKey(key);
          if (shared && i18next.exists(shared, options)) return i18next.t(shared, options);
          if (fallbackLanguage) {
            const inDefault = Object.assign({}, options, { lng: fallbackLanguage });
            if (i18next.exists(key, inDefault)) return i18next.t(key, inDefault);
            if (shared && i18next.exists(shared, inDefault)) return i18next.t(shared, inDefault);
          }
        }
        return interpolate(fallback !== undefined ? fallback : key, options);
      },
    });
  }, { once: true });

  // The global the generated templates bind against (safe in Velocity-rendered files - no '$').
  window.T = (key, fallback, options) => {
    const store = window.Alpine && Alpine.store('i18n');
    if (store) return store.t(key, fallback, options);
    const local = countryLabel(key);
    if (local !== undefined) return interpolate(local, options);
    return interpolate(fallback !== undefined ? fallback : key, options);
  };

  const loadScript = (src) => new Promise((resolve, reject) => {
    const script = document.createElement('script');
    script.src = src;
    script.onload = resolve;
    script.onerror = () => reject(new Error('Failed to load ' + src));
    document.head.appendChild(script);
  });

  // The catalogs to request: the platform shell chrome ('application-core', shipped with the shared
  // runtime) plus the hosting app's own project namespace ('common' is always included by the
  // service). The shared application shell has no project and uses only the shell catalog; the
  // namespaces of the apps it aggregates are added on demand via AppI18nAddNamespaces below.
  const project = window.App && App.config && App.config.projectName;
  const namespaces = project ? ['application-core', project] : ['application-core'];
  const loadedNamespaces = new Set(namespaces);

  // `languages` narrows the answer to those locales' catalogs. T() resolves a key in the active language
  // and the installation's default one only, so once those are known every other locale's catalogs
  // are dead weight - for the shell's dozens of hosted namespaces, most of a megabyte per load (#8346).
  // `missingIn` narrows it further to the keys that language's catalogs lack (#9462).
  const fetchCatalogs = async (requested, languages, missingIn) => {
    const params = 'extensionPoints=platform-locales&extensionPoints=application-locales'
        + languages.map(language => '&langs=' + encodeURIComponent(language)).join('')
        + requested.map(ns => '&namespaces=' + encodeURIComponent(ns)).join('')
        + (missingIn ? '&missingIn=' + encodeURIComponent(missingIn) : '');
    const response = await fetch(LOCALES_SERVICE + '?' + params, {
      credentials: 'same-origin',
      headers: { 'Accept': 'application/json', 'X-Requested-With': 'XMLHttpRequest' },
    });
    if (!response.ok) throw new Error('locales service returned ' + response.status);
    return response.json();
  };

  // The installation's default language's catalogs, requested apart from the active language's
  // (#9373): a fault in them - a broken catalog, an error of the service - costs only the fallback,
  // never the active language's own text. Null when there is no such language or it cannot be read.
  // T() reads it only for a key the active language lacks, so only those keys are asked for (#9462).
  const fetchFallbackCatalogs = async (requested, language, active) => {
    if (!language) return null;
    try {
      return await fetchCatalogs(requested, [language], active);
    } catch (e) {
      console.error('i18n: catalogs of the default language unavailable, untranslated keys read the built-in labels', e);
      return null;
    }
  };

  // Resolved after init: false when the default language rendered from the baked literals (no
  // catalogs, i18next not even loaded), true when the catalogs are live.
  let initPromise;

  // Whether the last init failed - its false is then no default language but a load still to do,
  // which the next AppI18nAddNamespaces runs again (#9461).
  let initFailed = false;

  const alpineStarted = new Promise(resolve => document.addEventListener('alpine:init', resolve, { once: true }));

  // The language the labels render in: the locale store's, once settled. The store checks the saved
  // code against the languages the instance offers (DIRIGIBLE_APPLICATION_LANGUAGES) and the fetch
  // client stamps the same value as Accept-Language, so the labels follow the data and the server's
  // messages (#8632) - the registered catalogs alone cannot tell, since a language's catalogs ship
  // whether or not the instance offers it. Awaiting alpine:init lets every listener register its
  // store first. A standalone page that does not load the store has only the saved code to go by,
  // and stamps it on <html lang> itself, as the store does (#8784): screen readers, hyphenation and
  // spell-check read the page's language from there.
  const currentLanguage = async () => {
    await alpineStarted;
    const locale = Alpine.store('locale');
    if (!locale) {
      let code = 'en';
      try { code = localStorage.getItem(STORAGE_KEY) || 'en'; } catch (e) { /* storage unavailable */ }
      try { document.documentElement.lang = code; } catch (e) { /* no document */ }
      return code;
    }
    await locale.settled();
    return locale.value || 'en';
  };

  // The locale store's rule (stores/locale.js), not a copy of it; the fallback only for a page without
  // the store, which HarmoniaLocaleStoreIT holds no shipped page is.
  const primarySubtag = (code) => {
    const locale = window.Alpine && Alpine.store('locale');
    return locale ? locale.primarySubtag(code) : String(code || '').trim().split(/[-_]/)[0].toLowerCase();
  };

  // The installation's default language when a key the active language lacks reads it (#9373): the
  // locale store's first offered language, unless it is the active one or English. A standalone page
  // without the store does not know the offered languages and reads the English literal.
  const installationLanguageFor = (code) => {
    const locale = window.Alpine && Alpine.store('locale');
    const first = locale ? locale.languages()[0] : null;
    return first && primarySubtag(first) !== primarySubtag(code) && primarySubtag(first) !== primarySubtag(DEFAULT_LOCALE)
      ? first
      : null;
  };

  const init = async () => {
    try {
      const code = await currentLanguage();
      // The default language renders from the baked-in literals - no i18next. Only the hosting app's
      // own catalog is read, for the chrome labels it overrides (#9325); the shared shell has no
      // project and needs no request.
      // English is recognized by its primary subtag, so en, en-US and en-GB alike (#9377).
      if (primarySubtag(code) === primarySubtag(DEFAULT_LOCALE)) {
        defaultLanguage = code;
        if (project) {
          try {
            collectAllOverrides(await fetchCatalogs([project], [code]), [project]);
            Alpine.store('i18n').version++;
          } catch (e) {
            console.error('i18n: catalog overrides unavailable, using built-in labels', e);
          }
        }
        return false;
      }
      // Only the active language's catalogs, and the installation's default language's when a missing
      // key reads it (#9373), each in its own request: the service picks a requested language's locale
      // by the platform's one rule (bg -> bg-BG, de-AT -> de-DE) and keys the translations by that
      // locale's id (#8159, #8784). Those are the languages i18next renders, never a second match of
      // its own (#9373, #9377).
      const [data, fallbackData] = await Promise.all([
        fetchCatalogs(namespaces, [code]),
        fetchFallbackCatalogs(namespaces, installationLanguageFor(code), code),
        loadScript(I18NEXT_WEBJAR),
      ]);
      const language = Object.keys(data.translations || {})[0] || DEFAULT_LOCALE;
      const fallbackTranslations = (fallbackData && fallbackData.translations) || {};
      fallbackLanguage = Object.keys(fallbackTranslations)[0] || null;
      await i18next.init({
        lng: language,
        // No fallback of i18next's own: t() walks the chain itself - the active language, then the
        // installation's default language, then the baked English literal - and no English catalog
        // is ever loaded.
        fallbackLng: false,
        defaultNS: 'common',
        // escapeValue:false - every binding renders through Alpine x-text (textContent, already
        // XSS-safe), so i18next's default HTML-escaping is redundant and corrupts interpolated
        // values (e.g. a date's "/" became "&#x2F;").
        interpolation: { skipOnVariables: false, escapeValue: false },
        resources: Object.assign({}, fallbackTranslations, data.translations),
      });
      // `{{name, lowercase}}`: a name that sits INSIDE a sentence. The labels interpolated into a
      // phrase ("Search {{name}}...") are title-cased display names, and whether one keeps its capital
      // mid-sentence is the language's rule, so the catalog that needs it opts in per phrase - bg
      // "Търсене в {{name, lowercase}}..." - while English and German keep their capitals (#8133).
      // An acronym (ДДС, VAT) is a word in capitals and stays one.
      i18next.services.formatter.add('lowercase', (value, lng) => String(value)
        .split(' ')
        .map(word => word.length > 1 && word === word.toLocaleUpperCase(lng) ? word : word.toLocaleLowerCase(lng))
        .join(' '));
      markReady();
      return true;
    } catch (e) {
      // Untranslated fallbacks keep rendering - the page stays fully usable in English.
      console.error('i18n: catalogs unavailable, using built-in labels', e);
      initFailed = true;
      return false;
    }
  };

  initPromise = init();

  // Resolve the tenant's country and apply the app's overrides for it. Only an app that actually
  // declares country labels pays for the request; every other page skips it entirely. Already-rendered
  // T() bindings pick the overrides up through the store's version bump, exactly as a late catalog is
  // picked up - the base label renders first and swaps once the country is known.
  const applyCountryLabels = async () => {
    const declared = window.App && App.config && App.config.countryLabels;
    if (!declared || !Object.keys(declared).length) return;
    try {
      const response = await fetch(COUNTRY_SERVICE, {
        credentials: 'same-origin',
        headers: { 'Accept': 'application/json', 'X-Requested-With': 'XMLHttpRequest' },
      });
      if (!response.ok) throw new Error('country service returned ' + response.status);
      const country = ((await response.json()).country || '').trim().toUpperCase();
      if (!country || !declared[country]) return;
      countryLabels = declared[country];
      const store = window.Alpine && Alpine.store('i18n');
      if (store) store.version++;
    } catch (e) {
      // The base labels keep rendering - the app stays fully usable without the country overrides.
      console.error('i18n: tenant country unavailable, using the base labels', e);
    }
  };

  applyCountryLabels();

  // Load additional catalog namespaces AFTER init - the shared application shell calls this with
  // the projects of the perspectives it aggregates (their generated entity/label keys live in each
  // project's own namespace). In the default language only the chrome overrides of the namespaces are read (#9325); no-op for namespaces
  // already loaded; already-rendered T() bindings re-evaluate through the store's version bump.
  // A namespace is marked loaded before its request, so the calls that arrive together ask for it once,
  // and unmarked when the request fails, so the next call asks again (#9461).
  window.AppI18nAddNamespaces = async (extra) => {
    let missing = [];
    try {
      const pending = initPromise;
      let active = await pending;
      // A failed first load is run again, once per call; the calls that arrive together share the run.
      if (initFailed && initPromise === pending) {
        initFailed = false;
        initPromise = init();
      }
      if (initPromise !== pending) active = await initPromise;
      if (!active && !defaultLanguage) return;
      missing = (extra || []).filter(ns => ns && !loadedNamespaces.has(ns));
      if (!missing.length) return;
      missing.forEach(ns => loadedNamespaces.add(ns));
      if (!active) {
        collectAllOverrides(await fetchCatalogs(missing, [defaultLanguage]), missing);
        Alpine.store('i18n').version++;
        return;
      }
      const [data, fallbackData] = await Promise.all([
        fetchCatalogs(missing, [i18next.language]),
        fetchFallbackCatalogs(missing, fallbackLanguage, i18next.language),
      ]);
      [fallbackData, data].filter(Boolean).forEach((loaded) => {
        const translations = loaded.translations || {};
        for (const lng of Object.keys(translations)) {
          for (const ns of Object.keys(translations[lng])) {
            i18next.addResourceBundle(lng, ns, translations[lng][ns], true, true);
          }
        }
      });
      const store = window.Alpine && Alpine.store('i18n');
      if (store) store.version++;
    } catch (e) {
      missing.forEach(ns => loadedNamespaces.delete(ns));
      console.error('i18n: additional catalogs unavailable', e);
    }
  };

  // Load the catalogs a set of fully-qualified keys ('<namespace>:<path>') live in. For a surface
  // listing items of modules it does not know - the Inbox's tasks, Monitoring's processes - whose
  // keys travel with the items; a missing key, or one naming no namespace, is skipped.
  window.AppI18nAddNamespacesOf = (keys) => {
    const namespaces = new Set();
    (keys || []).forEach((key) => {
      const separator = key ? key.indexOf(':') : -1;
      if (separator > 0) namespaces.add(key.substring(0, separator));
    });
    return namespaces.size ? window.AppI18nAddNamespaces([...namespaces]) : Promise.resolve();
  };
})();
