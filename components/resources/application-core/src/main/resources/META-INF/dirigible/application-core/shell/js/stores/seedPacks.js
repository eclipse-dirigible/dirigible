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
 * seedPacks store - the optional seed packs of the installed applications, for the "Data packs"
 * section of Settings (#9275).
 *
 * A tenant owner imports a pack - a larger reference data set such as a country's settlements - into
 * the tenant. The import runs in the background: starting one is ONE request to
 * /services/core/seed-packs/{pack}/import, answered 202 at once, and the list shows its progress.
 * The list answers only those who may import, and the section is offered only when at least one
 * pack is installed - so anything but a 200 with packs means "not offered here" and it stays hidden.
 *
 * The markup is ONE fragment (shell/views/_seed-packs.html), mounted by the application shell's
 * Settings and by every generated application shell through x-html, like the Data export section.
 * The mounts use only `visible`, `markup` and `load()`. Shells generated before this store existed
 * never load it; shared code that reaches for it must check Alpine.store('seedPacks') first.
 */
document.addEventListener('alpine:init', () => {
  const PACKS_URL = '/services/core/seed-packs';
  const MARKUP_URL = '/services/web/application-core/shell/views/_seed-packs.html';
  const HEADERS = { 'Accept': 'application/json', 'X-Requested-With': 'XMLHttpRequest' };
  /** How often a running import is re-read. */
  const POLL_MS = 3 * 1000;

  Alpine.store('seedPacks', {
    /** The packs, with where the tenant's import of each stands. */
    items: [],
    /** Whether the caller may import - the list answered 200. */
    allowed: false,
    loaded: false,
    busy: false,
    /** The pack the import dialog asks about; null while it is closed. */
    importTarget: null,
    /** The last refusal, in the user's words; empty when there is none. */
    error: '',
    /** The fragment the section renders from. */
    markup: '',
    pollTimer: null,

    /** The section is offered to those who may import, while the installed applications ship a pack. */
    get visible() {
      return this.allowed && this.items.length > 0;
    },

    /** An import of the tenant runs. */
    get running() {
      return this.items.some((item) => this.isRunning(item));
    },

    init() {
      this.load();
      document.addEventListener('visibilitychange', () => {
        if (!document.hidden && this.running) this.load();
      });
    },

    async loadMarkup() {
      if (this.markup) return;
      try {
        const response = await fetch(MARKUP_URL, { credentials: 'same-origin' });
        if (response.ok) this.markup = await response.text();
      } catch (e) {
        console.error('seedPacks: could not load the section', e);
      }
    },

    /** Reads the packs - at start, when the section is opened, after every change, and while an import runs. */
    async load() {
      try {
        const response = await App.services.api.fetch(PACKS_URL, { headers: HEADERS, credentials: 'same-origin' });
        if (!response.ok) {
          if (this.allowed) this.error = this.messageFor(response.status);
          else this.allowed = false;
          return;
        }
        this.items = await response.json();
        this.allowed = true;
        if (this.items.length > 0) this.loadMarkup();
      } catch (e) {
        console.error('seedPacks: could not read the packs', e);
        if (this.allowed) this.error = this.messageFor(0);
      } finally {
        this.loaded = true;
        this.schedulePoll();
      }
    },

    /** Asks before a pack is imported - its rows cannot be removed later. */
    askImport(item) {
      if (this.busy || !item || !this.canImport(item)) return;
      this.importTarget = item;
    },

    closeImport() {
      this.importTarget = null;
    },

    /** Starts the import the dialog asks about - one request, answered 202; the list follows it from there. */
    async startImport() {
      const item = this.importTarget;
      if (this.busy || !item) return;
      this.busy = true;
      this.error = '';
      try {
        const response = await App.services.api.fetch(PACKS_URL + '/' + encodeURIComponent(item.pack) + '/import',
          { method: 'POST', headers: HEADERS, credentials: 'same-origin' });
        if (!response.ok) {
          this.error = this.messageFor(response.status, await response.json().catch(() => null));
        } else {
          this.announce(this.t('shell.seedPacks.started', 'The import of {{label}} has started', { label: item.label }));
        }
        this.importTarget = null;
        await this.load();
      } catch (e) {
        console.error('seedPacks: the request failed', e);
        this.error = this.messageFor(0);
      } finally {
        this.busy = false;
      }
    },

    // ---- what a row shows ----

    isRunning(item) {
      return item.status === 'RUNNING';
    },

    isFailed(item) {
      return item.status === 'FAILED';
    },

    /** A pack the tenant has not imported, or whose import failed, can be imported. */
    canImport(item) {
      return !item.status || item.status === 'FAILED';
    },

    statusVariant(item) {
      switch (item.status) {
        case 'COMPLETED': return 'positive';
        case 'FAILED': return 'negative';
        default: return 'information';
      }
    },

    statusLabel(item) {
      if (!item.status) return this.t('shell.seedPacks.notImported', 'Not imported');
      const fallback = { RUNNING: 'Importing', COMPLETED: 'Imported', FAILED: 'Failed' }[item.status] || item.status;
      return this.t('shell.seedPacks.status.' + item.status, fallback);
    },

    /** A count with the user's number separators; empty when there is none. */
    count(value) {
      return value === null || value === undefined ? '' : HarmoniaFormat.number(value, '#,##0', '');
    },

    /** How far a running import is. */
    progress(item) {
      return this.t('shell.seedPacks.progress', '{{done}} of {{total}} rows',
        { done: this.count(item.rowsDone), total: this.count(item.rowsTotal === null ? item.rows : item.rowsTotal) });
    },

    // ---- internals ----

    /** The section is on screen: mounted, shown and in a visible tab. */
    onScreen() {
      const page = document.getElementById('seed-packs-page');
      return !document.hidden && !!page && page.offsetParent !== null;
    },

    /** Re-reads the list while an import runs and the section is on screen; stops when none does. */
    schedulePoll() {
      if (this.pollTimer) {
        clearTimeout(this.pollTimer);
        this.pollTimer = null;
      }
      if (!this.running || !this.onScreen()) return;
      this.pollTimer = setTimeout(() => this.load(), POLL_MS);
    },

    /** The words for a refusal: the server's own sentence for a 400 / 409, which it translated, else from the status. */
    messageFor(status, body) {
      const quoted = status === 400 || status === 409 ? App.services.apiErrors.messageOf(body) : '';
      if (quoted) return quoted;
      if (status === 409) return this.t('shell.seedPacks.error.RUNNING', 'This pack is being imported. Wait for it to finish.');
      if (status === 404) return this.t('shell.seedPacks.error.GONE', 'This pack is no longer offered. Reload the list.');
      if (status === 403) return this.t('shell.seedPacks.error.FORBIDDEN', 'Only an owner of this tenant can import data packs.');
      if (status === 401) return this.t('shell.seedPacks.error.SESSION', 'Your session has expired. Reload the page to sign in again.');
      return this.t('shell.seedPacks.error.FAILED', 'Something went wrong. Please try again.');
    },

    announce(message) {
      const notifications = Alpine.store('notifications');
      if (notifications && typeof notifications.announce === 'function') {
        notifications.announce({ title: message, variant: 'positive' });
      }
    },

    /** Translate a shell key for this store's fragment, with {{name}} placeholders. */
    t(key, fallback, options) {
      return App.utils.shellT(key, fallback, options);
    },
  });
}, { once: true });
