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
 * inboxPage — the built-in Process Inbox, an Outlook-style master-detail (the Harmonia counterpart
 * of the dashboard Process Inbox, #6064/#6068). The current user's BPM tasks (assignee + candidate
 * groups) come from the shared processTasks store; selecting a task shows it on the right, where a
 * candidate task is claimed first and a claimed task's form is rendered inline in an <iframe>. When
 * the form completes it posts `harmonia.form.close`; we drop the selection and re-fetch.
 *
 * A row's subject line (which record the task is about) costs a record read, so only the rows on screen
 * are resolved: each row is observed as it renders, and the store is asked for the visible ones as they
 * scroll in and after every re-read of the list (#8313).
 */
document.addEventListener('alpine:init', () => {
  // The ids of the task rows on screen, and the observer reporting them - one Inbox is open at a time. Not
  // view state, so kept out of the reactive component.
  const visibleIds = new Set();
  let rowObserver = null;

  Alpine.data('inboxPage', () => ({
    ...basePage(),
    searchTerm: '',
    // Task ordering is client-side (the house style — see the entity list views' sortedItems). The
    // backend returns tasks unordered, so default to newest-first and let the user flip the direction.
    sortDir: 'desc',
    selectedId: null,
    autoRefresh: false,
    lastUpdated: null,
    busy: false,
    _timer: null,
    _onMessage: null,

    // Act-as (delegated entry): while armed, this Inbox serves the ACTING identity's assigned
    // tasks, so the real user's own tasks are not in the list. Rendering that as a plain empty
    // list is indistinguishable from "nothing to do" — a forgotten arming looked exactly like a
    // broken process (#6694) — so the page states who is armed and how much it is hiding.
    actAs: { acting: null, hiddenTasks: 0 },

    init() {
      // The store self-loads at startup; re-read the list on entry so it is current — warm, since nothing
      // has changed under us just by navigating here.
      this.reload();
      this._onMessage = (e) => {
        if (e && e.data && e.data.type === 'harmonia.form.close') {
          // The form wrote the record the selected task is about — that one subject re-reads, the rest of
          // the list keeps its cache.
          Alpine.store('processTasks').invalidate({ id: this.selectedId });
          this.selectedId = null;
          this.reload();
        }
      };
      window.addEventListener('message', this._onMessage);
      if (window.IntersectionObserver) {
        rowObserver = new IntersectionObserver((entries) => {
          entries.forEach((entry) => {
            const id = entry.target.dataset.taskId;
            if (entry.isIntersecting) visibleIds.add(id);
            else visibleIds.delete(id);
          });
          this.resolveVisibleSubjects();
        });
      }
    },

    destroy() {
      if (this._onMessage) window.removeEventListener('message', this._onMessage);
      if (rowObserver) rowObserver.disconnect();
      rowObserver = null;
      visibleIds.clear();
      this.stopAuto();
    },

    // Called by each task row as it renders (x-init), so its subject is resolved once it is on screen.
    observeRow(el) {
      if (rowObserver) rowObserver.observe(el);
    },

    resolveVisibleSubjects() {
      if (!visibleIds.size) return;
      Alpine.store('processTasks').resolveSubjects(this.tasks.filter(t => visibleIds.has(t.id)));
    },

    get tasks() { return Alpine.store('processTasks').tasks; },
    // the size of the whole inbox, which can exceed the newest tasks listed (#7977)
    get total() { return Math.max(Alpine.store('processTasks').total || 0, this.tasks.length); },

    get filtered() {
      const q = this.searchTerm.trim().toLowerCase();
      const store = Alpine.store('processTasks');
      // Filter on what the row actually reads — the translated names — as well as the raw ones, so
      // typing what is on screen finds it in any language.
      const base = q
        ? this.tasks.filter(t => [store.taskLabel(t), store.subject(t), t.name, t.processDefinitionName,
                                  t.processInstanceBusinessKey, t.assignee]
            .some(v => v && String(v).toLowerCase().includes(q)))
        : this.tasks;
      return this.sortByTime(base);
    },

    // Order by task creation time (a copy — the store's list is shared with the notification bell).
    // A task missing a createTime sinks to the bottom either way, rather than jumping to the top.
    sortByTime(list) {
      const dir = this.sortDir === 'asc' ? 1 : -1;
      return [...list].sort((a, b) => {
        const ta = a.createTime ? new Date(a.createTime).getTime() : 0;
        const tb = b.createTime ? new Date(b.createTime).getTime() : 0;
        return (ta - tb) * dir;
      });
    },

    toggleSort() {
      this.sortDir = this.sortDir === 'desc' ? 'asc' : 'desc';
      this.refreshIcons();
    },

    get selected() { return this.tasks.find(t => t.id === this.selectedId) || null; },
    isSelected(task) { return task.id === this.selectedId; },
    select(task) { this.selectedId = task.id; this.refreshIcons(); },

    // The standalone form URL (task.formKey) + the task context it needs to complete itself.
    formSrc(task) {
      if (!task || !task.formKey) return '';
      const sep = task.formKey.indexOf('?') >= 0 ? '&' : '?';
      return task.formKey + sep + 'taskId=' + encodeURIComponent(task.id)
           + '&processInstanceId=' + encodeURIComponent(task.processInstanceId || '');
    },

    async claim(task) {
      this.busy = true;
      try {
        await App.services.api.post('/services/inbox/tasks/' + task.id, { action: 'CLAIM' }, { baseUrl: '' });
        // A claim changes who owns the task, not the record it is about; the subjects stay valid.
        await this.reload();
        this.selectedId = task.id; // keep the selection after the list re-fetches
      } catch (e) {
        // another candidate took it first, or it was completed meanwhile: say so, and show the list as it is now
        console.error('inbox: unable to claim task', e);
        App.services.toast(App.services.apiErrors.refusalMessageFor(e, T('application-core:shell.inbox.claimFailed', 'The task could not be claimed.')), 'negative');
        await this.reload();
      } finally {
        this.busy = false;
      }
    },

    async loadActAs() {
      try {
        const state = await App.services.api.get('/services/inbox/act-as', { baseUrl: '' });
        this.actAs = { acting: state.actingAs || null, hiddenTasks: state.hiddenTasks || 0 };
      } catch (e) {
        console.error('inbox: unable to load the act-as state', e);
      }
    },

    // Exiting reloads: the whole shell (banner, personal pages, hosted apps) resolves under the
    // armed identity, so a partial in-place update would leave half the UI acting as someone else.
    async exitActAs() {
      const res = await fetch('/services/core/actas', { method: 'DELETE', credentials: 'same-origin' });
      if (res.ok) window.location.reload();
    },

    // The Refresh button: authoritative, so it drops the subject cache and re-reads the records the
    // subject lines on screen are built from.
    refresh() {
      return this._load(true);
    },

    // Everything automatic — page entry, the auto-refresh tick, a claim, a completed form — re-reads the
    // task LIST and keeps the subject cache warm. Clearing it on a 15s timer meant every record and every
    // relation target was re-fetched each cycle and the subject lines blanked out and repopulated (#7157);
    // what a cycle can genuinely invalidate is one task, and that is invalidated where it happens.
    reload() {
      return this._load(false);
    },

    async _load(authoritative) {
      await this.loadActAs();
      const store = Alpine.store('processTasks');
      await (authoritative ? store.refresh() : store.load());
      this.lastUpdated = new Date();
      // A completed task drops out of the list — clear a stale selection.
      if (this.selectedId && !this.tasks.some(t => t.id === this.selectedId)) this.selectedId = null;
      // A refresh dropped the subjects and a completed form invalidated one; the rows on screen ask again.
      this.resolveVisibleSubjects();
      this.refreshIcons();
    },

    toggleAuto() {
      this.autoRefresh = !this.autoRefresh;
      if (this.autoRefresh) {
        this._timer = setInterval(() => {
          // Self-clean if the view was swapped out (no Alpine destroy hook for intervals).
          if (!this.$root || !this.$root.isConnected) return this.stopAuto();
          // Server gone — processTasks already stopped its own poll; stop auto-refresh too (refresh to resume).
          if (Alpine.store('processTasks').serverUnavailable) return this.stopAuto();
          this.reload();
        }, 15000);
      } else {
        this.stopAuto();
      }
    },

    stopAuto() { if (this._timer) { clearInterval(this._timer); this._timer = null; } },

    // Task timestamps print through the instance Timestamp pattern, like every other date the
    // application shows. toLocaleString() rendered them in the BROWSER's locale, so the Inbox could
    // date a task dd/mm/yyyy on an instance whose lists and forms were all ISO.
    fmtTime(t) {
      if (!t) return '';
      try { return HarmoniaFormat.value(t, true); } catch (_) { return String(t); }
    },
  }));
}, { once: true });
