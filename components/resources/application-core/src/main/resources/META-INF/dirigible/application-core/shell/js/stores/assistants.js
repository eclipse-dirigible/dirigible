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
 * assistants store - the "Assistants" section of Settings (#9354): whether AI assistants may use the
 * MCP endpoints of this tenant, the assistants each person connected, and the record of their calls.
 *
 * Everybody signed in sees the assistants they connected and can end one. The people who administer
 * the tenant (an Owner, an ADMINISTRATOR or an OPERATOR - the server says so in `canManage`) also turn
 * assistant access on or off, limit it to a few roles, end any connection in the tenant, and read the
 * record of the tool calls, for a person or an application. Everything goes through
 * /services/security/mcp; the section holds no rule of its own about who may do what.
 *
 * The markup is ONE fragment (shell/views/_assistants.html), mounted by the application shells'
 * Settings and by every generated application shell through x-html, like the Users section. The
 * mounts use only `visible`, `markup` and `load()`. Shells generated before this store existed never
 * load it; shared code that reaches for it must check Alpine.store('assistants') first.
 */
document.addEventListener('alpine:init', () => {
  const ACCESS_URL = '/services/security/mcp/access';
  const MINE_URL = '/services/security/mcp/connections';
  const CONNECTIONS_URL = '/services/security/mcp/administration/connections';
  const CALLS_URL = '/services/security/mcp/administration/calls';
  const MARKUP_URL = '/services/web/application-core/shell/views/_assistants.html';
  const HEADERS = { 'Accept': 'application/json', 'X-Requested-With': 'XMLHttpRequest' };
  /** How many calls one page of the record shows. */
  const CALLS_PAGE = 50;

  Alpine.store('assistants', {
    /** What the server says: { enabled, admitted, oauth, canManage, roles, changedBy, changedAt, limits }; null until read. */
    access: null,
    /** The roles field as typed, comma-separated. */
    rolesDraft: '',
    /** The assistants the signed-in person connected. */
    mine: [],
    /** Every connection in the tenant, for the people who administer it. */
    connections: [],
    connectionsPerson: '',
    /** The record of calls shown, the newest first, and the id to read the next page before. */
    calls: [],
    callsNext: null,
    callsPerson: '',
    callsApplication: '',
    loaded: false,
    busy: false,
    /** The last refusal, in the user's words; empty when there is none. */
    error: '',
    /** The connection the end dialog asks about: { connection, own }; null when closed. */
    endTarget: null,
    /** Whether the dialog that asks before turning access off is open. */
    confirmOff: false,
    /** The fragment the section renders from. */
    markup: '',
    /** A load asked for before the access arrived - e.g. the page opened on the section's route. */
    loadRequested: false,

    /** Offered to the people who administer access, and to everybody else once an assistant can connect. */
    get visible() {
      const access = this.access;
      return !!access && (access.canManage || (access.oauth && access.enabled && access.admitted));
    },

    get canManage() {
      return !!this.access && !!this.access.canManage;
    },

    /** Whether the people connect through the platform's own sign-in, so there are connections to list. */
    get oauth() {
      return !!this.access && !!this.access.oauth;
    },

    /** The roles as typed, trimmed, without empty entries and duplicates, sorted - the server's own form. */
    get draftRoles() {
      const roles = this.rolesDraft.split(',')
        .map((role) => role.trim())
        .filter((role) => role.length > 0);
      return Array.from(new Set(roles)).sort();
    },

    get rolesChanged() {
      const saved = (this.access && this.access.roles) || [];
      return this.draftRoles.join('\n') !== saved.join('\n');
    },

    init() {
      this.loadAccess();
    },

    /** Reads what decides whether the section is offered. */
    async loadAccess() {
      const access = await this.read(ACCESS_URL);
      this.access = access;
      this.rolesDraft = access && access.roles ? access.roles.join(', ') : '';
      if (this.visible) this.loadMarkup();
      if (this.visible && this.loadRequested) this.load();
    },

    async loadMarkup() {
      if (this.markup) return;
      try {
        const response = await fetch(MARKUP_URL, { credentials: 'same-origin' });
        if (response.ok) this.markup = await response.text();
      } catch (e) {
        console.error('assistants: could not load the section', e);
      }
    },

    /** Reads everything the section shows - called when the section is opened, and by Refresh. */
    async load() {
      if (this.access === null) {
        this.loadRequested = true;
        return;
      }
      this.loadRequested = false;
      this.error = '';
      await this.loadAccess();
      if (!this.visible) return;
      const reads = [this.loadMine()];
      if (this.canManage) reads.push(this.loadConnections(), this.loadCalls());
      await Promise.all(reads);
      this.loaded = true;
    },

    async loadMine() {
      this.mine = this.oauth ? (await this.read(MINE_URL)) || [] : [];
    },

    async loadConnections() {
      if (!this.oauth) {
        this.connections = [];
        return;
      }
      const person = this.connectionsPerson.trim();
      this.connections = (await this.read(CONNECTIONS_URL + (person ? '?person=' + encodeURIComponent(person) : ''))) || [];
    },

    /** Reads the first page of the record for the filters typed. */
    async loadCalls() {
      const page = await this.read(this.callsUrl(null));
      this.calls = page ? page.calls : [];
      this.callsNext = page ? page.next : null;
    },

    /** Reads the next, older page of the record. */
    async moreCalls() {
      if (this.callsNext === null) return;
      const page = await this.read(this.callsUrl(this.callsNext));
      if (!page) return;
      this.calls = this.calls.concat(page.calls);
      this.callsNext = page.next;
    },

    callsUrl(before) {
      const query = new URLSearchParams();
      const person = this.callsPerson.trim();
      const application = this.callsApplication.trim();
      if (person) query.set('person', person);
      if (application) query.set('application', application);
      if (before !== null) query.set('before', before);
      query.set('limit', CALLS_PAGE);
      return CALLS_URL + '?' + query.toString();
    },

    // ---- the access ----

    /** The switch: turning access on applies at once, turning it off asks first, since it ends every connection. */
    toggle(on) {
      if (on) {
        this.saveAccess(true);
      } else {
        this.confirmOff = true;
      }
    },

    closeConfirmOff() {
      this.confirmOff = false;
      this.error = '';
    },

    async turnOff() {
      if (await this.saveAccess(false)) this.confirmOff = false;
    },

    saveRoles() {
      return this.saveAccess(this.access.enabled);
    },

    async saveAccess(enabled) {
      const done = await this.send('PUT', ACCESS_URL, { enabled: enabled, roles: this.draftRoles });
      if (done) await this.load();
      return done;
    },

    // ---- the connections ----

    openEnd(connection, own) {
      this.error = '';
      this.endTarget = { connection: connection, own: own };
    },

    closeEnd() {
      this.endTarget = null;
      this.error = '';
    },

    async endConnection() {
      const target = this.endTarget;
      if (!target) return;
      const url = (target.own ? MINE_URL : CONNECTIONS_URL) + '/' + encodeURIComponent(target.connection.id);
      const done = await this.send('DELETE', url, null);
      if (!done) return;
      this.endTarget = null;
      await Promise.all(this.canManage ? [this.loadMine(), this.loadConnections()] : [this.loadMine()]);
    },

    // ---- what a row shows ----

    /** The assistant of a connection or a call, by the name it gave, else the host it identified itself from. */
    assistantName(entry) {
      return entry.clientName || entry.clientHost || this.t('shell.assistants.unnamed', 'Unnamed assistant');
    },

    /** The application a connection or a call was for; the endpoint of every application has none. */
    applicationName(entry) {
      return entry.application || this.t('shell.assistants.everyApplication', 'Every application');
    },

    signInLabel(call) {
      switch (call.signIn) {
        case 'OAUTH':
          return this.t('shell.assistants.signIn.OAUTH', 'Assistant connection');
        case 'BEARER':
          return this.t('shell.assistants.signIn.BEARER', 'Access token');
        case 'BASIC':
          return this.t('shell.assistants.signIn.BASIC', 'Password');
        default:
          return this.t('shell.assistants.signIn.SESSION', 'Session');
      }
    },

    outcomeLabel(call) {
      switch (call.outcome) {
        case 'OK':
          return this.t('shell.assistants.outcome.OK', 'Answered');
        case 'ERROR':
          return this.t('shell.assistants.outcome.ERROR', 'Failed');
        case 'UNKNOWN_TOOL':
          return this.t('shell.assistants.outcome.UNKNOWN_TOOL', 'Unknown tool');
        case 'RATE_LIMITED':
          return this.t('shell.assistants.outcome.RATE_LIMITED', 'Too many calls');
        // A tool that changes data only proposes (#9353): the proposal, and what became of it.
        case 'PROPOSED':
          return this.t('shell.assistants.outcome.PROPOSED', 'Proposed');
        case 'CONFIRMED':
          return this.t('shell.assistants.outcome.CONFIRMED', 'Confirmed');
        case 'DISMISSED':
          return this.t('shell.assistants.outcome.DISMISSED', 'Dismissed');
        case 'REFUSED':
          return this.t('shell.assistants.outcome.REFUSED', 'Refused at confirmation');
        case 'EXPIRED':
          return this.t('shell.assistants.outcome.EXPIRED', 'Expired');
        case 'INTERRUPTED':
          return this.t('shell.assistants.outcome.INTERRUPTED', 'Outcome not known');
        default:
          return this.t('shell.assistants.outcome.TOO_LARGE', 'Result too large');
      }
    },

    outcomeVariant(call) {
      if (call.outcome === 'OK' || call.outcome === 'CONFIRMED') return 'positive';
      if (call.outcome === 'PROPOSED') return 'information';
      if (call.outcome === 'DISMISSED' || call.outcome === 'EXPIRED') return 'outline';
      return call.outcome === 'ERROR' ? 'negative' : 'warning';
    },

    time(iso) {
      if (!iso) return '';
      const date = new Date(iso);
      return isNaN(date.getTime()) ? iso : window.HarmoniaFormat.value(date, true);
    },

    bytes(n) {
      return window.HarmoniaFormat.bytes(n);
    },

    duration(millis) {
      return this.t('shell.assistants.milliseconds', '{{value}} ms', { value: window.HarmoniaFormat.number(millis, '#,##0') });
    },

    /** The limits in force, each with its label; zero or less means that limit is off. */
    get limits() {
      const limits = this.access && this.access.limits;
      if (!limits) return [];
      const off = this.t('shell.assistants.noLimit', 'No limit');
      const count = (n) => (n > 0 ? window.HarmoniaFormat.number(n, '#,##0') : off);
      return [
        { id: 'person', label: this.t('shell.assistants.limitPerson', 'Tool calls a minute for one person'), value: count(limits.callsPerPersonPerMinute) },
        { id: 'tenant', label: this.t('shell.assistants.limitTenant', 'Tool calls a minute for everybody together'), value: count(limits.callsPerTenantPerMinute) },
        { id: 'size', label: this.t('shell.assistants.limitSize', 'Largest result'), value: limits.maxResultBytes > 0 ? this.bytes(limits.maxResultBytes) : off },
        { id: 'days', label: this.t('shell.assistants.limitDays', 'Days a call stays on the record'), value: count(limits.recordRetentionDays) },
      ];
    },

    get changedText() {
      const access = this.access;
      if (!access || !access.changedBy) return this.t('shell.assistants.neverChanged', 'Nobody has turned assistant access on yet.');
      return this.t('shell.assistants.changed', 'Last changed by {{by}} on {{at}}', { by: access.changedBy, at: this.time(access.changedAt) });
    },

    // ---- the requests ----

    async read(url) {
      try {
        const response = await App.services.api.fetch(url, { headers: HEADERS, credentials: 'same-origin' });
        if (response.ok) return await response.json();
        // 404 on the person's connections: the platform does not play the authorization server
        if (response.status !== 404) this.error = this.messageFor(response.status, await this.refusalOf(response));
      } catch (e) {
        console.error('assistants: could not read', url, e);
        this.error = this.messageFor(0, null);
      }
      return null;
    },

    async send(method, url, body) {
      if (this.busy) return false;
      this.busy = true;
      this.error = '';
      try {
        const options = { method: method, headers: Object.assign({}, HEADERS), credentials: 'same-origin' };
        if (body !== null) {
          options.headers['Content-Type'] = 'application/json';
          options.body = JSON.stringify(body);
        }
        const response = await App.services.api.fetch(url, options);
        if (!response.ok) {
          this.error = this.messageFor(response.status, await this.refusalOf(response));
          return false;
        }
        return true;
      } catch (e) {
        console.error('assistants: the request failed', e);
        this.error = this.messageFor(0, null);
        return false;
      } finally {
        this.busy = false;
      }
    },

    async refusalOf(response) {
      try {
        return await response.json();
      } catch (e) {
        return null;
      }
    },

    /**
     * The words for a failed request: a refusal (400 / 409) is the server's sentence, already in the
     * user's language; any other status is this page's own sentence for it, never the server's text.
     */
    messageFor(status, refusal) {
      const quoted = status === 400 || status === 409 ? App.services.apiErrors.messageOf(refusal) : '';
      if (quoted) return quoted;
      switch (status) {
        case 401:
          return this.t('shell.assistants.error.session', 'Your session has expired. Reload the page to sign in again.');
        case 403:
          return this.t('shell.assistants.error.forbidden', 'Only the people who administer this tenant can do this.');
        case 404:
          return this.t('shell.assistants.error.gone', 'This connection has already ended.');
        default:
          return this.t('shell.assistants.error.failed', 'The server could not do this. Try again.');
      }
    },

    t(key, fallback, options) {
      return App.utils.shellT(key, fallback, options);
    },
  });
});
