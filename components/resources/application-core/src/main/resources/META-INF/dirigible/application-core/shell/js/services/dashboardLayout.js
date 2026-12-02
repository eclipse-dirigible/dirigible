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
/*
 * dashboardLayout - the column spans of the generated home dashboard (pure functions, no DOM).
 *
 * The dashboard is a 12-column grid at the `lg` breakpoint. Tiles are given as spans from a fixed
 * table of literal class strings, so the class names appear verbatim in source (the stylesheet only
 * ships what is written out; nothing is assembled from a number at run time).
 *
 *   kpiSpans(count)  - the number tiles: rows of at most four, filled evenly, so a row has no hole.
 *   pack(tiles)      - the content tiles (list, page, chart): each weighs WIDE (8 columns), NARROW (4) or
 *                      FULL (a 12-column row of its own); a wide tile takes a narrow partner of its kind
 *                      (chart or table), the other narrow tiles share rows, and no row is left short.
 *   reportWeight(r)  - a chart tile's weight (chart type); tableWeight(n) a table's. Both yield to the
 *                      widget's own `size` (narrow | wide | full) through tileWeight.
 *   byOrder(items)   - the authored `order` (lower first; unordered ones after, in their given order).
 *   sections(tiles)  - the tiles grouped by their `section`, one tab each; a tile without a section is not shown.
 *
 * Used by the generated application's dashboard and the application shell's, so both lay a tile out alike.
 */
