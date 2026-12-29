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
 * detailPanel — generic master-detail child panel (metadata-driven, no per-detail code).
 *
 * A master page renders one of these per registered detail (App.detailsFor(master)),
 * passing the panel definition and the selected master id. The panel lists that detail's
 * rows filtered to the master via the controller's `?<masterEntityId>=<id>` query (which
 * the generated REST controller supports for MANAGE_DETAILS/LIST_DETAILS), supports delete,
 * and opens create/edit/preview in the shared related-record iframe dialog (never a main-pane
 * navigation - the master form may hold unsaved edits).
 *
 * `def` shape (from App.registerDetail): { entity, apiPath, masterEntityId, label,
 *   columns: [{ name }] }. apiPath is relative to App.config.restBase (the api client
 *   prepends it), so detail calls pass no baseUrl override.
 *
 * A def carrying `calendar: { start, end?, title?, color?, view, range }` (a composition child
 * declared `view: calendar` in the intent) renders as an embedded x-h-calendar instead of the
 * table: the same master-filtered rows become events; event-click edits the child, date-click
 * creates one with the master FK AND the clicked date preset. An empty month is meaningful, so a
 * calendar panel shows the calendar even with zero rows.
 *
 * A def carrying `files: { readOnly }` (a composition child declared `function: Attachment` or
 * `function: Snapshot`) renders as a Files panel instead of the table: the master-filtered rows are
 * uploaded files, each downloadable via the controller's `/{id}/download` route. Editable (Attachment):
 * an Upload control adds files (multipart POST to `/upload`) and each row can be removed. Read-only
 * (Snapshot): per-version Open (inline, view/print) + Download — no upload, no delete (copies are
 * generated server-side, e.g. on issue).
 * Like a calendar, a files panel always renders (its empty state is meaningful), never the shared
 * "no records" line.
 *
 * Every panel carries a Refresh action and re-reads itself when a custom action finished or a BPM
 * task of its master completed (#7612) - the rows a server-side chain writes behind the panel's back
 * (the Snapshot copy minted after Issue, an allocation a settlement recorded) appear without a reload.
 */
function detailPanel(def, masterId, master) {
  return {
    ...basePage(),
    def,
    masterId,
    // The master RECORD the panel is rendered under (the form/master page already holds it). Read only
    // by isForbidden() to hide affordances the server would refuse - never fetched here.
    master,
    rows: [],
    state: "loading", // loading | error | empty | default
    error: null,
    deleteOpen: false,
    deleteTarget: null,
    deleteBusy: false,
    uploading: false, // files defs only
    fileError: null,
    refreshing: false, // a re-read while the rows stay on screen (refresh)
    // Reactive config for the embedded x-h-calendar (calendar defs only); rebuilt on every load.
    calCfg: { view: (def.calendar && def.calendar.view) || "month", events: [] },

    lookups: {}, // relationship column name -> { fkValue: referencedRow }

    async init() {
      // Role-scoped columns (intent `visibleTo:`): the def says whether this child has any, and its
      // controller says which of them THIS caller may not see. Drop those before the table renders,
      // so the panel does not carry a column the server nulls in every row. The def belongs to the
      // shared registry, so the pruned copy is local to this panel.
      if (this.def.restrictedFields) {
        await this.loadRestrictedFields(this.def.apiPath);
        this.def = { ...this.def, columns: (this.def.columns || []).filter((c) => this.canSee(c.name)) };
      }
      await this.load();
      this.loadLookups();
      // A custom action can create or change rows this panel lists (a Record Reminder writes a
      // PaymentReminder against the open invoice), and it does so behind the panel's back - through
      // its own endpoint, not this panel's editing path. Re-read on every action so the panel stops
      // saying "No records" about a record that exists (issue #7073).
      this.onActionDone(() => this.refresh());
      // A completed BPM task of the master changes this panel's rows the same way - and the chain behind
      // the task keeps writing after the completion returned, which is why the processTasks store
      // announces the master's process again on a bounded schedule after the task form closed (#7612).
      this.onTasksChanged(() => this.master && this.master.ProcessId, () => this.refresh());
    },

    // Re-read the rows and the labels they resolve through: the panel's Refresh action, and every re-read
    // something else triggers (a custom action, a task completed on the master). Quiet - the rows stay on
    // screen while the fresh ones are fetched - so a background re-read does not replace the panel with
    // its spinner each time.
    async refresh() {
      this.refreshing = true;
      try {
        await this.load(true);
        await this.loadLookups();
      } finally {
        this.refreshing = false;
      }
    },

    // Fetch the referenced rows of each relationship column, keyed by FK -> the whole row (so both the
    // display label AND any `via` extra columns resolve off the same fetched record). Only the keys the
    // panel's rows hold are read (#8358), with an IN - never the target table; rows already known stay.
    async loadLookups() {
      const all = { ...this.lookups };
      await Promise.all(
        (this.def.columns || [])
          .filter((col) => col.lookup)
          .map(async (col) => {
            const known = all[col.name] || {};
            const missing = this.keysOf(this.rows, col.name, col.multi).filter((k) => !Object.prototype.hasOwnProperty.call(known, String(k)));
            if (!missing.length) return;
            try {
              const rows = await this.rowsByKeys(col.lookup.url, col.lookup.key, missing);
              // A label that is a number: { stampOn: issue } field reads as the draft marker until it is
              // stamped (issue #7722) - marked once here, so every cell, subset and title resolving off
              // these rows shows it.
              const labelled = col.lookup.documentNumber ? this.documentNumberLabels(rows, col.lookup.text) : rows;
              const m = { ...known };
              labelled.forEach((e) => {
                m[e[col.lookup.key]] = e;
              });
              all[col.name] = m;
            } catch (e) {
              console.error("detailPanel: failed to load lookup for " + col.name, e);
            }
          }),
      );
      this.lookups = all;
      // A calendar def re-renders its events once the maps arrive - a title naming a relation
      // column resolves to the referenced label instead of the raw FK id.
      if (this.def.calendar) this.calCfg = { view: this.calCfg.view, events: this.buildEvents() };
      this.refreshIcons();
    },

    // Resolve a cell:
    // - a relationship column shows its referenced label
    // - a `via` column shows a field of that same referenced row (relation `show`)
    // - a `multi` column resolves EACH key of its list
    // - a `list` column joins the texts its rows carry
    // - a date column is formatted.
    // A column whose field declares `emptyText:` (#8605) prints that text for an empty value instead
    // of the em dash; a `via` column shows another row's field and keeps the dash.
    cellValue(col, row) {
      const shown = this.baseCellValue(col, row);
      if (col.emptyText && !col.via) return this.orEmptyText(row[col.name], shown, col.emptyTkey, col.emptyText);
      return shown;
    },

    baseCellValue(col, row) {
      // A `via` column reads a field off another (lookup) column's referenced row.
      if (col.via) {
        const src = this.lookups[col.via.column];
        const ref = src ? src[row[col.via.column]] : undefined;
        const shown = ref ? ref[col.via.field] : undefined;
        // A `show:` field that is a number: { stampOn: issue } reads as the draft marker (#7722).
        if (col.documentNumber) return String(window.HarmoniaFormat.documentNumber(shown));
        return this.displayValue(shown, col.date);
      }
      const v = row[col.name];
      // A collection column (intent `list:` collection path, #8295) arrives as the texts of the row's
      // child rows; the panel renders them as chips, and as one text wherever a single value is read.
      if (col.list) return Array.isArray(v) ? v.join(", ") : "";
      // A subset column holds a key LIST ("1,3"): resolve each key through the lookup map and
      // join the labels. Routed by the explicit `multi` flag, never by sniffing the value for commas.
      if (col.multi && col.lookup) {
        if (v === undefined || v === null || v === "") return this.displayValue(v, false);
        const m = this.lookups[col.name] || {};
        return String(v)
          .split(",")
          .map((k) => {
            const ref = m[k.trim()];
            const t = ref ? ref[col.lookup.text] : undefined;
            return t !== undefined && t !== null && t !== "" ? t : k.trim();
          })
          .join(", ");
      }
      if (col.lookup) {
        const m = this.lookups[col.name];
        const ref = m ? m[v] : undefined;
        const t = ref ? ref[col.lookup.text] : undefined;
        if (t !== undefined && t !== null && t !== "") return t;
      }
      if (col.documentNumber) return String(window.HarmoniaFormat.documentNumber(v));
      if (col.float) return this.formatNumber(v, col.pattern);
      // A boolean reads as its words, never as true / false (#8564).
      if (col.bool) return this.booleanText(v, col.bool);
      return this.displayValue(v, col.date);
    },

    // Render a date/datetime cell value through the instance Date/Timestamp patterns (services/format.js).
    displayValue(v, isDate) {
      return window.HarmoniaFormat.value(v, isDate);
    },

    // `quiet` keeps the current rows (and state) on screen until the fresh ones arrive, for a re-read of
    // a panel that is already showing something; the first load shows the spinner.
    async load(quiet) {
      // No master selected yet — don't fetch (avoids a ?<fk>=null call).
      if (this.masterId == null) {
        this.rows = [];
        this.state = "empty";
        return;
      }
      if (!quiet) this.state = "loading";
      this.error = null;
      try {
        // The detail controller filters by the master FK query param (apiPath is relative to restBase).
        // getAll (paged), NOT get: get returns only the controller's first page (default 20), which
        // would silently cap a detail with more rows and hide the ones past the first page.
        const q = "?" + encodeURIComponent(this.def.masterEntityId) + "=" + encodeURIComponent(this.masterId);
        this.rows = await App.services.api.getAll(this.def.apiPath + q);
        if (this.def.calendar) {
          this.calCfg = { view: this.def.calendar.view || "month", events: this.buildEvents() };
          this.state = "default";
        } else if (this.def.files) {
          // A files panel always renders (its empty state carries the upload prompt / "generated on
          // issue" note), so it never falls back to the shared "no records" line.
          this.state = "default";
        } else {
          this.state = this.rows.length === 0 ? "empty" : "default";
        }
      } catch (e) {
        this.error = App.services.apiErrors.messageFor(e, T('application-core:shell.related.error.load', 'Could not load {{name}}.', { name: T(this.def.tkey, this.def.label) }));
        this.state = "error";
      }
      this.refreshIcons();
    },

    // The detail's own form page, opened in the shared related-record iframe DIALOG - never a
    // main-pane navigation. The parent form may hold unsaved edits, and navigating away silently
    // discards them (observed live: fill a record, add a child, come back to empty fields). The
    // child form runs the same SPA embedded (?embedded=1 hides its chrome) in dialog mode
    // (dialog=1 - save/cancel post messages to the opener instead of navigating); on save the
    // panel reloads its rows while the parent form keeps its state.
    openForm(route, title) {
      Alpine.store("related").create(window.location.pathname + "?embedded=1#" + route, title, () => this.load());
    },
    // The master FK as a query param. On create it PRESETS the value; on edit/preview it carries the
    // navigation context, which is what makes the form render the parent control locked (the record
    // is being worked on from inside its master, so re-pointing it here is never the intent).
    masterQuery() {
      return encodeURIComponent(this.def.masterEntityId) + "=" + encodeURIComponent(this.masterId);
    },
    // A forbidWhen check over this child's master (intent `checks: forbidWhen`, dirigible #7275): the
    // server rejects the write on every path, and here the affordance is hidden when the condition
    // holds against the master the panel already holds - no extra fetch, the fromStatus (#7068) pattern.
    // `def.forbidWhen` is a list of guards (each a list of ANDed terms); any guard that fully holds
    // hides Add/edit/delete. A term reads `master[property]`, comparing as strings so a numeric status
    // FK matches its seed id; a missing master value never equals a real id, so `==` shows and `!=` hides.
    // A guard scoped by `verbs:` (#7710) arrives as { verbs, terms } and hides only the affordances of
    // its verbs - `verb` is the one asked about ('create' = Add, 'update' = row edit, 'delete' = row
    // delete); asked without one, any guard counts.
    // A system-written child (#8503) is forbidden every verb, whatever its master holds.
    isForbidden(verb) {
      if (this.def && this.def.systemWritten) return true;
      const guards = this.def && this.def.forbidWhen;
      if (!Array.isArray(guards) || !guards.length) return false;
      const m = this.master;
      if (!m || typeof m !== "object") return false;
      return guards.some((guard) => {
        const scoped = guard && !Array.isArray(guard) && Array.isArray(guard.verbs);
        if (scoped && verb && !guard.verbs.includes(verb)) return false;
        const terms = scoped ? guard.terms : guard;
        return (
          Array.isArray(terms) &&
          terms.length &&
          terms.every((t) => {
            const cur = m[t.property];
            const eq = String(cur === undefined || cur === null ? "" : cur) === String(t.value);
            return t.equal ? eq : !eq;
          })
        );
      });
    },
    // The Create dialog names what it adds, as the Edit / Preview dialogs do.
    createTitle() {
      const name = T(this.def.tkey, this.def.label);
      return T("application-core:shell.related.addNewNamed", "{{name}}: new record", { name });
    },
    addRow() {
      const q = "?" + this.masterQuery() + "&embedded=1&dialog=1";
      this.openForm("/" + this.def.entity + "/create" + q, this.createTitle());
    },
    editRow(row) {
      this.openForm("/" + this.def.entity + "/" + encodeURIComponent(row[this.def.primaryKey]) + "/edit?" + this.masterQuery() + "&embedded=1&dialog=1", T(this.def.tkey, this.def.label));
    },
    // Read-only view of the detail record (the routed form page in preview mode).
    previewRow(row) {
      this.openForm("/" + this.def.entity + "/" + encodeURIComponent(row[this.def.primaryKey]) + "/preview?" + this.masterQuery() + "&embedded=1&dialog=1", T(this.def.tkey, this.def.label));
    },

    // A row's record's own contributed actions (#8289), for the row menu: the child entity's actions its
    // status guards and roles allow - the rule of the list's row menu (#8116). A composition child has no
    // list, and the record dialog Preview opens shows no actions, so the row menu is the one place they
    // can be offered. A composition child belongs to this application, so every panel asks; relatedPanel
    // keeps its own rule (#8118: a cross-project register asks nothing). An action is the child's own
    // declared operation, guarded by its own endpoint - not an edit through the master - so the row menu
    // offers it on the master's preview too, and the panel re-reads after it (onActionDone in init).
    // A row's own actions, the destructive ones left for rowDestructiveActions (#8364): the row menu
    // lists those in its destructive group, beside Delete.
    rowActions(row) {
      const store = Alpine.store("customActions");
      return row && store ? store.getActions(this.def.entity, "entity", row).filter((a) => !store.isDestructive(a)) : [];
    },

    rowDestructiveActions(row) {
      const store = Alpine.store("customActions");
      return row && store ? store.getActions(this.def.entity, "entity", row).filter((a) => store.isDestructive(a)) : [];
    },

    runRowAction(action, row) {
      Alpine.store("customActions").trigger(action, row[this.def.primaryKey], row);
    },

    // --- embedded calendar (calendar defs only) -------------------------------------------------
    // Row -> event mapping, the same conventions as the standalone calendar page: Jackson java.time
    // arrays / epoch seconds / ISO strings normalize via toISO; rows with no start are skipped.
    buildEvents() {
      const cal = this.def.calendar;
      return (this.rows || [])
        .map((row) => {
          const start = this.toISO(row[cal.start]);
          if (!start) return null;
          const ev = {
            id: String(row[this.def.primaryKey]),
            start: start,
            allDay: cal.range ? true : this.isDateOnly(row[cal.start]),
          };
          if (cal.end) {
            const end = this.toISO(row[cal.end]);
            if (end) ev.end = end;
          }
          if (cal.color) ev.color = this.colorFor(row[cal.color]);
          // A getter: the calendar reads it in its own effect, so it follows translations that arrive
          // after the rows (#9925).
          Object.defineProperty(ev, "title", { enumerable: true, get: () => this.eventTitle(row) });
          return ev;
        })
        .filter(Boolean);
    },
    eventTitle(row) {
      const cal = this.def.calendar;
      if (cal.title) {
        const v = row[cal.title];
        // A title naming a RELATION column resolves to its referenced label, exactly like the
        // table cell does; the raw value stays the fallback for dangling FKs / unloaded maps.
        const col = (this.def.columns || []).find((c) => c.name === cal.title && c.lookup);
        if (col) {
          const m = this.lookups[cal.title];
          const ref = m ? m[v] : undefined;
          const t = ref ? ref[col.lookup.text] : undefined;
          if (t !== undefined && t !== null && String(t) !== "") return String(t);
        }
        if (v !== undefined && v !== null && String(v) !== "") return String(v);
      }
      return T('application-core:generated.defaults.recordWithId', '{{name}} #{{id}}', { name: T(this.def.tkey, this.def.label), id: row[this.def.primaryKey] });
    },
    toISO(v) {
      if (v === undefined || v === null || v === "") return "";
      if (Array.isArray(v)) {
        const p = (n) => String(n).padStart(2, "0");
        const date = v[0] + "-" + p(v[1]) + "-" + p(v[2]);
        if (v.length <= 3) return date;
        return date + "T" + p(v[3] || 0) + ":" + p(v[4] || 0) + ":" + p(v[5] || 0);
      }
      if (typeof v === "number") {
        // Jackson serializes Instant/Timestamp as epoch SECONDS; JS Date wants millis.
        const ms = v < 1e12 ? v * 1000 : v;
        try {
          return new Date(ms).toISOString();
        } catch (e) {
          return "";
        }
      }
      return String(v);
    },
    isDateOnly(v) {
      return Array.isArray(v) ? v.length <= 3 : typeof v === "string" && v.length <= 10;
    },
    // Deterministic categorical colour from the Harmonia calendar palette.
    colorFor(v) {
      const palette = ["blue", "green", "purple", "orange", "teal", "pink", "indigo", "yellow", "red", "gray"];
      const key = v === undefined || v === null ? "" : String(v);
      let h = 0;
      for (let i = 0; i < key.length; i++) h = (h * 31 + key.charCodeAt(i)) >>> 0;
      return palette[h % palette.length];
    },
    // Event click -> edit the child; empty-day click -> create one with the master FK AND the
    // clicked date preset (the shared form presets any create query param whose name matches).
    // Both open the shared iframe dialog (openForm) so the parent's unsaved edits survive.
    onEventClick(e) {
      const id = e && e.detail && e.detail.event ? e.detail.event.id : null;
      if (!id) return;
      this.openForm("/" + this.def.entity + "/" + encodeURIComponent(id) + "/edit?" + this.masterQuery() + "&embedded=1&dialog=1", T(this.def.tkey, this.def.label));
    },
    onDateClick(e) {
      const cal = this.def.calendar;
      let q = "?" + this.masterQuery() + "&embedded=1&dialog=1";
      const d = e && e.detail ? e.detail.date : null;
      if (d instanceof Date && !isNaN(d.getTime())) {
        const p = (n) => String(n).padStart(2, "0");
        let val = d.getFullYear() + "-" + p(d.getMonth() + 1) + "-" + p(d.getDate());
        if (e.detail.time) val += "T" + e.detail.time;
        q += "&" + encodeURIComponent(cal.start) + "=" + encodeURIComponent(val);
      }
      this.openForm("/" + this.def.entity + "/create" + q, this.createTitle());
    },

    // --- files panel (files defs only) ----------------------------------------------------------
    // Read-only (Snapshot): per-version Open + Download. Editable (Attachment): upload + remove.
    get filesReadOnly() {
      return !!(this.def.files && this.def.files.readOnly);
    },

    // Absolute URL of the controller's download route (a plain browser GET, not the fetch client):
    // apiPath is relative to restBase, so prepend it once. The row's own id keys the file.
    downloadHref(row) {
      const base = (App.config && App.config.restBase) || "";
      return base + this.def.apiPath + "/" + encodeURIComponent(row[this.def.primaryKey]) + "/download";
    },

    // The same route with inline disposition: the file opens in a new tab (view/print) instead of
    // downloading. This is how a stored Snapshot version is opened/printed - the bytes ARE the
    // record, nothing is re-rendered.
    openHref(row) {
      return this.downloadHref(row) + "?disposition=inline";
    },

    // Human-readable size from the injected FileSize column (bytes).
    fileSizeText(row) {
      const n = Number(row.FileSize);
      if (!isFinite(n) || n <= 0) return "";
      return HarmoniaFormat.bytes(n);
    },

    // Multipart upload of the picked files to the controller's /upload route (master FK query),
    // then reload. FormData bodies are sent as-is by the api client (browser sets the boundary).
    async uploadFiles(fileList) {
      const files = Array.from(fileList || []);
      if (!files.length || this.masterId == null) return;
      this.uploading = true;
      this.fileError = null;
      try {
        const fd = new FormData();
        files.forEach((f) => fd.append("file", f, f.name));
        const q = "?" + encodeURIComponent(this.def.masterEntityId) + "=" + encodeURIComponent(this.masterId);
        await App.services.api.post(this.def.apiPath + "/upload" + q, fd);
        await this.load();
      } catch (e) {
        this.fileError = App.services.apiErrors.messageFor(e, T('application-core:shell.related.error.upload', 'Could not upload the files.'));
      } finally {
        this.uploading = false;
      }
    },
    onFilePick(e) {
      this.uploadFiles(e.target.files);
      e.target.value = ""; // allow re-picking the same file
    },

    askDelete(row) {
      this.deleteTarget = row;
      this.deleteOpen = true;
    },
    async confirmDelete() {
      if (!this.deleteTarget) return;
      this.deleteBusy = true;
      try {
        await App.services.api.delete(this.def.apiPath + "/" + encodeURIComponent(this.deleteTarget[this.def.primaryKey]));
        this.deleteOpen = false;
        this.deleteTarget = null;
        await this.load();
      } catch (e) {
        this.error = App.services.apiErrors.refusalMessageFor(e, T('application-core:shell.related.error.delete', 'Could not delete the record.'));
      } finally {
        this.deleteBusy = false;
      }
    },
  };
}
