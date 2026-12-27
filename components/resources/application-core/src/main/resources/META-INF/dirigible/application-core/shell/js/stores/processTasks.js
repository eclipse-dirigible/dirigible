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
 * processTasks — surfaces a record's BPM user tasks as in-context actions, the Harmonia/Alpine
 * counterpart of the dashboard's ProcessTasks module. A process-aware entity carries a
 * system-managed ProcessId (the started process-instance id, written back by the intent process
 * trigger); the current user's actionable inbox tasks are fetched once and bucketed by
 * processInstanceId, so any view — list, manage, or a master-detail pane — surfaces the tasks for a
 * given record by matching entity.ProcessId === task.processInstanceId.
 *
 * It is a global Alpine store so every generated view reads it the same way:
 *   $store.processTasks.getTasks(row)        -> the record's actionable tasks
 *   $store.processTasks.openTask(task)       -> claim if needed, then open the task form
 * The task form is opened in the app-wide dialog wired in index.html; on close the store re-fetches.
 *
 * Every re-fetch compares the task set per process with the previous one and raises a window event
 * `harmonia:tasks-changed` naming the processes that differ (basePage.onTasksChanged is the consumer),
 * and a completed task form is followed by a bounded series of re-fetches, because the chain behind the
 * task keeps writing the record after the completion returned (#7612).
 *
 * A reading of the inbox fetches the task LIST only. The subject lines (which record a task is about) are
 * resolved on demand - resolveSubjects(tasks) - for the rows the Inbox actually shows: resolving every
 * task on each load, route change and poll cost one record GET per task plus one per relation label,
 * hundreds of requests at ~200 visible tasks, for lines nothing on the page displayed (#8313).
 *
 * ONE reading of the inbox per browser tab (#8347). A generated app hosted in a shell's iframe (the
 * application, personal, partner and admin shells; a related-record dialog inside a generated app) runs
 * this same store a second time, and each copy read and polled the inbox on its own: four requests on
 * load and four every 30 s for an idle page, ~230 KB a cycle for a user with a large queue. So a store
 * that finds a same-origin host with this store FOLLOWS it instead: it mirrors the host's reading, asks
 * the host to re-read when its own router navigates, opens a task in the host's dialog, and polls
 * nothing. The host publishes every reading to its followers, and re-announces `harmonia:tasks-changed`
 * on the follower's window so the hosted page's record re-reads as it does standalone. A host on another
 * origin, or one without this store (the Workbench preview), is no host: the store runs standalone.
 */
document.addEventListener('alpine:init', () => {
  // Records already fetched while building subject lines, keyed by '<controller url>/<id>'. Deliberately
  // outside the store: it is a request cache, not view state, and several tasks of the same document (or
  // several documents of the same customer) must share one fetch rather than one each.
  //
  // It is BOUNDED in both directions, because a shell stays open for a working day: an entry older than
  // the TTL is re-fetched (so a record edited elsewhere stops answering with the value it had this
  // morning), and the map never holds more than MAX entries (least recently used dropped first), so the
  // memory a long session holds is a function of the cap, not of how many documents were ever inspected.
  const RECORD_CACHE_TTL_MS = 60000;
  const RECORD_CACHE_MAX = 200;
  const recordCache = new Map();

  const cacheKey = (url, id) => url + '/' + id;

  const fetchRecord = (url, id) => {
    const key = cacheKey(url, id);
    const cached = recordCache.get(key);
    if (cached && (Date.now() - cached.at) < RECORD_CACHE_TTL_MS) {
      // A Map iterates in insertion order, so re-inserting a hit makes it the most recently used and the
      // eviction below always drops the coldest entry.
      recordCache.delete(key);
      recordCache.set(key, cached);
      return cached.promise;
    }
    const promise = App.services.api.get(url + '/' + encodeURIComponent(id), { baseUrl: '' })
      .catch(() => null);   // unreachable or not permitted: the subject simply omits what it cannot read
    recordCache.delete(key);
    recordCache.set(key, { at: Date.now(), promise });
    while (recordCache.size > RECORD_CACHE_MAX) recordCache.delete(recordCache.keys().next().value);
    return promise;
  };

  // The cache keys each task's subject line was built from — the record itself plus every relation target
  // a label was read from — keyed by task id, since the task objects themselves are replaced on every
  // load. Dropping exactly those keys is what lets a task whose record just changed re-read it while
  // every other task keeps its warm entry.
  const subjectKeys = new Map();

  const forgetTask = (taskId) => {
    (subjectKeys.get(taskId) || []).forEach((key) => recordCache.delete(key));
    subjectKeys.delete(taskId);
  };

  // The process instances whose task set differs between two readings of the inbox - a task completed
  // (gone), the next wait state reached (a new one appeared) - compared by task id, so a re-read that
  // changed nothing announces nothing.
  const changedProcesses = (before, after) => {
    const ids = (tasks) => (tasks || []).map((t) => t.id).sort().join(',');
    const changed = [];
    new Set([...Object.keys(before), ...Object.keys(after)]).forEach((processInstanceId) => {
      if (ids(before[processInstanceId]) !== ids(after[processInstanceId])) changed.push(processInstanceId);
    });
    return changed;
  };

  // The stores of the same-origin pages embedded in this one that follow this store's readings (#8347),
  // each a function taking the changed process instances; and the host store THIS one follows, when it
  // is the embedded page. Closure state, not store state: a store is view state, a frame is not.
  const followers = new Set();
  let host = null;
  let hostAlpine = null;

  // The same-origin host's processTasks store, when this page is embedded in one; null standalone, in a
  // host without the store, or in a host on another origin (whose window throws on every read).
  const findHost = () => {
    try {
      const parent = window.parent;
      if (!parent || parent === window) return null;
      const store = parent.Alpine && parent.Alpine.store('processTasks');
      if (!store || typeof store.follow !== 'function') return null;
      hostAlpine = parent.Alpine;
      return store;
    } catch (e) {
      return null;
    }
  };

  // The plain object behind a host-side reactive proxy, so the follower's Alpine wraps the host's data in
  // its own reactivity rather than in a proxy over the host's.
  const hostRaw = (value) => (hostAlpine && typeof hostAlpine.raw === 'function' ? hostAlpine.raw(value) : value);

  // Tell the open page that these processes' records may have changed (basePage.onTasksChanged listens,
  // filtered by the record's own ProcessId, so a change in someone else's documents re-reads nothing) -
  // and hand every reading, changed or not, to the stores following this one, so an embedded page mirrors
  // it and announces the change on its own window.
  const publish = (processInstanceIds) => {
    if (processInstanceIds.length) {
      window.dispatchEvent(new CustomEvent('harmonia:tasks-changed', { detail: { processInstanceIds } }));
    }
    followers.forEach((follower) => {
      try {
        follower(processInstanceIds);
      } catch (e) {
        // the follower's frame is gone (navigated away without unloading cleanly): drop it
        console.warn('processTasks: dropping a follower that no longer answers', e);
        followers.delete(follower);
      }
    });
  };

  // How long after a completed task form closed the inbox is re-read and the record's page told to look
  // again (cumulative: 2 s, 5 s, 10 s, 20 s). The chain behind a user task - number stamping, the status,
  // the totals, the snapshot copy - runs behind Flowable's async boundaries, so the re-read the completion
  // itself triggers can run before the chain has written (#7612). Bounded: a process that ends without a
  // further task never reports "done", so this is the only way its last writes are picked up.
  const SETTLE_DELAYS_MS = [2000, 3000, 5000, 10000];

  Alpine.store('processTasks', {
    byProcessId: {},
    tasks: [],          // flat list of all the user's tasks (assignee + groups) — the Inbox view
    total: 0,           // how many tasks the user has in all; tasks holds the newest pages of them (#7977)
    loaded: false,
    formOpen: false,
    formUrl: '',
    formTitle: '',
    formTitleKey: '',   // the open task's translation key; '' for a process that declares no catalog
    formTaskId: '',     // the open task, so closing the form re-reads exactly the record it wrote
    formProcessInstanceId: '',   // the open task's process, so the record's page is told to re-read once the form closed
    subjects: {},       // taskId -> the resolved parts of the business-identity line; [] while unresolved or when there are none
    serverUnavailable: false,   // set once the backend is unreachable; stops the poll until a reload
    _baseline: false,   // byProcessId holds a successful reading a later one may be compared against
    _poll: null,
    _settle: null,      // the pending follow-up re-read after a completed task form closed (see settle)

    init() {
      host = findHost();
      if (host) {
        this.followHost();
        return;
      }
      this.load();
      // A task form (opened in the app-wide dialog) asks its host to close when it completes.
      window.addEventListener('message', (e) => {
        if (e && e.data && e.data.type === 'harmonia.form.close' && this.formOpen) this.closeForm(true);
      });
      // Keep every consumer fresh without a manual page refresh — the bell notifications AND the
      // in-record task buttons (which read this store) — by re-checking the inbox on navigation and
      // on a periodic poll. So a task raised by a just-created record (e.g. a new Loan starting a
      // process) shows up on its own, not only after a full refresh or visiting the Inbox.
      document.addEventListener('pinecone:end', () => { if (this.loaded) this.load(); });
      this._poll = setInterval(() => this.load(), 30000);
    },

    // Whether this store follows the store of a same-origin host page instead of reading the inbox itself.
    get embedded() {
      return !!host;
    },

    // Register the store of an embedded same-origin page to be handed every reading; answers the
    // function that unregisters it.
    follow(follower) {
      followers.add(follower);
      return () => followers.delete(follower);
    },

    // The embedded side of #8347: mirror the host's reading now and on every one it publishes, drop out
    // when this page unloads, and ask the host to re-read when this page's router navigates - except
    // for the first route, the page's own load, which the host's reading already covers. No poll: the
    // host's is the one reading of the inbox this tab makes.
    followHost() {
      const unfollow = host.follow((changed) => this.mirror(changed));
      window.addEventListener('pagehide', unfollow);
      this.mirror([]);
      let routed = false;
      document.addEventListener('pinecone:end', () => {
        if (routed) this.load();
        routed = true;
      });
    },

    // Take over the host's reading: the task lists and their bucketing, the subjects it resolved, and
    // whether it is still polling; then re-announce the changed processes on THIS window, where the
    // hosted page's components listen, and hand the reading on to any page embedded in this one in turn.
    mirror(changed) {
      this.byProcessId = hostRaw(host.byProcessId);
      this.tasks = hostRaw(host.tasks);
      this.total = host.total;
      this.loaded = host.loaded;
      this.serverUnavailable = host.serverUnavailable;
      this.subjects = Object.assign({}, hostRaw(host.subjects));
      // The names are rendered by this window's translator, so it needs the catalogs the tasks reference.
      this.loadTaskLabelCatalogs(this.tasks);
      const notifications = Alpine.store('notifications');
      if (notifications && notifications.syncTasks) notifications.syncTasks(this.tasks);
      publish(changed || []);
    },

    async load() {
      if (host) return host.load();
      // Once the server has gone away we stop polling entirely; a browser refresh recreates this
      // store (serverUnavailable back to false) and resumes.
      if (this.serverUnavailable) return [];
      try {
        // A personal shell (`taskScope: 'assignee'`) serves strictly the person's own work, so it asks
        // only for the tasks assigned to them. The back-office group queues a user's ROLES make them a
        // candidate for - Credit Note Confirm, Journal Entry Post - belong to the back-office shell;
        // listing them next to an employee's own Submit tasks made the Personal Inbox a second, wider
        // back office (#7077). The scope is a display choice: the server gates every task either way.
        const personalOnly = (window.App && App.config && App.config.taskScope) === 'assignee';
        // Each list is the newest page of at most 100 tasks; the server says how many there are in all
        // (X-Total-Count), so a queue of thousands neither has to travel nor shows as "100" (#7977).
        const [minePage, groupsPage] = await Promise.all([
          App.services.api.get('/services/inbox/tasks?type=assignee&limit=100', { baseUrl: '', withTotal: true }),
          personalOnly ? Promise.resolve({ items: [], total: 0 })
            : App.services.api.get('/services/inbox/tasks?type=groups&limit=100', { baseUrl: '', withTotal: true }),
        ]);
        // a page is { items, total }; a bare array (an API without withTotal) is a page of itself
        const itemsOf = (page) => (Array.isArray(page) ? page : (page && page.items) || []);
        const mine = itemsOf(minePage);
        const groups = itemsOf(groupsPage);
        // A candidate-group query lists unclaimed tasks only, so the two totals do not overlap.
        const countOf = (page, items) => (page && typeof page.total === 'number' ? page.total : items.length);
        this.total = countOf(minePage, mine) + countOf(groupsPage, groups);
        const map = {};
        const flat = [];
        const seen = new Set();
        const collect = (tasks, isMine) => (tasks || []).forEach((t) => {
          if (seen.has(t.id)) return;
          seen.add(t.id);
          t.mine = isMine;
          flat.push(t);
          // Only process-bound tasks bucket for in-record surfacing; all tasks show in the Inbox.
          if (t.processInstanceId) (map[t.processInstanceId] = map[t.processInstanceId] || []).push(t);
        });
        collect(mine, true);
        collect(groups, false);
        // The first reading is a baseline, not a change: the page that is open loaded its own record. So is
        // the first one after a failed reading, which emptied byProcessId - compared against that, every
        // process would be announced and every open page re-read itself (#8313).
        const changed = this._baseline ? changedProcesses(this.byProcessId, map) : [];
        this.byProcessId = map;
        this.tasks = flat;
        this.loaded = true;
        this._baseline = true;
        this.loadTaskLabelCatalogs(flat);
        this.forgetGoneSubjects(flat);
        // Surface the user's actionable tasks in the shell's notification bell.
        const notifications = Alpine.store('notifications');
        if (notifications && notifications.syncTasks) notifications.syncTasks(flat);
        publish(changed);
        return changed;
      } catch (e) {
        // Stop the loop when retrying can't help: a transport failure (httpStatus 0 → dead server) or
        // an auth failure (401 not-authenticated / 403 forbidden → the session expired or lacks the
        // role). Polling every 30s in those cases just spams the console/network. A browser refresh
        // recreates this store (serverUnavailable back to false) and resumes; a 401 typically means the
        // user must re-login. Other 4xx/5xx are transient app errors, so keep polling for those.
        if (e && e.isApiError && (e.httpStatus === 0 || e.httpStatus === 401 || e.httpStatus === 403)) {
          this.serverUnavailable = true;
          if (this._poll) { clearInterval(this._poll); this._poll = null; }
          console.warn('processTasks: ' + (e.httpStatus === 0 ? 'server unavailable' : 'not authenticated (' + e.httpStatus + ')')
            + ' — stopped polling for tasks; refresh the page to resume');
          publish([]);
          return [];
        }
        this.byProcessId = {};
        this.tasks = [];
        this._baseline = false;
        console.error('processTasks: unable to load inbox tasks', e);
        publish([]);
        return [];
      }
    },

    // An explicit refresh — the Inbox's Refresh button — drops the records the subject lines are built
    // from, so the rows it resolves next read them afresh, which is what makes it authoritative. Everything
    // automatic (the 30s poll, the Inbox's 15s auto-refresh) goes through load() instead and keeps the
    // resolved subjects, so the subject lines do not blank out and repopulate on every cycle (#7157).
    refresh() {
      if (host) return host.refresh();
      recordCache.clear();
      subjectKeys.clear();
      this.subjects = {};
      return this.load();
    },

    // The targeted counterpart: the record behind ONE task has just been written (its form completed), so
    // that task alone re-resolves and every other subject stays warm.
    invalidate(task) {
      if (!task) return;
      if (host) {
        host.invalidate(task);
        this.mirror([]);
        return;
      }
      forgetTask(task.id);
      delete this.subjects[task.id];
    },

    /**
     * The business identity of the record a task is about - the document's number, its counterparty and
     * its total - for the row that lists the task away from its own application. Before this, a row
     * carried only the BPM business key ('Ref 6', the record id), so the approver had to open every task
     * to learn what they were approving (#7077).
     *
     * The task carries LOCATORS, not values (see the TaskSubject DTO): the record's REST URL and the
     * properties that identify it. They are resolved here, live, the same way the task form resolves the
     * record it edits - a subject stamped when the process started would state the total of a document
     * whose lines are added afterwards.
     */
    subject(task) {
      const parts = (task && this.subjects[task.id]) || [];
      // A shell tab that was open while the platform was upgraded hands an embedded page the line as text.
      if (typeof parts === 'string') return parts;
      return parts.map((part) => this.subjectText(part)).join(' · ');
    },

    // A task no longer in the inbox takes its subject with it.
    forgetGoneSubjects(tasks) {
      const current = new Set(tasks.map((t) => t.id));
      Object.keys(this.subjects).forEach((id) => {
        if (current.has(id)) return;
        delete this.subjects[id];
        subjectKeys.delete(id);   // the records stay cached (another task may share them); they age out on TTL
      });
    },

    // Resolve the subject lines of these tasks - the rows a view shows, never the whole inbox (#8313). A
    // task already resolved (or being resolved) is skipped, so a view may ask again after every re-read.
    async resolveSubjects(tasks) {
      // The host holds the cache and resolves; its publication brings the lines here.
      if (host) return host.resolveSubjects(tasks);
      const pending = (tasks || []).filter((t) => t && t.subject && this.subjects[t.id] === undefined);
      if (!pending.length) return;
      await Promise.all(pending.map((t) => this.resolveSubject(t)));
      publish([]);
    },

    async resolveSubject(task) {
      this.subjects[task.id] = [];   // claim it, so a concurrent load does not resolve the same task twice
      try {
        const declared = task.subject;
        const keys = [cacheKey(declared.url, declared.id)];
        const record = await fetchRecord(declared.url, declared.id);
        subjectKeys.set(task.id, keys);
        if (!record) return;
        const parts = [];
        for (const field of declared.fields) {
          const part = await this.subjectPart(field, record[field.property], keys);
          if (part && this.subjectText(part)) parts.push(part);
        }
        this.subjects[task.id] = parts;
      } catch (e) {
        console.warn('processTasks: unable to resolve the subject of task ' + task.id, e);
      }
    },

    // One property of a subject line, { kind, value } - a relation's value is its target's label - or null
    // when there is nothing to show. Kept as a value, not as its text: the draft marker is translated, so
    // a line resolved before the catalogs must not keep it in English (#9898).
    async subjectPart(field, value, keys) {
      if (value === null || value === undefined || value === '') return null;
      if (field.kind !== 'relation') return { kind: field.kind, value };
      if (keys) keys.push(cacheKey(field.url, value));
      const related = await fetchRecord(field.url, value);
      const label = related && related[field.label];
      return label === null || label === undefined ? null : { kind: 'relation', value: label };
    },

    // A part of a subject line, rendered the way the record's own application renders it.
    subjectText({ kind, value }) {
      if (kind === 'relation' || !window.HarmoniaFormat) return String(value);
      // A number: { stampOn: issue } reads as the draft marker until it is stamped (#7722).
      if (kind === 'docnumber') return String(HarmoniaFormat.documentNumber(value));
      if (kind === 'number') return HarmoniaFormat.number(value, null, '');
      if (kind === 'integer') return HarmoniaFormat.number(value, '0', '');
      if (kind === 'date') return HarmoniaFormat.value(value, true);
      return String(value);
    },

    // A task names its own translation key ('<project>:<model>-model.processes.<task>', minted into
    // the process definition at generation time), and the module that raised it is not necessarily
    // the one hosting this shell — the Inbox and the bell aggregate every deployed app. So the
    // namespaces the tasks actually reference are added to the translator on arrival; already
    // rendered T() bindings re-evaluate when they land.
    loadTaskLabelCatalogs(tasks) {
      if (window.AppI18nAddNamespacesOf) AppI18nAddNamespacesOf(tasks.map((t) => t.nameKey));
    },

    // The display names, in the user's language. A generated process carries the i18n key of every
    // name it shows (see loadTaskLabelCatalogs); anything else — a hand-authored BPMN, an older
    // deployment — carries none and keeps rendering the raw BPMN name it always did. One rule here so
    // the Inbox, the bell, the task dialog and the in-record buttons cannot drift apart.
    taskName(task) {
      const name = (task && task.name) || T('application-core:shell.inbox.task', 'Task');
      return T(task && task.nameKey, name);
    },

    processName(task) {
      const name = task && task.processDefinitionName;
      if (!name) return '';
      return T(task.processDefinitionNameKey, name);
    },

    // How a task reads where it is listed on its own, away from the record it belongs to.
    taskLabel(task) {
      const process = this.processName(task);
      const name = this.taskName(task);
      return process ? process + ' — ' + name : name;
    },

    getTasks(entity) {
      return (entity && entity.ProcessId && this.byProcessId[entity.ProcessId]) || [];
    },

    async openTask(task) {
      // Embedded, the task opens in the host's dialog: it claims, opens and re-reads, and its reading
      // comes back here through mirror(). The host is handed the plain task, not this store's proxy.
      if (host) return host.openTask(typeof Alpine.raw === 'function' ? Alpine.raw(task) : task);
      // A candidate (group) task must be claimed for the user before its form opens.
      if (!task.mine) {
        try {
          await App.services.api.post('/services/inbox/tasks/' + task.id, { action: 'CLAIM' }, { baseUrl: '' });
          task.mine = true;
          this.load();
        } catch (e) {
          // another candidate took it first, or it was completed meanwhile: say so, and show the list as it is now
          console.error('processTasks: unable to claim task', e);
          App.services.toast(App.services.apiErrors.refusalMessageFor(e, T('application-core:shell.inbox.claimFailed', 'The task could not be claimed.')), 'negative');
          this.load();
          return;
        }
      }
      if (!task.formKey) {
        console.warn('processTasks: task has no formKey', task);
        return;
      }
      const sep = task.formKey.indexOf('?') >= 0 ? '&' : '?';
      this.formUrl = task.formKey + sep + 'taskId=' + encodeURIComponent(task.id)
                   + '&processInstanceId=' + encodeURIComponent(task.processInstanceId);
      // The dialog title is bound as T(formTitleKey, formTitle), so it keeps following the language
      // (and the catalogs, which may still be loading) rather than being resolved once here.
      this.formTitle = task.name || T('application-core:shell.inbox.task', 'Task');
      this.formTitleKey = task.nameKey || '';
      this.formTaskId = task.id;
      this.formProcessInstanceId = task.processInstanceId || '';
      this.formOpen = true;
    },

    // Called when the task-form dialog closes; the generated task form completes the task itself,
    // so a re-fetch drops the finished task from the originating view's badge. `completed` is true when
    // the form itself asked to close (its `harmonia.form.close`, posted once the task is completed) and
    // absent when the user dismissed the dialog - only a completion has a chain to wait for.
    closeForm(completed) {
      if (host) return host.closeForm(completed);
      const processInstanceId = this.formProcessInstanceId;
      // The form just wrote the record this task is about, so that one subject is re-read; the rest of
      // the inbox is untouched and keeps its cache.
      this.invalidate({ id: this.formTaskId });
      this.formOpen = false;
      this.formUrl = '';
      this.formTitleKey = '';
      this.formTaskId = '';
      this.formProcessInstanceId = '';
      // The re-read itself announces the process whose task just vanished, so the record's page re-reads
      // at once; the follow-up below catches what the chain behind the task writes after that.
      const reread = this.load();
      if (completed) reread.then(() => this.settle(processInstanceId));
    },

    // The record a task was just completed on keeps changing AFTER the completion returned (#7612): see
    // SETTLE_DELAYS_MS. Each tick re-reads the inbox and tells the record's page to look again, and stops
    // early once the process reached its next wait state - a new task of that process appeared, which the
    // re-read announces itself - because the chain up to that state has then run. A second completion
    // restarts the schedule for its own process.
    settle(processInstanceId) {
      if (host) return host.settle(processInstanceId);
      this.cancelSettle();
      if (!processInstanceId) return;
      const tick = (index) => {
        if (index >= SETTLE_DELAYS_MS.length) return;
        this._settle = setTimeout(async () => {
          this._settle = null;
          if (this.serverUnavailable) return;
          const changed = await this.load();
          if (changed.indexOf(processInstanceId) >= 0) return;
          publish([processInstanceId]);
          tick(index + 1);
        }, SETTLE_DELAYS_MS[index]);
      };
      tick(0);
    },

    cancelSettle() {
      if (this._settle) {
        clearTimeout(this._settle);
        this._settle = null;
      }
    },
  });
}, { once: true });
