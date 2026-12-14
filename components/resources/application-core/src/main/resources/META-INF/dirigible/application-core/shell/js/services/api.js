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
/**
 * Adopted from codbex-athena-app (js/services/api.js).
 *
 * ApiError — rich error thrown by api.request() for any non-OK response or
 * transport failure. Extends Error so legacy `err.message` access keeps working,
 * but `err.message` is the DEVELOPER-facing text and MUST NOT be shown to the
 * end-user. UI code selects localized text via App.services.apiErrors.
 *
 * Error body contract:
 *   { errorType, errorMessage, errorCauses: [{ errorType, errorMessage, field }], requestId }
 *
 * A refusal of one property's value also names it as `field` (#8596, #8597), and a refusal resolved
 * from a translation catalog carries its `messageKey`.
 *
 * `requestId` is the id the platform gave the failed request (#7948) - from the body, else the
 * X-Request-Id response header. It is safe to show: a user quotes it, and an issue report carries it
 * so the operator finds the request's log lines.
 *
 * `bodyMessage` is the body's own `message` and nothing else - empty when the server sent none (a
 * failure's text is dropped everywhere but the staff shells' paths, #9097 / #9124), where
 * `errorMessage` falls back to the HTTP reason phrase.
 */
class ApiError extends Error {
  constructor({ httpStatus, errorType, errorMessage, errorCauses, requestId, field, messageKey, bodyMessage } = {}) {
    super(errorMessage || String(httpStatus || ''));
    this.name = 'ApiError';
    this.isApiError = true;
    this.httpStatus = httpStatus || 0;          // 0 == transport/network failure
    this.errorType = errorType || null;
    this.errorMessage = errorMessage || '';     // dev-facing — never shown to user
    this.errorCauses = Array.isArray(errorCauses) ? errorCauses : [];
    this.requestId = requestId || null;
    this.field = typeof field === 'string' && field ? field : null;
    this.messageKey = typeof messageKey === 'string' && messageKey ? messageKey : null;
    this.bodyMessage = typeof bodyMessage === 'string' ? bodyMessage.trim() : '';
  }
}

App.services.ApiError = ApiError;

/**
 * The last failed requests of this page, newest first (#7948) - what "Report an issue" pre-fills its
 * report with. The developer message is kept: the reporter sees the bundle before sending, and the
 * server redacts it.
 */
App.services.recentFailures = {
  max: 10,
  items: [],
  record(method, path, err) {
    this.items.unshift({
      at: new Date().toISOString(),
      method: method,
      path: path,
      status: err.httpStatus,
      errorType: err.errorType,
      errorMessage: err.errorMessage,
      requestId: err.requestId,
    });
    if (this.items.length > this.max) this.items.length = this.max;
  },
};

/**
 * The generated controllers that refused this page a READ (#8728). A role may write invoices without
 * reading customers, and every page that shows an invoice's customer asks the customer controller -
 * its list for the picker, the stored row by id, the label of an Inbox subject. The first 403 on a read
 * is remembered per controller; every later read of that controller fails at once with the same
 * refusal and sends nothing, so a narrow role costs one refusal per controller and page instead of a
 * row of them. A page asks `readRefused(url)` (basePage) to show what it cannot list as a stored value.
 *
 * Only a generated Java controller (`/services/java/.../<Name>Controller`) is tracked, and only its
 * reads: a GET, or a POST to `/search` or `/count`. `/access` is never refused - it is what answers
 * which gates the caller passes. A reload starts afresh, as does a role the caller gains meanwhile.
 * `controllers` becomes reactive once Alpine starts, so a page that renders from it re-renders when
 * the refusal arrives.
 */
