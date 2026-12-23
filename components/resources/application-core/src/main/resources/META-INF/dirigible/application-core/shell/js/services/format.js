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
 * format — the Harmonia stack's SINGLE source of value formatting (dates, datetimes, floating-point
 * numbers). Previously the same logic was hand-copied into ~12 page components; every one of them now
 * delegates here so the whole instance formats identically.
 *
 * The three display patterns are per-user preferences (Region & Language setting), persisted in
 * localStorage exactly like the language flag, with instance defaults that reproduce the historical
 * output (space-grouped 2-decimal numbers, ISO-ish dates). This file is deliberately self-contained
 * and dependency-free (no Alpine, no window.App): the standalone BPM task-form iframe loads it by
 * absolute URL and reads the same keys, so a form opened outside the shell formats the same way.
 *
 * DISPLAY formatting (HarmoniaFormat.number / .value) honours the patterns, and so does what a date
 * INPUT shows and accepts: HarmoniaFormat.pickerConfig() describes the Date pattern to the Harmonia
 * date pickers, which would otherwise display and parse in the document's (or the browser's) locale —
 * the one surface where guessing is not merely inconsistent but silently wrong, 06.09.2026 typed into
 * an m/d/yyyy field being a valid 9 June. A value typed in any other shape than the pattern or ISO
 * the picker refuses itself, so HarmoniaFormat.readTypedDate() respells the two shapes that name their
 * own order - a dotted date (day first) and a year-first one - before the picker reads them (#9565).
 * HarmoniaFormat.timePickerConfig() does for the time pickers' clock
 * what pickerConfig() does for the date (pickerConfig('dateTime') sets a date-time picker's clock the
 * same way). The MODEL behind those inputs stays ISO regardless, which is
 * what HarmoniaFormat.toDateInput produces: an <input> model dictates its own value shape
 * (YYYY-MM-DD, ...THH:mm, HH:mm), so that helper is pattern-free; it lives here only to dedupe.
 *
 * Number rule (per the design decision): the DECIMAL COUNT and whether-to-group come from the field's
 * own DecimalFormat pattern (money scale 2 vs quantity scale 0 stay distinct); the GROUPING and DECIMAL
 * SEPARATORS come from the instance-wide Number pattern. So switching the Number setting to a European
 * "#.##0,00" renders "1.234,56" everywhere while each field keeps its authored precision.
 */
(() => {
  const KEYS = {
    date: 'codbex.harmonia.format.date',
    dateTime: 'codbex.harmonia.format.datetime',
    number: 'codbex.harmonia.format.number',
  };

  const SPACE = ' ';
  const NBSP = String.fromCharCode(0xA0);

  // Defaults reproduce the pre-unification output: space grouping, dot decimal, two fraction digits;
  // ISO-style dates. Date/datetime use DateTimeFormatter-style tokens; number uses DecimalFormat style.
  const DEFAULTS = {
    date: 'yyyy-MM-dd',
    dateTime: 'yyyy-MM-dd HH:mm:ss',
    number: '###' + SPACE + '###' + SPACE + '###' + SPACE + '##0.00',
  };

  const readKey = (k) => {
    try {
      return localStorage.getItem(KEYS[k]);
    } catch (e) {
      return null;
    }
  };

  // Current effective patterns (read live so a reload-free change or a parent-window edit is picked up).
  const patterns = () => ({
    date: readKey('date') || DEFAULTS.date,
    dateTime: readKey('dateTime') || DEFAULTS.dateTime,
    number: readKey('number') || DEFAULTS.number,
  });

  const pad = (n) => String(n).padStart(2, '0');

  // "2026-08-10 12:30" -> "2026-08-10T12:30": the single space separating date and time becomes the
  // ISO 'T', so both new Date() (WebKit rejects the space form) and 'T'-splitting consumers accept it.
  const isoT = (s) => (s.length > 10 && s[10] === ' ' ? s.slice(0, 10) + 'T' + s.slice(11) : s);

  // The text each picker input refused as the user entered it. A picker marks its input the same way when
  // the page's code hands it a value it cannot read (a .form setting a Date object), leaving the text
  // before it on screen: nothing the user typed, and nothing they could correct. Read once the picker's
  // own listener on the input has judged the text.
  const refusedTexts = new WeakMap();
  if (typeof document !== 'undefined' && document.addEventListener) {
    document.addEventListener('change', (event) => {
      const input = event.target;
      if (!event.isTrusted || !input.closest || !input.closest('[data-picker]')) return;
      if (input.validity && input.validity.customError) refusedTexts.set(input, input.value);
      else refusedTexts.delete(input);
    });
  }

  const firstOf = (p, chars) => {
    for (const c of chars) {
      if (p.indexOf(c) >= 0) return c;
    }
    return '';
  };

  // Grouping + decimal separators from a DecimalFormat-style pattern. Two conventions are recognised:
  // a comma AFTER the last dot means the European "#.##0,00" (comma decimal, dot/space group); otherwise
  // the dot is the decimal and grouping is space > nbsp > comma if present.
  const separators = (pattern) => {
    const p = String(pattern);
    if (p.lastIndexOf(',') > p.lastIndexOf('.')) {
      return { groupSep: firstOf(p, ['.', SPACE, NBSP]), decimalSep: ',' };
    }
    return { groupSep: firstOf(p, [SPACE, NBSP, ',']), decimalSep: '.' };
  };

  // Fraction digits declared by a field pattern (its decimal separator is always '.', as emitted by the
  // intent generator): a '0' is a digit always shown, a '#' one shown only when the value has it (#8878),
  // so "##0.00####" is { min: 2, max: 6 }. No field pattern -> follow the instance Number pattern's own
  // fraction.
  const fractionDigits = (frac) => ({ min: (frac.match(/0/g) || []).length, max: frac.length });
  const fieldDecimals = (fieldPattern) => {
    if (fieldPattern) {
      const dot = String(fieldPattern).lastIndexOf('.');
      return fractionDigits(dot >= 0 ? String(fieldPattern).slice(dot + 1) : '');
    }
    const gp = patterns().number;
    const ds = separators(gp).decimalSep;
    const i = gp.lastIndexOf(ds);
    const frac = i >= 0 ? gp.slice(i + 1) : '';
    return fractionDigits(/^[0#]+$/.test(frac) ? frac : '');
  };

  // Whether the field's integer part carries a grouping placeholder (so "0" / a plain integer pattern
  // is NOT grouped — keeps ids and years intact). No field pattern -> group (the shell default did).
  const groupingChars = [SPACE, NBSP, ','];
  const fieldGroups = (fieldPattern) => {
    if (!fieldPattern) return true;
    const intPart = String(fieldPattern).split('.')[0];
    return groupingChars.some((c) => intPart.indexOf(c) >= 0);
  };

  // Substitute DateTimeFormatter-style tokens (yyyy, yy, MM, M, dd, d, HH, H, mm, ss) with the value's
  // components. Longer tokens are replaced before their shorter prefixes; substituted values are digits,
  // so no token re-matches an already-substituted run.
  const applyDatePattern = (pattern, c) => String(pattern)
    .replace(/yyyy/g, c.y)
    .replace(/yy/g, pad(c.y % 100))
    .replace(/MM/g, pad(c.mo))
    .replace(/M/g, c.mo)
    .replace(/dd/g, pad(c.da))
    .replace(/d/g, c.da)
    .replace(/HH/g, pad(c.h))
    .replace(/H/g, c.h)
    .replace(/mm/g, pad(c.mi))
    .replace(/ss/g, pad(c.s));

  // An ISO-ish date / date-time string as a backend or a user may write it: "2026-09-06",
  // "2026-09-06T17:02:31", "2026-09-06 17:02". Its fields are read LITERALLY, as the wall clock they
  // spell; anything trailing (fractional seconds) is ignored - the components below are all the display
  // patterns can render. A string carrying a zone offset is NOT one of these: see ZONED.
  const ISO_LIKE = /^(\d{4})-(\d{2})-(\d{2})(?:[T ](\d{2}):(\d{2})(?::(\d{2}))?)?/;

  // A zone offset closing the TIME component: "...T17:02:31Z", "...+00:00", "...-0500", "...+03".
  // Its presence means the string names an INSTANT rather than a wall clock, so its literal fields are
  // the offset's, not the viewer's: Jackson serializes a java.util.Date / Instant / Timestamp as
  // "2026-09-06T17:02:31.000+00:00", and reading that literally prints the UTC clock to a user three
  // zones away. Such a value is parsed and rendered from its LOCAL fields, like the epoch-number branch.
  const ZONED = /\d{2}:\d{2}(?::\d{2})?(?:[.,]\d+)?(?:Z|z|[+-]\d{2}(?::?\d{2})?)$/;

  // The local (viewer-zone) date-time components of a Date, in the shape applyDatePattern takes.
  const localComponents = (d) => ({
    y: d.getFullYear(), mo: d.getMonth() + 1, da: d.getDate(),
    h: d.getHours(), mi: d.getMinutes(), s: d.getSeconds(),
  });

  // Pattern letters that carry a date field, and the order codes the Harmonia picker's config takes.
  // The time of day a value stands for, or null when it names none: a Date or an epoch number in the
  // viewer's zone, an offset-carrying string converted to it, an ISO-ish date-time read literally.
  const timeComponents = (v) => {
    if (v instanceof Date || typeof v === 'number') {
      const d = v instanceof Date ? v : new Date(v < 1e11 ? v * 1000 : v); // epoch seconds or millis
      return isNaN(d.getTime()) ? null : localComponents(d);
    }
    if (typeof v === 'string') {
      if (ZONED.test(v)) {
        const d = new Date(v);
        return isNaN(d.getTime()) ? null : localComponents(d);
      }
      const m = ISO_LIKE.exec(v);
      if (m && m[4] !== undefined) return { y: +m[1], mo: +m[2], da: +m[3], h: +m[4], mi: +m[5], s: +(m[6] || 0) };
    }
    return null;
  };

  // The time part of the instance Timestamp pattern - from its first hour token on ("HH:mm:ss" of
  // "dd.MM.yyyy HH:mm:ss"); a pattern without one shows the full time.
  const timePattern = () => {
    const p = patterns().dateTime;
    const hour = p.indexOf('H');
    return hour >= 0 ? p.slice(hour) : 'HH:mm:ss';
  };

  const DATE_FIELDS = { y: 'year', M: 'month', d: 'day' };
  const ORDER_CODES = { year: 'Y', month: 'M', day: 'D' };

  // Translate a DateTimeFormatter-style pattern into the { order, delimiter, options } config a
  // Harmonia date picker takes, so the picker DISPLAYS and PARSES exactly what the instance Date
  // setting says. Without it a picker follows the document language (or, absent one, the browser's),
  // which is how a form parsed 06.09.2026 as 9 June while the same instance printed dates elsewhere
  // day-first. A pattern that is not a plain three-field date with one repeated separator yields null,
  // and the picker keeps its own locale default rather than a half-applied shape.
  const pickerConfigFrom = (pattern) => {
    const p = String(pattern);
    const runs = [];
    let i = 0;
    while (i < p.length) {
      const field = DATE_FIELDS[p[i]];
      if (!field) { i++; continue; }
      let j = i;
      while (p[j] === p[i]) j++;
      runs.push({ field: field, len: j - i, start: i, end: j });
      i = j;
    }
    if (runs.length !== 3) return null;
    const fields = runs.map((r) => r.field);
    if (new Set(fields).size !== 3) return null;
    const delimiter = p.slice(runs[0].end, runs[1].start);
    if (!delimiter || delimiter !== p.slice(runs[1].end, runs[2].start)) return null;
    const options = {};
    runs.forEach((r) => {
      // A year is spelled out in full only as yyyy; a month/day is zero-padded only as MM/dd.
      options[r.field] = r.field === 'year'
        ? (r.len >= 4 ? 'numeric' : '2-digit')
        : (r.len >= 2 ? '2-digit' : 'numeric');
    });
    return { order: fields.map((f) => ORDER_CODES[f]).join(''), delimiter: delimiter, options: options };
  };

  // A typed date of three digit runs around one repeated separator: 06.09.2026, 6/9/26, 2026-9-6, and
  // the 2026.09.06. that some locales close with a dot.
  const TYPED_DATE = /^(\d{1,4})\s*([./-])\s*(\d{1,2})\s*\2\s*(\d{1,4})\s*\.?$/;

  // Whether three digit runs fit the configured order the way the picker's own parser reads them: a
  // year of 2-4 digits, a month and a day of 1-2.
  const fitsOrder = (order, runs) => [...order].every((code, i) => (code === 'Y' ? runs[i].length >= 2 : runs[i].length <= 2));

  // Whether { y, mo, da } names a real day: new Date(y, mo - 1, da) rolls 31.02 over into March.
  const realDay = (c) => {
    const d = new Date(c.y, c.mo - 1, c.da);
    return d.getFullYear() === c.y && d.getMonth() === c.mo - 1 && d.getDate() === c.da;
  };

  // The text a date picker has to be handed for a typed date it would refuse although the text names its
  // own order: a dotted one is day first, one opening with a four-digit year is year first. null leaves
  // the text to the picker, which reads its configured shape and ISO, and refuses the rest: a numeric
  // date naming no order (6/9/2026 under a year-first pattern) and a day that does not exist
  // (31.02.2026). `pattern` is the one the picker is configured from; without one (null, or a pattern no
  // picker can take) the day is spelled ISO, which every picker reads.
  const readTypedDateFrom = (pattern, text) => {
    const m = TYPED_DATE.exec(String(text === null || text === undefined ? '' : text).trim());
    if (!m) return null;
    const runs = [m[1], m[3], m[4]];
    const separator = m[2];
    const config = pattern ? pickerConfigFrom(pattern) : null;
    if (config && separator === config.delimiter && fitsOrder(config.order, runs)) return null;
    let c;
    if (runs[0].length === 4 && runs[2].length <= 2) {
      c = { y: +runs[0], mo: +runs[1], da: +runs[2] };
    } else if (separator === '.' && runs[0].length <= 2 && (runs[2].length === 2 || runs[2].length === 4)) {
      c = { y: runs[2].length === 2 ? 2000 + +runs[2] : +runs[2], mo: +runs[1], da: +runs[0] };
    } else {
      return null;
    }
    return realDay(c) ? applyDatePattern(config ? pattern : DEFAULTS.date, { ...c, h: 0, mi: 0, s: 0 }) : null;
  };

  // A 12-hour clock when the pattern writes its hour as h or K, a 24-hour one otherwise. Text in quotes
  // is a literal, not a field: the h of "HH:mm 'Uhr'" names no hour.
  const isTwelveHour = (pattern) => /[hK]/.test(String(pattern).replace(/'[^']*'/g, ''));

  const HarmoniaFormat = {
    KEYS,
    defaults() {
      return { ...DEFAULTS };
    },
    patterns,

    /**
     * Format a floating-point value for display. Decimals + whether-to-group come from the field
     * pattern (a '0' decimal always shown, a '#' one only when the value has it); the separators come
     * from the instance Number pattern. Empty -> emptyText (default '—');
     * a non-finite value passes through unchanged.
     */
    number(value, fieldPattern, emptyText) {
      const empty = emptyText === undefined ? '—' : emptyText;
      if (value === null || value === undefined || value === '') return empty;
      const n = Number(value);
      if (!isFinite(n)) return value;
      const decimals = fieldDecimals(fieldPattern);
      const { groupSep, decimalSep } = separators(patterns().number);
      const parts = n.toFixed(decimals.max).split('.');
      if (parts.length > 1) {
        // Drop the optional digits the value does not have: trailing zeros past the mandatory count.
        parts[1] = parts[1].slice(0, decimals.min) + parts[1].slice(decimals.min).replace(/0+$/, '');
        if (!parts[1]) parts.pop();
      }
      if (groupSep && fieldGroups(fieldPattern)) {
        parts[0] = parts[0].replace(/\B(?=(\d{3})+(?!\d))/g, groupSep);
      }
      return parts.length > 1 ? parts[0] + decimalSep + parts[1] : parts[0];
    },

    /**
     * Format a date/datetime value for display using the instance Date / Timestamp patterns. A Java
     * controller answers java.time as ISO-8601 (#8083): an Instant/Timestamp with its zone ("...Z"), a
     * LocalDate / LocalDateTime without one. With DIRIGIBLE_JAVA_CONTROLLER_DATES_AS_TIMESTAMPS it
     * answers Jackson timestamps instead - arrays (LocalDate [y,m,d], LocalDateTime
     * [y,m,d,h,mi,s,ns]) and an Instant/Timestamp as epoch seconds; every one of these shapes is
     * recognised. An offset-carrying string is converted to the viewer's zone (an
     * offset-less one is a wall clock and is read literally). Empty -> '—'; an unrecognised value
     * (e.g. an already-formatted string) passes through unchanged.
     */
    value(v, isDate) {
      if (v === null || v === undefined || v === '') return '—';
      const p = patterns();
      if (Array.isArray(v)) {
        if (v.length === 3) return applyDatePattern(p.date, { y: v[0], mo: v[1], da: v[2], h: 0, mi: 0, s: 0 });
        if (v.length >= 5) return applyDatePattern(p.dateTime, { y: v[0], mo: v[1], da: v[2], h: v[3], mi: v[4], s: v[5] || 0 });
        return v.join(', ');
      }
      if (isDate && (typeof v === 'number' || v instanceof Date)) {
        const d = v instanceof Date ? v : new Date(v < 1e11 ? v * 1000 : v); // epoch seconds or millis
        if (!isNaN(d.getTime())) return applyDatePattern(p.dateTime, localComponents(d));
      }
      if (isDate && typeof v === 'string') {
        // An offset-carrying string is an instant: convert to the viewer's zone before formatting.
        if (ZONED.test(v)) {
          const d = new Date(v);
          if (!isNaN(d.getTime())) return applyDatePattern(p.dateTime, localComponents(d));
        }
        const m = ISO_LIKE.exec(v);
        if (m) {
          const c = { y: +m[1], mo: +m[2], da: +m[3], h: +(m[4] || 0), mi: +(m[5] || 0), s: +(m[6] || 0) };
          return applyDatePattern(m[4] === undefined ? p.date : p.dateTime, c);
        }
      }
      return v;
    },

    /**
     * A time of day for display, in the time part of the instance Timestamp pattern - the Logs, a
     * poll's "updated at", a chart's time axis (#9155). Takes the shapes value(v, true) takes; empty ->
     * '—', a value naming no time passes through unchanged.
     */
    time(v) {
      if (v === null || v === undefined || v === '') return '—';
      const c = timeComponents(v);
      return c ? applyDatePattern(timePattern(), c) : v;
    },

    /**
     * A size in bytes for display, in the unit a person reads it in - "512 B", "1.5 MB" - with the
     * instance Number pattern's separators (#9155). The unit symbols are symbols, not words, and stay
     * as they are. Empty or not a number -> ''.
     */
    bytes(n) {
      if (n === null || n === undefined || n === '' || !isFinite(Number(n))) return '';
      const units = ['B', 'KB', 'MB', 'GB', 'TB'];
      let size = Number(n);
      let unit = 0;
      while (size >= 1024 && unit < units.length - 1) {
        size = size / 1024;
        unit++;
      }
      return this.number(size, unit === 0 ? '#,##0' : '#,##0.0') + ' ' + units[unit];
    },

    /**
     * DISPLAY-format a date/date-time value against the active date pattern. Convenience alias for
     * value(v, true) - a backend LocalDate array, epoch number, or ISO string renders as a date.
     */
    date(v) {
      return this.value(v, true);
    },

    /**
     * A document number for display. A not-yet-issued document holds a create-time UUID placeholder in
     * its number field (the platform's numbering places it there until the real number is stamped at
     * issue). The placeholder is a storage detail, so it renders as the translated draft marker - the
     * title reads "Sales Invoice (draft)", a list cell or a picker label "(draft)" - never as the raw
     * UUID (issue #7722). Once the real number is stamped it passes through unchanged, as does any
     * non-UUID value. Callers pass only a `number: { stampOn: issue }` field (or a label that is one):
     * a plain uuid field shares the shape and is shown as it is.
     */
    documentNumber(v) {
      if (v === null || v === undefined) return '';
      const uuid = /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/;
      if (!uuid.test(String(v))) return v;
      // The one shell file that still checks for T (#8943): a task form generated before #6706 and a report
      // page generated before #6531 load it without app.js and i18n.js, and keep that page until their
      // next Generate.
      return typeof window.T === 'function' ? window.T('application-core:shell.defaults.draftNumber', '(draft)') : '(draft)';
    },

    /**
     * The active Date pattern as an input hint ("dd.mm.yyyy" for dd.MM.yyyy): the same pattern, lower
     * cased, which is how a date placeholder is conventionally spelled. Shown in the date inputs so the
     * expected field order is visible before anything is typed.
     */
    dateHint() {
      return patterns().date.toLowerCase();
    },

    /**
     * The { order, delimiter, options } configuration a Harmonia date / date-time picker popup takes,
     * derived from the instance Date (or Timestamp) pattern. `kind` is 'date' (default) or 'dateTime'.
     * A date-time picker also takes its clock from the Timestamp pattern ({ is12Hour }, as a time
     * picker does); a date half the picker cannot be configured from leaves it at its locale default.
     */
    pickerConfig(kind) {
      const p = patterns();
      if (kind !== 'dateTime') return pickerConfigFrom(p.date) || {};
      return { ...(pickerConfigFrom(p.dateTime) || {}), is12Hour: isTwelveHour(p.dateTime) };
    },

    /**
     * The spelling of a typed date the picker reads as the day it names, or null when the text is left
     * to the picker as typed: 06.09.2026 is 6 September whatever the instance Date pattern. A picker not
     * configured from that pattern (`configured` false) gets ISO. Applied to every date picker by the
     * change listener below.
     */
    readTypedDate(text, configured = true) {
      return readTypedDateFrom(configured ? patterns().date : null, text);
    },

    /**
     * The { is12Hour } configuration a Harmonia time picker takes, from the instance Timestamp pattern.
     * Without it the picker shows the clock of the page's language, whatever the instance prints times in.
     */
    timePickerConfig() {
      return { is12Hour: isTwelveHour(patterns().dateTime) };
    },

    /**
     * Convert a date/datetime value to the FIXED shape an HTML <input> requires — NOT pattern-driven.
     * `widget` is one of DATE, DATETIME-LOCAL, TIME, MONTH, WEEK (case-insensitive). Empty -> ''.
     * An input holds a LOCAL wall clock, so an offset-carrying string is converted to the viewer's zone.
     * MONTH (YYYY-MM) and WEEK (YYYY-Www) are stored as plain strings, so they slice through unchanged.
     */
    toDateInput(value, widget) {
      if (value === null || value === undefined || value === '') return '';
      const w = String(widget || 'DATE').toUpperCase();
      // WEEK (YYYY-Www) has no calendar-date form, so it is always a stored string.
      if (w === 'WEEK') return String(value).slice(0, 8);
      let y, mo = 1, da = 1, h = 0, mi = 0;
      if (Array.isArray(value)) {
        y = value[0]; mo = value[1] || 1; da = value[2] || 1; h = value[3] || 0; mi = value[4] || 0;
      } else if (typeof value === 'number') {
        const d = new Date(value < 1e11 ? value * 1000 : value);
        if (isNaN(d.getTime())) return '';
        y = d.getFullYear(); mo = d.getMonth() + 1; da = d.getDate(); h = d.getHours(); mi = d.getMinutes();
      } else if (ZONED.test(String(value))) {
        // An offset-carrying string is an instant, and an <input> holds a LOCAL wall clock: slicing the
        // raw string would seed the field with the offset's clock, which toPayload then reads back as a
        // different instant. Derive the local components instead, as the number branch above does.
        const d = new Date(String(value));
        if (isNaN(d.getTime())) return '';
        y = d.getFullYear(); mo = d.getMonth() + 1; da = d.getDate(); h = d.getHours(); mi = d.getMinutes();
      } else {
        // A backend/user string may separate date and time with a space ("2026-08-10 12:30:00");
        // normalize to the ISO 'T' so the slice below yields a value the datetime input (and the
        // picker's 'T'-splitting seed logic) accepts.
        const s = isoT(String(value));
        switch (w) {
          case 'DATETIME-LOCAL': return s.slice(0, 16);
          case 'TIME': return s.slice(0, 5);
          case 'MONTH': return s.slice(0, 7);
          default: return s.slice(0, 10);
        }
      }
      const date = y + '-' + pad(mo) + '-' + pad(da);
      switch (w) {
        case 'DATETIME-LOCAL': return date + 'T' + pad(h) + ':' + pad(mi);
        case 'TIME': return pad(h) + ':' + pad(mi);
        case 'MONTH': return y + '-' + pad(mo);
        default: return date;
      }
    },

    /**
     * Inverse of toDateInput: convert an HTML <input> value to the payload value the backend expects.
     * DATE / DATETIME-LOCAL -> a full ISO instant (…Z) so a Jackson java.time.* field binds;
     * TIME / MONTH / WEEK -> pass through unchanged (they are stored as plain strings, not instants);
     * empty -> null. An unparseable value is returned unchanged.
     * `widget` is one of DATE, DATETIME-LOCAL, TIME, MONTH, WEEK (case-insensitive).
     */
    toPayload(value, widget) {
      if (value === null || value === undefined || value === '') return null;
      const w = String(widget || 'DATE').toUpperCase();
      if (w === 'TIME' || w === 'MONTH' || w === 'WEEK') return value;
      // Normalize a space-separated date-time before parsing: WebKit's new Date() rejects
      // "2026-08-10 12:30" (a shape a user can type), which would pass the raw string through.
      const d = new Date(typeof value === 'string' ? isoT(value) : value);
      return isNaN(d.getTime()) ? value : d.toISOString();
    },

    /**
     * The date, month and week pickers of the page that show a text they refused (#9645). Such a
     * picker marks its input and leaves the model on the value it held BEFORE, so whatever sends the
     * model on - a save, a filter, a task's completion - asks here first and stops: the user sees the
     * refused text, not that value. A picker takes part by naming the model it writes to,
     * `data-picker="<buffer>.<field>"`, and its label, `data-picker-label`; `buffer` picks the ones of
     * one form or dialog. A disabled input is the user's no longer, and is left out; so is one marked for
     * a value the page's code set, see refusedTexts.
     * Answers [{ field, picker, input, hint, message }]: `hint` is the picker's own refusal ("Enter the
     * date as dd.mm.yyyy."), `message` the same naming the field, for a place that is not beside it.
     */
    refusedPickers(buffer) {
      const prefix = buffer + '.';
      const refused = [];
      for (const picker of document.querySelectorAll('[data-picker]')) {
        const name = picker.getAttribute('data-picker');
        const input = picker.querySelector('input');
        if (!name.startsWith(prefix) || !input || !input.willValidate) continue;
        if (!input.validity.customError || input.value.trim() === '' || refusedTexts.get(input) !== input.value) continue;
        const field = name.slice(prefix.length);
        const hint = input.validationMessage;
        refused.push({ field, picker, input, hint,
          message: window.T('application-core:shell.format.refused', '{{field}}: {{hint}}',
            { field: picker.getAttribute('data-picker-label') || field, hint }) });
      }
      return refused;
    },

    /**
     * Hands a picker the text being typed into it. It reads the text on `change`, which the browser
     * fires as the field is left, so a keyboard shortcut would act on the value from before the typing.
     */
    takeTypedText() {
      const input = document.activeElement;
      if (!input || !input.closest('[data-picker]')) return;
      input.blur();
      input.focus();
    },
  };

  window.HarmoniaFormat = HarmoniaFormat;

  // The picker reads typed text on its input's `change`. This CAPTURE listener on the document runs
  // before that, on every date picker of the page, the table-cell variant included; a date-time picker
  // takes no typed text. A page generated before #7083 has a popup without a configuration, which reads
  // the page language's order, not the pattern's; a popup configured by its own page keeps its reading.
  if (typeof document !== 'undefined' && document.addEventListener) {
    document.addEventListener('change', (event) => {
      const input = event.target;
      if (!event.isTrusted || !input || input.tagName !== 'INPUT') return;
      const picker = input.closest('[x-h-date-picker], [x-h-date-picker\\.table]');
      const popup = picker && picker.querySelector('[x-h-date-picker-popup]');
      if (!popup) return;
      const config = popup.getAttribute('x-h-date-picker-popup');
      if (config && !config.includes('HarmoniaFormat.pickerConfig(')) return;
      const respelled = HarmoniaFormat.readTypedDate(input.value, !!config);
      if (respelled !== null) input.value = respelled;
    }, true);
  }

  // The Region & Language editing surface. Values mirror localStorage; a change persists and reloads
  // (like the language flag) so every already-rendered cell re-formats. Absent Alpine (standalone
  // form iframe) the store is simply never registered — the pure helpers above still work.
  if (typeof document !== 'undefined' && document.addEventListener) {
    document.addEventListener('alpine:init', () => {
      Alpine.store('formats', {
        date: DEFAULTS.date,
        dateTime: DEFAULTS.dateTime,
        number: DEFAULTS.number,

        init() {
          const d = readKey('date'); if (d) this.date = d;
          const dt = readKey('dateTime'); if (dt) this.dateTime = dt;
          const n = readKey('number'); if (n) this.number = n;
        },

        defaults() {
          return { ...DEFAULTS };
        },

        // Persist the three edited patterns (blank -> the instance default) and reload once so every
        // already-rendered cell re-formats at once — the same reload-to-apply the language flag uses.
        apply() {
          Object.keys(KEYS).forEach((k) => {
            const value = (this[k] || '').trim() || DEFAULTS[k];
            this[k] = value;
            try { localStorage.setItem(KEYS[k], value); } catch (e) { /* storage unavailable */ }
          });
          window.location.reload();
        },

        // Restore all three to the instance defaults.
        reset() {
          Object.keys(KEYS).forEach((k) => {
            this[k] = DEFAULTS[k];
            try { localStorage.removeItem(KEYS[k]); } catch (e) { /* storage unavailable */ }
          });
          window.location.reload();
        },
      });
    }, { once: true });
  }
})();
