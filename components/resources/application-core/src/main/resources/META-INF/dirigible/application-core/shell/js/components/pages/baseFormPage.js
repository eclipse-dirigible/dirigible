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
 * Adopted from codbex-athena-app (js/components/pages/baseFormPage.js).
 *
 * baseFormPage — mixin for form page components. Extends basePage — spread this
 * instead of basePage in form pages.
 *
 * Provides: errors, saveFailureMessage, loadFailureMessage, unmatchedCauses, serverErrors,
 *           fieldMap, clearError, resetSaveOutcome, dropStaleServerErrors, rememberServerErrors,
 *           refusedErrors, following, followsSettled, validateOnBlur, scrollToSummary, navigateBack, refreshIcons,
 *           applyApiError, mapCauses, applyLoadError, inlineCreated,
 *           adoptCreatedOption, rememberInlineCreated, savedAlongside
 *           (the relation pickers - pickerRows, searchPicker - are basePage's).
 *
 * NOTE: Do NOT put ES6 getters in this object — the spread operator invokes
 * them at spread-time and copies the result as a plain value, breaking Alpine
 * reactivity. Define getters (e.g. errorCount) directly on the page component.
 */
function baseFormPage() {
  return {
    ...basePage(),

    errors: {},
    saveFailureMessage: '',
    loadFailureMessage: '',
    // 422 causes that could not be matched to a form field. Surfaced in the
    // summary so they are never silently dropped.
    unmatchedCauses: [],
    // Per-page override: maps a backend errorCauses[].field name to this page's
    // `errors` key when they differ.
    fieldMap: {},
    // Per-page override: maps a field name to its display label, used to render a server
    // rejection that names the property ("The 'TaxRate' property is required") in the user's
    // own vocabulary. Unmapped names are shown as the server wrote them.
    fieldLabels: {},
    // The field errors the last refused save put on screen, each with the value it refused (#8637).
    serverErrors: {},

    clearError(field) {
      if (this.errors[field]) this.errors[field] = '';
      if (this.errors.__summary) this.errors.__summary = '';
      this.unmatchedCauses = [];
    },

    // Called by a save before it validates, so each attempt shows only its own outcome (#8637): the
    // previous refusal's sentence must not stay beside the next attempt's own summary.
    resetSaveOutcome() {
      this.saveFailureMessage = '';
      this.unmatchedCauses = [];
      this.serverErrors = {};
    },

    // A server field error is about the value the server refused, so it goes once the field holds
    // another one (#8637) - whether or not the field has a client rule (a duplicate key has none, and
    // validateOnBlur skips such a field). Bound as the form's x-effect, so it re-runs as those fields
    // change; an error the client's own rules have since written is left to them.
    dropStaleServerErrors() {
      for (const [field, refused] of Object.entries(this.serverErrors)) {
        if (JSON.stringify(this.form[field]) === refused.value) continue;
        delete this.serverErrors[field];
        if (this.errors[field] !== refused.message) continue;
        this.errors[field] = '';
        if (this.errors.__summary === refused.message) this.errors.__summary = '';
      }
      this.dropStaleCheckErrors();
      this.dropStaleRefusals();
    },

    // The errors of the fields whose picker shows a text it refused (#9645), as { <Property>: hint }:
    // validate() adds them to the schema's, the model behind such a field being the value it held before.
    refusedErrors() {
      this.refusedFields = Object.fromEntries(this.refusedPickers('form').map(({ field, hint }) => [field, hint]));
      return { ...this.refusedFields };
    },
    refusedFields: {},

    // Such an error goes once the picker took a text, or was emptied.
    dropStaleRefusals() {
      if (!this.pickerChanges) return;
      const refused = new Set(this.refusedPickers('form').map(({ field }) => field));
      for (const [field, hint] of Object.entries(this.refusedFields)) {
        if (refused.has(field)) continue;
        delete this.refusedFields[field];
        if (this.errors[field] !== hint) continue;
        this.errors[field] = '';
        if (!Object.keys(this.errors).some((key) => key !== '__summary' && this.errors[key])) this.errors.__summary = '';
      }
    },

    // The lookups that fill a field from another one (follows, Depends-On) and have not answered yet.
    followsRunning: [],

    // Remembers a lookup until it has settled; the page passes every one it starts through here.
    following(lookup) {
      const settled = lookup.finally(() => {
        this.followsRunning = this.followsRunning.filter((running) => running !== settled);
      });
      this.followsRunning.push(settled);
      return settled;
    },

    // Waits until no such lookup is running, including the ones an answer started in turn (#9635): a
    // save right after typing would otherwise send what was filled for the previous text. The tick
    // lets the watchers of the last change start theirs. Answers whether the page is still shown.
    async followsSettled() {
      await this.$nextTick();
      while (this.followsRunning.length) {
        await Promise.allSettled(this.followsRunning);
        await this.$nextTick();
      }
      return !this.pageLeft;
    },

    /**
     * The save payload with every following value the page has no answer for sent empty (#9708): what
     * the form still shows was found for an earlier input, and sent it would read as the user's own.
     * A value read through such a one is unanswered with it; one the user set is theirs.
     */
    releaseUnanswered(follows, payload) {
      this.unanswered = [];
      const released = { ...payload };
      for (const { name, derived } of follows) {
        if (derived || !(name in payload) || !this.isUnanswered(follows, name)) continue;
        released[name] = null;
        this.unanswered.push(name);
      }
      return released;
    },
    /**
     * Whether the server decides on the following value `name`: a save sends it empty (releaseUnanswered).
     * That is one whose last lookup failed, or one saved before the page asked for the first time - its
     * other parts may still load - while an input is no longer the loaded one. On a create page a value
     * the page did not compute came from the caller (a URL prefill, typed early) and is theirs.
     * `by` is a single name in a page generated before dates were on the list.
     */
    isUnanswered(follows, name, seen = []) {
      const followed = follows.find((f) => f.name === name);
      if (!followed || seen.includes(name)) return false;
      const state = this['follows' + name];
      if (state ? !state.on : !this.holdsLoaded(name)) return false;
      const undecided = !state || (!state.decided && !followed.derived);
      if (undecided && !followed.derived && !this.isEdit && (this.form[name] ?? '') !== '') return false;
      const inputs = [].concat(followed.by);
      const changed = this.inputsChanged(inputs);
      // The server keeps a stored value beside its stored inputs, so that one is sent as it is.
      const kept = undecided && this.loadedForm && !changed && (this.form[name] ?? '') !== '';
      return !!(state && state.failed && !kept) || (undecided && changed)
        || inputs.some((by) => this.isUnanswered(follows, by, [...seen, name]));
    },

    // Whether the form still holds what the record filled `name` with - on a create page, anything.
    holdsLoaded(name) {
      const loaded = this.loadedForm || this.form;
      return String(loaded[name] ?? '') === String(this.form[name] ?? '');
    },

    // Whether one of `inputs` is not what the record filled it with - on a create page, is filled at all.
    inputsChanged(inputs) {
      const loaded = this.loadedForm || (this.isEdit ? this.form : {});
      return inputs.some((input) => String(loaded[input] ?? '') !== String(this.form[input] ?? ''));
    },

    // The form as the record last filled it, before the user can edit it - null on a create page.
    loadedForm: null,

    /**
     * What the page knows of the following value `name` before the first answer: the inputs `by` the
     * record was loaded with, and whether the value is still the loaded one. The form shows while the
     * rest of the page still loads, so either may have been edited by now.
     */
    followState(name, by) {
      const loaded = this.loadedForm || this.form;
      return { on: this.holdsLoaded(name), value: null, pass: 0, decided: false, from: by.map((input) => loaded[input]) };
    },

    /**
     * After the form took over the stored record again (a save that stays on the page, a re-read): what
     * the following values hold is the server's by now, not the user's, so whether each one follows is
     * decided anew, by the first answer for the stored input. One stored empty
     * follows from the next change of its input: filling it here would leave an unsaved change nobody
     * made. The first load of a page leaves it to init.
     */
    refollow(follows) {
      // A page saved while the rest of it still loads has no states yet: they start from this record.
      this.loadedForm = { ...this.form };
      if (this.isPreview) return;
      const followed = follows.filter(({ name, derived }) => !derived && this['follows' + name]);
      const held = (name) => (this.form[name] ?? '') !== '';
      for (const { name, by } of followed) {
        const state = this['follows' + name];
        state.pass++;
        Object.assign(state,
          { on: true, value: String(this.form[name] ?? ''), decided: !held(name), failed: false,
            from: [].concat(by).map((input) => this.form[input]) });
      }
      for (const { name } of followed) if (held(name)) this.following(this['applyFollows' + name]());
    },
    // The values the running save sent empty for that reason.
    unanswered: [],

    /**
     * After a refusal that names `name`: a value that was sent empty is shown empty, so that the
     * message is about what the user sees, and picking the record it had is a pick. One the user set
     * while the save was running stays.
     */
    showUnanswered(name) {
      const state = this['follows' + name];
      if (!this.unanswered.includes(name) || (state ? !state.on : !this.holdsLoaded(name))) return;
      if (state) state.value = null;
      this.form[name] = '';
    },

    // The error of a field a check required goes once the check's condition no longer holds (#9626):
    // the marker is gone by then, and the message would contradict it.
    dropStaleCheckErrors() {
      for (const [field, checks] of Object.entries(this.requiredChecks)) {
        if (!this.errors[field] || this.requiredByCheck(checks, this.form)) continue;
        if (!checks.some((check) => check.message && T(check.tkey, check.message) === this.errors[field])) continue;
        this.errors[field] = '';
        if (!Object.keys(this.errors).some((key) => key !== '__summary' && this.errors[key])) this.errors.__summary = '';
      }
    },

    // The validationSchema() rules of a field a check requires, in the check's own words (#9626): none
    // while its condition does not hold, and none for a field withheld from this caller.
    requiredCheckRules(field) {
      const check = this.canSee(field) ? this.requiredByCheck(this.requiredChecks[field], this.form) : null;
      return check && check.message ? [{ rule: 'required', message: T(check.tkey, check.message) }] : [];
    },

    // Remember the field errors a refusal just set, with the values they are about.
    rememberServerErrors() {
      const remembered = {};
      for (const [field, message] of Object.entries(this.errors)) {
        if (field === '__summary' || !message) continue;
        remembered[field] = { value: JSON.stringify(this.form[field]), message };
      }
      this.serverErrors = remembered;
    },

    // Re-checks the one field focus just left against the page's validationSchema(), so a required
    // text field left empty - or holding only spaces - is marked the moment the user moves on rather
    // than only on Save, and a corrected one is unmarked the same way (#7719). Bound as the form's
    // @focusout (focusout bubbles, blur does not). Only typed controls: a picker or a dropdown loses
    // focus to its own popover while a value is being chosen, and must not flash red meanwhile.
    validateOnBlur(event) {
      const el = event && event.target;
      if (!el || !el.id || !el.id.startsWith('f_') || !this.form || typeof this.validationSchema !== 'function') return;
      const typed = el.tagName === 'TEXTAREA' || el.hasAttribute('x-h-input') || !!el.closest('[x-h-input-number]');
      if (!typed) return;
      const field = el.id.slice(2);
      const rules = this.validationSchema()[field];
      if (!rules || !rules.length) return;
      const { errors } = FormValidation.validate({ [field]: this.form[field] }, { [field]: rules });
      this.errors[field] = errors[field] || '';
    },

    /**
     * Central catch handler for save()/submit. Selects UX by errorType:
     *  - ValidationError (422) -> map causes onto field errors + summary
     *  - a 400/409 refusal     -> the server's own sentence in the save-failure banner
     *  - everything else       -> generic save-failure banner (localized)
     * Tolerates non-ApiError values.
     */
    applyApiError(err, { fallbackMessage, formState } = {}) {
      if (err && err.isApiError && err.errorType === 'ValidationError') {
        this.mapCauses(err.errorCauses);
        this.rememberServerErrors();
        this.state = 'validation-error';
        this.scrollToSummary();
        return;
      }
      // A plain 400 that NAMES a field of this form is a per-field rejection the generated
      // controllers state in prose instead of structured causes. Answering it with the generic
      // banner points at nothing (and leaves whatever field happened to be marked, marked), so
      // map it onto that field and say what the server said.
      const named = App.services.apiErrors.namedProperty(err, Object.keys(this.form || {}));
      if (named) {
        this.showUnanswered(named);
        const message = App.services.apiErrors.messageWithLabels(err, this.fieldLabels);
        this.errors = { [named]: message, __summary: message };
        this.rememberServerErrors();
        this.state = 'validation-error';
        this.scrollToSummary();
        return;
      }
      // A refusal naming no field (a `checks:` rule, #8342) is a sentence authored for the user;
      // refusalMessageFor quotes it and keeps the catalog line for faults.
      this.saveFailureMessage = App.services.apiErrors.refusalMessageFor(err, fallbackMessage);
      this.state = formState || 'save-failure';
      this.scrollToSummary();
    },

    /** Build this.errors (+ summary) from 422 errorCauses, honoring fieldMap. */
    mapCauses(causes) {
      const apiErrors = App.services.apiErrors;
      const errors = {};
      const unmatched = [];
      for (const cause of (causes || [])) {
        let key = null;
        if (cause.field && Object.prototype.hasOwnProperty.call(this.fieldMap, cause.field)) {
          key = this.fieldMap[cause.field];                 // deliberate mapping
        } else if (cause.field && Object.prototype.hasOwnProperty.call(this.form, cause.field)) {
          key = cause.field;                                // direct 1:1 form field
        }
        if (key) {
          errors[key] = apiErrors.fieldMessageFor(cause);
        } else {
          unmatched.push(cause);
        }
      }
      this.unmatchedCauses = unmatched;
      if (unmatched.length) {
        errors.__summary = T('application-core:shell.apiErrors.additionalErrors',
          unmatched.length === 1 ? '{{count}} additional error occurred.' : '{{count}} additional errors occurred.',
          { count: unmatched.length });
      }
      this.errors = errors;
    },

    /** Catch handler for edit-page init() load failures -> load-failure page. */
    applyLoadError(err, { fallbackMessage } = {}) {
      this.loadFailureMessage = App.services.apiErrors.messageFor(err, fallbackMessage);
      this.state = 'load-failure';
    },

    scrollToSummary() {
      this.$nextTick(() => {
        requestAnimationFrame(() => {
          requestAnimationFrame(() => {
            const container = document.getElementById('app');
            if (container) container.scrollTop = 0;
          });
        });
      });
    },

    // Raw query string from the current URL. With hash routing the query lives in the
    // hash (e.g. #/Detail/create?Customer=3&returnTo=/Customer), not location.search.
    queryString() {
      if (window.location.hash.includes('?')) return window.location.hash.split('?')[1];
      if (window.location.search) return window.location.search.slice(1);
      return '';
    },

    // A single query param value, or null.
    queryParam(name) {
      try {
        return new URLSearchParams(this.queryString()).get(name);
      } catch (_) {
        return null;
      }
    },

    // A relationship control is CONTEXT-LOCKED when the URL that opened this form already names it:
    // the record is being created or edited from inside that parent (a master's detail panel, a
    // create-from flow), so the parent is implied by where the user is standing rather than chosen
    // here. The generated form then renders the referenced record's label read-only instead of a
    // dropdown that would let the record be re-pointed mid-flow. A form opened with no such param
    // (the entity's own top-level create) keeps free selection. UI only - the payload is unchanged
    // and the controller stays authoritative.
    isContextLocked(name) {
      const v = this.queryParam(name);
      return v !== null && v !== '';
    },

    // The label of a context-locked relation: the referenced record's display value out of the
    // option list the form already loaded, falling back to the raw id while the options are in
    // flight (or when the referenced row is outside the loaded set).
    contextLabel(value, options) {
      if (value === null || value === undefined || value === '') return '';
      const opt = (options || []).find(o => String(o.value) === String(value));
      return opt ? opt.text : String(value);
    },

    // Read a validated `returnTo` from the current URL (must be an in-app path).
    returnToParam() {
      const ret = this.queryParam('returnTo');
      return ret && ret.startsWith('/') ? ret : '';
    },

    navigateBack(defaultRoute) {
      window.PineconeRouter.navigate(this.returnToParam() || defaultRoute);
    },

    // Hosted without its own chrome (the shell-hosted app OR an FK "Add" dialog both pass ?embedded).
    // Controls whether this form renders its own toolbar - NOT whether save navigates.
    get isEmbedded() {
      return this.queryParam('embedded') === '1' || this.queryParam('embedded') === 'true';
    },

    // Hosted specifically inside an FK combobox's "Add" iframe dialog (opened with ?dialog=1). Only in
    // this case does a create report the new record to the opener instead of navigating to the list.
    get isDialog() {
      return this.queryParam('dialog') === '1' || this.queryParam('dialog') === 'true';
    },

    // Tell the hosting window a record was created so the opener can refresh + select it.
    emitCreated(id) {
      try {
        if (window.parent && window.parent !== window) {
          window.parent.postMessage({ type: 'harmonia.entity.created', id: id }, '*');
        }
      } catch (e) { /* cross-origin / standalone: nothing to notify */ }
    },

    // Tell the hosting dialog an EDIT saved (a detail-panel dialog's update) so it can close and
    // reload the panel - navigating this iframe to a list nobody sees would strand the dialog open.
    emitSaved(id) {
      try {
        if (window.parent && window.parent !== window) {
          window.parent.postMessage({ type: 'harmonia.entity.updated', id: id }, '*');
        }
      } catch (e) { /* cross-origin / standalone: nothing to notify */ }
    },

    // Rows the user created through a picker's inline "New <entity>" dialog since this form last
    // saved (#7725). The child commits on its own, before the parent, so a parent save that fails
    // afterwards leaves the child behind; savedAlongside() names it in the error so the user
    // corrects this form instead of creating the child a second time. A page clears it once its
    // own write lands.
    inlineCreated: [],

    // After an inline create: make sure the picker lists the new row, and return its option. The
    // reloaded list is the picker's NARROWED one (a `where:` filter, a Depends-On cascade, a
    // `pickable:` rule that hides, a leaf-only hierarchy), and a new row outside it matched no
    // option - the id was assigned but the select read as empty. The row is spliced in by id, as
    // ensureFilteredCurrent does for a stored off-filter value; the server stays the gate.
    async adoptCreatedOption(options, id, lookup) {
      if (!Array.isArray(options) || id == null) return null;
      const existing = options.find(o => String(o.value) === String(id));
      if (existing) return existing;
      if (!lookup || !lookup.url) return null;
      try {
        const row = await App.services.api.get(lookup.url + '/' + encodeURIComponent(id), { baseUrl: '' });
        if (row && row[lookup.key] != null) {
          const option = { value: row[lookup.key], text: row[lookup.text] };
          options.unshift(option);
          return option;
        }
      } catch (e) {
        console.error('[baseFormPage] failed to resolve the inline-created option ' + id, e);
      }
      return null;
    },

    // Record an inline-created row in `created` (this.inlineCreated, or a dialog's own list) under
    // the label the picker shows for it.
    rememberInlineCreated(created, entity, id, option) {
      const text = option && option.text != null && option.text !== '' ? String(option.text) : '#' + id;
      created.push({ entity: entity, text: text });
    },

    // The sentence a failed save adds to its error when inline-created rows are already saved:
    // two independent commits must not read as one failure, or the user creates the child again.
    savedAlongside(created) {
      if (!created || !created.length) return '';
      const saved = created.map(c => c.entity + " '" + c.text + "'").join(', ');
      return created.length === 1
        ? T('application-core:shell.related.savedOne', '{{saved}} was saved; this record was not. It stays selected - correct this record and save again instead of creating it anew.', { saved })
        : T('application-core:shell.related.savedMany', '{{saved}} were saved; this record was not. They stay selected - correct this record and save again instead of creating them anew.', { saved });
    },

    // Ask the hosting dialog to close (embedded Cancel) instead of navigating this iframe to a list.
    emitClose() {
      try {
        if (window.parent && window.parent !== window) {
          window.parent.postMessage({ type: 'harmonia.dialog.cancel' }, '*');
        }
      } catch (e) { /* standalone: nothing to close */ }
    },
  };
}
