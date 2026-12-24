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
 * proposals store - the changes AI assistants proposed on behalf of the signed-in person (#9353).
 *
 * A tool that changes data never changes it: its call is stored as a proposal, and nothing happens
 * until the person it was made for opens it here, reads what would be written, and confirms. The
 * confirmation is an ordinary request of this signed-in page - POST .../confirm - which the server
 * turns into the application's own REST call, made as the person with the roles they hold then. A
 * refusal of the application (a validation, a role, a record that moved on) is shown in its own
 * words and the proposal keeps waiting until it expires.
 *
 * Everything goes through /services/security/mcp/proposals, which answers only the caller's own
 * proposals in the current tenant. The page shows every value as plain text: what an assistant wrote
 * is data, never markup and never an instruction to this page.
 *
 * The page is ONE fragment (shell/views/_proposals.html) routed by every shell at #/proposals and
 * #/proposals/<id>. The list is read once assistants are on for the person (the assistants store
 * says so), so a tenant that does not use assistants pays no request for it. Shells generated before
 * this store existed never load it; shared code that reaches for it must check
 * Alpine.store('proposals') first.
 */
document.addEventListener('alpine:init', () => {
  const PROPOSALS_URL = '/services/security/mcp/proposals';
  const ROUTE = '/proposals';
  const HEADERS = { 'Accept': 'application/json', 'X-Requested-With': 'XMLHttpRequest' };

  Alpine.store('proposals', {
    /** The proposals that wait for the signed-in person, the newest first. */
    items: [],
    /** The proposal shown, with what it would write; null when none is. */
    selected: null,
    loaded: false,
    busy: false,
    /** The last refusal, in the user's words; empty when there is none. */
    error: '',
    /** Whether the list was asked for by the sidebar count. */
    started: false,

    get count() {
      return this.items.length;
    },

    init() {
      // The count beside the sidebar entry: read once the server says assistants are on for this person.
      Alpine.effect(() => {
        const assistants = Alpine.store('assistants');
        const access = assistants && assistants.access;
        if (!this.started && access && access.enabled && access.admitted) {
          this.started = true;
          this.loadList();
        }
      });
    },

    /** Entering the page: the list, and the proposal the address names. */
    async enterPage() {
      this.started = true;
      this.error = '';
      this.selected = null;
      await this.loadList();
      const id = this.routeId();
      if (id) await this.select(id, true);
    },

    /** The proposal id in the address (#/proposals/<id>), or null. */
    routeId() {
      const route = (window.location.hash || '').replace(/^#/, '').split('?')[0];
      const match = /^\/proposals\/(\d+)$/.exec(route);
      return match ? match[1] : null;
    },

    async loadList() {
      const items = await this.call('GET', PROPOSALS_URL);
      if (Array.isArray(items)) this.items = items;
      this.loaded = true;
    },

    async select(id, fromRoute) {
      const detail = await this.call('GET', PROPOSALS_URL + '/' + encodeURIComponent(id));
      this.selected = detail || null;
      // The address follows the selection, so the page can be reloaded or its link kept.
      if (detail && !fromRoute && window.history && window.history.replaceState) {
        window.history.replaceState(window.history.state, '', '#' + ROUTE + '/' + encodeURIComponent(id));
      }
    },

    isSelected(proposal) {
      return !!(this.selected && proposal && this.selected.id === proposal.id);
    },

    /** Confirms the proposal shown: the application makes the change as the signed-in person, or refuses it. */
    async confirm(confirmedWarnings) {
      const proposal = this.selected;
      if (!proposal || this.busy) return;
      const headers = confirmedWarnings && confirmedWarnings.length ? { 'X-Confirm-Warnings': confirmedWarnings.join(',') } : {};
      const answer = await this.call('POST', PROPOSALS_URL + '/' + encodeURIComponent(proposal.id) + '/confirm', headers, true);
      if (!answer) return;
      if (answer.status === 428 && answer.body && Array.isArray(answer.body.warnings) && answer.body.warnings.length) {
        // The application asks before it saves (a `warnWhen` rule): the person answers, as on its own form.
        const accepted = await App.services.confirmWarnings(answer.body.warnings);
        if (accepted) await this.confirm(answer.body.warnings.map((warning) => warning.code));
        return;
      }
      if (!answer.ok) {
        this.error = this.messageFor(answer.status, answer.body);
        if (answer.status === 404) await this.leave();
        return;
      }
      this.announce(this.t('shell.proposals.confirmed', 'The change was made.'));
      await this.leave();
    },

    /** Dismisses the proposal shown: it stops waiting and nothing changes. */
    async dismiss() {
      const proposal = this.selected;
      if (!proposal || this.busy) return;
      const answer = await this.call('POST', PROPOSALS_URL + '/' + encodeURIComponent(proposal.id) + '/dismiss', {}, true);
      if (!answer) return;
      if (!answer.ok && answer.status !== 404) {
        this.error = this.messageFor(answer.status, answer.body);
        return;
      }
      this.announce(this.t('shell.proposals.dismissed', 'The proposal was dismissed. Nothing was changed.'));
      await this.leave();
    },

    /** Back to the list after a proposal stopped waiting. */
    async leave() {
      this.selected = null;
      if (window.history && window.history.replaceState) window.history.replaceState(window.history.state, '', '#' + ROUTE);
      await this.loadList();
    },

    /** A value as plain text: the application's own text for it when it gave one, else the value itself. */
    display(value, text) {
      if (text !== null && text !== undefined && text !== '') return String(text);
      if (value === null || value === undefined || value === '') return this.t('shell.proposals.empty', '(empty)');
      if (value === true) return this.t('shell.proposals.yes', 'Yes');
      if (value === false) return this.t('shell.proposals.no', 'No');
      return typeof value === 'object' ? JSON.stringify(value) : String(value);
    },

    /**
     * One side of a field, 'current' or 'proposed', as the person reads it. Two different records of one
     * name carry their ids, or the change would read as none.
     */
    sideOf(field, side) {
      const shown = this.display(field[side], field[side + 'Text']);
      const alike = field.changed && field.currentText && field.currentText === field.proposedText;
      return alike ? shown + ' (' + field[side] + ')' : shown;
    },

    /** The record a proposal is about, as the values of the tool's path: "id 7". */
    targetOf(proposal) {
      const target = (proposal && proposal.target) || {};
      return Object.keys(target).map((name) => name + ' ' + this.display(target[name])).join(', ');
    },

    /** A proposal's caption: what the application calls it, else its tool. */
    titleOf(proposal) {
      if (!proposal) return '';
      return proposal.subject || proposal.tool;
    },

    time(iso) {
      if (!iso) return '';
      const date = new Date(iso);
      return isNaN(date.getTime()) ? iso : window.HarmoniaFormat.value(date, true);
    },

    // ---- plumbing ----

    /**
     * One request. A read answers the parsed body, or null after recording the refusal in `error`; a
     * decision (`whole`) answers { ok, status, body } so the caller reads the application's own answer.
     */
    async call(method, url, headers, whole) {
      this.busy = true;
      this.error = '';
      try {
        const response = await App.services.api.fetch(url, {
          method: method,
          headers: Object.assign({}, HEADERS, headers || {}),
          credentials: 'same-origin',
        });
        const text = await response.text();
        const parsed = text ? safeParse(text) : null;
        if (whole) return { ok: response.ok, status: response.status, body: parsed };
        if (!response.ok) {
          // A list nothing answers is an instance without assistants: there is nothing to show, and nothing to say.
          if (!(response.status === 404 && url === PROPOSALS_URL)) this.error = this.messageFor(response.status, parsed);
          return null;
        }
        return parsed;
      } catch (e) {
        console.error('proposals: %s %s failed', method, url, e);
        this.error = this.messageFor(0, null);
        return null;
      } finally {
        this.busy = false;
      }
    },

    /**
     * The words for a refusal: the server's own text only for a 400/409, short and without markup
     * unless the body carries the catalog key it was built from (#9546).
     */
    messageFor(status, refusal) {
      const reason = refusal && typeof refusal.message === 'string' ? refusal.message : '';
      const quotable = reason && (refusal.messageKey || (reason.length <= 500 && reason.indexOf('<') < 0));
      if ((status === 400 || status === 409) && quotable) {
        return this.t('shell.proposals.refused', 'The application refused the change: {{reason}}', { reason: reason });
      }
      if (status === 403) return this.t('shell.proposals.forbidden', 'You may no longer make this change, so it was not made.');
      if (status === 404) return this.t('shell.proposals.notFound', 'This proposal no longer waits, or is not yours.');
      if (status === 0) return this.t('shell.proposals.offline', 'The server could not be reached. Try again in a moment.');
      return this.t('shell.proposals.failed', 'The change was not made. Try again in a moment.');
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

  function safeParse(text) {
    try {
      return JSON.parse(text);
    } catch (e) {
      return null;
    }
  }
});