(function () {
  'use strict';

  const WIDE = 8;
  const NARROW = 4;
  const FULL = 12;
  const ROW = 12;
  const MAX_KPIS_PER_ROW = 4;
  const COMPACT_CHARTS = ['pie', 'doughnut', 'polararea', 'radar'];

  // Span class by number of columns.
  const SPAN = {
    3: 'lg:col-span-3',
    4: 'lg:col-span-4',
    6: 'lg:col-span-6',
    8: 'lg:col-span-8',
    12: 'lg:col-span-12',
  };
  // Span class of a KPI tile in a row of k tiles (12 / k columns each; a lone tile takes half the row,
  // as one figure stretched across the page reads as a banner, not a number).
  const KPI_SPAN_BY_ROW_SIZE = { 1: SPAN[6], 2: SPAN[6], 3: SPAN[4], 4: SPAN[3] };

  /**
   * Spans for `count` number tiles. They are split into ceil(count / 4) rows, distributed evenly with
   * the earlier rows taking the extra tile (5 -> 3 + 2, 7 -> 4 + 3, 9 -> 3 + 3 + 3), and a tile in a
   * row of k gets 12 / k columns - except a lone tile (count 1), which takes half the row.
   *
   * @param {number} count how many tiles
   * @returns {string[]} one `lg:col-span-N` class per tile, in order
   */
  function kpiSpans(count) {
    const spans = [];
    if (!(count > 0)) return spans;
    const rows = Math.ceil(count / MAX_KPIS_PER_ROW);
    const base = Math.floor(count / rows);
    const extra = count % rows;
    for (let row = 0; row < rows; row++) {
      const size = base + (row < extra ? 1 : 0);
      for (let i = 0; i < size; i++) spans.push(KPI_SPAN_BY_ROW_SIZE[size]);
    }
    return spans;
  }

  // The weight a widget's authored `size` stands for.
  const WEIGHT_BY_SIZE = { narrow: NARROW, wide: WIDE, full: FULL };

  /**
   * Places content tiles into full rows of 12 columns:
   *
   * 0. a FULL tile is a row of its own (12);
   * 1. each WIDE tile takes a NARROW one beside it (8 + 4) - a chart beside a chart and a table beside
   *    a table first (a line chart with its pie chart), then across kinds;
   * 2. the NARROW tiles left over share rows of three (4 + 4 + 4);
   * 3. a short last row is never stretched from one narrow tile: two narrow tiles split a row (6 + 6),
   *    and a single one left over takes a partner - from the last row of three (making 6 + 6 twice) or
   *    from a wide tile's pair (a table's before a chart's), that wide tile then joining step 4;
   * 4. the wide tiles without a narrow partner share rows two at a time (6 + 6), in order, and an odd
   *    last one fills a row alone (12).
   *
   * A wide tile keeps at least half the row; a narrow one is never stretched to a full row beside
   * others, where a pie chart or a two-column table would only gain margins. Rows keep the order of
   * their first tile, and the tiles in a row keep their given order. A weight other than NARROW or
   * FULL counts as WIDE.
   *
   * @param {{weight: number, chart?: boolean}[]} tiles `weight` WIDE (8), NARROW (4) or FULL (12),
   *        anything else is WIDE; `chart` marks a chart (pairing prefers the same kind)
   * @returns {{tile: object, span: string}[]} the tiles in render order with their span class
   */
  function pack(tiles) {
    const entries = tiles.map((tile, index) => ({ tile, index }));
    const fulls = entries.filter(e => weightOf(e.tile) === FULL);
    const wides = entries.filter(e => weightOf(e.tile) === WIDE);
    let narrows = entries.filter(e => weightOf(e.tile) === NARROW);

    const pairs = [];
    const lone = [];
    const pairWide = (wide, accept) => {
      const at = narrows.findIndex(n => accept(n, wide));
      if (at < 0) return false;
      pairs.push([wide, narrows.splice(at, 1)[0]]);
      return true;
    };
    const unpaired = wides.filter(w => !pairWide(w, (n, wide) => isChart(n) === isChart(wide)));
    for (const wide of unpaired) {
      if (!pairWide(wide, () => true)) lone.push(wide);
    }

    const rows = pairs.map(pair => pair.map(e => ({ entry: e, span: weightOf(e.tile) })));
    for (const full of fulls) rows.push([{ entry: full, span: FULL }]);

    const narrowRows = [];
    for (let i = 0; i < narrows.length; i += 3) narrowRows.push(narrows.slice(i, i + 3));
    const last = narrowRows[narrowRows.length - 1];
    if (last && last.length === 1) {
      if (narrowRows.length > 1) {
        const four = narrowRows.splice(-2).flat();
        narrowRows.push(four.slice(0, 2), four.slice(2));
      } else {
        const breakable = pairs.filter(([, narrow]) => !isChart(narrow)).pop() || pairs[pairs.length - 1];
        if (breakable) {
          rows.splice(pairs.indexOf(breakable), 1);
          lone.push(breakable[0]);
          narrowRows[0] = [breakable[1], last[0]];
        }
      }
    }
    for (const row of narrowRows) {
      const span = row.length === 3 ? NARROW : ROW / row.length;
      rows.push(row.map(e => ({ entry: e, span })));
    }
    lone.sort((a, b) => a.index - b.index);
    for (let i = 0; i < lone.length; i += 2) {
      const row = lone.slice(i, i + 2);
      rows.push(row.map(e => ({ entry: e, span: ROW / row.length })));
    }

    return rows
      .map(row => row.sort((a, b) => a.entry.index - b.entry.index))
      .sort((a, b) => a[0].entry.index - b[0].entry.index)
      .flat()
      .map(cell => ({ tile: cell.entry.tile, span: SPAN[cell.span] }));
  }

  /**
   * The weight of a table tile: up to three columns read in a third of the row, more need two thirds.
   * An unknown count (a manifest written before it carried one) is WIDE, because a wide table in a
   * narrow cell scrolls sideways.
   *
   * @param {number} [columnCount] the columns the table shows
   * @returns {number} WIDE or NARROW
   */
  function tableWeight(columnCount) {
    return typeof columnCount === 'number' && columnCount >= 1 && columnCount <= 3 ? NARROW : WIDE;
  }

  /**
   * The weight of a chart tile: a part-to-whole chart (pie, doughnut, polar area, radar) is compact,
   * any other chart needs width - unless the widget's `size` says otherwise.
   *
   * @param {{chart?: string, widget?: {size?: string}}} report a reports-store item
   * @returns {number} WIDE, NARROW or FULL
   */
  function reportWeight(report) {
    const natural = COMPACT_CHARTS.includes(String(report.chart).toLowerCase()) ? NARROW : WIDE;
    return tileWeight(report.widget && report.widget.size, natural);
  }

  /**
   * A tile's weight: the authored `size` (narrow | wide | full) when it names one, else the weight its
   * content calls for.
   *
   * @param {string} [size] the widget's `size`
   * @param {number} natural the weight the content calls for
   * @returns {number} WIDE, NARROW or FULL
   */
  function tileWeight(size, natural) {
    return Object.hasOwn(WEIGHT_BY_SIZE, size) ? WEIGHT_BY_SIZE[size] : natural;
  }

  /**
   * The items by their authored `order`, lower first; items without one follow, in the position they
   * were given.
   *
   * @param {{order?: number}[]} items anything carrying an optional integer `order`
   * @returns {object[]} a new array
   */
  function byOrder(items) {
    const rank = item => (Number.isInteger(item.order) ? item.order : Infinity);
    return items
      .map((item, index) => ({ item, index }))
      .sort((a, b) => (rank(a.item) === rank(b.item) ? a.index - b.index : rank(a.item) < rank(b.item) ? -1 : 1))
      .map(entry => entry.item);
  }

  /**
   * Groups tiles into sections, one tab each. A tile without a section (blank or absent) is dropped:
   * no section, no show. A section's tiles come back in `byOrder`; the sections themselves go by the
   * lowest `order` among their tiles (a section of unordered tiles after the ordered ones), then by
   * first appearance. Sections of the same name merge, whichever application contributed the tiles.
   *
   * @param {{section?: string, order?: number}[]} tiles anything carrying an optional `section` and `order`
   * @returns {{name: string, tiles: object[]}[]} the sections in tab order
   */
  function sections(tiles) {
    const byName = new Map();
    for (const tile of tiles) {
      const name = typeof tile.section === 'string' ? tile.section.trim() : '';
      if (!name) continue;
      if (!byName.has(name)) byName.set(name, []);
      byName.get(name).push(tile);
    }
    const groups = [...byName].map(([name, members]) => ({ name, tiles: byOrder(members) }));
    const lowest = group => (Number.isInteger(group.tiles[0].order) ? group.tiles[0].order : Infinity);
    return groups
      .map((group, index) => ({ group, index }))
      .sort((a, b) => (lowest(a.group) === lowest(b.group) ? a.index - b.index : lowest(a.group) < lowest(b.group) ? -1 : 1))
      .map(entry => entry.group);
  }

  function weightOf(tile) {
    return tile.weight === NARROW || tile.weight === FULL ? tile.weight : WIDE;
  }

  function isChart(entry) {
    return entry.tile.chart === true;
  }

  window.DashboardLayout = { WIDE, NARROW, FULL, kpiSpans, pack, tableWeight, reportWeight, tileWeight, byOrder, sections };
})();
