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
 * reports store — the project's standalone reports, for the sidebar Reports entry (shown only when
 * non-empty), the Reports landing page and the dashboard tiles.
 *
 * Intent-generated reports are standalone `.report` files rendered (by the Harmonia report-file
 * template) as self-contained pages under gen/<reportGenFolder>/reports/<Name>/index.html — a
 * DIFFERENT gen folder than the SPA shell (gen/<modelGenFolder>/). The intent knows them all at
 * generation time, so a generated app's shell carries them in App.config.reports, and the store
 * lists those the reader may read (#8277).
 *
 * The application shell aggregates every published app: one request to /services/platform/reports
 * answers the same manifest shape for all of them, already filtered to the reports the reader may
 * read (#8345).
 *
 * Without a manifest — a shell generated before it existed — the store walks the project's registry
 * tree once through the core repository API and collects every `.../reports/<Name>/index.html` page.
 * That API answers ADMINISTRATOR and OPERATOR only, so for anyone else the walk finds nothing.
 *
 * Only a report with a `widget` reaches a dashboard, and only inside the widget's `section` (see
 * services/dashboardLayout.js). Widget values are loaded only when a dashboard asks for them
 * (loadWidgets), never at boot: a deep link to a record must not pay for the dashboard's queries, and
 * a dashboard asks for the tiles of the section it shows, not of every section.
 */
// Mirror of NamingHelper.sanitizeJavaIdentifier (the generation pipeline) — the rule that maps
// a raw gen-folder name to the Java package folder the generated report controller lives under.
// Keep the two in sync: lowercase, every non-[a-z0-9_] char -> '_', digit-prefixed -> '_'-prefixed.
function sanitizeJavaIdentifier(name) {
  if (name === undefined || name === null || name === '') return '_';
  let s = String(name).toLowerCase().replace(/[^a-z0-9_]/g, '_');
  if (/^[0-9]/.test(s)) s = '_' + s;
  return s === '' ? '_' : s;
}

// The names of a .report's parameters that declare no initial value - a dashboard tile, which sends
// no parameter of its own, has nothing to run the report with (#8749). Mirrors ReportsAggregator.
function requiredParameters(definition) {
  return ((definition && definition.parameters) || [])
    .filter(p => p && p.name && (p.initial === undefined || p.initial === null || String(p.initial).trim() === ''))
    .map(p => p.name);
}

// "MembersWithLoansDue" -> "Members With Loans Due" (PascalCase/camelCase -> spaced Title Case).
function humanizeReportName(s) {
  return String(s || '')
    .replace(/[_-]+/g, ' ')
    .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
    .replace(/\s+/g, ' ')
    .trim()
    .replace(/^./, c => c.toUpperCase());
}

document.addEventListener('alpine:init', () => {
  Alpine.store('reports', {
    items: [],      // [{ name, label, url }]
    selected: null, // the report shown embedded on the /reports page (chosen from the sidebar)
    loaded: false,
    widgetData: {}, // KPI widget value cache, keyed by report name: { loaded, value | rows | forbidden | error }
    widgetsWanted: false, // a dashboard asked for the widget values before discovery finished
    widgetsSelect: null,  // which reports it asked for (a function over the items), null = every widget report
    returnTo: null, // the shell route the Reports page was entered from - its Back button's target (#8430)

    init() {
      this._trackReturnRoute();
      this.load();
    },

    // Remembers the route the user was on when they entered the Reports page (a dashboard tile, a
    // hosted app, the Inbox), so the page can offer a way back to it (#8430). Switching between
    // reports keeps the original route; a deep link straight to /reports has none, and the page shows
    // no Back. Every shell routes by hash; Pinecone pushes the state itself (no hashchange), so the
    // route is read from the address bar on its pinecone:end and on the browser's own Back/Forward.
    _trackReturnRoute() {
      const route = () => (window.location.hash || '').replace(/^#/, '') || '/';
      const isReports = r => { const path = r.split('?')[0]; return path === '/reports' || path.indexOf('/reports/') === 0; };
      let current = route();
      const follow = () => {
        const next = route();
        if (next === current) return;
        if (isReports(next) && !isReports(current)) this.returnTo = current;
        current = next;
      };
      document.addEventListener('pinecone:end', follow);
      window.addEventListener('popstate', follow);
    },

    // The Reports page's Back: the route it was entered from, through the shell's router so the
    // shell's own route handling (the hosted app, the dashboard's widget refresh) runs as for a click.
    goBack() {
      if (this.returnTo) window.PineconeRouter.navigate(this.returnTo);
    },

    async load() {
      try {
        await this._discover();
      } catch (e) {
        console.error('reports: discovery failed', e);
      }
      this.loaded = true;
      if (this.widgetsWanted) this.loadWidgets(false, this.widgetsSelect);
    },

    async _discover() {
      // The application shell sets aggregateReports to collect reports from EVERY published app (one
      // server-side manifest); a generated app lists its own manifest, or, without one, walks only its
      // own project's gen tree.
      const aggregate = !!(App.config && App.config.aggregateReports);
      const project = (App.config && App.config.projectName) || '';
      const manifest = App.config && App.config.reports;
      if (aggregate) {
        const r = await fetch('/services/platform/reports', {
          headers: { 'Accept': 'application/json' }, credentials: 'same-origin',
        });
        if (!r.ok) return;
        this.items = (await r.json())
          .map(it => this._fromManifest(it, it.project))
          .sort((a, b) => a.label.localeCompare(b.label));
        return;
      }
      if (Array.isArray(manifest)) {
        // Assigned once, after the probe, so a report the reader may not read never flashes in.
        this.items = await this._readable(manifest.map(r => this._fromManifest(r, project)), project);
        return;
      }
      if (!project) return;
      const r = await fetch('/services/core/repository/registry/public/' + project + '/gen', {
        headers: { 'Accept': 'application/json' }, credentials: 'same-origin',
      });
      if (!r.ok) return;
      const tree = await r.json();
      const found = [];
      this._walk(tree, found);
      const seen = new Set();
      this.items = found
        .filter(x => { if (seen.has(x.url)) return false; seen.add(x.url); return true; })
        .sort((a, b) => a.label.localeCompare(b.label));
      await this._enrich();
    },

    // One App.config.reports entry as a store item: the same shape the walk and _enrich produce, so
    // the sidebar, the dashboard and the KPI tiles cannot tell the two sources apart.
    _fromManifest(r, project) {
      const it = {
        name: r.name, label: r.label || humanizeReportName(r.name), url: r.url, project, apiBase: r.apiBase,
      };
      if (r.description) it.description = r.description;
      if (r.chart) it.chart = r.chart;
      if (r.tId) it.tId = r.tId;
      if (r.descriptionTId) it.descriptionTId = r.descriptionTId;
      if (r.widget) {
        it.widget = r.widget;
        it.columns = r.columns || [];
        if (r.requiredParameters) it.requiredParameters = r.requiredParameters;
      }
      // A report whose rows open the records they count (#8374): the generated app's list tile links
      // each row there. Read by that dashboard only.
      if (r.drill) it.drill = r.drill;
      // A report with a movable window (#8506): its tile names the window it shows.
      if (r.period) it.period = r.period;
      return it;
    },

    // The reports the reader may read. A report's page and controller sit behind the role gate its
    // permissions declare, so a report the user may not read is left out of the sidebar - as
    // kpiReports() hides a widget tile on a 403 - rather than listed as an entry that fails when
    // opened. The platform decides it from each report's declared read gate, in one request for the
    // whole project (#8699): probing each report's /count ran every report's query on every page load
    // of the app. No answer keeps them all - the controller's 403 stays the guard.
    async _readable(items, project) {
      if (!items.length || !project) return items;
      try {
        const r = await fetch('/services/platform/reports?project=' + encodeURIComponent(project), {
          headers: { 'Accept': 'application/json' }, credentials: 'same-origin',
        });
        if (!r.ok) return items;
        const readable = new Set((await r.json()).map(it => it.name));
        return items.filter(it => readable.has(it.name));
      } catch (e) {
        return items;
      }
    },

    // Enrich each discovered report from its .report model file (project root): the human label, the
    // description (shown on the dashboard tile). Best-effort — a missing/unreadable .report just leaves
    // the defaults (label = humanized name).
    async _enrich() {
      await Promise.all(this.items.map(async (it) => {
        if (!it.project) return;
        try {
          const r = await fetch('/services/core/repository/registry/public/' + it.project + '/' + it.name + '.report', {
            headers: { 'Accept': 'application/json' }, credentials: 'same-origin',
          });
          if (!r.ok) return;
          const def = await r.json();
          if (!def) return;
          if (def.label) it.label = def.label;
          if (def.description) it.description = def.description;
          if (def.tId) it.tId = def.tId;
          // The report's chart type (line / pie / bar / ...), when it declares one. The dashboard
          // reads it to pick the tile shape (a chart tile is a padded, borderless card).
          if (def.chart) it.chart = def.chart;
          if (def.descriptionTId) it.descriptionTId = def.descriptionTId;
          // A report-attached widget: the dashboard shows a compact KPI tile (count / single
          // aggregate value), a top-N list or the report's chart - in the widget's section.
          if (def.widget) {
            it.widget = def.widget;
            it.columns = def.columns || [];
            const required = requiredParameters(def);
            if (required.length) it.requiredParameters = required;
          }
          if (def.drill) it.drill = def.drill;
          if (def.period) it.period = def.period;
        } catch (e) { /* keep defaults */ }
      }));
      // Reassign so Alpine re-renders the sidebar / dashboard with the enriched items.
      this.items = [...this.items];
    },

    // --- Report-attached KPI widgets on the dashboard (reports[].widget). The value is loaded once
    //     from the report's generated controller and formatted for display; shared by the standalone
    //     per-app dashboard and the application shell so both render identical KPI tiles. ---

    // Reports carrying a widget; a role-guarded report the user may not read (403 on the value fetch)
    // is hidden, not shown as an error tile, and so is one the dashboard cannot run for want of a
    // parameter value (#8749). A chart tile embeds the report's own page, which asks for its parameters
    // itself, so it needs none.
    kpiReports() {
      return this.items.filter(r => r.widget && (r.widget.kind === 'chart' || !(r.requiredParameters && r.requiredParameters.length)))
        .filter(r => !(this.widgetData[r.name] && this.widgetData[r.name].forbidden));
    },

    // Load each KPI widget's value (memoized in widgetData); tiles render independently, an error on
    // one never blocks the rest. Pass force=true to re-pull already-loaded widgets — used when the
    // dashboard is re-entered so freshly entered records show without a full browser refresh; the
    // current tile value is kept until the new one arrives (no skeleton flash on refresh). The shells
    // call it on entering the dashboard; called before discovery has finished, it is remembered and
    // runs once the reports are known. `select` (a function) names the reports a dashboard shows, so
    // the tabs it does not show cost no request; without it every widget report is loaded. A chart
    // tile has no value to load - it is the report's own page in a frame.
    async loadWidgets(force, select) {
      if (!this.loaded) { this.widgetsWanted = true; this.widgetsSelect = select || null; return; }
      const wanted = select ? select() : this.items;
      await Promise.all(wanted.filter(r => r.widget && r.widget.kind !== 'chart').map(async (r) => {
        if (this.widgetData[r.name] && !force) return;
        if (!this.widgetData[r.name]) this.widgetData[r.name] = { loaded: false };
        const result = await this.loadWidgetValue(r);
        this.widgetData[r.name] = { loaded: true, ...result };
      }));
    },

    widgetState(it) { return this.widgetData[it.name] || { loaded: false }; },

    // The KPI number, formatted: a value-kind widget with a decimal pattern gets the platform money
    // format; counts and pattern-less numbers render as clean integers (the DB may return 12.0).
    widgetValueText(it) {
      const d = this.widgetState(it);
      if (!d.loaded || d.error) return '';
      return this.displayNumber(d.value, (it.widget && it.widget.pattern) || '0');
    },

    // list-kind helpers: the tile shows the report's own selected columns (from the .report metadata).
    widgetColumns(it) { return (it.columns || []).filter(c => c.select === true || c.select === 'true'); },
    widgetRows(it) { return this.widgetState(it).rows || []; },
    widgetCellText(it, row, c) {
      const v = row[c.alias];
      if (c.pattern) return this.displayNumber(v, c.pattern);
      const numeric = c.type === 'INTEGER' || c.type === 'BIGINT' || c.type === 'DECIMAL';
      return numeric ? this.displayNumber(v, '0') : v;
    },
    widgetAlignClass(c) { return c.align === 'right' ? 'text-right' : ''; },
    // A list tile is a quick look and its figures are what the reader came for (#9184): a text column
    // gives way before the tile scrolls. Its cells are cut with an ellipsis (the whole value is the
    // cell's title) and add nothing to the column's width, so the column is as wide as its header at
    // the least and takes the room the numbers and dates leave - shared between several text columns
    // by the length of what each holds. A number or a date is never cut. Only the tile does this; the
    // report page (View all) prints the whole text. The rows are passed in: the generated shell's
    // dashboard keeps its tiles' rows itself.
    widgetTextColumn(c) {
      return !c.pattern && c.align !== 'right' && /CHAR|TEXT|CLOB|STRING/i.test(String(c.type || ''));
    },
    widgetCellClass(c) { return this.widgetTextColumn(c) ? 'truncate' : this.widgetAlignClass(c); },
    widgetCellStyle(c) { return this.widgetTextColumn(c) ? 'max-width: 0' : null; },
    widgetCellTitle(row, c) {
      const v = row[c.alias];
      return this.widgetTextColumn(c) && v !== null && v !== undefined && v !== '' ? String(v) : null;
    },
    widgetHeadStyle(it, c, rows) {
      if (!this.widgetTextColumn(c)) return null;
      const weight = (col) => (rows || []).reduce((max, row) => Math.max(max, String(row[col.alias] ?? '').length),
        String(this.widgetColumnLabel(it, col) ?? '').length) || 1;
      const total = this.widgetColumns(it).filter(col => this.widgetTextColumn(col)).reduce((sum, col) => sum + weight(col), 0);
      return 'width: ' + Math.max(1, Math.round(100 * weight(c) / total)) + '%';
    },

    // Decimals from the column pattern, separators from the instance Number setting (services/format.js);
    // empty cells stay blank ('') rather than showing a dash.
    displayNumber(v, pattern) {
      return window.HarmoniaFormat.number(v, pattern, '');
    },

    // Translated display labels. Reports ship per-project catalogs under the '<Name>-report'
    // translation prefix (the report template's translate action); the fully-qualified i18next key
    // is '<project>:<Name>-report.t.<tId>'. In the default language the baked label wins (T's
    // contract), and a tId off an older .report renders the raw label.
    tkey(it, tId) { return it.project + ':' + it.name + '-report.t.' + tId; },
    displayLabel(it) {
      return it.tId ? T(this.tkey(it, it.tId), it.label) : it.label;
    },
    displayDescription(it) {
      return it.descriptionTId ? T(this.tkey(it, it.descriptionTId), it.description) : it.description;
    },
    widgetLabel(it) {
      const w = it.widget || {};
      return w.tId ? T(this.tkey(it, w.tId), w.label) : w.label;
    },
    // The window a period report's tile shows (#8506) - its default preset, which is what the tile's
    // unparameterized read covers - translated; '' for a report without one or a custom default.
    periodText(it) {
      const preset = it && it.period && it.period.default;
      if (!preset || preset === 'custom') return '';
      const fallback = {
        last7Days: 'Last 7 days', last30Days: 'Last 30 days', next30Days: 'Next 30 days', next90Days: 'Next 90 days',
        currentMonth: 'Current month', previousMonth: 'Previous month',
        currentQuarter: 'Current quarter', lastQuarter: 'Last quarter', yearToDate: 'Year to date', currentYear: 'Current year',
        previousYear: 'Previous year',
      };
      const label = fallback[preset] || preset;
      return T('application-core:shell.report.periods.' + preset, label);
    },
    // A dashboard tile's title: the label with the window it covers - "Sales By Product (Last 30 days)",
    // so a number on the dashboard is never read without its period.
    withPeriod(it, label) {
      const period = this.periodText(it);
      return period ? T('application-core:shell.report.withPeriod', '{{label}} ({{period}})', { label: label, period: period }) : label;
    },
    tileLabel(it) { return this.withPeriod(it, this.displayLabel(it)); },
    tileWidgetLabel(it) { return this.withPeriod(it, this.widgetLabel(it)); },
    // A list tile's column header: the report catalog carries one entry per column (its tId), the
    // same label the report page itself shows - never the raw column alias (#7610).
    widgetColumnLabel(it, c) {
      return c.tId ? T(this.tkey(it, c.tId), c.label) : c.label;
    },

    // Load a KPI widget's data from the report's generated controller. Returns
    //   { value }               for kind count/value (missing data coalesces to 0); a count over an
    //                           aggregating report reads the server-side SUM of its countColumn,
    //   { rows }                for kind list,
    //   { forbidden: true }     when the report is role-guarded and the user lacks the role
    //                           (the tile should be hidden, not shown as an error),
    //   { error: true, skipped: true } without a request, when the report has a parameter without an
    //                           initial (the application shell hides that tile),
    //   { error: true }         on any other failure.
    // `at` pins become typed EQ conditions over the report's output columns — the same
    // per-column filter contract the report page's filter panel uses. The `now` token is
    // resolved here, type-aware: month(x) bucket -> current YYYYMM, year(x) -> current year,
    // date column -> today ISO.
    async loadWidgetValue(it) {
      const w = it.widget;
      if (!w || !it.apiBase) return { error: true };
      // The tile sends no parameter, so the report binds each declared initial. A parameter without
      // one has nothing to run with: the report is never called without it (#8749).
      if (it.requiredParameters && it.requiredParameters.length) {
        console.warn('reports: widget of ' + it.name + ' skipped - parameters without an initial: ' + it.requiredParameters.join(', '));
        return { error: true, skipped: true };
      }
      try {
        const conditions = (w.at || []).map(pin => ({ column: pin.column, operator: 'EQ', value: this._pinValue(pin) }));
        if (w.kind === 'value') {
          const rows = await this._fetchJson(it.apiBase + '/search', { conditions, $limit: 1 });
          const v = rows && rows.length ? rows[0][w.valueColumn] : 0;
          return { value: v === null || v === undefined ? 0 : v };
        }
        if (w.kind === 'list') {
          const rows = await this._fetchJson(it.apiBase + '/search', { conditions, $limit: w.limit || 5 });
          return { rows: rows || [] };
        }
        // kind: count (the default) — the number of records the report yields. An aggregating report
        // yields one row per group, so its record count is its count(*) measure SUMMED over the rows;
        // the count endpoint would report the number of groups (dirigible #7102). `countColumn` is
        // present exactly for such a report, so its absence means one row is one record. The sum is
        // the SERVER's (dirigible #7161): computing it here meant fetching every group row of the
        // report - thousands, for one grouped by day or customer - per tile per dashboard load.
        if (w.countColumn) {
          const r = await this._fetchJson(it.apiBase + '/sum', { column: w.countColumn, conditions });
          const total = r ? Number(r.sum) : NaN;
          return { value: Number.isFinite(total) ? total : 0 };
        }
        const r = conditions.length
          ? await this._fetchJson(it.apiBase + '/count', { conditions })
          : await this._fetchJson(it.apiBase + '/count');
        return { value: r && typeof r.count === 'number' ? r.count : 0 };
      } catch (e) {
        if (e && e.status === 403) return { forbidden: true };
        console.error('reports: widget load failed for ' + it.name, e);
        return { error: true };
      }
    },

    _pinValue(pin) {
      if (pin.token === 'now') {
        const d = new Date();
        if (pin.bucket === 'month') return d.getFullYear() * 100 + (d.getMonth() + 1);
        if (pin.bucket === 'year') return d.getFullYear();
        // A plain date column: today as the ISO date the typed condition parameter expects.
        return d.toISOString().slice(0, 10);
      }
      return pin.value;
    },

    // GET when no body, POST with a JSON body otherwise; throws { status } on a non-OK response.
    async _fetchJson(url, body) {
      const r = await App.services.api.fetch(url, {
        method: body === undefined ? 'GET' : 'POST',
        headers: body === undefined
          ? { 'Accept': 'application/json' }
          : { 'Accept': 'application/json', 'Content-Type': 'application/json' },
        credentials: 'same-origin',
        body: body === undefined ? undefined : JSON.stringify(body),
      });
      if (!r.ok) { const err = new Error('HTTP ' + r.status + ' for ' + url); err.status = r.status; throw err; }
      return r.json();
    },

    // Walk the registry tree (collections + resources); a report page is a `reports/<Name>/index.html`.
    _walk(node, out) {
      if (!node) return;
      (node.resources || []).forEach(res => {
        const path = res && res.path;
        // Skip the `bin/` build-output mirror (client-Java build copies gen/ under bin/), or the same
        // report page is discovered twice and listed twice.
        if (res && res.name === 'index.html' && path && path.indexOf('/reports/') >= 0 && path.indexOf('/bin/') < 0) {
          const m = path.match(/\/reports\/([^/]+)\/index\.html$/);
          if (m) {
          const pm = path.match(/\/registry\/public\/([^/]+)\//);
          // The generated report controller URL, derived from the page path: the Java package folder
          // is the SANITIZED gen-folder name and the perspective folder is the sanitized constant
          // 'reports' (mirrors report.js.template's apiBase). Absent when the path doesn't match the
          // gen/<folder>/reports/<Name> convention — then a KPI widget on this report can't load.
          const gm = path.match(/\/registry\/public\/([^/]+)\/gen\/([^/]+)\/reports\/([^/]+)\/index\.html$/);
          const apiBase = gm
            ? '/services/java/' + gm[1] + '/gen/' + sanitizeJavaIdentifier(gm[2]) + '/api/reports/' + gm[3] + 'Controller'
            : '';
          out.push({ name: m[1], label: humanizeReportName(m[1]), url: path.replace('/registry/public/', '/services/web/'), project: pm ? pm[1] : '', apiBase });
        }
        }
      });
      // Don't descend into a `bin` collection - it's a build-output mirror, not source of truth.
      (node.collections || []).forEach(c => { if (!c || c.name !== 'bin') this._walk(c, out); });
    },
  });
}, { once: true });
