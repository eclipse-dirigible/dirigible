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
 * Adopted from codbex-athena-app (js/components/pages/basePage.js).
 *
 * basePage — mixin for every page component.
 *
 * Usage:
 *   Alpine.data('myPage', () => ({
 *     ...basePage(),
 *     // page-specific members
 *   }));
 */
function basePage() {
  return {
    // No-op: Lucide icons now render via the x-h-lucide directive (harmonia-lucide bundle), which
    // upgrades icons on init and inside dynamically loaded views - no manual createIcons scan needed.
    refreshIcons() {},

    /**
     * Sort relation-dropdown options by their displayed label, in place, returning the same array.
     *
     * A relation picker was rendered in whatever order the controller's unordered list call returned
     * - database heap order, which drifts as rows are re-seeded and reads as a list that "restarts at
     * A" several times over (issue #7464). This is the DEFAULT ordering for an otherwise unconfigured
     * picker; a hierarchy picker's depth-indented options are built by hierarchizeOptions and never
     * pass through here. Collation is textCollator's.
     *
     * `serverOrdered` is the opt-out: a target entity declaring `orderBy:` has already been listed in
     * that order by its controller, and that order is the answer to this picker too.
     */
    sortOptions(options, serverOrdered) {
      const list = options || [];
      // The target declares its own row order (intent `orderBy:`, issue #7727), so the controller
      // already listed its rows in it - re-sorting them by label would override what the model says.
      if (serverOrdered) return list;
      const collator = this.textCollator();
      return list.sort((a, b) => collator.compare(String(a && a.text != null ? a.text : ''),
        String(b && b.text != null ? b.text : '')));
    },

    /**
     * The collator every displayed-text ordering goes through - relation pickers (sortOptions) and a
     * list sorted by a relation column (issue #7721). Locale-aware: the app's current language (the
     * locale store, the same value i18n and Accept-Language follow - never a saved code the instance
     * no longer offers, #8632) drives it, so a Bulgarian label list sorts in Bulgarian order, falling
     * back to the runtime locale; numeric:true keeps "Item 2" before "Item 10", and sensitivity:'base'
     * ignores case and accents.
     */
    textCollator() {
      const locale = window.Alpine && Alpine.store('locale');
      return new Intl.Collator(locale ? locale.value : undefined, { numeric: true, sensitivity: 'base' });
    },

    /**
     * Compare two cell values of a list column, for a list sorted by a column that is not a relation
     * (those sort by their label through textCollator). `dir` is 'asc' or 'desc'; an empty value sorts
     * as the empty string, i.e. first ascending.
     *
     * Both sides go through sortKey first, so a temporal column sorts chronologically however the
     * controller serialised it (issue #8433): a Java LocalDate written as the array [2025, 10, 6] -
     * before #8083, or with DIRIGIBLE_JAVA_CONTROLLER_DATES_AS_TIMESTAMPS=true - compared as the string
     * "2025,10,6" and sorted after "2025,10,16".
     */
    compareSortValues(a, b, dir) {
      const ka = this.sortKey(a);
      const kb = this.sortKey(b);
      const sign = dir === 'asc' ? 1 : -1;
      if (ka < kb) return -sign;
      if (ka > kb) return sign;
      return 0;
    },

    /**
     * The comparable form of one cell value: a temporal value - a Date, or the integer array Jackson
     * writes for a LocalDate / LocalDateTime / LocalTime - becomes its zero-padded ISO text, the shape
     * the controller writes when dates are not timestamps; text is lower-cased so case does not decide
     * the order; numbers and booleans stay as they are; null and undefined become ''.
     */
    sortKey(value) {
      if (value === null || value === undefined) return '';
      let key = value;
      if (value instanceof Date) {
        key = isNaN(value.getTime()) ? '' : value.toISOString();
      } else if (Array.isArray(value) && value.length >= 2 && value.every(Number.isInteger)) {
        key = this.isoFromTemporalParts(value);
      }
      return typeof key === 'string' ? key.toLowerCase() : key;
    },

    /**
     * ISO text of a Jackson temporal array: [year, month, day] (LocalDate), [year, month, day, hour,
     * minute, second?, nano?] (LocalDateTime) or [hour, minute, second?, nano?] (LocalTime). Jackson
     * drops a trailing zero second and nano, so the time parts are filled to their full width - 10:00
     * and 10:00:15 of one column then compare as the same shape. A date's first part is a year and a
     * time's an hour (0-23), which is what tells a three-part date from a three-part time.
     */
    isoFromTemporalParts(parts) {
      const pad = (n, width) => String(n).padStart(width, '0');
      const time = (t) => `${pad(t[0] || 0, 2)}:${pad(t[1] || 0, 2)}:${pad(t[2] || 0, 2)}.${pad(t[3] || 0, 9)}`;
      if (parts.length >= 3 && parts[0] > 23) {
        const date = `${pad(parts[0], 4)}-${pad(parts[1], 2)}-${pad(parts[2], 2)}`;
        return parts.length > 3 ? `${date}T${time(parts.slice(3))}` : date;
      }
      return time(parts);
    },

    /**
     * The target rows of a relation whose label property `text` is a `number: { stampOn: issue }` field,
     * with that label shown as the draft marker until the number is stamped (issue #7722) - so a picker
     * option, a lookup cell or a register label reads "(draft)", never the placeholder UUID. The rows
     * are copies feeding an option list or a lookup map, which nothing writes back.
     */
    documentNumberLabels(rows, text) {
      return (rows || []).map((row) => (row && row[text] !== undefined && row[text] !== null
        ? { ...row, [text]: window.HarmoniaFormat.documentNumber(row[text]) } : row));
    },

    /**
     * Build relation-picker options from the target rows, applying the relation's `pickable:` rule
     * (issue #7496) when it declares one.
     *
     * The rule is the generated `{ when: [{ property, op, value? }], hide, message }` literal. A row
     * failing it stays in the list - the list also resolves the label of a value stored before the
     * rule existed - but is `disabled` and carries the rule's `message` as its `description`, and is
     * additionally `hidden` when the rule says `hide`; visibleOptions decides what the picker lists.
     * The picker is not the gate: the server's own checks still refuse what a REST client submits.
     */
    pickableOptions(rows, key, text, rule) {
      return (rows || []).map((row) => {
        const option = { value: row[key], text: row[text] };
        if (rule && !this.meetsPickable(row, rule.when)) {
          option.disabled = true;
          // A getter: the page keeps its options, and the message follows the translations (#9898).
          Object.defineProperty(option, 'description', { enumerable: true, get: () => this.pickableMessage(rule) });
          option.hidden = !!rule.hide;
        }
        return option;
      });
    },

    /**
     * The message a marked row carries, in the UI language (issue #7611). The rule names its catalog
     * key (`messageCatalogKey`, the module catalog's `checks.<key>`), so a language catalog translates
     * it like a label; `message` is the default-language text it falls back to.
     */
    pickableMessage(rule) {
      return rule.messageCatalogKey ? T(rule.messageCatalogKey, rule.message) : rule.message;
    },

    /**
     * Whether a target row meets every term of a `pickable:` rule. `present` / `absent` test for a
     * value that is neither null nor blank; `eq` / `ne` compare its text with the authored literal,
     * which is exact for the only types a rule compares (strings, whole numbers, booleans) and treats
     * a missing value as unequal, as the server-side guards do.
     */
    meetsPickable(row, terms) {
      return (terms || []).every((term) => {
        const value = row ? row[term.property] : undefined;
        const present = value != null && String(value).trim() !== '';
        if (term.op === 'present') return present;
        if (term.op === 'absent') return !present;
        const equal = present && String(value) === String(term.value);
        return term.op === 'eq' ? equal : !equal;
      });
    },

    /**
     * The options a picker lists: every option but the ones a `pickable: { else: hide }` rule hides -
     * except the value (or, for a multi-select, the values) the record already holds, which stays
     * listed, disabled, so the field still shows what is stored and why it could not be picked today.
     */
    visibleOptions(options, current) {
      const held = new Set((Array.isArray(current) ? current : [current])
        .filter((v) => v != null && v !== '')
        .map((v) => String(v)));
      return (options || []).filter((o) => !o.hidden || held.has(String(o.value)));
    },

    /**
     * Re-read this component's data whenever a custom action finishes.
     *
     * The customActions store raises `harmonia:action-done` after every action it runs (a transition,
     * a create-from, a page action that closed) - and until #7073 nothing listened to it, so a
     * Record Reminder that had already created its row left the panel showing "No records" until the
     * user reloaded the page by hand. An action changes server-side state the open page is a view of;
     * the page has to go and look again.
     *
     * `handler` is the component's own reload. Registered once, per component instance, and removed
     * in destroy() below - a page navigated away from must not keep reloading in the background.
     */
    onActionDone(handler) {
      this.listenOnWindow('harmonia:action-done', () => this.runReload(handler, 'action-done'));
    },

    /**
     * Re-read this component's data when the BPM tasks of the record it shows changed (issue #7612).
     *
     * The processTasks store raises `harmonia:tasks-changed` naming the process instances whose task
     * set differs from its previous reading: after a task form closed, on the bounded follow-up
     * re-reads it runs while the chain behind the completed task is still writing the record, and on
     * every poll. Until then a document whose Issue task had just been completed kept showing the
     * pre-Issue number, status and an empty Copies panel until the browser was reloaded.
     *
     * `processIdOf` answers the ProcessId of the record on screen (nothing while no record is loaded);
     * `handler` is the component's own reload, run only when that process is among the changed ones,
     * so a change in another user's documents never re-reads this page. Removed in destroy().
     */
    onTasksChanged(processIdOf, handler) {
      this.listenOnWindow('harmonia:tasks-changed', (event) => {
        const processId = processIdOf.call(this);
        if (processId === null || processId === undefined || processId === '') return;
        const changed = (event && event.detail && event.detail.processInstanceIds) || [];
        if (changed.indexOf(String(processId)) < 0) return;
        this.runReload(handler, 'tasks-changed');
      });
    },

    /**
     * Re-read this component's data when the user navigates to the page it already shows (issue
     * #8130): the sidebar entry of the open list, or the hosting shell's entry of the app on screen.
     * Neither re-renders the page, so without this the list kept its first visit's rows. See
     * App.pageReentered. Removed in destroy().
     */
    onReentered(handler) {
      this.listenOnWindow('harmonia:page-reentered', () => this.runReload(handler, 'page-reentered'));
    },

    // A window listener this component owns, dropped in destroy() with the others.
    listenOnWindow(type, listener) {
      this._windowListeners = this._windowListeners || [];
      this._windowListeners.push({ type, listener });
      window.addEventListener(type, listener);
    },

    // Run a component's reload for the event `source`, so a failing one is logged rather than lost.
    runReload(handler, source) {
      try {
        const done = handler.call(this);
        if (done && typeof done.catch === 'function') done.catch((e) => console.error('[' + source + '] reload failed', e));
      } catch (e) {
        console.error('[' + source + '] reload failed', e);
      }
    },

    /**
     * Re-read this component's data while what it shows is moving (issue #8375): a record in a status
     * the server moves on its own - a scheduled job, an inbound message, another user - which otherwise
     * looks stuck until the user presses Refresh. The entity's intent `refresh:` names those statuses.
     * The page registers here once, in init(), and calls pollCheck() after each of its reads.
     *
     * - After a read, while isMoving() answers true, ONE setTimeout(everyMs) is pending - never an
     *   interval - and it runs reread().
     * - A tick is skipped while the tab is hidden or the page's root is detached; when the tab shows
     *   again, the poll that fell due meanwhile runs at once.
     * - Polling stops pollWindowMs (10 minutes) after it began. A Refresh or a re-entry
     *   (pollCheck(true)), or a status that starts moving again, restarts that window.
     * - A failed re-read keeps what is on screen, logs the error and stops polling; a Refresh resumes it.
     * - destroy() clears the timer.
     */
    pollWhile(isMoving, reread, everyMs) {
      this._poll = { isMoving, reread, everyMs, timer: null, since: 0, due: false, stopped: false };
      if (!this._pollVisibility) {
        this._pollVisibility = () => {
          const poll = this._poll;
          if (poll && poll.due && !document.hidden) {
            poll.due = false;
            this.pollTick();
          }
        };
        document.addEventListener('visibilitychange', this._pollVisibility);
      }
    },

    // How long a poll runs before it stops by itself (#8375).
    pollWindowMs: 10 * 60 * 1000,

    // The step after each read: schedule the next re-read while something on screen moves. `restart`
    // (a Refresh, a re-entry) resumes a poll that failed or ran out, with a fresh window.
    pollCheck(restart) {
      const poll = this._poll;
      if (!poll) return;
      if (restart) {
        poll.stopped = false;
        poll.since = 0;
      }
      if (poll.timer !== null) clearTimeout(poll.timer);
      poll.timer = null;
      poll.due = false;
      if (poll.stopped === 'failed' || poll.stopped === 'destroyed') return;
      let moving = false;
      try { moving = !!poll.isMoving.call(this); } catch (e) { moving = false; }
      if (!moving) {
        // Settled: the next status that starts moving opens a new window.
        poll.since = 0;
        if (poll.stopped === 'expired') poll.stopped = false;
        return;
      }
      if (poll.stopped === 'expired') return;
      const now = Date.now();
      if (!poll.since) poll.since = now;
      if (now - poll.since >= this.pollWindowMs) {
        poll.stopped = 'expired';
        return;
      }
      poll.timer = setTimeout(() => {
        poll.timer = null;
        this.pollTick();
      }, poll.everyMs);
    },

    // One poll: skipped while nobody can see the page, never after the window closed.
    pollTick() {
      const poll = this._poll;
      if (!poll || poll.stopped) return;
      const detached = !!(this.$root && this.$root.isConnected === false);
      if (document.hidden || detached) {
        poll.due = true;
        return;
      }
      if (Date.now() - poll.since >= this.pollWindowMs) {
        poll.stopped = 'expired';
        return;
      }
      let pending;
      try {
        pending = Promise.resolve(poll.reread.call(this));
      } catch (e) {
        pending = Promise.reject(e);
      }
      pending.then(() => this.pollCheck(), (e) => {
        console.error('[poll] re-read failed - polling stopped until the next Refresh', e);
        poll.stopped = 'failed';
      });
    },

    // The page was navigated away from: what it still waited for has nobody to act for.
    pageLeft: false,

    // When a list last read its rows from the server, for the "Updated <time>" stamp beside its
    // Refresh button (issue #8130) - the Inbox's stamp, so it reads the same on every page.
    lastUpdated: null,
    updatedTime() {
      if (!this.lastUpdated) return '';
      try { return window.HarmoniaFormat.value(this.lastUpdated, true); } catch (e) { return String(this.lastUpdated); }
    },

    /**
     * Alpine calls this when the component's element goes away. A component that overrides destroy()
     * must call basePage's (or drop its own window listeners itself).
     */
    destroy() {
      this.pageLeft = true;
      (this._windowListeners || []).forEach((entry) => window.removeEventListener(entry.type, entry.listener));
      this._windowListeners = [];
      // A page navigated away from stops polling (#8375).
      if (this._poll) {
        if (this._poll.timer !== null) clearTimeout(this._poll.timer);
        this._poll.timer = null;
        this._poll.stopped = 'destroyed';
      }
      if (this._pollVisibility) {
        document.removeEventListener('visibilitychange', this._pollVisibility);
        this._pollVisibility = null;
      }
      // The two files are cached by the browser independently, so a page may be running this one
      // against a previous app.js - which must not turn every destroy into an exception.
      if (App.leaveGuard) App.leaveGuard.release(this);
    },

    // ===== Unsaved changes (issue #7359) =========================================================
    // A form page takes a snapshot of what it loaded (markPristine) and is DIRTY while its buffer
    // differs from it. Every exit - the page's own Back / Cancel, a sidebar entry, the browser's
    // Back button, a reload - then goes through guardExit / App.leaveGuard instead of dropping the
    // edit silently. A page that never calls markPristine (a list, a report) is never dirty and
    // everything here stays inert.
    //
    // The comparison is over the SAVE PAYLOAD, not `form`: toPayload already normalizes dates,
    // dropdown ids to strings and a multiselect to its csv, so a value that only LOOKS different
    // (3 vs "3") does not read as an edit.

    // The payload as it was last known to be saved, serialized. null = nothing to protect.
    pristine: null,
    // The guard dialog's own state. `leaveIntent` is 'leave' (an exit) or 'continue' (the user is
    // staying on the page but starting something that would save behind the dirty header).
    leaveOpen: false,
    leaveIntent: 'leave',
    leaveBusy: false,
    leaveProceed: null,

    dirtySnapshot(saved) {
      try {
        const payload = typeof this.toPayload === 'function' ? this.toPayload() : this.form;
        return JSON.stringify(saved ? { ...payload, ...saved } : payload);
      } catch (e) {
        console.error('[leaveGuard] could not snapshot the form', e);
        return null;
      }
    },

    // Declare the current buffer saved. Called after a load and after every successful save; the page
    // registers with the shared guard from here, so the guard is armed exactly while a form is open.
    // `saved` names the values the server holds where the buffer may already hold a later edit.
    markPristine(saved) {
      this.pristine = this.dirtySnapshot(saved);
      if (!this.pickerChanges) {
        this.pickerChanges = 1;
        this.listenOnWindow('change', () => { this.pickerChanges++; });
      }
      if (App.leaveGuard) App.leaveGuard.register(this);
    },

    // Stop guarding (the page is about to navigate itself after a successful write, or the user
    // discarded). Not a getter - see the note at the top of baseFormPage about spread and getters.
    clearPristine() {
      this.pristine = null;
      if (App.leaveGuard) App.leaveGuard.release(this);
    },

    isDirty() {
      if (this.pristine === null) return false;
      // A read-only surface cannot be edited, so it can never be dirty: preview, and a document the
      // immutability pre-check reported closed (its inputs are disabled).
      if (this.isPreview === true || this.mutable === false) return false;
      // A text a picker refused is typed but not in the payload (#9645): Save has to stay pressable to
      // say so, and an exit has to ask. Reading the counter re-evaluates a bound `isDirty()` as one is.
      if (this.pickerChanges && this.refusedPickers('form').length) return true;
      const snapshot = this.dirtySnapshot();
      // A snapshot that could not be taken says nothing about the buffer - reporting it as an edit
      // would put the dialog in front of every exit for the rest of the session.
      return snapshot !== null && snapshot !== this.pristine;
    },

    // Counts the `change` events since the form was loaded: whether a picker refused its text is the
    // input's own state, which nothing reactive tells.
    pickerChanges: 0,

    /**
     * The pickers of `buffer` holding a text they refused - see HarmoniaFormat.refusedPickers (#9645).
     * The browser caches the two files independently, so a previous format.js may answer none.
     */
    refusedPickers(buffer) {
      const format = window.HarmoniaFormat;
      return format && format.refusedPickers ? format.refusedPickers(buffer) : [];
    },

    /**
     * Shows in every picker of `buffer` that refused a text the value the buffer holds, once that is
     * what the user asked for - the edits discarded, a line dialog opened again: a picker writes its
     * text again only when its model changes, and a refused text never reached the model.
     */
    dropRefusedText(buffer) {
      for (const { field, picker, input } of this.refusedPickers(buffer)) {
        const held = this[buffer][field] || '';
        input.value = picker.hasAttribute('x-h-date-picker') ? window.HarmoniaFormat.date(held) : held;
        input.setCustomValidity('');
      }
      this.pickerChanges++;
    },

    /**
     * Run `proceed` unless the form has unsaved changes - then ask first. `intent` is 'leave' (the
     * default) or 'continue' for an action that stays on the page (opening the line-item dialog,
     * whose save would otherwise commit a line under a header the server has never seen).
     */
    guardExit(proceed, intent) {
      if (!this.isDirty()) {
        proceed();
        return;
      }
      this.confirmLeave(proceed, intent);
    },

    /** Raise the guard dialog. Also the entry point the shared router guard calls. */
    confirmLeave(proceed, intent) {
      this.leaveProceed = proceed;
      this.leaveIntent = intent || 'leave';
      this.leaveOpen = true;
    },

    leaveKeepEditing() {
      this.leaveOpen = false;
      this.leaveProceed = null;
    },

    /**
     * Discard: leave without saving. On an exit there is nothing to restore - the page is going away
     * - so the snapshot is simply dropped; when the user is STAYING ('continue') the buffer is put
     * back to what the server holds, which is what makes the line save honest again.
     */
    async leaveDiscard() {
      const proceed = this.leaveProceed;
      this.leaveOpen = false;
      this.leaveProceed = null;
      if (this.leaveIntent === 'continue' && typeof this.reloadForm === 'function') {
        this.leaveBusy = true;
        try {
          await this.reloadForm();
          this.dropRefusedText('form');
        } catch (e) {
          console.error('[leaveGuard] could not restore the form', e);
        } finally {
          this.leaveBusy = false;
        }
      } else {
        this.clearPristine();
      }
      if (proceed) proceed();
    },

    /**
     * Save, then do what the user was trying to do. A refused save (a validation error, a 400/409 the
     * server raised) keeps the user on the page with the usual summary - the dialog closes, because
     * the message it hides is the answer to the question it asked.
     */
    async leaveSave() {
      const proceed = this.leaveProceed;
      this.leaveBusy = true;
      try {
        await this.save();
      } catch (e) {
        console.error('[leaveGuard] save failed', e);
      } finally {
        this.leaveBusy = false;
      }
      this.leaveOpen = false;
      this.leaveProceed = null;
      if (this.isDirty()) return;   // refused: the page reports why, and stays
      if (proceed) proceed();
    },

    /**
     * Open a calendar that is SCOPED BY the record in front of us (intent `calendar.scope`): the
     * calendar entity's own page, filtered to this record through the query parameter its scope
     * foreign key reads - the same URL the calendar page itself builds when it navigates to create.
     * Without this the filter was reachable only by typing the URL. Same application always: the
     * scope target's pages and the calendar's are generated from one model.
     */
    openScopedCalendar(entity, scopeProperty, id) {
      if (id === null || id === undefined || id === '') return;
      window.PineconeRouter.navigate('/' + entity + '?' + scopeProperty + '=' + encodeURIComponent(id));
    },

    /**
     * Role-scoped fields (intent `visibleTo:`) this caller may not see. The SERVER decides: it strips
     * those properties from every response and ignores them on writes, and its /restricted endpoint
     * says which ones they are for the caller in front of us. The page asks once and leaves the
     * matching columns and inputs out, so the user never sees a permanently empty control instead of
     * being told nothing about a field that is not theirs.
     *
     * Only pages that HAVE such a field call load - the endpoint is generated only for those entities.
     */
    restrictedFields: [],

    // ===== Values that follow an input, on a form that does not preview them (#9708, #9709) =======
    // A to-one or a date with intent `follows:` is filled by the server. A form that shows it without
    // computing it holds the STORED value, and sending that back reads as the user's own - so an edit that
    // changed what the value follows would never move it. Such a form tells the server only what the
    // user did: a value they set in this edit is sent, one whose inputs did not change is sent as it
    // is stored, and any other is sent empty, for the server to follow again or to keep (#9634).
    //
    // `follows` is the entity's generated list: { name, by, date, derived } - `by` names the fields and
    // relations it follows (a single name in a page generated before dates were on the list), `date` marks
    // a date, which follows the date `by` names first, and `derived` a read-only one, which the server
    // computes whatever arrives.

    // Per buffer ('form', 'draft', 'childDraft'): the stored row and what the user picked since.
    followed: {},

    /** Start an edit of the stored `row` in `buffer`; no row (a create) leaves nothing to compare with. */
    trackFollowed(buffer, follows, row) {
      const known = this.followed[buffer] || { watched: {} };
      const tracked = { follows: (row && follows) || [], stored: { ...row }, picked: {}, released: {}, watched: known.watched };
      this.followed[buffer] = tracked;
      for (const { name } of tracked.follows) {
        if (tracked.watched[name]) continue;
        tracked.watched[name] = true;
        // Once it held anything but the stored record, what it holds is the user's - the stored one
        // picked again included.
        this.$watch(buffer + '.' + name, (value) => {
          const current = this.followed[buffer];
          if (!this.holdsStored(current, name, value)) current.picked[name] = true;
        });
      }
    },

    // Whether `value`, as its input holds it, is the stored one: a date input holds the day alone.
    holdsStored(tracked, name, value) {
      const text = (v) => tracked.follows.some((f) => f.date && (f.name === name || f.by[0] === name))
        ? window.HarmoniaFormat.toDateInput(v, 'DATE') : String(v ?? '');
      return text(value) === text(tracked.stored[name]);
    },

    /** The save payload of `buffer` with the values the server is to decide on sent empty. */
    releaseFollowed(buffer, payload) {
      const tracked = this.followed[buffer];
      if (!tracked) return payload;
      const { follows, picked } = tracked;
      const edited = (name) => name in payload && !this.holdsStored(tracked, name, this[buffer][name]);
      // A value read through another following one moves with it, so the chain is walked to its first input.
      const moved = (name, seen = []) => {
        if (edited(name)) return true;
        const followed = follows.find((f) => f.name === name);
        return !!followed && !picked[name] && !seen.includes(name) && [].concat(followed.by).some((by) => moved(by, [...seen, name]));
      };
      tracked.released = {};
      const released = { ...payload };
      for (const { name, by, derived } of follows) {
        if (derived || picked[name] || !(name in payload) || edited(name) || ![].concat(by).some((input) => moved(input))) continue;
        released[name] = null;
        tracked.released[name] = true;
      }
      return released;
    },

    /**
     * After a refusal that names `name`: a value that was sent empty is shown empty, so that the
     * message is about what the user sees, and picking the record it had is a pick. One the user set
     * while the save was running stays.
     */
    showReleased(buffer, name) {
      const tracked = this.followed[buffer];
      if (tracked && tracked.released[name] && !tracked.picked[name]) this[buffer][name] = '';
    },

    /**
     * After a save that stays on the form: take over the values the server filled in the `saved` row.
     * `sent` is the payload the buffer gave when the save started - a value that is another one by now was
     * set while the save was running, and stays the user's.
     */
    adoptFollowed(buffer, follows, saved, sent) {
      const row = saved || sent;
      const picked = follows.filter(({ name }) => name in this[buffer])
        .filter((followed) => this.followedPayload(followed, this[buffer][followed.name]) !== this.followedPayload(followed, sent[followed.name]))
        .map(({ name }) => name);
      for (const { name, date } of follows) {
        if (!(name in this[buffer]) || picked.includes(name)) continue;
        if (date) this[buffer][name] = window.HarmoniaFormat.toDateInput(row[name], 'DATE');
        else this[buffer][name] = row[name] == null ? '' : String(row[name]);
      }
      this.trackFollowed(buffer, follows, row);
      for (const name of picked) this.followed[buffer].picked[name] = true;
    },

    /** The followed values of `buffer` as the server holds them, in the shape of the save payload. */
    savedFollowed(buffer) {
      const { follows, stored } = this.followed[buffer];
      return Object.fromEntries(follows.filter(({ name }) => name in this[buffer])
        .map((followed) => [followed.name, this.followedPayload(followed, followed.date
          ? window.HarmoniaFormat.toDateInput(stored[followed.name], 'DATE') : stored[followed.name])]));
    },

    // What the save payload carries for a followed value its input holds.
    followedPayload({ date }, value) {
      if (value == null || value === '') return null;
      return date ? window.HarmoniaFormat.toPayload(value, 'DATE') : String(value);
    },

    /** Whether a value is filled by the server from another field of its record. */
    isFollowed(follows, name) {
      return (follows || []).some((f) => f.name === name);
    },

    /** Whether a property may be rendered for this caller. */
    canSee(name) {
      return !this.restrictedFields.includes(name);
    },

    /**
     * Whether the controller at `url` refused this page a read (#8728): a relation whose target the
     * caller's role may not read. The picker then shows the stored value instead of a list it cannot
     * load, and offers no New. Reactive - it turns true when the refusal arrives.
     */
    readRefused(url) {
      return App.services.readRefusals.has(url);
    },

    /**
     * Whether a status-gated panel shows (intent `visibleWhen:` on a composition child, dirigible
     * #7502): every term - `{ property, equal, value }`, ANDed - holds against the master record the
     * panel is rendered under. Values compare as text, so a numeric status FK matches its seed id
     * whether the record carries it as a number or a string. A panel without terms always shows; one
     * whose master is not loaded yet stays hidden rather than flashing up and disappearing.
     */
    visibleWhenHolds(terms, record) {
      if (!Array.isArray(terms) || !terms.length) return true;
      if (!record || typeof record !== 'object') return false;
      return terms.every((t) => {
        const cur = record[t.property];
        const eq = String(cur === undefined || cur === null ? '' : cur) === String(t.value);
        return t.equal ? eq : !eq;
      });
    },

    /**
     * The fields of this page's `form` a check requires (dirigible #9626), as `{ <Property>: [{ when,
     * tkey, message }] }`; a page whose entity has such a check overrides it.
     */
    requiredChecks: {},

    /**
     * The first of a field's checks whose condition holds for the record, or null: what decides the
     * required marker of a header field (`requiredChecks.<Property>`) and of a line column
     * (`col.requiredBy`).
     */
    requiredByCheck(checks, record) {
      return (record && (checks || []).find((check) => check.when(record))) || null;
    },

    /**
     * The first of the columns (`{ name, requiredBy }`) a check requires and the record leaves empty,
     * as `{ field, message }`, or null. A check without a message is the server's to judge: it may
     * fill the value itself.
     */
    missingByCheck(columns, record) {
      for (const col of columns) {
        const check = col.readonly ? null : this.requiredByCheck(col.requiredBy, record);
        const value = record[col.name];
        if (check && check.message && (value == null || String(value).trim() === '')) {
          return { field: col.name, message: T(check.tkey, check.message) };
        }
      }
      return null;
    },

    /** The same for the page's own form: a field withheld from this caller is not theirs to fill. */
    missingRequiredCheck() {
      return this.missingByCheck(Object.entries(this.requiredChecks)
        .filter(([name]) => this.canSee(name))
        .map(([name, requiredBy]) => ({ name, requiredBy })), this.form);
    },

    /**
     * The row a record-page banner speaks about (intent `banners:`, dirigible #8371), or null when it
     * does not hold. Its own `when` terms read the record; a `related` banner then reads the rows of
     * the register it names - `rowsByRegister[banner.related.register]`, as the page searched them -
     * and tests either the latest row (the highest primary key, `row: 'latest'`) or every row
     * (`row: 'any'`) against its `when` terms. The subject is the matched row, else the record. A
     * register whose read failed (null) or that has no rows holds no banner. UI-only, like
     * visibleWhen: a banner decides what the page says, never what the server allows.
     */
    bannerSubject(banner, record, rowsByRegister) {
      if (!banner || !record || typeof record !== 'object') return null;
      if (!this.visibleWhenHolds(banner.when, record)) return null;
      const related = banner.related;
      if (!related) return record;
      const rows = rowsByRegister ? rowsByRegister[related.register] : null;
      if (!Array.isArray(rows) || !rows.length) return null;
      if (related.row === 'any') {
        return rows.find((row) => this.visibleWhenHolds(related.when, row)) || null;
      }
      const key = related.primaryKey || 'Id';
      const latest = rows.reduce((best, row) => (best === null || Number(row[key]) > Number(best[key]) ? row : best), null);
      return latest && this.visibleWhenHolds(related.when, latest) ? latest : null;
    },

    /**
     * Display text of a field shown as a value rather than a control - the read-only Details card and
     * the frozen header card (issue #7522). The same formatting a line cell gets: a DROPDOWN resolves
     * its option label, a MULTISELECT (an array or a stored "1,3" key list) its labels, a date goes
     * through the instance date format, a float through its own pattern (passed only for a float, so
     * an integer is not given decimals), a checkbox the label of its state - its options are the two
     * states, `{ value: true|false, text }`, so the page supplies the translated Yes/No (English when
     * it passes none). A DOCUMENT_NUMBER - the widget a `number: { stampOn: issue }` field is shown
     * with - prints its draft marker until the number is stamped (issue #7722). Empty - an empty
     * MULTISELECT included - is '', so a card hides the row on THIS output rather than on the raw value.
     */
    fieldDisplay(value, widget, pattern, options) {
      if (value === null || value === undefined || value === '') return '';
      const label = (key) => {
        const opt = (options || []).find((o) => String(o.value) === String(key));
        return opt ? opt.text : String(key);
      };
      switch (widget) {
        case 'DROPDOWN':
        case 'DOCUMENT_STATUS':
          return label(value);
        case 'DOCUMENT_NUMBER':
          return String(window.HarmoniaFormat.documentNumber(value));
        case 'MULTISELECT':
          return (Array.isArray(value) ? value : String(value).split(','))
            .map((key) => String(key).trim())
            .filter((key) => key !== '')
            .map(label)
            .join(', ');
        case 'DATE':
        case 'DATETIME-LOCAL':
          return window.HarmoniaFormat.date(value);
        case 'CHECKBOX':
          if (options) return label(Boolean(value));
          return value ? T('application-core:generated.defaults.yes', 'Yes') : T('application-core:generated.defaults.no', 'No');
        default:
          return pattern ? window.HarmoniaFormat.number(value, pattern, '') : String(value);
      }
    },

    /**
     * The address a URL field's value links to (intent `format: url`, dirigible #9249): the value when
     * it is an absolute http(s) address, else null - and the page then prints it as text. The server
     * refuses anything else on write, but a row imported or written before the format was declared
     * may hold any text, and a `javascript:` value must never become a link.
     */
    linkHref(value) {
      if (value === null || value === undefined) return null;
      const text = String(value).trim();
      return /^https?:\/\/[^\s/?#]+\S*$/i.test(text) ? text : null;
    },

    /**
     * The word a boolean value reads as (dirigible #8564) - a list cell, a record sheet, a filter chip,
     * an export. `words` is the property's generated [trueKey, trueText, falseKey, falseText]: its own
     * intent `labels:` or, without them, the module's shared defaults.yes / defaults.no - translated,
     * with the authored word as the fallback. Empty reads as every other empty value does.
     */
    booleanText(value, words) {
      if (value === null || value === undefined || value === '') return window.HarmoniaFormat.value(value);
      const [trueKey, trueText, falseKey, falseText] = words || ['', 'Yes', '', 'No'];
      const yes = value === true || value === 1 || String(value) === 'true';
      const key = yes ? trueKey : falseKey;
      const text = yes ? trueText : falseText;
      return key ? T(key, text) : text;
    },

    /**
     * The field's emptyText (intent `emptyText:`, dirigible #8605) in place of an empty value - null,
     * undefined, '' or an empty list - else what the caller formatted (`shown`). The text is
     * translated through its own catalog key when the caller names one, so a language catalog
     * replaces it like any label; a `related:` register over another project passes no key and prints
     * the authored text.
     */
    orEmptyText(value, shown, tkey, text) {
      const empty = value === null || value === undefined || value === '' || (Array.isArray(value) && !value.length);
      if (!empty) return shown;
      return tkey ? T(tkey, text) : text;
    },

    /**
     * Ask the entity's controller which fields it withholds from this caller. Failure leaves every
     * field visible: the values are stripped server-side either way, so the worst case is an empty
     * column the user can see is empty - never a field silently hidden from someone entitled to it.
     */
    async loadRestrictedFields(apiPath) {
      const path = apiPath || this.apiPath;
      if (!path) return;
      try {
        const answer = await App.services.api.get(path + '/restricted');
        this.restrictedFields = (answer && answer.restricted) || [];
      } catch (e) {
        console.error('[restricted] could not read the field visibility of ' + path, e);
      }
    },

    /**
     * What this caller may do with the entity - `{ read, write }`, answered by the controller's
     * GET /access from the same gates its endpoints enforce (dirigible #8089). A page whose entity
     * has a write gate asks once and hides New / Edit / Delete / Save from a caller who may only
     * read, instead of offering a form the server was always going to refuse with a 403.
     *
     * `null` until the answer arrives, and canWrite() is false while it is, so the write controls
     * never flash up and disappear. A page without a write gate sets the answer itself and asks
     * nothing.
     */
    access: null,

    /** Whether the write controls show for this caller. */
    canWrite() {
      return this.access === null ? false : this.access.write !== false;
    },

    /**
     * Ask the entity's controller what this caller may do. Failure shows the write controls, the way
     * loadRestrictedFields shows every field: each write still answers 403 to a caller who may not
     * make it, so the worst case is today's refusal - never a control hidden from someone entitled
     * to it.
     */
    async loadAccess(apiPath) {
      const path = apiPath || this.apiPath;
      try {
        const answer = await App.services.api.get(path + '/access');
        this.access = { read: !answer || answer.read !== false, write: !answer || answer.write !== false };
      } catch (e) {
        console.error('[access] could not read what this caller may do with ' + path, e);
        this.access = { read: true, write: true };
      }
    },

    /**
     * Whether a date picker's `change` event carries a value the picker actually PARSED.
     *
     * The picker listens on its own input, so its handler has already run by the time the event
     * bubbles to a consumer's handler on the wrapper. When the typed text is not a date the picker
     * logs it, marks the input with a custom validity message and returns WITHOUT touching the
     * model - but the trusted `change` event still arrives here. A handler that acts unconditionally
     * therefore acts on the PREVIOUS model value: a half-typed date silently re-applied the filter
     * that was already in force, which reads as if the half-typed one had matched.
     *
     * A successful parse, a pick from the popup and an emptied input all clear that message, so the
     * input's own validity is the discriminator - `false` here means "the picker did not take this,
     * do nothing". The user is not left guessing: Harmonia paints a `user-invalid` picker input with
     * the negative border, so the rejected text is visibly marked where it was typed.
     */
    datePickerAccepted(event) {
      const input = event && event.target;
      return !input || !input.validity || input.validity.valid;
    },

    /**
     * Format a floating-point value for display: decimals from the field's DecimalFormat pattern, the
     * grouping/decimal separators from the instance-wide Number setting (services/format.js).
     */
    formatNumber(value, pattern) {
      return window.HarmoniaFormat.number(value, pattern);
    },

    // Relation pickers over a large table (#8343). A picker lists a bounded first page of its target,
    // and a target holding more than that is searched on the server as the user types, so opening a
    // record never waits on, transfers or renders the whole referenced table (1,393 customers held a
    // sales invoice's page for 20 s). Per field: where its rows come from and whether that first page
    // was all of them. `partial` says whether the open list leaves matches out as it stands - the first
    // page, or a search the server answered with a full page - which pickerHint tells the reader.
    pickers: {},
    pickerPageSize: 100,

    /**
     * The first page of a picker's target rows matching `conditions`, remembered for searchPicker. A
     * page that comes back larger than asked for is from a controller that ignores `$limit` - it is
     * the whole set, which needs no search either.
     */
    async pickerRows(field, url, { conditions = [], text, ordered, merge } = {}) {
      const limit = this.pickerPageSize;
      const body = { conditions, $limit: limit + 1 };
      if (text) body.$labelOrder = this.labelOrder(text, ordered);
      const rows = await App.services.api.post(url + '/search', body, { baseUrl: '' });
      const list = Array.isArray(rows) ? rows : [];
      const complete = list.length !== limit + 1;
      this.pickers[field] = { url, conditions, text, ordered, merge, complete, partial: !complete, sequence: 0 };
      return complete ? list : list.slice(0, limit);
    },

    /**
     * The order a picker asks a page of its target in (#9622, #9629), as the search body's `$labelOrder`:
     * the rows whose label equals the typed `match`, then those starting with it, then the rest, and
     * within that by label - unless the picker is `ordered`, i.e. lists its target in the order the
     * target declares. A controller generated before it existed ignores the key and answers as before.
     */
    labelOrder(text, ordered, match) {
      const order = { propertyName: text, sort: !ordered };
      if (match) order.match = match;
      return order;
    },

    /**
     * What an open picker says under a list that is not all of its target (#9622); empty for a list
     * that is, so a complete one shows nothing.
     */
    pickerHint(field) {
      const picker = this.pickers[field];
      if (!picker || !picker.partial) return '';
      return picker.typed
        ? T('application-core:shell.picker.firstMatches', 'First {{count}} matches shown - type more to narrow them', { count: this.pickerPageSize })
        : T('application-core:shell.picker.firstRows', 'First {{count}} shown - type to search all', { count: this.pickerPageSize });
    },

    /**
     * The conditions a picker narrowed by several Depends-On triggers is read under (#9619): for each
     * trigger that holds a value in `source`, its record's `valueFrom` compared with the picker
     * target's `filterBy`. A trigger that is empty, or whose record leaves the value empty, adds none.
     */
    async dependsOnConditions(source, triggers) {
      const conditions = await Promise.all(triggers.map(async (t) => {
        const value = source[t.property];
        if (value == null || value === '') return null;
        const rec = await App.services.api.get(t.url + '/' + encodeURIComponent(value), { baseUrl: '' });
        const from = rec == null ? null : rec[t.valueFrom];
        return from == null || from === '' ? null : { propertyName: t.filterBy, operator: 'EQ', value: from };
      }));
      return conditions.filter(Boolean);
    },

    /** `options` and, after them, those of `added` it does not list yet - each value once (#9620). */
    withOptions(options, added) {
      const listed = new Set(options.map(o => String(o.value)));
      return options.concat(added.filter((o) => {
        const value = String(o.value);
        if (listed.has(value)) return false;
        listed.add(value);
        return true;
      }));
    },

    /**
     * Bound to the picker's search box: a picker whose first page was not all of its target asks the
     * server for the rows whose label contains the typed text, and adds them to the options, where the
     * select's own `contains` filter shows them beside the matches already listed. The page maps rows
     * to options with its `optionsFrom<Field>`, the same way as the first page - or, for a picker whose
     * options live elsewhere (a line dialog's column, the `my` / `partner` pages' option map, a list's
     * Filter menu, #8358), hands them to the `merge(rows)` its pickerRows named.
     */
    async searchPicker(field, term) {
      const picker = this.pickers[field];
      const typed = String(term || '').trim();
      if (!picker || picker.complete || !picker.text) return;
      const sequence = ++picker.sequence;
      if (!typed) {
        // The search box was emptied: the list is the first page again.
        picker.typed = false;
        picker.partial = true;
        return;
      }
      let rows;
      try {
        rows = await this.pickerMatches(picker, typed);
      } catch (e) {
        console.error('[basePage] picker search failed for ' + field, e);
        return;
      }
      // A newer keystroke, or a reload of the list, has superseded this answer.
      if (sequence !== picker.sequence || this.pickers[field] !== picker) return;
      picker.typed = true;
      picker.partial = Array.isArray(rows) && rows.length >= this.pickerPageSize;
      if (picker.merge) {
        picker.merge(rows);
        return;
      }
      const options = this['options' + field] || [];
      const all = this.withOptions(options, this['optionsFrom' + field](rows));
      if (all.length > options.length) this['options' + field] = this.sortOptions(all, picker.ordered);
    },

    // CONTAINS is case-insensitive; a controller generated before it existed refuses it with a 400,
    // and is asked again with a plain LIKE.
    pickerMatches(picker, typed) {
      return this.labelMatches(picker.url, picker.text, typed, picker.conditions, picker.ordered);
    },

    /**
     * The first page of a target's rows whose label (`text`) contains `typed`, under `conditions`:
     * what a picker's search and a list's search over a relation column ask for. The label that is the
     * typed text comes first, then those starting with it, so a page of a common word never leaves the
     * row called exactly that word out (#9629). CONTAINS is
     * case-insensitive; a controller generated before it existed refuses it with a 400, and is asked
     * again with a plain LIKE.
     */
    async labelMatches(url, text, typed, conditions = [], ordered) {
      const body = (condition) => ({
        conditions: conditions.concat([condition]), $limit: this.pickerPageSize, $labelOrder: this.labelOrder(text, ordered, typed),
      });
      try {
        return await App.services.api.post(url + '/search', body({ propertyName: text, operator: 'CONTAINS', value: typed }), { baseUrl: '' });
      } catch (e) {
        if (!e || e.httpStatus !== 400) throw e;
        return App.services.api.post(url + '/search', body({ propertyName: text, operator: 'LIKE', value: '%' + typed + '%' }), { baseUrl: '' });
      }
    },

    /**
     * The rows of a relation's target holding `keys` (#8358): what a list cell, a detail row, a
     * calendar title or a picker's held value shows is read for the keys on screen, never by loading
     * the target table. One `/search` with IN per 500 keys, all in flight together.
     */
    async rowsByKeys(url, key, keys) {
      const wanted = [...new Set((keys || []).filter(k => k !== null && k !== undefined && k !== '').map(String))];
      const chunks = [];
      for (let i = 0; i < wanted.length; i += 500) chunks.push(wanted.slice(i, i + 500));
      const pages = await Promise.all(chunks.map(chunk => App.services.api.post(url + '/search', {
        conditions: [{ propertyName: key, operator: 'IN', value: chunk.map(k => (isNaN(Number(k)) ? k : Number(k))) }],
      }, { baseUrl: '' })));
      return pages.flatMap(rows => (Array.isArray(rows) ? rows : []));
    },

    /**
     * A line or child dialog's options for one relation column (#8358): the rows of its target that
     * the shown `lines` hold - so the table resolves its labels and an edited line lists its value -
     * and, under a picker `field`, the first page of the target (its search reaches beyond it). Never
     * the target table. `toOptions(rows)` maps rows the column's way; `get()` / `set(options)` read and
     * store the list, which keeps what it already holds and is only ever extended.
     */
    async lineOptions({ field, col, lines, conditions = [], toOptions, get, set }) {
      const lookup = col.lookup;
      const merge = (rows) => {
        const current = get() || [];
        // A row a line holds is often on the first page too, so the batch may name it twice (#9620).
        const all = this.withOptions(current, toOptions(rows || []));
        if (all.length > current.length || !get()) set(this.sortOptions(all, col.ordered));
      };
      const held = new Set((get() || []).map(o => String(o.value)));
      const missing = this.keysOf(lines, col.name, col.widget === 'MULTISELECT').filter(k => !held.has(String(k)));
      const [shown, first] = await Promise.all([
        missing.length ? this.rowsByKeys(lookup.url, lookup.key, missing) : [],
        field && !this.pickers[field] ? this.pickerRows(field, lookup.url, { conditions, text: lookup.text, ordered: col.ordered, merge }) : [],
      ]);
      merge(shown.concat(first));
    },

    /** The keys a column holds on `rows` - each key of a subset column's list ("1,3") on its own. */
    keysOf(rows, name, multi) {
      const keys = [];
      for (const row of rows || []) {
        const v = row ? row[name] : null;
        if (v === null || v === undefined || v === '') continue;
        if (multi) String(v).split(',').forEach(k => { if (k.trim() !== '') keys.push(k.trim()); });
        else keys.push(v);
      }
      return keys;
    },

    /**
     * One page of a generated list and the count it is a page of (#9273). A list never reads its
     * whole table: it asks its controller's `/search` for the rows of `page` under `filter` (its
     * `conditions` and `anyOf`), in the order of the `sort` column when one is chosen, and `/count`
     * for every row the same filter leaves - the two requests run together. `query` is the
     * controller's own query string (`?mine=true`), kept on both.
     */
    async readListPage(url, filter, { page, pageSize, sort, order, query = '' }) {
      const body = { ...filter, $limit: pageSize, $offset: (Math.max(1, page) - 1) * pageSize };
      if (sort) {
        body.$sort = sort;
        body.$order = order === 'desc' ? 'desc' : 'asc';
      }
      const [rows, counted] = await Promise.all([
        App.services.api.post(url + '/search' + query, body),
        App.services.api.post(url + '/count' + query, filter),
      ]);
      return { rows: Array.isArray(rows) ? rows : [], total: Number(counted && counted.count) || 0 };
    },

    /**
     * Every row of a generated list under `filter`, in the order of its `sort` column - what Export
     * and Print of "All records" hand on, read when they are asked for (#9273), never when the list
     * opens.
     */
    async readListRows(url, filter, { sort, order, query = '' } = {}) {
      const body = { ...filter };
      if (sort) {
        body.$sort = sort;
        body.$order = order === 'desc' ? 'desc' : 'asc';
      }
      const rows = await App.services.api.post(url + '/search' + query, body);
      return Array.isArray(rows) ? rows : [];
    },

    /**
     * One page of a personal (`my` / `partner`) list and the count it is a page of (#9273): those
     * controllers scope their rows to the caller and offer no search, so the page is the GET's
     * `$limit` / `$offset` and the count their GET `/count`.
     */
    async readOwnListPage(url, { page, pageSize }) {
      const offset = (Math.max(1, page) - 1) * pageSize;
      const [rows, counted] = await Promise.all([
        App.services.api.get(url + '?$limit=' + pageSize + '&$offset=' + offset),
        App.services.api.get(url + '/count'),
      ]);
      return { rows: Array.isArray(rows) ? rows : [], total: Number(counted && counted.count) || 0 };
    },

    /**
     * The search box of a server-paged list as `anyOf` conditions (#9273): the typed text in any
     * column the list shows. A text column matches it as a case-insensitive CONTAINS, a number column
     * equals a typed whole number, and a relation column holds one of the keys whose label
     * `labelKeys(column, text)` finds. Answers null when no column can hold the text, so the list
     * shows no rows without asking. `columns` carry the list's type flags: `fk` / `multi` / `list` /
     * `number` / `date` / `bool`, a text column none of them.
     */
    async searchConditions(term, columns, labelKeys) {
      const text = String(term || '').trim();
      if (!text) return [];
      const anyOf = [];
      for (const col of columns) {
        if (col.multi || col.list || col.date || col.bool) continue;
        if (col.fk) {
          const keys = await labelKeys(col, text);
          if (keys.length) anyOf.push({ propertyName: col.name, operator: 'IN', value: keys });
        } else if (col.number) {
          if (/^-?\d+$/.test(text)) anyOf.push({ propertyName: col.name, operator: 'EQ', value: text });
        } else {
          anyOf.push({ propertyName: col.name, operator: 'CONTAINS', value: text });
        }
      }
      return anyOf.length ? anyOf : null;
    },

    /**
     * Translate a column header: columns carry an optional i18next key (tkey) next to the
     * design-time label, exactly like the table headers render them.
     */
    columnHeader(col) {
      return col.tkey ? T(col.tkey, col.label) : col.label;
    },

    /**
     * Download rows as a CSV file. Values come from cellText(row, col) - the SAME resolver the
     * table cells use, so FK columns carry their referenced labels and dates their formatted
     * form, never raw ids or serialized arrays. The BOM makes Excel decode UTF-8 (Cyrillic
     * included) without an import wizard.
     */
    exportRowsCsv(rows, columns, cellText, filename) {
      const esc = (v) => {
        const s = String(v == null ? '' : v);
        return /[",\n\r]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s;
      };
      const head = columns.map((c) => esc(this.columnHeader(c))).join(',');
      const lines = rows.map((r) => columns.map((c) => esc(cellText(r, c))).join(','));
      const blob = new Blob(['\ufeff' + [head].concat(lines).join('\r\n')], { type: 'text/csv;charset=utf-8' });
      const a = document.createElement('a');
      a.href = URL.createObjectURL(blob);
      a.download = filename;
      a.click();
      URL.revokeObjectURL(a.href);
    },

    /**
     * Print rows as a minimal table document in a new window (the browser dialog covers paper and
     * Save as PDF). Same data path as the CSV export: the full filtered set through cellText.
     */
    printRows(rows, columns, cellText, title) {
      const esc = (v) => String(v == null ? '' : v)
        .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
      const th = columns.map((c) =>
        '<th class="' + (c.number ? 'text-right' : '') + '">' + esc(this.columnHeader(c)) + '</th>').join('');
      const body = rows.map((r) => '<tr>' + columns.map((c) =>
        '<td class="' + (c.number ? 'text-right' : '') + '">' + esc(cellText(r, c)) + '</td>').join('') + '</tr>').join('');
      // Fixed table layout + column-count font scaling so a wide table fits the page instead of
      // overflowing and being clipped at the right edge (mirrors the server-side XslFoRenderer PDF
      // path). Long unbreakable tokens (ids, IBANs) wrap inside the fixed cell.
      const fontSize = Math.max(6, 10 - Math.max(0, columns.length - 3));
      const html = '<!doctype html><html><head><title>' + esc(title) + '</title><style>'
        + 'body{font-family:system-ui,-apple-system,sans-serif;margin:24px;color:#111}'
        + 'h1{font-size:18px;margin:0 0 4px}'
        + '.meta{font-size:11px;color:#555;margin:0 0 16px}'
        + 'table{border-collapse:collapse;width:100%;table-layout:fixed;font-size:' + fontSize + 'pt}'
        + 'th,td{border:1px solid #999;padding:2pt;text-align:left;overflow-wrap:anywhere;word-break:break-word}'
        + 'th{background:#eee}.text-right{text-align:right}'
        + '</style></head><body><h1>' + esc(title) + '</h1>'
        + '<p class="meta">' + esc(T('application-core:shell.print.rows', rows.length === 1 ? '{{count}} row - {{date}}' : '{{count}} rows - {{date}}',
          { count: rows.length, date: HarmoniaFormat.value(new Date(), true) })) + '</p>'
        + '<table><thead><tr>' + th + '</tr></thead><tbody>' + body + '</tbody></table></body></html>';
      const w = window.open('', '_blank');
      if (!w) return;
      w.document.write(html);
      w.document.close();
      w.focus();
      w.print();
    },
  };
}