App.services.readRefusals = {
  controllers: {},

  // The generated controller a URL addresses, or null for any other URL.
  controllerOf(url) {
    const path = String(url || '').split(/[?#]/)[0];
    const match = path.match(/^(.*\/services\/java\/.*?[^/]Controller)(\/.*)?$/);
    return match ? { controller: match[1], rest: match[2] || '' } : null;
  },

  // The controller a request READS, or null when the request is not a tracked read.
  readOf(method, url) {
    const target = this.controllerOf(url);
    if (!target || target.rest === '/access') return null;
    const read = method === 'GET' || (method === 'POST' && /^\/(search|count)\/?$/.test(target.rest));
    return read ? target.controller : null;
  },

  remember(method, url, err) {
    const controller = this.readOf(method, url);
    if (controller && err.httpStatus === 403) {
      this.controllers[controller] = { errorType: err.errorType, errorMessage: err.errorMessage, requestId: err.requestId };
    }
  },

  // The refusal a read of an already-refusing controller fails with, or null.
  refusalFor(method, url) {
    const controller = this.readOf(method, url);
    const refusal = controller ? this.controllers[controller] : null;
    return refusal ? new ApiError({ httpStatus: 403, ...refusal }) : null;
  },

  // Whether reads of the controller a URL addresses were refused on this page.
  has(url) {
    const target = this.controllerOf(url);
    return !!(target && this.controllers[target.controller]);
  },
};

document.addEventListener('alpine:init', () => {
  App.services.readRefusals.controllers = Alpine.reactive(App.services.readRefusals.controllers);
});

App.services.api = {
  // Base URL for this application's generated REST controllers. Read from the
  // generated config (js/config.js) so this file stays model-independent; a shell
  // without REST entities of its own leaves it empty.
  get baseUrl() {
    return (App.config && App.config.restBase) || '';
  },

  // Base URLs for OTHER backend modules, referenced by a logical name via
  // request(method, url, body, { base: 'name' }). Populate per app as needed.
  baseUrls: {},

  // Resolve the base URL for a request from its options:
  //   { baseUrl: '…' } explicit override  >  { base: 'name' } named module  >  default.
  resolveBaseUrl(opts = {}) {
    // Note: check for `undefined`, not truthiness — `{ baseUrl: '' }` is a valid
    // override meaning "the url is already absolute, prepend nothing".
    if (opts.baseUrl !== undefined) return opts.baseUrl;
    if (opts.base) {
      const named = this.baseUrls[opts.base];
      if (!named) throw new Error(`[api] unknown base '${opts.base}' — add it to App.services.api.baseUrls`);
      return named;
    }
    return this.baseUrl;
  },

  // Canonical HTTP status -> errorType, so errorType is always populated even
  // when the server omits a structured body.
  typeFromStatus(status) {
    switch (status) {
      case 400: return 'BadRequest';
      case 401: return 'Unauthorized';
      case 403: return 'InsufficientPermission';
      case 404: return 'NotFound';
      case 409: return 'Conflict';
      case 422: return 'ValidationError';
      case 428: return 'ConfirmationRequired';
      case 502: return 'UpstreamError';
      default:  return 'InternalServerError';
    }
  },

  // The app's single language flag (the Region & Language setting, an Alpine store). Sent as
  // Accept-Language on every call so the SAME flag drives the backend: generated multilingual
  // repositories overlay <TABLE>_LANG values for it. Absent store (standalone pages) -> no header
  // override (the browser's own Accept-Language applies). Waits for the store to settle its value
  // against the platform's supported set: a saved code the instance does not offer is replaced by
  // the default once the set arrives, and a list fetched before that rendered in the other language
  // (#7558).
  async language() {
    let locale;
    try { locale = window.Alpine && Alpine.store('locale'); } catch (e) { return null; }
    if (!locale) return null;
    await locale.settled();
    return locale.value || null;
  },

  // A raw fetch in the app's language (#9357), for a caller that reads the response itself - a
  // store's own status handling, a file or a PDF - but whose answer still carries text a person
  // reads: a refusal, a server-written label, overlaid data. The language flag goes out as
  // Accept-Language, as from request(), unless the caller set one; nothing else of request() applies.
  async fetch(url, init = {}) {
    const language = await this.language();
    return fetch(url, language ? { ...init, headers: { 'Accept-Language': language, ...init.headers } } : init);
  },

  // The browser's IANA time zone ('Europe/Sofia'), or null where Intl cannot name it.
  timeZone() {
    try { return Intl.DateTimeFormat().resolvedOptions().timeZone || null; } catch (e) { return null; }
  },

  // request(method, url, body, opts?) — opts selects the base URL for this call:
  //   { baseUrl } explicit override, or { base } named entry in baseUrls.
  async request(method, url, body, opts = {}) {
    const baseUrl = this.resolveBaseUrl(opts);

    // A FormData body is a multipart upload: send it as-is and let the browser set the
    // Content-Type (with its boundary) — never JSON-encode it or override the header.
    const isForm = (typeof FormData !== 'undefined') && (body instanceof FormData);

    // X-Requested-With marks the call as programmatic for browsers without Sec-Fetch-Mode: the
    // server then answers an expired session with a PLAIN 401 (no Basic challenge), so the
    // browser's native login dialog never pops over a background poll.
    // A caller may pin the Accept header for THIS call ({ accept: 'text/plain' }) - e.g. the
    // monitoring Logs page, whose file endpoint produces text/plain and answers 406 to a JSON-only
    // Accept before the handler even runs. JSON stays the default.
    const headers = { 'Accept': opts.accept || 'application/json', 'X-Requested-With': 'XMLHttpRequest' };
    if (!isForm) headers['Content-Type'] = 'application/json';
    // A caller may pin the request language for THIS call ({ language: 'bg' }) — e.g. Print, where the
    // chosen print language must drive the multilingual data overlay, not the UI locale. Absent the
    // override, the app's single language flag (the Region & Language store) applies as before.
    const language = opts.language !== undefined ? opts.language : await this.language();
    if (language) headers['Accept-Language'] = language;
    // The warning codes the user already confirmed for THIS write (the repeat below, #7466).
    if (opts.confirmWarnings && opts.confirmWarnings.length) headers['X-Confirm-Warnings'] = opts.confirmWarnings.join(',');
    // The zone this page draws wall-clock times in (#8097): a server rule that reads one - a slots
    // window, 09:00-18:00 - reads it in the zone the picker showed it in, not the server's. Sent only
    // to a relative URL: on a cross-origin call a custom header needs the CORS preflight to grant it,
    // and there the server's own zone applies.
    const timeZone = this.timeZone();
    if (timeZone && !/^([a-z][a-z0-9+.-]*:)?\/\//i.test(`${baseUrl}${url}`)) headers['X-Time-Zone'] = timeZone;

    // A read of a controller that already refused this page fails as it did, unsent (#8728).
    const refusal = App.services.readRefusals.refusalFor(method, `${baseUrl}${url}`);
    if (refusal) throw refusal;

    let r;
    try {
      r = await fetch(`${baseUrl}${url}`, {
        method,
        headers,
        body: body ? (isForm ? body : JSON.stringify(body)) : undefined,
        credentials: 'same-origin'
      });
    } catch (e) {
      const err = new ApiError({ httpStatus: 0, errorType: 'NetworkError', errorMessage: e.message });
      // The URL is data, never the format string: a `%` in a path would otherwise be read as a directive.
      console.error('[api] %s %s failed:', method, `${baseUrl}${url}`, err.errorMessage);
      App.services.recentFailures.record(method, `${baseUrl}${url}`, err);
      throw err;
    }

    if (r.ok) {
      // A success can carry an empty body (204, or a 200 from an action endpoint such as task
      // claim/complete). Reading r.json() on an empty body throws "Unexpected end of JSON input",
      // so read text first and only parse when there's something to parse.
      const text = r.status === 204 ? '' : await r.text();
      let result = null;
      if (text) {
        try { result = JSON.parse(text); } catch (_) { result = text; }
      }
      // A paged listing names the size of the whole collection in X-Total-Count (the Inbox, #7977);
      // { withTotal: true } hands it back next to the page, null when the server sent none.
      if (opts.withTotal) {
        const header = r.headers.get('X-Total-Count');
        return { items: result, total: header === null || header === '' ? null : Number(header) };
      }
      return result;
    }

    // Non-OK: read the body ONCE as text, then attempt to parse the structured error.
    const raw = await r.text().catch(() => '');
    let parsed = null;
    if (raw) {
      try { parsed = JSON.parse(raw); } catch (_) { /* non-JSON body */ }
    }

    // A soft `severity: warn` check (#7466): the write is legitimate but the user must confirm it
    // first. Ask once, listing every warning, and repeat the SAME request naming the codes confirmed -
    // so every generated form, line dialog and detail panel gets the prompt without a line of its own.
    // A warning that appears only on the repeat (the data changed in between) is asked about again.
    if (r.status === 428 && parsed && Array.isArray(parsed.warnings) && parsed.warnings.length && !isForm) {
      const confirmed = await App.services.confirmWarnings(parsed.warnings);
      if (confirmed) {
        return this.request(method, url, body, { ...opts, confirmWarnings: parsed.warnings.map(w => w.code) });
      }
      throw new ApiError({ httpStatus: r.status, errorType: 'ConfirmationDeclined', errorMessage: parsed.message || 'Warnings not confirmed' });
    }

    const requestId = (parsed && typeof parsed === 'object' && parsed.requestId) || r.headers.get('X-Request-Id');
    const err = parsed && typeof parsed === 'object'
      ? new ApiError({
          httpStatus: r.status,
          errorType: parsed.errorType || parsed.code || this.typeFromStatus(r.status),
          // The body's one sentence (#8856), read the way every client reads it - including the
          // `error` an application generated before #8850 answers a refusal in (#7073).
          errorMessage: App.services.apiErrors.messageOf(parsed) || r.statusText,
          errorCauses: parsed.errorCauses,
          requestId,
          field: parsed.field,
          messageKey: parsed.messageKey,
          bodyMessage: parsed.message,
        })
      : new ApiError({
          httpStatus: r.status,
          errorType: this.typeFromStatus(r.status),
          errorMessage: raw || r.statusText,
          requestId,
        });

    console.error('[api] %s %s -> %s %s:', method, `${baseUrl}${url}`, err.httpStatus, err.errorType, err.errorMessage, err.errorCauses);
    App.services.recentFailures.record(method, `${baseUrl}${url}`, err);
    App.services.readRefusals.remember(method, `${baseUrl}${url}`, err);
    throw err;
  },

  // Thin verb helpers over request(). `opts` selects the base URL (see request).
  get(url, opts)        { return this.request('GET', url, undefined, opts); },
  post(url, body, opts) { return this.request('POST', url, body, opts); },
  put(url, body, opts)  { return this.request('PUT', url, body, opts); },
  delete(url, opts)     { return this.request('DELETE', url, undefined, opts); },

  // getAll(url, opts?) — fetch an ENTIRE collection, transparently paging past the
  // generated controllers' default page size. A bare GET on a list controller returns
  // only its first page ($limit defaults to 20), which silently truncated client-side-
  // paginated lists and relationship dropdowns to 20 rows. This walks $limit/$offset
  // pages until a short (or empty) page, concatenating the results. Use it wherever the
  // UI needs the whole set (entity lists with client-side pagination, dropdown options);
  // keep get() for single records and /count.
  async getAll(url, opts = {}) {
    const pageSize = 1000;
    const sep = url.includes('?') ? '&' : '?';
    const all = [];
    let previousFirst = null;
    for (let offset = 0;; offset += pageSize) {
      const page = await this.get(`${url}${sep}$limit=${pageSize}&$offset=${offset}`, opts);
      if (!Array.isArray(page) || page.length === 0) break;
      // An endpoint that ignores $limit/$offset answers every page with the whole set, so a set of
      // pageSize or more rows never ends the walk (dirigible #7982). A page larger than asked for IS
      // the whole set; a page that starts where the last one started is the same page again.
      const first = JSON.stringify(page[0]);
      if (offset > 0 && first === previousFirst) break;
      previousFirst = first;
      if (page.length > pageSize) {
        if (offset === 0) all.push(...page);
        break;
      }
      all.push(...page);
      if (page.length < pageSize) break;
    }
    return all;
  },
};

/**
 * Ask the user to confirm the warnings a write raised (#7466) - resolves true to go ahead. The page
 * that made the call knows nothing about it: the dialog is mounted on the body for the one question
 * and removed once answered. Rendered with the shell's Harmonia dialog when Alpine is running, and as
 * the browser's own confirm otherwise (a standalone page), so the question is never skipped.
 *
 * @param warnings [{ code, message }] as the server listed them
 * @returns {Promise<boolean>}
 */
App.services.confirmWarnings = function (warnings) {
  // The shell catalog's keys are namespaced: a bare 'warnings.title' resolved against no catalog and
  // the dialog stayed English in every language (#7610).
  // T is called directly, never through App.utils.shellT: the capture page and the task form load this
  // file with i18n.js but without app.js, so there is no App.utils on them.
  const title = T('application-core:shell.warnings.title', 'Please confirm');
  const question = T('application-core:shell.warnings.question', 'Do you want to save anyway?');
  const messages = warnings.map(w => w.message);
  if (!window.Alpine || typeof document === 'undefined') {
    return Promise.resolve(window.confirm(title + '\n\n' + messages.join('\n') + '\n\n' + question));
  }
  return new Promise(resolve => {
    const host = document.createElement('div');
    // Alpine initialises the Harmonia directives of the subtree; the dialog itself needs no state.
    // It is mounted CLOSED and opened on the next frame: the overlay directive starts hidden and
    // opens only on a CHANGE of data-open, which it can observe only once Alpine has attached it.
    host.setAttribute('x-data', '{}');
    host.innerHTML = `
      <div x-h-dialog-overlay data-open="false">
        <div x-h-dialog role="alertdialog" aria-modal="true">
          <div x-h-dialog-header>
            <h2 x-h-dialog-title></h2>
          </div>
          <div x-h-dialog-content>
            <ul class="warnings-list"></ul>
            <p class="warnings-question mt-2"></p>
          </div>
          <div x-h-dialog-footer>
            <button type="button" x-h-button data-variant="outline" data-answer="no"></button>
            <button type="button" x-h-button data-variant="primary" data-answer="yes"></button>
          </div>
        </div>
      </div>`;
    // Text goes in through textContent, never markup: the messages are authored in the model, but a
    // dialog is no place to trust that.
    host.querySelector('[x-h-dialog-title]').textContent = title;
    const list = host.querySelector('.warnings-list');
    for (const message of messages) {
      const item = document.createElement('li');
      item.textContent = message;
      list.appendChild(item);
    }
    host.querySelector('.warnings-question').textContent = question;
    const no = host.querySelector('[data-answer="no"]');
    const yes = host.querySelector('[data-answer="yes"]');
    no.textContent = T('application-core:shell.warnings.cancel', 'Cancel');
    yes.textContent = T('application-core:shell.warnings.confirm', 'Save anyway');
    const answer = (confirmed) => {
      document.removeEventListener('keydown', onKey, true);
      host.remove();
      resolve(confirmed);
    };
    const onKey = (event) => {
      if (event.key === 'Escape') {
        event.stopPropagation();
        answer(false);
      }
    };
    no.addEventListener('click', () => answer(false));
    yes.addEventListener('click', () => answer(true));
    document.addEventListener('keydown', onKey, true);
    document.body.appendChild(host);
    // A task, not a frame: Alpine attaches the directive in the microtask after the append, and a
    // frame never comes in a background tab. Opening focuses the first button - Cancel, the answer
    // that writes nothing.
    setTimeout(() => host.querySelector('[x-h-dialog-overlay]').setAttribute('data-open', 'true'), 0);
  });
};
