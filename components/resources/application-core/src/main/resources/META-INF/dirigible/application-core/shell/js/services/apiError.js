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
 * Adopted from codbex-athena-app (js/services/apiError.js).
 *
 * apiErrors — localized, user-safe message catalog for API errors.
 *
 * The server's `errorMessage` is developer-facing and MUST NOT be shown to the
 * end-user (it is logged to the console by api.js). The UI selects what to
 * display based on `errorType` via the resolvers below.
 *
 * Each catalog line carries its shell key (application-core:shell.apiErrors.*) beside the English
 * text, so it renders in the user's language once the catalogs are loaded (#8350).
 */
(function (root) {
  const App = root.App = root.App || {};
  App.services = App.services || {};

  // A catalog entry is [shell key, English text]: the text renders until the catalogs load, and in
  // the default language; T() is absent only where i18n.js is not loaded.
  const localize = (entry) => (typeof root.T === 'function' ? root.T(entry[0], entry[1]) : entry[1]);

  App.services.apiErrors = {
    // Top-level errorType -> user-facing message.
    messages: {
      BadRequest:             ['application-core:shell.apiErrors.BadRequest', 'The request could not be completed. Please review your input.'],
      ValidationError:        ['application-core:shell.apiErrors.ValidationError', 'Please correct the highlighted fields.'],
      Unauthorized:           ['application-core:shell.apiErrors.Unauthorized', 'Your session has ended. Please sign in again.'],
      InsufficientPermission: ['application-core:shell.apiErrors.InsufficientPermission', 'You do not have permission to perform this action.'],
      TokenExpired:           ['application-core:shell.apiErrors.TokenExpired', 'Your session has expired. Please sign in again.'],
      NotFound:               ['application-core:shell.apiErrors.NotFound', 'The requested item could not be found.'],
      Conflict:               ['application-core:shell.apiErrors.Conflict', 'This is not allowed in the record\u2019s current state.'],
      UpstreamError:          ['application-core:shell.apiErrors.UpstreamError', 'A dependent service is unavailable. Please try again shortly.'],
      InternalServerError:    ['application-core:shell.apiErrors.InternalServerError', 'Something went wrong on our end. Please try again.'],
      NetworkError:           ['application-core:shell.apiErrors.NetworkError', 'Unable to reach the server. Check your connection and try again.'],
      // The user answered "Cancel" to the warnings a save raised (#7466) - nothing was written.
      ConfirmationDeclined:   ['application-core:shell.apiErrors.ConfirmationDeclined', 'Not saved - the warnings were not confirmed.'],
      // A 428 the client could not put to the user (a form-data request, or one naming no warnings).
      ConfirmationRequired:   ['application-core:shell.apiErrors.ConfirmationRequired', 'Not saved - this change needs a confirmation first.'],
    },

    // 422 cause errorType -> per-field message. Extend as backend cause types appear.
    fieldMessages: {
      NotNull:   ['application-core:shell.apiErrors.field.required', 'This field is required.'],
      Required:  ['application-core:shell.apiErrors.field.required', 'This field is required.'],
      NotEmpty:  ['application-core:shell.apiErrors.field.required', 'This field is required.'],
      Future:    ['application-core:shell.apiErrors.field.Future', 'Date must be in the future.'],
      Past:      ['application-core:shell.apiErrors.field.Past', 'Date must be in the past.'],
      Pattern:   ['application-core:shell.apiErrors.field.Pattern', 'This value has an invalid format.'],
      Email:     ['application-core:shell.apiErrors.field.Email', 'Enter a valid email address.'],
      Size:      ['application-core:shell.apiErrors.field.Size', 'This value has an invalid length.'],
      Min:       ['application-core:shell.apiErrors.field.Min', 'This value is too small.'],
      Max:       ['application-core:shell.apiErrors.field.Max', 'This value is too large.'],
      Duplicate: ['application-core:shell.apiErrors.field.Duplicate', 'This value already exists.'],
    },

    default: ['application-core:shell.apiErrors.default', 'Something went wrong. Please try again.'],

    /**
     * Top-level, user-safe message for an error.
     *
     * `fallback` is the caller's own, already translated sentence naming what failed ("Could not load
     * the line items."). For a fault - a 5xx or a request that never reached the server - it says more
     * than the generic type sentence and is preferred (dirigible #8781); for any other status the
     * type's sentence wins, and `fallback` stands in only for a type the catalog does not know.
     */
    messageFor(err, fallback) {
      const status = err && err.httpStatus;
      if (fallback && (status === 0 || status >= 500)) return fallback;
      const type = err && err.errorType;
      const entry = type && this.messages[type];
      return entry ? localize(entry) : (fallback || localize(this.default));
    },

    /**
     * The message for a REFUSAL - a business rule the server applied to something the user asked for
     * (a transition outside its `from:` statuses, a `checks:` gate) rather than a fault.
     *
     * Those messages are authored, in the intent, to be read by the person who pressed the button
     * ("VoidSalesInvoice is allowed only from status [3, 4] - current status is [6]"), so here the
     * server's text IS the user-facing text and the generic catalog line would destroy the only
     * information the response carried (dirigible #7073). Restricted to the two statuses that mean
     * "your request was refused" - 400 and 409; every other failure keeps going through messageFor,
     * where a developer-facing errorMessage never reaches the screen.
     */
    refusalMessageFor(err, fallback) {
      return this.refusalText(err) || this.messageFor(err, fallback);
    },

    /**
     * The sentence an error body carries - the ONE field every client reads (dirigible #8856): the
     * body's `message`, which the server translated into the request's language. Two older shapes
     * are read only when the body has no `message` at all: `errorMessage`, and `error`, in which an
     * application generated before #8850 answers a transition or a generate refusal (elsewhere
     * `error` is the HTTP reason phrase). A body that is not JSON has no sentence - the platform
     * answers none in plain text.
     *
     * Not a gate: the text is shown only through `refusalText`, i.e. for a 400 or a 409.
     */
    messageOf(body) {
      if (!body || typeof body !== 'object') return '';
      if (typeof body.message === 'string') return body.message;
      if (typeof body.errorMessage === 'string') return body.errorMessage;
      return typeof body.error === 'string' ? body.error : '';
    },

    /**
     * The server's own text when - and only when - the response is a refusal we may quote, else ''.
     *
     * The gate is the whole safety of every caller that shows or reads the server's message: with
     * `spring.web.error.include-message=always` a 500 carries the raw exception text, so a Hibernate
     * failure quoting a column name that happens to be a form field would otherwise reach the screen
     * (dirigible #7151). 400 and 409 are the two statuses that mean "your request was refused", where
     * the text is a sentence authored for the person who pressed the button.
     *
     * A refusal is one such sentence. A markup blob or an essay is a proxy/container error page that
     * happens to carry the same status - those keep the catalog line rather than pasting an HTML
     * document into a toast. A body carrying a `messageKey` is neither: our server built its sentence
     * from a catalog, so it is quoted whatever its length or characters (dirigible #9546) - a delete
     * refusal lists every kind of record in the way, one per line, and a pattern refusal may quote a
     * `(?<name>...)`. Every refusal is rendered as text, never as markup.
     */
    refusalText(err) {
      const status = err && err.httpStatus;
      if (status !== 400 && status !== 409) return '';
      const message = typeof (err && err.errorMessage) === 'string' ? err.errorMessage.trim() : '';
      if (!message) return '';
      if (err.messageKey) return message;
      return (message.length <= 300 && message.indexOf('<') === -1) ? message : '';
    },

    /** Per-field message for a single 422 errorCauses[] entry. */
    fieldMessageFor(cause) {
      const type = cause && cause.errorType;
      const entry = type && this.fieldMessages[type];
      return localize(entry || this.default);
    },

    /**
     * The property a server rejection NAMES, or null.
     *
     * The generated controllers reject a bad write as a plain 400 or 409 rather than a structured
     * 422 with errorCauses, naming the property in the body's `field` - a required value, a unique
     * one repeated, a `checks:` rule about one field (#8596, #8597). Read that way it is a per-field
     * rejection, and answering it with the generic banner tells the user nothing about which field
     * to fix. A server that does not send `field` (an application generated earlier) names the
     * property in single quotes inside its sentence ("The 'TaxRate' property is required"), which
     * is read as a fallback.
     *
     * `knownNames` is one half of the gate that keeps the developer-facing rule intact: only a
     * quoted token that IS a field of the form in hand is recognised, so an arbitrary refusal (a
     * stack-trace reason, an internal identifier) still falls back to the catalog message. The
     * other half is `refusalText` - a 500 carries the raw exception text, and a JDBC failure
     * quoting a column name doubling as a form field would name that field on the strength of a
     * fault (dirigible #7151).
     */
    namedProperty(err, knownNames) {
      const text = this.refusalText(err);
      const known = new Set(knownNames || []);
      if (text && err.field) return known.has(err.field) ? err.field : null;
      const pattern = /'([A-Za-z_][A-Za-z0-9_]*)'/g;
      let match;
      while ((match = pattern.exec(text)) !== null) {
        if (known.has(match[1])) return match[1];
      }
      return null;
    },

    /**
     * The server's message rewritten for a person: every quoted property name it carries is
     * replaced by that property's display label ("The 'Tax Rate' property is required").
     * `labels` maps a property name to its label; an unmapped name is left as it stands.
     *
     * Quoted through `refusalText`, so a response that is not a refusal yields '' rather than
     * developer-facing text - the callers reach here only after `namedProperty` said yes, which
     * is the same gate. A message the server resolved from a catalog (it carries a `messageKey`)
     * already names the property by its label in the reader's language, and is quoted as it is.
     */
    messageWithLabels(err, labels) {
      const text = this.refusalText(err);
      if (err && err.messageKey) return text;
      const map = labels || {};
      return text.replace(/'([A-Za-z_][A-Za-z0-9_]*)'/g,
        (whole, name) => (Object.prototype.hasOwnProperty.call(map, name) ? `'${map[name]}'` : whole));
    },
  };
})(window);
