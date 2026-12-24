/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.db;

import java.util.Locale;

/**
 * The intent field's {@code normalize:} step (issue #7726): what a string value becomes before it
 * is validated and stored. A pasted {@code +359 898 123 456} is stored as {@code +359898123456}, so
 * a {@code pattern:} can demand the canonical form without refusing the way people actually type
 * it.
 *
 * <p>
 * The generated repository applies it on every create and update, and the generated controllers
 * before their checks, so the value a {@code pattern:} or a {@code checks:} rule reads is the value
 * that is stored. The transforms run in one fixed order whatever order the intent lists them in:
 * trim, then strip, then the phone prefix (issue #8920), then the case fold, then
 * {@code emptyToNull} (issue #8492).
 */
public final class Normalize {

    private Normalize() {}

    /**
     * Normalizes one value.
     *
     * @param value the submitted value, may be null
     * @param trim whether leading and trailing whitespace is removed
     * @param strip the characters removed wherever they occur, null or empty for none
     * @param caseFold {@code upper}, {@code lower}, or null for none
     * @return the normalized value, or null for a null value
     */
    public static String apply(String value, boolean trim, String strip, String caseFold) {
        return apply(value, trim, strip, caseFold, false);
    }

    /**
     * Normalizes one value, and with {@code emptyToNull} stores a blank result as null (issue #8492): a
     * unique key ignores nulls, so records without a value no longer collide on an empty string.
     *
     * @param value the submitted value, may be null
     * @param trim whether leading and trailing whitespace is removed
     * @param strip the characters removed wherever they occur, null or empty for none
     * @param caseFold {@code upper}, {@code lower}, or null for none
     * @param emptyToNull whether a result that {@link #isBlank} becomes null, applied last
     * @return the normalized value, or null for a null value or a blank result under
     *         {@code emptyToNull}
     */
    public static String apply(String value, boolean trim, String strip, String caseFold, boolean emptyToNull) {
        return apply(value, trim, strip, caseFold, emptyToNull, null);
    }

    /**
     * Normalizes one value, and with a dial prefix rewrites a phone number to its international form
     * (issue #8920), after the strip: {@code 00<digits>} becomes {@code +<digits>}, a national
     * {@code 0<digits>} becomes {@code <dialPrefix><digits>}. Anything else - already {@code +...}, no
     * leading {@code 0}, empty - is left as it is, for a {@code pattern:} to judge.
     *
     * @param value the submitted value, may be null
     * @param trim whether leading and trailing whitespace is removed
     * @param strip the characters removed wherever they occur, null or empty for none
     * @param caseFold {@code upper}, {@code lower}, or null for none
     * @param emptyToNull whether a result that {@link #isBlank} becomes null, applied last
     * @param dialPrefix the prefix a national number gets, such as {@code +359}, or null for no rewrite
     * @return the normalized value, or null for a null value or a blank result under
     *         {@code emptyToNull}
     */
    public static String apply(String value, boolean trim, String strip, String caseFold, boolean emptyToNull, String dialPrefix) {
        if (value == null) {
            return null;
        }
        String result = trim ? value.trim() : value;
        if (strip != null && !strip.isEmpty()) {
            StringBuilder kept = new StringBuilder(result.length());
            result.codePoints()
                  .filter(codePoint -> strip.indexOf(codePoint) < 0)
                  .forEach(kept::appendCodePoint);
            result = kept.toString();
        }
        if (dialPrefix != null && !dialPrefix.isEmpty()) {
            if (result.startsWith("00")) {
                result = "+" + result.substring(2);
            } else if (result.startsWith("0")) {
                result = dialPrefix + result.substring(1);
            }
        }
        if ("upper".equals(caseFold)) {
            result = result.toUpperCase(Locale.ROOT);
        } else if ("lower".equals(caseFold)) {
            result = result.toLowerCase(Locale.ROOT);
        }
        return emptyToNull && isBlank(result) ? null : result;
    }

    /**
     * Removes a text value's leading and trailing blank characters (issue #8110): whitespace, and also
     * the Unicode space separators {@link String#strip()} keeps (U+00A0, U+2007, U+202F) and the
     * zero-width characters U+200B..U+200D and U+FEFF. A value made only of them becomes empty.
     *
     * @param value the value, may be null
     * @return the value without its blank edges, or null for a null value
     */
    public static String trim(String value) {
        if (value == null) {
            return null;
        }
        int start = 0;
        int end = value.length();
        while (start < end && isBlankChar(value.charAt(start))) {
            start++;
        }
        while (end > start && isBlankChar(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    /**
     * Whether a text value is no value: null, or made only of the blank characters {@link #trim}
     * removes - so a no-break or a zero-width space alone is as missing as spaces are.
     *
     * @param value the value, may be null
     * @return true when the value is null or blank
     */
    public static boolean isBlank(String value) {
        return value == null || trim(value).isEmpty();
    }

    private static boolean isBlankChar(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || (c >= 0x200B && c <= 0x200D) || c == 0xFEFF;
    }
}
