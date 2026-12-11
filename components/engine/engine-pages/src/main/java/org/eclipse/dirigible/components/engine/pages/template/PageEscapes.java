/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages.template;

/**
 * The escaping of a value for the place of a page it is written into.
 *
 * <p>
 * Three places, three rules. Element text and a quoted attribute take {@link #html(String)}. A
 * script takes a value as a JavaScript literal, {@link #javaScriptString(String)}, and data as
 * JSON, {@link #scriptSafe(String)}. Both script forms are written so that they hold no character
 * HTML gives a meaning to: the same text is then right inside an attribute - an Alpine expression -
 * and inside a script element, and cannot end either of them.
 */
final class PageEscapes {

    private static final char LINE_SEPARATOR = (char) 0x2028;

    private static final char PARAGRAPH_SEPARATOR = (char) 0x2029;

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private PageEscapes() {}

    /**
     * Escapes a text for element content and for a quoted attribute.
     *
     * @param value the text
     * @return the text with {@code &}, {@code <}, {@code >} and both quotes as character references
     */
    static String html(String value) {
        StringBuilder escaped = null;
        for (int index = 0; index < value.length(); index++) {
            String reference = switch (value.charAt(index)) {
                case '&' -> "&amp;";
                case '<' -> "&lt;";
                case '>' -> "&gt;";
                case '"' -> "&quot;";
                case '\'' -> "&#39;";
                default -> null;
            };
            if (reference != null && escaped == null) {
                escaped = new StringBuilder(value.length() + 16).append(value, 0, index);
            }
            if (escaped != null) {
                if (reference == null) {
                    escaped.append(value.charAt(index));
                } else {
                    escaped.append(reference);
                }
            }
        }
        return escaped == null ? value : escaped.toString();
    }

    /**
     * Writes a text as a JavaScript string literal. The literal is a template literal, delimited by
     * backticks, with everything that could end it, start a substitution in it or mean something to
     * HTML written as a {@code \}{@code uXXXX} escape.
     *
     * @param value the text
     * @return the literal, delimiters included
     */
    static String javaScriptString(String value) {
        StringBuilder literal = new StringBuilder(value.length() + 16).append('`');
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (current == '\\') {
                literal.append("\\\\");
            } else if (current == '`' || current == '$' || isHtmlSignificant(current) || current == '"' || isLineBreak(current)
                    || current < ' ') {
                appendUnicodeEscape(literal, current);
            } else {
                literal.append(current);
            }
        }
        return literal.append('`')
                      .toString();
    }

    /**
     * Makes serialized JSON safe to write into a page. The characters replaced can only occur inside
     * JSON strings, where a {@code \}{@code uXXXX} escape means the same character, so the data is
     * unchanged.
     *
     * @param json the serialized JSON
     * @return the JSON without a character that could end a script element or an attribute's Alpine
     *         expression
     */
    static String scriptSafe(String json) {
        StringBuilder safe = null;
        for (int index = 0; index < json.length(); index++) {
            char current = json.charAt(index);
            boolean escape = isHtmlSignificant(current) || isLineBreak(current);
            if (escape && safe == null) {
                safe = new StringBuilder(json.length() + 16).append(json, 0, index);
            }
            if (safe != null) {
                if (escape) {
                    appendUnicodeEscape(safe, current);
                } else {
                    safe.append(current);
                }
            }
        }
        return safe == null ? json : safe.toString();
    }

    private static boolean isHtmlSignificant(char character) {
        return character == '<' || character == '>' || character == '&' || character == '\'';
    }

    /** The two characters that end a line in JavaScript source but not in JSON. */
    private static boolean isLineBreak(char character) {
        return character == LINE_SEPARATOR || character == PARAGRAPH_SEPARATOR;
    }

    private static void appendUnicodeEscape(StringBuilder target, char character) {
        target.append("\\u")
              .append(HEX[(character >> 12) & 0xF])
              .append(HEX[(character >> 8) & 0xF])
              .append(HEX[(character >> 4) & 0xF])
              .append(HEX[character & 0xF]);
    }
}
