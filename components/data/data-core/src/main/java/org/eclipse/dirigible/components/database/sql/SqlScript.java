/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.database.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A text of one or more SQL statements, cut into its statements. A delimiter ends a statement only
 * where it is code: in a text literal, a quoted name, a dollar-quoted body or a comment it is part
 * of what the author wrote (#9888).
 */
public final class SqlScript {

    /** Stands for a character of a literal or of a quoted name in {@link Statement#code}. */
    private static final char QUOTED = '\u0001';

    /** Stands for a character of a line that holds nothing but dashes, the procedure delimiter. */
    private static final char DASHES = '\u0002';

    /** The start of a dollar quote, bare or tagged. */
    private static final Pattern DOLLAR_QUOTE = Pattern.compile("\\$(?:[\\p{L}_][\\p{L}\\p{N}_]*)?\\$");

    private static final Pattern CREATE_PROCEDURE = Pattern.compile("CREATE PROCEDURE", Pattern.CASE_INSENSITIVE);

    /** The verbs no query starts with. */
    private static final Pattern CHANGE =
            Pattern.compile("\\s*(?:INSERT|UPDATE|DELETE|MERGE|REPLACE|UPSERT|CREATE|ALTER|DROP|TRUNCATE|GRANT|REVOKE)\\b.*",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** A common table expression that changes data, which PostgreSQL allows in front of a query. */
    private static final Pattern CHANGE_IN_WITH = Pattern.compile(
            "\\s*WITH\\b.*\\(\\s*(?:INSERT\\s+INTO|UPDATE|DELETE\\s+FROM|MERGE\\s+INTO)\\s.*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /**
     * One statement.
     *
     * @param sql the statement as written
     * @param code the same text with the comments blanked and the quoted parts masked, so that a word
     *        found in it is a word of the statement
     */
    public record Statement(String sql, String code) {

        /**
         * Whether the statement is by its own words one that changes data or structure. A statement this
         * says nothing about may still turn out not to be a query when the database runs it.
         *
         * @return true, if it is a changing statement
         */
        public boolean isChange() {
            return CHANGE.matcher(code)
                         .matches()
                    || CHANGE_IN_WITH.matcher(code)
                                     .matches();
        }
    }

    private SqlScript() {}

    /**
     * Cuts a text into its statements, by semicolons - or, where it creates a procedure, whose body has
     * semicolons of its own, by {@code --} with nothing after it on the line. A part with nothing but
     * white space and comments is not a statement.
     *
     * @param text the text
     * @return the statements, in their order
     */
    public static List<Statement> split(String text) {
        String code = mask(text);
        boolean procedure = CREATE_PROCEDURE.matcher(code)
                                            .find();
        char delimiter = procedure ? DASHES : ';';

        List<Statement> statements = new ArrayList<>();
        int start = 0;
        for (int i = 0; i <= code.length(); i++) {
            if (i == code.length() || code.charAt(i) == delimiter) {
                String part = code.substring(start, i)
                                  .replace(DASHES, ' ');
                if (!part.isBlank()) {
                    statements.add(new Statement(text.substring(start, i), part));
                }
                start = i + 1;
            }
        }
        return statements;
    }

    /** The text, character for character, with its comments blanked and its quoted parts masked. */
    private static String mask(String text) {
        StringBuilder code = new StringBuilder(text);
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            int end;
            char mask = QUOTED;
            if (c == '\'' || c == '"' || c == '`') {
                end = endOfQuoted(text, i, c == '\'' && isEscapeString(text, i));
            } else if (c == '$' && !isNamePart(text, i - 1)) {
                end = endOfDollarQuoted(text, i);
            } else if (text.startsWith("--", i)) {
                end = endOfLine(text, i);
                mask = text.substring(i, end)
                           .replace('-', ' ')
                           .isBlank() ? DASHES : ' ';
            } else if (text.startsWith("/*", i)) {
                end = endOfBlockComment(text, i);
                mask = ' ';
            } else {
                end = i;
            }
            if (end == i) {
                i++;
                continue;
            }
            for (; i < end; i++) {
                code.setCharAt(i, mask);
            }
        }
        return code.toString();
    }

    /**
     * A doubled quote inside the literal reads as the end of one and the start of the next, which cuts
     * at the same places. An unterminated literal runs to the end, for the database to refuse.
     */
    private static int endOfQuoted(String text, int start, boolean backslashEscapes) {
        char quote = text.charAt(start);
        for (int i = start + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && backslashEscapes) {
                i++;
            } else if (c == quote) {
                return i + 1;
            }
        }
        return text.length();
    }

    /** Whether the literal is PostgreSQL's {@code E'...'}, the one a backslash escapes a quote in. */
    private static boolean isEscapeString(String text, int quote) {
        return quote > 0 && (text.charAt(quote - 1) == 'E' || text.charAt(quote - 1) == 'e') && !isNamePart(text, quote - 2);
    }

    /** The end of the dollar-quoted body, or the start itself where the dollar opens none. */
    private static int endOfDollarQuoted(String text, int start) {
        Matcher opening = DOLLAR_QUOTE.matcher(text)
                                      .region(start, text.length());
        if (!opening.lookingAt()) {
            return start;
        }
        int closing = text.indexOf(opening.group(), opening.end());
        return closing < 0 ? start
                : closing + opening.group()
                                   .length();
    }

    private static int endOfLine(String text, int start) {
        int i = start;
        while (i < text.length() && text.charAt(i) != '\n' && text.charAt(i) != '\r') {
            i++;
        }
        return i;
    }

    /**
     * Block comments nest, as in the SQL standard. An unterminated one is left as code, so that the
     * database refuses it instead of the rest of the text being passed over in silence.
     */
    private static int endOfBlockComment(String text, int start) {
        int depth = 0;
        int i = start;
        while (i < text.length()) {
            if (text.startsWith("/*", i)) {
                depth++;
                i += 2;
            } else if (text.startsWith("*/", i)) {
                depth--;
                i += 2;
                if (depth == 0) {
                    return i;
                }
            } else {
                i++;
            }
        }
        return start;
    }

    private static boolean isNamePart(String text, int index) {
        return index >= 0 && (Character.isLetterOrDigit(text.charAt(index)) || text.charAt(index) == '_' || text.charAt(index) == '$');
    }

}
