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
 * locale store — the PLATFORM's single language flag (the Region & Language setting). A global
 * store (like the theme) persisted per user in localStorage. The shared fetch client
 * (services/api.js) sends the value as Accept-Language on every call, so the same flag drives
 * BOTH the frontend and the backend: generated multilingual repositories overlay <TABLE>_LANG
 * values for it, and the document Print flow prefers it. The offered codes are the platform's
 * supported language set (DIRIGIBLE_APPLICATION_LANGUAGES, default en) — individual modules
 * never define what the stack supports; they only provide translations, and anything a module
 * does not translate falls back to the base (first/default) language naturally.
 *
 * A saved value is only a candidate until that set is known: a code the instance does not offer
 * falls back to the first entry once the set arrives, so a request sent before then would carry a
 * language the requests after it do not (#7558). settled() is the moment the value is final; the
 * fetch client waits for it before it stamps Accept-Language. With nothing saved - a first visit -
 * the value is the first entry too, so an instance offering `bg,en` opens in Bulgarian (#9153).
 * A saved language is the same language whatever its spelling - `en` is kept on an instance offering
 * `en-US` - by the platform's one rule (`AppLanguage.pick`, #9162), and the offered spelling is kept
 * (#9377).
 */
document.addEventListener('alpine:init', () => {
  const STORAGE_KEY = 'codbex.harmonia.language';

  const LANGUAGES_URL = '/services/platform/languages';

  // Kept outside the store: Alpine makes every store property reactive, and a promise is not state.
  let valueFinal = Promise.resolve();

  // The platform's one rule by which a language finds an offered one (AppLanguage.pickInOrder, #9162,
  // #9376): the candidate naming it exactly, ignoring case and _ / -, else the first sharing its primary
  // subtag in the offered order - the administrator's, the default first - as the server negotiates it.
  const tag = (code) => String(code || '').trim().replace(/_/g, '-').toLowerCase();
  const primarySubtag = (code) => tag(code).split('-')[0];
  const pick = (candidates, code) => candidates.find(candidate => tag(candidate) === tag(code))
      || candidates.find(candidate => primarySubtag(candidate) === primarySubtag(code));

  Alpine.store('locale', {
    value: 'en',
    // The platform's supported set; the served value replaces this default asynchronously. It is the
    // server's own default, so an instance whose set cannot be read offers English only (#9377).
    supported: ['en'],

    init() {
      let saved = null;
      try { saved = localStorage.getItem(STORAGE_KEY); } catch (e) { /* storage unavailable */ }
      if (saved) this.value = saved;
      // Stamp the document language BEFORE components mount: Harmonia's date/time/month pickers and
      // x-h-date-format resolve their display locale as explicit -> <html lang> -> navigator.language,
      // so without the stamp every date renders in the BROWSER's locale whatever this store says.
      this.stamp();
      // Refresh the platform set (DIRIGIBLE_APPLICATION_LANGUAGES); on failure the built-in default
      // stands. A saved language the set offers in any spelling is kept, in the offered one; nothing
      // saved, or a language outside the set, takes the first entry.
      valueFinal = fetch(LANGUAGES_URL, { credentials: 'same-origin', headers: { 'X-Requested-With': 'XMLHttpRequest' } })
        .then((r) => r.ok ? r.json() : null)
        .then((codes) => {
          if (!Array.isArray(codes) || !codes.length) {
            this.keepSaved(saved);
            return;
          }
          this.supported = codes;
          const offered = saved ? pick(this.supported, this.value) : null;
          this.value = offered || this.supported[0];
          if (offered && offered !== saved) {
            try { localStorage.setItem(STORAGE_KEY, offered); } catch (e) { /* storage unavailable */ }
          }
          this.stamp();
        })
        .catch(() => this.keepSaved(saved));
    },

    // The offered set could not be read (a failed answer, a network error): nothing says the saved
    // language is no longer offered, so it stays chosen - and offered, so the picker shows it - rather
    // than turning the page English for one load (#9377).
    keepSaved(saved) {
      if (saved && !pick(this.supported, saved)) this.supported = this.supported.concat([saved]);
      this.stamp();
    },

    // The platform's one rule (AppLanguage.pick), for the other scripts of the shell to share instead of
    // keeping copies of their own (#9377).
    pick(candidates, code) {
      return pick(candidates, code);
    },

    primarySubtag(code) {
      return primarySubtag(code);
    },

    // Resolves once value is final - the supported set arrived (or could not be fetched). Never rejects.
    settled() {
      return valueFinal;
    },

    // Mirror the value into a component's property for a picker's x-model: the property takes the value
    // once it is final, so a first visit or a saved language the instance no longer offers shows what
    // the page renders, and a choice in the picker sets the store (#9377). Every Settings picker - the
    // shared page and the shells' own - binds through this.
    mirror(component, property) {
      component[property] = this.value;
      this.settled().then(() => { component[property] = this.value; });
      component.$watch(property, (value) => this.set(value));
    },

    // Keep the document language in sync with the effective value (guarded for non-browser runs).
    stamp() {
      try { document.documentElement.lang = this.value; } catch (e) { /* no document */ }
    },

    // The platform's supported data-language codes (never per-module).
    languages() {
      return this.supported;
    },

    // A language's name in that language ('bg' -> 'Български', 'de' -> 'Deutsch'), falling back to
    // the code itself: the picker is read by someone looking for their own language, whatever the
    // UI currently speaks (#8133). Intl writes some names lower-case ('български'); a picker entry
    // starts with a capital.
    displayName(code) {
      try {
        const name = new Intl.DisplayNames([code], { type: 'language' }).of(code);
        return name ? name.charAt(0).toLocaleUpperCase(code) + name.slice(1) : code;
      } catch (e) { return code; }
    },

    set(lang) {
      if (!lang || lang === this.value) return;
      this.value = lang;
      try { localStorage.setItem(STORAGE_KEY, lang); } catch (e) { /* storage unavailable */ }
      // Reload so everything follows at once: the i18n label catalogs re-init in the new language
      // and every list/form re-fetches its data with the new Accept-Language.
      window.location.reload();
    },
  });
}, { once: true });
