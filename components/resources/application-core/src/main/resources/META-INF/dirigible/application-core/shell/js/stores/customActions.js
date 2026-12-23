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
 * customActions - surfaces developer-contributed, per-view on-demand action buttons in the generated
 * Harmonia views. It is the Alpine counterpart of the AngularJS templates' `<project>-custom-action`
 * extension mechanism: any extension contributed to the `<project>-custom-action` extension point (a
 * view descriptor exporting at least { id, label, path } plus { perspective, view, type, order }) is
 * fetched once from the shared extension-services endpoint and surfaced on the view it targets.
 *
 * A descriptor's `type` decides where its button renders:
 *   'page' (or omitted) - a toolbar button acting on the whole view
 *   'entity'            - a per-record button that needs a selected row (its id is passed to the page)
 *
 * A descriptor's action decides what the button does: an `endpoint` descriptor POSTs the selected id to
 * a server controller (a create-from / generate action) and toasts the result; a `path` descriptor opens
 * the page in the app-wide dialog. An `endpoint` descriptor may also declare `notifies`, meaning the
 * controller mails as part of its work and answers { record, notify }: the delivery outcome then decides
 * the toast, so a fail-soft send that did not leave is a warning rather than a success (issue #7023).
 * A `call` descriptor (issue #8090) sends its declared request - method, path, body filled from the
 * prompt - to the application's OWN endpoint after the same confirm (`confirm` is its text) or prompt;
 * a descriptor naming `roles` reaches only a caller holding one of them, filtered by the server.
 * Its dialog says what it acts on (issue #8296): a `description` paragraph and the `confirm` text name
 * the clicked record's properties as `{property}` (`recordFields` says where each is read), `submit`
 * captions the run button, and a prompt input may open with a `default`, carry a `help` line, or be a
 * MULTISELECT of declared `options`, sent as a JSON array in options order. An EMAIL input refuses an
 * address the forms' `email` rule refuses, a DROPDOWN may choose from declared `options` without a
 * request, and a lookup's key is sent typed by its `keyType` (issue #8366).
 * A create-from's dialog carries the same `description`, `submit` and per-entry `help` (issue #9197),
 * with `texts.key`: the catalog entry its texts are translated under before the dialog opens - as a
 * call's dialog does too (issue #9495).
 *
 * It is a global Alpine store so every generated view reads it the same way:
 *   $store.customActions.getActions(view, 'page')            -> the view's toolbar actions
 *   $store.customActions.getActions(view, 'entity', record)  -> the view's per-record actions, minus
 *                                                               those the record's status bars
 *   $store.customActions.getActions(view, 'entity', record, 'my')
 *                                                            -> the same on the personal surface: only
 *                                                               the actions whose descriptor declares
 *                                                               `surface: 'my'`
 *   $store.customActions.trigger(action, id, record)         -> open the action page in the app-wide
 *                                                               dialog (an entity action passes the
 *                                                               record id as ?id=); the optional record
 *                                                               pre-fills a prompt's source defaults
 * The action page opens in the dialog wired in index.html; on its `harmonia.form.close` message (or an
 * explicit close) the store closes it and raises a `harmonia:action-done` window event, so a view that
 * a mutating action changed (duplicate / create-from / aggregate) can refresh without a manual reload.
 *
 * Every outcome is ANNOUNCED - a transient toast plus an entry in the notification centre (issue
 * #7073). A refusal shows the reason the server sent (a transition outside its `from:` statuses says
 * so in its 409), a success says what happened, and a page action that finished reports through the
 * same path. Nothing an action DOES ends in silence - but an action the user ABANDONED did nothing,
 * so a page that closes itself as `cancelled` is dismissed silently (issue #7149). The one exception
 * is a prompted run that failed: its reason shows inside the dialog, which stays open with its
 * inputs (issue #8365).
 */
document.addEventListener('alpine:init', () => {
  Alpine.store('customActions', {
    actions: [],        // the flat list of contributed action descriptors for this app
    loaded: false,
    dialogOpen: false,
    dialogUrl: '',
    dialogTitle: '',
    // Confirm-before-run state for `endpoint` actions: a generate/create-from mutates data the moment
    // it is POSTed, so the shell interposes an explicit confirmation the user can cancel - a bare
    // button click must never be the point of no return.
    confirmOpen: false,
    confirmAction: null,
    confirmId: null,
    confirmBusy: false,
    confirmText: '',      // a call's `confirm`, its {property} placeholders filled from the record
    dialogDescription: '', // a call's `description`, filled the same way - shown in both dialogs
    translatedAction: null, // the action a dialog is open for, its texts in the user's language (#9197)
    // Prompt-before-run state (issue #6685): a generate action may declare a small input form
    // (`prompt` on the descriptor) - the values the target needs that cannot be derived from the
    // source (which payment, how much). The dialog's controls are resolved AT RUNTIME from the
    // target entity's own detail registration (App.detailsFor), so the target's dropdown lookups,
    // dependsOn cascades and patterns apply unchanged - the descriptor carries only the authored
    // property names. The dialog replaces the plain confirm: submitting it IS the confirmation.
    promptOpen: false,
    promptAction: null,
    promptId: null,
    promptReg: null,      // the target's detail registration (master FK name, editColumns)
    promptCols: [],       // the prompted subset of the registration's editColumns
    promptValues: {},     // col.name -> the user's input
    promptOptions: {},    // col.name -> dropdown options (dependsOn-filtered when a cascade is active)
    promptBusy: false,
    promptError: '',
    promptBlurred: {},    // col.name -> the input has lost focus once: its format line may show (#8366)
    promptEdited: {},     // col.name -> the user changed the input since the dialog opened (#8598)
    promptChecked: false, // Run was pressed: every format line may show
    // Why the last run of the prompt failed (issue #8365) - the endpoint's refusal or the catalog
    // line for a fault, shown in an alert INSIDE the dialog, which stays open with its inputs.
    promptRefusal: '',
    serverUnavailable: false,   // set once the backend is unreachable; stops re-fetching until a reload
    extraPoints: [],            // extension points added via addProjects (the shared shell's hosted apps)

    init() {
      this.load();
      // An action page (opened in the app-wide dialog) asks its host to close when it is done. That
      // message carries the outcome the toast reports - a page may say so itself with `status`
      // ('ok' | 'error' | 'cancelled') and `message`, and one that says nothing still gets the default
      // "<label> completed" rather than the silence Save as Template used to end in (issue #7073).
      //
      // `cancelled` is the page's OWN Cancel/Close button (issue #7149): the user opened the action,
      // decided not to proceed, and abandoned it - so it is dismissed exactly as the dialog frame's X
      // is, with no toast and no notification-centre entry. Announcing it reported "<label> completed"
      // for work that deliberately never happened.
      window.addEventListener('message', (e) => {
        if (!e || !e.data || e.data.type !== 'harmonia.form.close' || !this.dialogOpen) return;
        if (e.data.status === 'cancelled') {
          this.closeDialog();
          return;
        }
        this.closeDialog({ status: e.data.status, message: e.data.message });
      });
      // Re-read the contributions on navigation so a newly published action shows without a full reload.
      document.addEventListener('pinecone:end', () => { if (this.loaded) this.load(); });
    },

    async load() {
      // Once the server has gone away we stop re-fetching; a browser refresh recreates this store
      // (serverUnavailable back to false) and resumes.
      if (this.serverUnavailable) return;
      const project = (window.App && App.config && App.config.projectName) || '';
      // The hosting app's own point, plus every point added via addProjects: the SHARED application
      // shell hosts OTHER apps' views, so it must ask for THEIR `<project>-custom-action` points -
      // exactly as it adds their i18n namespaces - or contributed actions surface only in each
      // app's standalone shell and silently vanish from the shared one.
      const points = new Set(this.extraPoints);
      if (project) points.add(project + '-custom-action');
      if (!points.size) return;
      try {
        const query = [...points].map((p) => 'extensionPoints=' + encodeURIComponent(p)).join('&');
        const data = await App.services.api.get(
          '/services/platform/extensions/views?' + query,
          { baseUrl: '' });
        this.actions = Array.isArray(data) ? data : [];
        this.loaded = true;
      } catch (e) {
        // A transport failure (httpStatus 0 -> dead server) or an auth failure (401/403) can't be helped
        // by retrying; stop until a reload. Other errors just leave the actions empty (buttons hidden).
        if (e && e.isApiError && (e.httpStatus === 0 || e.httpStatus === 401 || e.httpStatus === 403)) {
          this.serverUnavailable = true;
          console.warn('customActions: ' + (e.httpStatus === 0 ? 'server unavailable' : 'not authenticated (' + e.httpStatus + ')')
            + ' - custom action buttons unavailable until the page is reloaded');
          return;
        }
        this.actions = [];
        console.error('customActions: unable to load custom actions', e);
      }
    },

    refresh() { return this.load(); },

    // Add hosted apps' custom-action points and re-read the contributions. The shared application
    // shell calls this with the project names of the perspectives it aggregates (the same list it
    // feeds AppI18nAddNamespaces); each app's standalone shell never needs it. Idempotent: already
    // known projects are skipped, and load() always fetches the full accumulated point set, so a
    // navigation-triggered reload keeps the merged actions instead of dropping back to one app's.
    addProjects(projects) {
      const added = [...new Set((projects || [])
        .filter((p) => p && p !== 'application' && p !== 'application-core')
        .map((p) => p + '-custom-action'))]
        .filter((p) => !this.extraPoints.includes(p));
      if (!added.length) return Promise.resolve();
      this.extraPoints.push(...added);
      return this.load();
    },

    // The actions targeted at a given view. `view` is the entity name; the app-scoped extension point
    // (`<project>-custom-action`) already narrows to this app, so entity + type is unambiguous. `type`
    // is 'page' (a toolbar action on the whole view; matches page or an unset type) or 'entity' (a
    // per-record action). Contributors set `view`/`type` on the descriptor (a `perspective` field, if
    // present, stays informational). The list arrives already order-sorted from the endpoint.
    //
    // `record` (optional, entity actions only) is the record the buttons would act on: an action the
    // record's current status can never accept is left out entirely rather than offered and refused
    // (issues #7073 and #7068) - a transition outside its `from:` statuses, and a create-from whose
    // source has already left the statuses it generates from (a proforma already INVOICED stops
    // carrying a live "Generate Invoice" button). Callers that have the row - every generated view
    // does - should pass it; one that has none sees exactly what it saw before, the server's own
    // refusal staying the contract.
    //
    // `surface` (optional) is the generated surface asking (issue #8406): the personal pages pass
    // 'my', the power pages pass nothing. A descriptor declares the surface its endpoint serves - a
    // transition the owner runs on their own record contributes one with `surface: 'my'`, scoped to
    // the caller's records - so each page lists only the actions whose endpoint answers it.
    getActions(view, type, record, surface) {
      return (this.actions || []).filter((a) =>
        a && a.view === view && (a.surface || '') === (surface || '') &&
        (type === 'entity' ? a.type === 'entity'
                           : (a.type === 'page' || a.type === undefined || a.type === null)) &&
        this.appliesTo(a, record) && this.isAvailable(a, record));
    },

    // Whether an action can apply to a record AT ALL. A transition descriptor mirrors its `from:`
    // guard (`statusProperty` + `from`, emitted by TransitionsIntentGenerator), so Void stops being
    // offered on a paid invoice - the case that produced a 409 the user never saw.
    //
    // It fails OPEN in every uncertain case: no guard on the descriptor, no record in hand, or a
    // record that does not carry the status property (a list row projecting other columns). Hiding a
    // button that WOULD have worked is worse than showing one the server refuses - and the server's
    // check, including the `when:` guard that is deliberately not mirrored here, stays authoritative.
    appliesTo(action, record) {
      if (!action || !Array.isArray(action.from) || !action.from.length || !action.statusProperty) return true;
      if (!record || typeof record !== 'object') return true;
      const current = record[action.statusProperty];
      if (current === undefined || current === null || current === '') return true;
      return action.from.some((from) => String(from) === String(current));
    },

    // Whether a guarded create-from is offered on this record (issue #7068). The `guard` descriptor
    // carries the source statuses the create-from accepts (`allowed`) or refuses (`blocked`). It
    // fails open for the same reason `appliesTo` does: an absent guard, an absent record or a record
    // carrying no value for the guarded property all leave the action visible - hiding a button on a
    // value we do not have is how an action vanishes for no reason the user can see.
    //
    // The comparison is `appliesTo`'s, to the character: both guards read the SAME status property of
    // the SAME record, so a rule that differs between them makes the two disagree on one row. String
    // comparison is the rule (issue #7150) - the earlier `Number()` conversion made this guard fail
    // open on any status value that is not numeric, leaving the button live while the server 409s it.
    //
    // A create-from may also carry a `when` guard over the source's own values (issue #7992): ANDed
    // terms ({ property, equal, value }) compared as text, the way the master-detail panel reads a
    // forbidWhen. A term whose property the record does not carry fails open, like the status guard.
    isAvailable(action, record) {
      if (!this.whenHolds(action, record)) return false;
      const guard = action && action.guard;
      if (!guard || !guard.property || !record || typeof record !== 'object') return true;
      const current = record[guard.property];
      if (current === undefined || current === null || current === '') return true;
      if (Array.isArray(guard.allowed) && guard.allowed.length) {
        return guard.allowed.some((s) => String(s) === String(current));
      }
      if (Array.isArray(guard.blocked) && guard.blocked.length) {
        return !guard.blocked.some((s) => String(s) === String(current));
      }
      return true;
    },

    // Whether a create-from's `when` guard (issue #7992) holds on the record - true when the action
    // carries none, when there is no record, and for every term whose property the record lacks.
    whenHolds(action, record) {
      const terms = action && action.when;
      if (!Array.isArray(terms) || !terms.length || !record || typeof record !== 'object') return true;
      return terms.every((t) => {
        const current = record[t.property];
        if (current === undefined) return true;
        const eq = String(current === null ? '' : current) === String(t.value);
        return t.equal ? eq : !eq;
      });
    },

    // Whether an action's offer depends on the record's status - a transition's `from:` or a
    // create-from's `guard` (or its `when`, #7992) - i.e. exactly the actions appliesTo / isAvailable would consult the record
    // for. A page whose record is still LOADING holds no status yet, and both checks fail open on an
    // unknown one, so such a page leaves these actions out until the record arrives rather than
    // offering one the server then refuses (issue #7605). A caller with no row at all keeps the
    // fail-open answer.
    isGuarded(action) {
      if (!action) return false;
      const transition = Array.isArray(action.from) && action.from.length && action.statusProperty;
      const when = Array.isArray(action.when) && action.when.length;
      return Boolean(transition || (action.guard && action.guard.property) || when);
    },

    // Whether an action destroys data (`destructive: true`, issue #8364). Every menu that lists a
    // record's actions keeps these out of its actions group and lists them in its destructive group,
    // beside Delete, in the negative variant; their dialog runs from a red button.
    isDestructive(action) {
      return Boolean(action && action.destructive);
    },

    // The confirm dialog's sentence for the action being confirmed when it declares no `confirm`
    // (issue #8390): what the platform knows the action does, first match wins. A destructive action
    // cannot be undone, a transition changes the record's status, a generated `endpoint` (create-from
    // / generate) creates new records. A `call` reaches the application's own endpoint, whose effect
    // only its author knows - they declare `confirm` - so it gets the plain question. A getter, so the
    // markup passes nothing; `confirmBody` keeps its key, so a shell generated before this reads the
    // plain question too.
    get confirmBody() {
      const action = this.confirmAction;
      const options = { name: (action && action.label) || '' };
      if (this.isDestructive(action)) {
        return this.t('shell.customActions.confirmBodyDestructive', 'Run {{name}} for the selected record? This cannot be undone.', options);
      }
      if (action && action.kind === 'transition') {
        return this.t('shell.customActions.confirmBodyTransition', 'Run {{name}} for the selected record? This changes its status.', options);
      }
      if (action && action.endpoint) {
        return this.t('shell.customActions.confirmBodyCreate', 'Run {{name}} for the selected record? This creates new records.', options);
      }
      return this.t('shell.customActions.confirmBody', 'Run {{name}} for the selected record?', options);
    },

    /** Translate a shell key for this store's fragment, with {{name}} placeholders. */
    t(key, fallback, options) {
      return App.utils.shellT(key, fallback, options);
    },

    // Trigger a contributed action. Two flavours, decided by the descriptor:
    //   - `endpoint` present: POST the selected record's id to a server endpoint (a create-from /
    //     generate action) AFTER an explicit confirmation, then toast the result and raise
    //     `harmonia:action-done`. No iframe dialog opens.
    //   - otherwise (`path`): open the contributed page in the app-wide dialog.
    // An entity action carries the selected record's primary key as `id`; the view knows its own primary
    // key so it passes the id value here rather than the whole row.
    //   - `call` present: the same confirm / prompt, then the declared request to the application's own
    //     endpoint (issue #8090) - see runCall.
    trigger(action, id, record) {
      if (!action) return;
      // A dialog whose texts are in a catalog (issue #9197) opens once they are read in the user's
      // language; the copy it opens with carries no `texts`, so this runs once.
      if (action.texts && action.texts.key && (action.endpoint || action.call)) {
        this.inLanguage(action).then((translated) => {
          // Read back through the store: the dialogs compare the action they hold with the one they
          // were opened for, and what the store holds is its reactive twin, not the object put in.
          this.translatedAction = translated;
          this.trigger(this.translatedAction, id, record);
        });
        return;
      }
      if (action.endpoint || action.call) {
        // A declared input form (issue #6685) opens the prompt dialog instead of the plain
        // confirm; when the target's detail registration is unavailable (e.g. the shared shell,
        // which does not load the hosted apps' registrations) it degrades to the confirm below.
        if (Array.isArray(action.prompt) && action.prompt.length && this.openPrompt(action, id, record)) return;
        this.confirmAction = action;
        this.confirmId = (id !== undefined && id !== null && id !== '') ? id : null;
        this.confirmText = '';
        this.dialogDescription = '';
        this.confirmOpen = true;
        this.describe(action, record).then((texts) => {
          if (this.confirmAction !== action) return;
          this.confirmText = texts.confirm;
          this.dialogDescription = texts.description;
        });
        return;
      }
      if (!action.path) return;
      let url = action.path;
      if (id !== undefined && id !== null && id !== '') {
        url += (url.indexOf('?') >= 0 ? '&' : '?') + 'id=' + encodeURIComponent(id);
      }
      this.dialogUrl = url;
      this.dialogTitle = action.label || this.t('shell.customActions.action', 'Action');
      this.dialogOpen = true;
    },

    // An action with its dialog texts in the user's language (issue #9197): `description`, `submit` and
    // each prompt entry's `help` are the default-language texts, and `texts.key` is where the catalog
    // of the model that declares the action carries them - `description`, `submit`, `help.<input>`.
    // A call action (issue #9495) adds `confirm`, `success` and, on its `promptColumns`, each input's
    // caption (`label.<input>`) and its options' captions and help lines (`options.<input>.<value>`,
    // `optionHelp.<input>.<value>`). That catalog is loaded first: a cross-model source's view hosts
    // the action in a shell that need not have it. The {property} placeholders stay as authored; the
    // dialog fills them afterwards.
    async inLanguage(action) {
      const key = action.texts.key;
      const translate = (path, text) => text ? T(key + '.' + path, text) : text;
      if (window.AppI18nAddNamespaces && key.indexOf(':') > 0) await AppI18nAddNamespaces([key.split(':')[0]]);
      const translated = { ...action, texts: null };
      for (const text of ['confirm', 'description', 'submit', 'success']) {
        if (action[text]) translated[text] = translate(text, action[text]);
      }
      if (Array.isArray(action.prompt)) {
        translated.prompt = action.prompt.map((p) => (p && p.help ? { ...p, help: translate('help.' + p.name, p.help) } : p));
      }
      if (Array.isArray(action.promptColumns)) {
        translated.promptColumns = action.promptColumns.map((col) => ({
          ...col,
          label: translate('label.' + col.name, col.label),
          help: translate('help.' + col.name, col.help),
          options: Array.isArray(col.options)
            ? col.options.map((o) => ({
              ...o,
              label: translate('options.' + col.name + '.' + o.value, o.label),
              help: translate('optionHelp.' + col.name + '.' + o.value, o.help),
            }))
            : col.options,
        }));
      }
      return translated;
    },

    // The confirm dialog's Run/Cancel pair. Run stays disabled while the POST is in flight so a
    // double-click cannot fire the mutation twice. The dialog has no inputs to lose, so it closes
    // whatever the outcome, and a failure is announced (issue #8365).
    async confirmRun() {
      if (!this.confirmAction || this.confirmBusy) return;
      const action = this.confirmAction;
      this.confirmBusy = true;
      try {
        const outcome = await this.run(action, this.confirmId);
        if (!outcome.ok) this.notify(action.label || this.t('shell.customActions.action', 'Action'), outcome.message, 'negative');
      } finally {
        this.confirmBusy = false;
        this.cancelConfirm();
      }
    },
    cancelConfirm() {
      if (this.confirmBusy) return;
      this.confirmOpen = false;
      this.confirmAction = null;
      this.confirmId = null;
      this.confirmText = '';
      this.dialogDescription = '';
    },

    // ----- the prompt dialog (issue #6685) -----

    // Open the input dialog for a prompted action. Returns false (so trigger() falls back to the
    // plain confirm) when the target's detail registration is not loaded in this shell - the
    // registration is what types the controls, so without it there is nothing to render. A target
    // that is no detail of the view - a standalone or a cross-model one (issue #7748) - carries its
    // controls on the descriptor (`promptColumns`) instead.
    openPrompt(action, id, record) {
      const reg = Array.isArray(action.promptColumns)
        ? { editColumns: action.promptColumns, masterEntityId: null }
        : (window.App && typeof App.detailsFor === 'function')
          ? (App.detailsFor(action.view) || []).find((d) => d.entity === action.promptEntity)
          : null;
      if (!reg || !Array.isArray(reg.editColumns)) {
        console.warn('customActions: no detail registration for prompt target [' + action.promptEntity
          + '] on view [' + action.view + '] - falling back to a plain confirm');
        return false;
      }
      this.promptReg = reg;
      this.promptCols = action.prompt.map((p) => {
        const col = reg.editColumns.find((c) => c.name === p.name);
        // An unregistered property still renders (as a plain text input) rather than vanishing -
        // the authored-but-silently-unconsumed failure mode is worse than an untyped control.
        const typed = col ? { ...col, required: !!(p.required || col.required) }
                          : { name: p.name, label: p.name, widget: 'TEXT', required: !!p.required };
        // The SOURCE property the input defaults to (issue #7748): the controller applies it to an
        // input left empty, so a defaulted input is never missing.
        // A create-from input's help line (issue #9197), on its prompt entry: its control is the
        // target's own, which carries none.
        const helped = p.help ? { ...typed, help: p.help } : typed;
        return p.default ? { ...helped, sourceDefault: p.default } : helped;
      });
      // A caption is keyed in the catalog of the model declaring its property (#7820): a cross-model
      // target's in its owner's, which this shell need not have loaded (nor its own, where a cross-model
      // source's view hosts the action). Already loaded namespaces are skipped.
      if (window.AppI18nAddNamespaces) {
        AppI18nAddNamespaces([...new Set(this.promptCols.map((c) => (c.tkey || '').split(':')[0]).filter(Boolean))]);
      }
      this.promptValues = {};
      // Pre-fill the defaults from the record the dialog is opened on, when the view handed it over.
      // A value the dialog's control cannot hold as it is (a date the backend serialised as an array)
      // is left empty - the controller applies the same default.
      for (const col of this.promptCols) {
        const v = (col.sourceDefault && record) ? record[col.sourceDefault] : null;
        if (v == null || v === '' || typeof v === 'object') continue;
        this.promptValues[col.name] = col.widget === 'DROPDOWN' ? String(v) : v;
      }
      // A call's declared defaults (issue #8296): a literal opens the dialog with it, a "{property}" is
      // read off the record - asynchronously, as a to-one's display text is fetched - and fills the
      // input only while the user has not changed it (#8598): the change decides, not the value, so an
      // input the user emptied on purpose stays empty. A MULTISELECT always binds an array.
      const fromRecord = [];
      for (const col of this.promptCols) {
        if (col.widget === 'MULTISELECT') this.promptValues[col.name] = [];
        if (col.default === undefined || col.default === null) continue;
        const property = this.placeholderOf(col.default);
        if (property === null) {
          this.setPromptDefault(col, col.default);
        } else {
          fromRecord.push({ col, property });
        }
      }
      this.promptOptions = {};
      this.promptError = '';
      this.promptRefusal = '';
      this.promptBlurred = {};
      this.promptEdited = {};
      this.promptChecked = false;
      this.dialogDescription = '';
      this.promptAction = action;
      this.promptId = (id !== undefined && id !== null && id !== '') ? id : null;
      this.promptOpen = true;
      this.loadPromptOptions().then(() => this.seedPromptCascade());
      for (const { col, property } of fromRecord) {
        this.recordValue(action, record, property).then((v) => {
          if (this.promptAction === action && !this.promptEdited[col.name]) this.setPromptDefault(col, v);
        });
      }
      this.describe(action, record).then((texts) => {
        if (this.promptAction === action) this.dialogDescription = texts.description;
      });
      return true;
    },

    // An input's default as its control holds it: a MULTISELECT the ticked option values (in options
    // order, an unknown or non-list value ticking nothing), a dropdown key as a string. A value the
    // control cannot hold as it is - a date the backend serialised as an array, a value that is none
    // of a select's options (#8366) - is left empty.
    setPromptDefault(col, v) {
      if (col.widget === 'MULTISELECT') {
        this.promptValues[col.name] = Array.isArray(v) ? this.optionOrder(col, v) : [];
        return;
      }
      if (v === undefined || v === null || v === '' || typeof v === 'object') return;
      if (Array.isArray(col.options) && !col.options.some((o) => String(o.value) === String(v))) return;
      this.promptValues[col.name] = col.widget === 'DROPDOWN' ? String(v) : v;
    },

    // The ticked values of a MULTISELECT, in its options' order.
    optionOrder(col, ticked) {
      const values = ticked.map(String);
      return (col.options || []).map((o) => o.value).filter((v) => values.includes(String(v)));
    },

    isEmptyInput(v) {
      return v === undefined || v === null || v === '' || (Array.isArray(v) && !v.length);
    },

    // The property a whole "{property}" default names, or null for a literal.
    placeholderOf(value) {
      const whole = typeof value === 'string' ? /^\{([^{}]*)\}$/.exec(value) : null;
      return whole ? whole[1] : null;
    },

    // The clicked record's value for a dialog placeholder (issue #8296): a field as the record holds
    // it, a to-one relation by its target's display text. Null when the record lacks it - a page that
    // handed over no record, a row projecting other columns, a lookup that failed.
    async recordValue(action, record, name) {
      const field = action && action.recordFields ? action.recordFields[name] : null;
      if (!field || !record || typeof record !== 'object') return null;
      const v = record[field.property];
      if (v === undefined || v === null || v === '') return null;
      if (!field.lookup) return v;
      try {
        const target = await App.services.api.get(field.lookup.url + '/' + encodeURIComponent(v), { baseUrl: '' });
        return target == null ? null : target[field.lookup.text];
      } catch (e) {
        console.error('customActions: failed to read the display text of ' + name, e);
        return null;
      }
    },

    // A dialog text with its {property} placeholders filled from the record; one the record lacks
    // renders empty, and a collection path's texts (issue #8323) are joined with ", ".
    async fillText(action, record, text) {
      if (!text) return '';
      const names = [...new Set([...text.matchAll(/\{([^{}]*)\}/g)].map((m) => m[1]))];
      const values = {};
      for (const name of names) values[name] = await this.recordValue(action, record, name);
      return text.replace(/\{([^{}]*)\}/g, (m, name) => {
        const v = values[name];
        if (Array.isArray(v)) return v.join(', ');
        return (v === undefined || v === null || typeof v === 'object') ? '' : String(v);
      });
    },

    // A dialog's two texts, filled from the record it was opened on: a call's, and a create-from's
    // description (issue #9197).
    async describe(action, record) {
      return {
        description: await this.fillText(action, record, action.description),
        confirm: await this.fillText(action, record, action.confirm),
      };
    },

    cancelPrompt() {
      if (this.promptBusy) return;
      this.promptOpen = false;
      this.promptAction = null;
      this.promptId = null;
      this.promptReg = null;
      this.promptCols = [];
      this.promptValues = {};
      this.promptOptions = {};
      this.promptError = '';
      this.promptRefusal = '';
      this.promptBlurred = {};
      this.promptEdited = {};
      this.promptChecked = false;
      this.dialogDescription = '';
    },

    promptOptionsFor(name) { return this.promptOptions[name] || []; },

    // A prompted dropdown's option label. One labelled by a number: { stampOn: issue } field reads as
    // the draft marker until the number is stamped, never as its UUID placeholder (#7722).
    promptLabel(col, row) {
      const text = row[col.lookup.text];
      return col.lookup.documentNumber ? window.HarmoniaFormat.documentNumber(text) : text;
    },

    // Load each prompted dropdown's option list - the full target set, narrowed by the column's
    // static `where:` filter when it declares one (the same semantics as the item dialog).
    async loadPromptOptions() {
      for (const col of this.promptCols) {
        // A select's declared options (#8366): no request, and an option's help is its second line.
        if (col.widget === 'DROPDOWN' && !col.lookup && Array.isArray(col.options)) {
          this.promptOptions[col.name] = col.options.map((o) => ({ value: o.value, text: o.label || o.value, help: o.help }));
          continue;
        }
        if (col.widget !== 'DROPDOWN' || !col.lookup) continue;
        try {
          let rows;
          if (col.filter) {
            rows = await App.services.api.post(col.lookup.url + '/search', {
              conditions: [{ propertyName: col.filter.by, operator: 'EQ', value: col.filter.value }]
            }, { baseUrl: '' });
          } else {
            rows = await App.services.api.getAll(col.lookup.url, { baseUrl: '' });
          }
          this.promptOptions[col.name] = (rows || []).map((e) => ({ value: e[col.lookup.key], text: this.promptLabel(col, e) }));
        } catch (e) {
          console.error('customActions: failed to load prompt options for ' + col.name, e);
        }
      }
    },

    // Seed the dependsOn cascade once the dialog opens: every prompted column whose trigger value
    // is already determined (the clicked record itself, or a value reachable through the target's
    // UNPROMPTED dependsOn chain - e.g. the invoice's Customer) gets its options filtered / its
    // value defaulted before the user touches anything.
    async seedPromptCascade() {
      for (const col of this.promptCols) {
        if (!col.dependsOn || col.dependsOn.header || col.dependsOn.valueBy) continue;
        const triggerValue = await this.resolvePromptTriggerValue(col.dependsOn.property, 3);
        if (triggerValue == null || triggerValue === '') continue;
        await this.applyPromptDependsOn(col, triggerValue, true);
      }
    },

    // The current value of a dependsOn trigger property inside the prompt dialog:
    //   - a PROMPTED column's live value;
    //   - the master FK (the clicked record IS the master - a generate button is per-record);
    //   - an unprompted column reachable through its own dependsOn (valueFrom) chain, resolved by
    //     fetching the upstream record - e.g. Customer defaulting from the invoice the id points at.
    async resolvePromptTriggerValue(property, depth) {
      if (!property || depth <= 0) return null;
      const prompted = this.promptCols.find((c) => c.name === property);
      if (prompted) {
        const v = this.promptValues[property];
        return (v == null || v === '') ? null : v;
      }
      if (this.promptReg && property === this.promptReg.masterEntityId) return this.promptId;
      const chained = (this.promptReg.editColumns || []).find((c) => c.name === property);
      if (!chained || !chained.dependsOn || chained.dependsOn.header || chained.dependsOn.valueBy
          || !chained.dependsOn.valueFrom) return null;
      const upstream = await this.resolvePromptTriggerValue(chained.dependsOn.property, depth - 1);
      if (upstream == null || upstream === '') return null;
      try {
        const rec = await App.services.api.get(chained.dependsOn.url + '/' + encodeURIComponent(upstream), { baseUrl: '' });
        const v = rec == null ? null : rec[chained.dependsOn.valueFrom];
        return (v == null || v === '') ? null : v;
      } catch (e) {
        console.error('customActions: failed to resolve prompt cascade value for ' + property, e);
        return null;
      }
    },

    // Apply one dependsOn edge to a prompted column (the item dialog's applyDraftDependsOn,
    // scoped to the prompt): load the trigger's record, read valueFrom (default: its key), then
    // re-filter a dropdown's options by filterBy (auto-selecting a single match) or copy the
    // scalar as an editable default.
    async applyPromptDependsOn(col, triggerValue, adjust) {
      try {
        const rec = await App.services.api.get(col.dependsOn.url + '/' + encodeURIComponent(triggerValue), { baseUrl: '' });
        const prop = col.dependsOn.valueFrom;
        if (prop == null) return;
        const from = rec == null ? null : rec[prop];
        if (col.widget === 'DROPDOWN' && col.lookup) {
          if (from == null || from === '') return;
          const conditions = [{ propertyName: col.dependsOn.filterBy, operator: 'EQ', value: from }];
          if (col.filter) conditions.push({ propertyName: col.filter.by, operator: 'EQ', value: col.filter.value });
          const rows = await App.services.api.post(col.lookup.url + '/search', { conditions }, { baseUrl: '' });
          this.promptOptions[col.name] = (rows || []).map((e) => ({ value: e[col.lookup.key], text: this.promptLabel(col, e) }));
          if (adjust) {
            this.promptValues[col.name] = this.promptOptions[col.name].length === 1
              ? String(this.promptOptions[col.name][0].value) : '';
          }
        } else if (from != null) {
          this.promptValues[col.name] = from;
        }
      } catch (e) {
        console.error('customActions: prompt dependsOn refresh failed for ' + col.name, e);
      }
    },

    // A prompted control changed: re-run the cascade for every prompted column depending on it.
    async promptChanged(name) {
      const value = this.promptValues[name];
      if (value == null || value === '') return;
      for (const col of this.promptCols) {
        if (!col.dependsOn || col.dependsOn.header || col.dependsOn.valueBy) continue;
        if (col.dependsOn.property !== name) continue;
        await this.applyPromptDependsOn(col, value, true);
      }
    },

    // Validate + run: required inputs must be present (the generated controller enforces the same
    // with a 400 - the dialog check just keeps the failure local); the values are POSTed together
    // with the source id.
    //
    // The dialog closes only when the run worked (issue #8365). A refusal, a fault and a network
    // failure all keep it open with every input as the user left it and the reason in an alert
    // inside it - not in a toast, as the user is looking at the dialog - so Run sends the corrected
    // values, or simply retries. A page generated before that alert existed (the shell runtime is
    // shared across generated vintages, #7427) cannot show the reason, so there the dialog closes and
    // the failure is announced, as before.
    async promptRun() {
      if (!this.promptAction || this.promptBusy) return;
      this.promptRefusal = '';
      // A date text its picker refused is not among the values, which still hold the date before it (#9645).
      const format = window.HarmoniaFormat;
      const [refused] = format && format.refusedPickers ? format.refusedPickers('prompt') : [];
      if (refused) {
        this.promptError = '';
        this.promptRefusal = refused.message;
        return;
      }
      const missing = this.promptCols.filter((c) => c.required && !c.sourceDefault && this.isEmptyInput(this.promptValues[c.name]));
      if (missing.length) {
        this.promptError = missing.map((c) => (c.tkey ? T(c.tkey, c.label) : c.label) || c.name).join(', ');
        return;
      }
      // An address the forms would refuse is never sent (#8366): its line shows, and Run waits for it.
      this.promptChecked = true;
      if (this.promptHasInvalid) return;
      const action = this.promptAction;
      this.promptError = '';
      this.promptBusy = true;
      let outcome;
      try {
        outcome = await this.run(action, this.promptId, this.promptValues);
      } catch (e) {
        console.error('customActions: the prompted run failed', e);
        outcome = { ok: false, message: this.t('shell.customActions.failed', 'The action failed.') };
      } finally {
        this.promptBusy = false;
      }
      if (outcome.ok) {
        this.cancelPrompt();
      } else if (this.showsPromptRefusal()) {
        this.promptRefusal = outcome.message;
      } else {
        this.notify(action.label || this.t('shell.customActions.action', 'Action'), outcome.message, 'negative');
        this.cancelPrompt();
      }
    },

    // Whether an input holds a value of the wrong format - an EMAIL the forms' `email` rule refuses
    // (#8366). An empty input is valid here: whether it may be empty is the required check's.
    promptInvalid(col) {
      if (!col || col.widget !== 'EMAIL') return false;
      const v = this.promptValues[col.name];
      return !this.isEmptyInput(v) && !this.isEmailAddress(v);
    },

    // Whether an invalid input's line shows: once the input has lost focus, or once Run was pressed.
    promptShowsInvalid(col) {
      return this.promptInvalid(col) && (this.promptChecked || Boolean(this.promptBlurred[col.name]));
    },

    promptBlur(col) { this.promptBlurred[col.name] = true; },

    // The user changed an input (an `input` or `change` event bubbling to its field): a record default
    // read later no longer fills it. A default sets the model and dispatches no event, so it never
    // marks an input changed.
    promptEdit(col) { this.promptEdited[col.name] = true; },

    // Whether any input holds a value of the wrong format - Run is disabled while one does.
    get promptHasInvalid() {
      return this.promptCols.some((c) => this.promptInvalid(c));
    },

    // The forms' own `email` rule (formValidation.js), so a value one surface accepts the other does.
    isEmailAddress(v) {
      const text = String(v).trim();
      if (window.FormValidation && typeof FormValidation.validate === 'function') {
        return FormValidation.validate({ v: text }, { v: [{ rule: 'email' }] }).valid;
      }
      return /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(text);
    },

    // Whether the page's prompt dialog has the alert a refusal is shown in (issue #8365).
    showsPromptRefusal() {
      return typeof document.querySelector === 'function' && Boolean(document.querySelector('[data-prompt-refusal]'));
    },

    // Send a confirmed / prompted action: its declared call, or the POST to its generated endpoint.
    // Resolves to { ok: true } or { ok: false, message }: a success is announced here, a failure is
    // left to the caller, which shows it where the user is looking (issue #8365).
    run(action, id, values) {
      return action.call ? this.runCall(action, id, values) : this.runEndpoint(action, id, values);
    },

    // The user-facing reason a run failed: a 400/409's own message, else the catalog line. No sentence
    // of its own is handed over: the notification's title already names the action, and for a fault
    // the catalog line says what went wrong (the server, the connection).
    failureMessage(e) {
      return (App.services.apiErrors && App.services.apiErrors.refusalMessageFor)
        ? App.services.apiErrors.refusalMessageFor(e)
        : this.t('shell.customActions.failed', 'The action failed.');
    },

    // Send a `call` action's request to the application's own endpoint (issue #8090). `{id}` in the
    // path is the clicked record's key; the body is the declared one with its prompt placeholders
    // filled (callValue). The endpoint owns the rule, so its answer is reported and never read: a 2xx
    // toasts the authored `success`; a failure resolves to the endpoint's own message for a 400/409,
    // the catalog line for anything else.
    async runCall(action, id, values) {
      const label = action.label || this.t('shell.customActions.action', 'Action');
      const call = action.call;
      const key = (id !== undefined && id !== null) ? String(id) : '';
      const url = call.path.split('{id}').join(encodeURIComponent(key));
      const body = call.body ? this.callValue(call.body, action, values || {}) : undefined;
      try {
        await App.services.api.request(call.method || 'POST', url, body, { baseUrl: '' });
      } catch (e) {
        return { ok: false, message: this.failureMessage(e) };
      }
      this.notify(label, action.success || this.t('shell.customActions.completedNamed', '{{name}} completed', { name: label }), 'positive');
      window.dispatchEvent(new CustomEvent('harmonia:action-done'));
      return { ok: true };
    },

    // A body value with its prompt placeholders filled. A string that is exactly "{name}" becomes that
    // input TYPED by its control - a number, a boolean, the ticked values of a MULTISELECT as an array
    // in options order (`[]` when none), or null for an empty optional input - so the endpoint receives
    // `level: 2`, not `"2"`. A placeholder inside a longer string interpolates as
    // text; maps and lists are filled throughout; every other value is a constant, sent as written.
    callValue(value, action, values) {
      if (Array.isArray(value)) return value.map((v) => this.callValue(v, action, values));
      if (value && typeof value === 'object') {
        const out = {};
        for (const k of Object.keys(value)) out[k] = this.callValue(value[k], action, values);
        return out;
      }
      if (typeof value !== 'string') return value;
      const whole = /^\{([^{}]*)\}$/.exec(value);
      if (whole) return this.typedInput(action, whole[1], values[whole[1]]);
      return value.replace(/\{([^{}]*)\}/g, (m, name) => {
        const v = values[name];
        return (v === undefined || v === null) ? '' : String(v);
      });
    },

    typedInput(action, name, v) {
      const col = (action.promptColumns || []).find((c) => c.name === name);
      const widget = col ? col.widget : 'TEXT';
      if (widget === 'CHECKBOX') return Boolean(v);
      if (widget === 'MULTISELECT') return this.optionOrder(col, Array.isArray(v) ? v : []);
      if (v === undefined || v === null || v === '') return null;
      // An address is sent trimmed; a lookup's key typed by its keyType (#8366), so `teamId: 42`.
      if (widget === 'EMAIL') return String(v).trim() || null;
      if (widget === 'DROPDOWN' && col.keyType === 'number') return Number(v);
      return widget === 'NUMBER' ? Number(v) : v;
    },

    // POST { id } to the action's endpoint (a generated create-from controller). The server clones the
    // source record into a new target record and returns it; we surface a success notification and
    // raise `harmonia:action-done` so the originating view can refresh, and resolve a failure to its
    // message for the caller (issue #8365). The endpoint is an absolute
    // same-origin path (it targets gen/events, not the entity api base), so we prepend no baseUrl.
    async runEndpoint(action, id, values) {
      const label = action.label || this.t('shell.customActions.action', 'Action');
      const body = {};
      if (id !== undefined && id !== null && id !== '') body.id = id;
      if (values && Object.keys(values).length) body.values = values;
      let created;
      try {
        created = await App.services.api.post(action.endpoint, body, { baseUrl: '' });
      } catch (e) {
        // A refusal (400/409) carries the authored reason the intent wrote for this exact moment -
        // "allowed only from status [3, 4] - current status is [6]". That is the message the user
        // needs; the generic catalog line is for faults (issue #7073).
        return { ok: false, message: this.failureMessage(e) };
      }
      // A transition that mails answers { record, notify } - the descriptor's `notifies` says so, set
      // when the endpoint was generated (issue #7023). Its notify block is fail-soft, so the flip
      // succeeds even when nothing left the mail server: reporting that as a green toast is exactly
      // the silence this branch removes - the user learns the customer never got the invoice weeks
      // later, from the customer.
      const notified = action.notifies && created ? created.notify : null;
      const record = (action.notifies && created && created.record !== undefined) ? created.record : created;
      const ref = record && (record.Number || record.Name || record.Id || record.id);
      const prefix = ref ? ref + ': ' : '';
      if (notified && notified.status === 'failed') {
        // The mail server's own reason is passed on as it came; the sentence around it is ours.
        this.notify(label, prefix + this.t('shell.customActions.mailFailed', 'e-mail not sent - {{reason}}',
          { reason: notified.message || this.t('shell.customActions.mailFailedUnknown', 'unknown error') }), 'warning');
      } else if (notified && notified.status === 'skipped') {
        this.notify(label, prefix + this.t('shell.customActions.mailSkipped', 'no e-mail address on the record - nothing was sent'), 'warning');
      } else {
        // A transition moved a record that already existed; a generate/create-from made a new one.
        // Reporting a status flip as "Created INV-1" is how the Void toast read before #7073.
        const done = action.kind === 'transition'
          ? (ref ? this.t('shell.customActions.doneRef', 'Done - {{ref}}', { ref }) : this.t('shell.customActions.done', 'Done'))
          : (ref ? this.t('shell.customActions.createdRef', 'Created {{ref}}', { ref }) : this.t('shell.customActions.completed', 'Completed'));
        this.notify(label, done, 'positive');
      }
      window.dispatchEvent(new CustomEvent('harmonia:action-done'));
      return { ok: true };
    },

    // Surface the outcome of an action the user just triggered: a transient toast over the page PLUS
    // an entry in the shell's notification centre (announce does both). Recording it in the bell
    // alone - what this did before #7073 - is indistinguishable from nothing happening, which is
    // exactly how a refused Void came to read as a successful one.
    // Degrades to the console when the store is unavailable, so an action never fails silently.
    notify(title, description, variant) {
      try {
        const store = window.Alpine && Alpine.store('notifications');
        if (store && typeof store.announce === 'function') {
          store.announce({ title: title, description: description, variant: variant });
          return;
        }
        if (store && typeof store.add === 'function') {
          store.add({ title: title, description: description, variant: variant });
          return;
        }
      } catch (e) { /* fall through to the console */ }
      console.log('customActions: ' + title + (description ? ' - ' + description : ''));
    },

    // Close the action dialog. `outcome` is present only when the PAGE reported it is done (see the
    // message listener in init); the dialog's own X calls this with nothing, and a dismissal is not
    // an outcome worth announcing.
    closeDialog(outcome) {
      const label = this.dialogTitle || this.t('shell.customActions.action', 'Action');
      this.dialogOpen = false;
      this.dialogUrl = '';
      if (outcome) {
        const failed = outcome.status === 'error';
        this.notify(label, outcome.message || (failed ? this.t('shell.customActions.failed', 'The action failed.') : this.t('shell.customActions.completed', 'Completed')),
          failed ? 'negative' : 'positive');
      }
      // Let the originating view refresh after a (possibly) mutating action.
      window.dispatchEvent(new CustomEvent('harmonia:action-done'));
    },
  });

  // The prompt dialog's markup wrapper (issue #6685). Two reasons it exists: the per-project shell
  // is a VELOCITY template, where any `$store.x(...)` call with arguments breaks generation - the
  // component's `s` getter lets the markup stay `$`-free; and the dependsOn cascade needs a watcher
  // on the prompt values, which a store cannot register on itself.
  Alpine.data('customActionPrompt', () => ({
    _last: {},
    get s() { return Alpine.store('customActions'); },
    init() {
      this.$watch('s.promptOpen', (open) => { if (!open) this._last = {}; });
      // Deep-watch the values: a change to any prompted control re-runs the cascade for its
      // dependents (payment picked -> amount defaults). The _last snapshot keeps programmatic
      // cascade writes from re-firing endlessly - an unchanged value never re-triggers.
      this.$watch('s.promptValues', (values) => {
        const store = this.s;
        if (!store.promptOpen) return;
        for (const col of store.promptCols) {
          const v = values ? values[col.name] : undefined;
          if (this._last[col.name] !== v) {
            this._last[col.name] = v;
            store.promptChanged(col.name);
          }
        }
      });
    },
  }));
}, { once: true });
