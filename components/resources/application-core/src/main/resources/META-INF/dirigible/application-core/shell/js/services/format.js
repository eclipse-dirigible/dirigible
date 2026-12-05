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
 * an m/d/yyyy field being a valid 9 June. A value typed in any OTHER shape the picker hands to the
 * browser's Date constructor, which reads it month first whatever the pattern, so HarmoniaFormat.
 * readTypedDate() reads it ahead of the picker: day first when dotted, refused when ambiguous. The MODEL behind those inputs stays ISO regardless, which is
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

  // The display formats a user picks from (#9176): one convention for dates (the Date and the Timestamp
  // pattern together) and one for numbers, each well known in Europe or the USA. ISO is the default, so
  // nothing changes for a user who never picks. The stored values stay the patterns.
  const PRESETS = {
    dates: {
      iso: { date: DEFAULTS.date, dateTime: DEFAULTS.dateTime },
      europe: { date: 'dd.MM.yyyy', dateTime: 'dd.MM.yyyy HH:mm:ss' },
      usa: { date: 'MM/dd/yyyy', dateTime: 'MM/dd/yyyy h:mm:ss a' },
    },
    numbers: {
      iso: DEFAULTS.number,
      europe: '#.##0,00',
      usa: '#,##0.00',
    },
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

  // The hour on a 12-hour clock: 0 and 12 read 12.
  const hour12 = (h) => (h % 12 === 0 ? 12 : h % 12);

  // Substitute DateTimeFormatter-style tokens (yyyy, yy, MM, M, dd, d, HH, H, hh, h, mm, ss, a) with the value's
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
    .replace(/hh/g, pad(hour12(c.h)))
    .replace(/h/g, hour12(c.h))
    .replace(/mm/g, pad(c.mi))
    .replace(/ss/g, pad(c.s))
    // last: the marker it writes ('AM' / 'PM') holds no token
    .replace(/a/g, c.h < 12 ? 'AM' : 'PM');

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
  // A finite number with a field pattern's decimals, in a Number pattern's separators.
  const formatNumber = (n, fieldPattern, numberPattern) => {
    const decimals = fieldDecimals(fieldPattern);
    const { groupSep, decimalSep } = separators(numberPattern);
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
  };

  // The preset a stored pattern belongs to: its own, else the closest one - a pattern typed before the
  // presets (#9176) reads as the convention it follows until the user picks one.
  const datesPresetOf = (datePattern) => {
    const p = String(datePattern);
    const own = Object.keys(PRESETS.dates).find((id) => PRESETS.dates[id].date === p);
    if (own) return own;
    if (/^M/.test(p)) return 'usa';
    return /^d/.test(p) ? 'europe' : 'iso';
  };
  const numbersPresetOf = (numberPattern) => {
    const p = String(numberPattern);
    const own = Object.keys(PRESETS.numbers).find((id) => PRESETS.numbers[id] === p);
    if (own) return own;
    const { groupSep, decimalSep } = separators(p);
    if (decimalSep === ',') return 'europe';
    return groupSep === ',' ? 'usa' : 'iso';
  };

  // What a preset looks like - the dropdowns name each option by its own example, so they need no words.
  const SAMPLE = { y: 2026, mo: 12, da: 5, h: 17, mi: 2, s: 31 };
  const datesExample = (id) => applyDatePattern(PRESETS.dates[id].dateTime, SAMPLE);
  const numbersExample = (id) => formatNumber(1234.56, '#,##0.00', PRESETS.numbers[id]);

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
  // "dd.MM.yyyy HH:mm:ss", "h:mm:ss a" of "MM/dd/yyyy h:mm:ss a"); a pattern without one shows the full time.
  const timePattern = () => {
    const p = patterns().dateTime;
    const hour = p.search(/[Hh]/);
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
  const ORDER_FIELDS = { Y: 'y', M: 'mo', D: 'da' };

  // Whether three digit runs fit the configured order the way the picker's own parser reads them: a
  // year of 2-4 digits, a month and a day of 1-2.
  const fitsOrder = (order, runs) => [...order].every((code, i) => (code === 'Y' ? runs[i].length >= 2 : runs[i].length <= 2));

  // Whether { y, mo, da } names a real day: the picker builds new Date(y, mo - 1, da), which rolls
  // 31.02 over into March instead of refusing it.
  const realDay = (c) => {
    const d = new Date(c.y, c.mo - 1, c.da);
    return d.getFullYear() === c.y && d.getMonth() === c.mo - 1 && d.getDate() === c.da;
  };

  // What a typed date reads as, where the picker would otherwise guess. The picker parses a value only
  // in its configured shape; anything else goes to the browser's Date constructor, which reads
  // 06.09.2026 month first - 9 June, silently, under the default ISO pattern. So, ahead of the picker:
  // a value in the configured shape is left to it (null); a year-first value is unambiguous; a dotted
  // one is day first, the order a dot implies; any other numeric value names no order and is refused,
  // as is a day that does not exist. A recognised value comes back spelled in the instance pattern,
  // which the picker then reads as configured. Without a picker configuration (a pattern the picker
  // cannot take) only the unambiguous readings apply, spelled ISO, which the picker always accepts.
  const readTypedDateFrom = (pattern, text) => {
    const m = TYPED_DATE.exec(String(text === null || text === undefined ? '' : text).trim());
    if (!m) return null;
    const runs = [m[1], m[3], m[4]];
    const separator = m[2];
    const config = pickerConfigFrom(pattern);
    const year = (run) => (run.length <= 2 ? 2000 + +run : +run);
    let c;
    if (config && separator === config.delimiter && fitsOrder(config.order, runs)) {
      c = {};
      [...config.order].forEach((code, i) => { c[ORDER_FIELDS[code]] = code === 'Y' ? year(runs[i]) : +runs[i]; });
      return realDay(c) ? null : { refused: true };
    }
    if (runs[0].length === 4 && runs[2].length <= 2) {
      c = { y: +runs[0], mo: +runs[1], da: +runs[2] };
    } else if (separator === '.' && runs[0].length <= 2 && (runs[2].length === 2 || runs[2].length === 4)) {
      c = { y: year(runs[2]), mo: +runs[1], da: +runs[0] };
    } else {
      return config ? { refused: true } : null;
    }
    if (!realDay(c)) return { refused: true };
    return { value: applyDatePattern(config ? pattern : DEFAULTS.date, { ...c, h: 0, mi: 0, s: 0 }) };
  };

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
      return formatNumber(n, fieldPattern, patterns().number);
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
     * derived from the instance Date (or Timestamp) pattern. `kind` is 'date' (default) or 'dateTime';
     * only the date half of a Timestamp pattern is described, the time segments being the picker's own.
     * A pattern the picker cannot be configured from yields an empty config (its locale default).
     */
    pickerConfig(kind) {
      const p = patterns();
      return pickerConfigFrom(kind === 'dateTime' ? p.dateTime : p.date) || {};
    },

    /**
     * How a date typed into a picker is read against the instance Date pattern, ahead of the picker:
     * null when the picker reads it correctly itself (the configured shape, or not a numeric date at
     * all), { value } with the same day spelled in the instance pattern (06.09.2026 is 6 September),
     * or { refused: true } when the value names no unambiguous day (6/9/2026 under a year-first pattern,
     * 31.02.2026). Applied to every picker input by the change guard below.
     */
    readTypedDate(text) {
      return readTypedDateFrom(patterns().date, text);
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
  };

  window.HarmoniaFormat = HarmoniaFormat;

  // The date picker parses what was typed on the input's own `change`. This document-level CAPTURE
  // listener runs before it, on every picker of the page (generated views are fragments of this
  // document): a recognised value is respelled in the instance pattern for the picker to read, and a
  // refused one stops the event short of the picker and the model, flagged the way the picker flags a
  // value it cannot parse. The date-time picker types in segments, so it never sees free text.
  if (typeof document !== 'undefined' && document.addEventListener) {
    document.addEventListener('change', (event) => {
      const input = event.target;
      if (!event.isTrusted || !input || input.tagName !== 'INPUT' || !input.closest || !input.closest('[x-h-date-picker]')) return;
      const read = HarmoniaFormat.readTypedDate(input.value);
      if (!read) return;
      if (read.refused) {
        event.stopPropagation();
        // The browser's own bubble reads it, so it is translated like any other message (#8778); a task
        // form generated before #6706 loads this file without T (see documentNumber), and keeps the English
        // sentence.
        const hint = { pattern: HarmoniaFormat.dateHint() };
        input.setCustomValidity(typeof window.T === 'function'
          ? window.T('application-core:shell.format.dateHint', 'Enter the date as {{pattern}}.', hint)
          : 'Enter the date as ' + hint.pattern + '.');
        return;
      }
      input.value = read.value;
    }, true);
  }

  // The Region & Language editing surface. Values mirror localStorage; a change persists and reloads
  // (like the language flag) so every already-rendered cell re-formats. Absent Alpine (standalone
  // form iframe) the store is simply never registered — the pure helpers above still work.
  if (typeof document !== 'undefined' && document.addEventListener) {
    document.addEventListener('alpine:init', () => {
      Alpine.store('formats', {
        // The stored patterns. A Settings page generated before the presets (#9176) still edits these
        // three directly, so they stay the store's state and apply() persists them, as it always did.
        date: DEFAULTS.date,
        dateTime: DEFAULTS.dateTime,
        number: DEFAULTS.number,

        init() {
          const d = readKey('date'); if (d) this.date = d;
          const dt = readKey('dateTime'); if (dt) this.dateTime = dt;
          const n = readKey('number'); if (n) this.number = n;
        },

        // The preset the dates read in (Date + Timestamp together). Picking one takes effect at once,
        // as picking a language does - only a real change does: a select writing back the value it shows
        // must not reload the page.
        get dates() { return datesPresetOf(this.date); },
        set dates(id) {
          const preset = PRESETS.dates[id];
          if (!preset || (this.date === preset.date && this.dateTime === preset.dateTime)) return;
          this.date = preset.date;
          this.dateTime = preset.dateTime;
          this.apply();
        },

        // The preset the numbers read in; picking one takes effect at once, as for the dates.
        get numbers() { return numbersPresetOf(this.number); },
        set numbers(id) {
          const pattern = PRESETS.numbers[id];
          if (!pattern || this.number === pattern) return;
          this.number = pattern;
          this.apply();
        },

        // Each preset named by its own example, so the options need no words.
        dateOptions() {
          return Object.keys(PRESETS.dates).map((id) => ({ value: id, text: datesExample(id) }));
        },

        numberOptions() {
          return Object.keys(PRESETS.numbers).map((id) => ({ value: id, text: numbersExample(id) }));
        },

        defaults() {
          return { ...DEFAULTS };
        },

        // Persist the three patterns (blank -> the instance default) and reload once so every
        // already-rendered cell re-formats at once — the same reload-to-apply the language flag uses. A
        // preset picked applies itself; a Settings page generated before the presets calls this from its
        // Apply button, and reset() from its Reset one.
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
