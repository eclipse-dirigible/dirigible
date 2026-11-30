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
 * Adopted from codbex-athena-app (js/components/layout/appShell.js).
 *
 * The reusable Harmonia runtime dashboard: sidebar nav, route-derived breadcrumb,
 * responsive sidebar<->x-h-sheet drawer collapse, theme menu. Model-independent —
 * its only project-specific input is App.config (js/config.js).
 *
 * TODO (Phase 1/2): the `nav` / `routeTitles` / `sections` maps are currently a
 * demo placeholder. They should be generated from the model (one entry per
 * navigation node / list perspective) — see template/ui/navigation.js.
 */
document.addEventListener('alpine:init', () => {
  // The perspectives the platform offers the caller - filtered server-side by each perspective's role,
  // the listing the application shell builds its own navigation from.
  const PERSPECTIVES_URL = '/services/platform/extensions/perspectives?extensionPoints=application-perspectives';

  /** Adds the id of every perspective in a listing (its groups, their items, the standalone ones). */
  const collectPerspectiveIds = (node, ids) => {
    if (Array.isArray(node)) {
      node.forEach((child) => collectPerspectiveIds(child, ids));
    } else if (node && typeof node === 'object') {
      if (node.id) ids.add(node.id);
      collectPerspectiveIds(node.items, ids);
      collectPerspectiveIds(node.perspectives, ids);
    }
  };

  window.PineconeRouter.settings({
    basePath: (App.config && App.config.basePath) || '',
    hash: true
  });

  Alpine.data('app', () => ({
    // Narrow viewport (below the 1024px breakpoint). The sidebar then lives in the x-h-sheet drawer
    // and the content frame drops its gutter and card chrome to use the full width.
    isSmallScreen: false,

    // The narrow-screen sidebar drawer, two-way bound to the x-h-sheet-overlay.
    showSidebarSheet: false,

    // A route template is being fetched - drives the toolbar's indefinite progress bar.
    routeLoading: false,

    // THE PAGE CONTRACT IS PUBLIC ACROSS GENERATED VINTAGES. This file is served once, by absolute URL,
    // to every generated shell (#6094) - and a project's index.html is rewritten only by an explicit
    // Generate, so a platform upgrade swaps this runtime under pages generated months earlier. The
    // names a page binds (properties in its Alpine expressions, the x-ref names reached for below)
    // must therefore stay alive when they are renamed. A page generated before #7400 binds its split
    // panel to `hiddenPanels.left`, its sheet to `isOpen` and carries `sidebarPanel` / `overlay` refs;
    // dropping them left every deployed app's embedded iframe showing its own sidebar (#7427).
    get hiddenPanels() { return { left: this.isSmallScreen || this.embedded }; },
    get isOpen() { return this.showSidebarSheet; },
    set isOpen(open) { this.showSidebarSheet = open; },

    currentPath: '',

    // Embedded mode: when this SPA is hosted inside the shared application shell (the platform
    // dashboard loads each perspective with ?embedded), hide our own sidebar/chrome so the shared
    // shell provides the single navigation. Standalone (no ?embedded) is unaffected.
    embedded: false,

    // Route segment -> nav label, generated from the model (window.__harmoniaNav in index.html);
    // used to label the breadcrumb's entity crumb the same way the sidebar labels it.
    navLabels: {},

    // The role-gated sidebar entries the caller is offered (#8728): the ids of the perspectives the
    // platform lists for them, null until that listing is in. `navUnfiltered` shows every entry -
    // a page that declares no gated entry, the embedded mode (the host shell owns the navigation and
    // filters it the same way), or a listing that could not be read, where the page's own 403 stays
    // the guard.
    offeredPerspectives: null,
    navUnfiltered: false,

    init() {
      this.navLabels = window.__harmoniaNav || {};
      // The toast overlay is rendered by this component, so it lends its $notifications magic to
      // the shared store - a store has no component scope of its own to reach the magic from.
      Alpine.store('notifications').attachToaster(this.$notifications);
      try { this.embedded = new URLSearchParams(window.location.search).has('embedded'); } catch (e) { /* no URL */ }
      this.loadOfferedPerspectives();
      const getPath = () => {
        const p = window.PineconeRouter.context?.path || '/';
        return p === '/' ? '/dashboard' : p;
      };
      this.currentPath = getPath();
      window.addEventListener('popstate', () => { this.currentPath = getPath(); });
      document.addEventListener('pinecone:start', () => { this.routeLoading = true; });
      document.addEventListener('pinecone:fetch-error', () => { this.routeLoading = false; });
      document.addEventListener('pinecone:end', () => {
        this.routeLoading = false;
        this.currentPath = getPath();
      });

      this._bp = Harmonia.getBreakpointListener((isNarrow) => {
        this.isSmallScreen = isNarrow;
        // The sidebar is ONE element, moved between its wide-screen slot and the drawer. Embedded
        // mode has no navigation of its own (the host shell owns it), so it parks in the drawer -
        // which is closed, and whose trigger is hidden - at every width.
        // The refs by their current names, else by the names a page generated before #7400 carries.
        const sheet = this.$refs.sidebarSheet || this.$refs.overlay;
        const slot = this.$refs.sidebarSlot || this.$refs.sidebarPanel;
        (isNarrow || this.embedded ? sheet : slot).appendChild(this.$refs.sidebar);
      }, 1024);
    },

    destroy() {
      if (this._bp) this._bp.remove();
    },

    get pageTitle() {
      const trail = this.breadcrumbTrail;
      return trail.length ? trail[trail.length - 1].label : (window.T ? T('application-core:shell.nav.home', 'Home') : 'Home');
    },

    get isDashboard() {
      return this.currentPath === '/' || this.currentPath === '/dashboard';
    },

    // Crumbs after Home (Home is rendered separately as the icon). Derived from the path:
    // a built-in shell section, or an entity route /<Entity>[/create | /:id/edit]. The last crumb
    // is the current page (no route); earlier crumbs link back.
    get breadcrumbTrail() {
      // The dashboard names itself like every other page: the home icon ahead of it is the route,
      // this crumb is the label - the page itself carries no heading of its own.
      if (this.isDashboard) {
        return [{ label: window.T ? T('application-core:shell.nav.dashboard', 'Dashboard') : 'Dashboard', route: null }];
      }
      const segments = this.currentPath.split('/').filter(Boolean);
      const top = segments[0];
      const crumbs = [];

      // Named through the same keys as their sidebar entries (#8950).
      const SHELL = {
        inbox: ['application-core:shell.nav.inbox', 'Inbox'],
        documents: ['application-core:shell.nav.documents', 'Documents'],
        settings: ['application-core:shell.nav.settings', 'Settings'],
        reports: ['application-core:shell.nav.reports', 'Reports'],
      };
      if (SHELL[top]) {
        const [key, fallback] = SHELL[top];
        const selectedReport = top === 'reports' && this.$store.reports && this.$store.reports.selected;
        crumbs.push({ label: window.T ? T(key, fallback) : fallback, route: selectedReport ? '/' + top : null });
        if (selectedReport) crumbs.push({ label: this.$store.reports.displayLabel(this.$store.reports.selected), route: null });
        return crumbs;
      }

      const navKeys = window.__harmoniaNavKeys || {};
      const entityLabel = (entity) => window.T ? T(navKeys[entity], this.navLabel(this.navLabels[entity] || entity)) : this.navLabel(this.navLabels[entity] || entity);
      const actionLabel = (last) => last === 'create' ? (window.T ? T('application-core:shell.nav.create', 'Create') : 'Create')
              : last === 'edit' ? (window.T ? T('application-core:shell.nav.edit', 'Edit') : 'Edit')
              : last === 'preview' ? (window.T ? T('application-core:shell.nav.preview', 'Preview') : 'Preview')
              : this.navLabel(last);

      // The personal surface: /my/<Entity> (or /my/<Entity>/list beside a personal calendar) is the
      // browse page, named as its sidebar entry is ("My Invoices") - there is no page at /my, so "My"
      // is no crumb of its own - and /create and /:id/edit add the action after it (#7390). The phrase
      // is the sidebar's catalog one, a language may word it otherwise than "My <label>" (#8940).
      if (top === 'my' && segments.length > 1) {
        const entity = segments[1];
        const isBrowse = segments.length === 2 || (segments.length === 3 && segments[2] === 'list');
        const label = window.T
                ? T('application-core:generated.defaults.myEntity', 'My {{name}}', { name: entityLabel(entity) })
                : 'My ' + entityLabel(entity);
        crumbs.push({ label, route: isBrowse ? null : '/my/' + entity });
        if (!isBrowse) crumbs.push({ label: actionLabel(segments[segments.length - 1]), route: null });
        return crumbs;
      }

      // Entity route: top is the entity name; label it the same way the sidebar does.
      // /<Entity>/:id is the LIST with one of its rows selected - the record opens in a sheet over
      // the table, not on a page of its own - so it is one crumb, the list's. Only the routes that
      // really are their own page (/create, /:id/edit, /:id/preview) add a second one; without this
      // the id fell through to the action branch and the trail read "Expenses > 4".
      // Held to a KNOWN entity: /partner/<Entity> is two segments as well, and its second one is the
      // entity, which still earns its own crumb.
      const knownEntity = Object.prototype.hasOwnProperty.call(this.navLabels, top);
      const isRecordOnList =
              knownEntity && segments.length === 2 && segments[1] !== 'create' && segments[1] !== 'list';
      const isList = segments.length === 1 || isRecordOnList;
      crumbs.push({ label: entityLabel(top), route: isList ? null : '/' + top });
      if (!isList) crumbs.push({ label: actionLabel(segments[segments.length - 1]), route: null });
      return crumbs;
    },

    isActive(route) { return this.currentPath === route; },

    // Reads, once, which of the page's role-gated entities the caller is offered. The page declares
    // them in window.__harmoniaGuardedNav - the perspective ids of the sidebar entities whose
    // perspective carries a role; an entity without one is offered to everybody and is not asked
    // about. A page generated before #8728 declares none and keeps its whole sidebar.
    async loadOfferedPerspectives() {
      const guarded = window.__harmoniaGuardedNav;
      if (this.embedded || !Array.isArray(guarded) || guarded.length === 0) {
        this.navUnfiltered = true;
        return;
      }
      try {
        const response = await fetch(PERSPECTIVES_URL, { credentials: 'same-origin' });
        if (!response.ok) throw new Error('HTTP ' + response.status);
        const ids = new Set();
        collectPerspectiveIds(await response.json(), ids);
        this.offeredPerspectives = ids;
      } catch (e) {
        console.error('appShell: could not read the offered perspectives; the sidebar lists every entity', e);
        this.navUnfiltered = true;
      }
    },

    // Whether a role-gated sidebar entry is shown: its perspective is in the caller's listing. Hidden
    // while the listing is still being read, so an entry the role cannot open never flashes in.
    navReadable(perspectiveId) {
      if (this.navUnfiltered) return true;
      return !!this.offeredPerspectives && this.offeredPerspectives.has(perspectiveId);
    },

    // Open the task behind a (task-derived) notification, and mark it read.
    openNotification(n) {
      if (n && n.task) {
        this.$store.processTasks.openTask(n.task);
        n.unread = false;
      }
    },

    // Sidebar nav label safety net: humanize a PascalCase/camelCase label so multi-word names read
    // as words (e.g. "SalesInvoice" -> "Sales Invoice"). Idempotent on already-spaced labels, so it
    // is safe over the model's menuLabel. Pluralization is the model's job (the intent generator
    // emits plural menuLabels), so this does NOT pluralize.
    navLabel(label) {
      return String(label || '')
        .replace(/[_-]+/g, ' ')
        .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
        .replace(/\s+/g, ' ')
        .trim();
    },

    navigate(route) {
      // The router ignores a navigation to the route on screen, so the page hears it from the shell
      // instead (#8130). The live hash, not the router context: a list reflects its selected row in
      // the hash through replaceState, which the context never sees.
      const here = (window.location.hash || '').replace(/^#/, '').split('?')[0] || '/';
      if (here === route) App.pageReentered();
      else window.PineconeRouter.navigate(route);
      this.closeSideNav();
    },

    openSideNav() { this.showSidebarSheet = true; },

    closeSideNav() { this.showSidebarSheet = false; },
  }));
}, { once: true });
