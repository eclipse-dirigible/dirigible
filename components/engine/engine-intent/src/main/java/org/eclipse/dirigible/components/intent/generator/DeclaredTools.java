/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The tools a hand-written class declares, read from its source: each {@code @Tool} annotation's
 * name and description (dirigible #9351).
 *
 * <p>
 * The application offers what the class's annotations say, not what the intent says, so a Generate
 * that leaves the class alone still has to tell the developer when the two differ. The source is
 * read as text - the class may not compile yet, and nothing here loads it. A name or a description
 * that is not written as string literals (a constant, a method call) is not read, and is answered
 * as {@code null}: unknown, never a difference.
 */
final class DeclaredTools {

    private static final Pattern TOOL_ANNOTATION = Pattern.compile("@(?:[\\w.]+\\.)?Tool\\s*\\(");

    private static final String TEXT_BLOCK = "\"\"\"";

    /**
     * One {@code @Tool} annotation.
     *
     * @param name the name it declares, {@code null} when it declares none or one that is not a literal
     * @param description the description it declares, {@code null} when it is not a literal
     */
    record Declared(String name, String description) {
    }

    private DeclaredTools() {}

    /**
     * Reads every {@code @Tool} annotation of a Java source.
     *
     * @param source the source
     * @return the annotations, in the order they are written
     */
    static List<Declared> read(String source) {
        List<Declared> declared = new ArrayList<>();
        Matcher annotations = TOOL_ANNOTATION.matcher(source);
        while (annotations.find()) {
            int close = closing(source, annotations.end());
            if (close < 0) {
                break;
            }
            declared.add(declared(source.substring(annotations.end(), close)));
        }
        return declared;
    }

    private static Declared declared(String arguments) {
        String name = null;
        String description = null;
        for (String argument : split(arguments, ',')) {
            int equals = assignment(argument);
            String key = equals < 0 ? "value"
                    : argument.substring(0, equals)
                              .trim();
            String value = text(equals < 0 ? argument : argument.substring(equals + 1));
            if ("name".equals(key)) {
                name = value;
            } else if ("value".equals(key)) {
                description = value;
            }
        }
        return new Declared(name, description);
    }

    /** Where an {@code attribute = value} argument has its {@code =}; -1 for the bare value. */
    private static int assignment(String argument) {
        int index = 0;
        while (index < argument.length() && Character.isWhitespace(argument.charAt(index))) {
            index++;
        }
        int start = index;
        while (index < argument.length() && Character.isJavaIdentifierPart(argument.charAt(index))) {
            index++;
        }
        if (index == start) {
            return -1;
        }
        while (index < argument.length() && Character.isWhitespace(argument.charAt(index))) {
            index++;
        }
        return index < argument.length() && argument.charAt(index) == '=' ? index : -1;
    }

    /**
     * The text of an expression made of string literals joined by {@code +}; {@code null} otherwise.
     */
    private static String text(String expression) {
        StringBuilder text = new StringBuilder();
        for (String part : split(expression, '+')) {
            String literal = part.trim();
            if (literal.length() >= 2 * TEXT_BLOCK.length() && literal.startsWith(TEXT_BLOCK) && literal.endsWith(TEXT_BLOCK)) {
                String block = literal.substring(TEXT_BLOCK.length(), literal.length() - TEXT_BLOCK.length());
                int firstLine = block.indexOf('\n');
                if (firstLine < 0) {
                    return null;
                }
                text.append(translate(block.substring(firstLine + 1)
                                           .stripIndent()));
            } else if (literal.length() >= 2 && literal.startsWith("\"") && literal.endsWith("\"")) {
                text.append(translate(literal.substring(1, literal.length() - 1)));
            } else {
                return null;
            }
        }
        return text.toString();
    }

    private static String translate(String escaped) {
        try {
            return escaped.translateEscapes();
        } catch (IllegalArgumentException malformed) {
            // an escape the compiler would refuse: the text is kept as written, and still compared
            return escaped;
        }
    }

    /** Splits at a separator that stands outside every string literal and every bracket. */
    private static List<String> split(String text, char separator) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        int index = 0;
        while (index < text.length()) {
            char character = text.charAt(index);
            if (character == '"') {
                index = afterLiteral(text, index);
                continue;
            }
            if (character == '(' || character == '{' || character == '[') {
                depth++;
            } else if (character == ')' || character == '}' || character == ']') {
                depth--;
            } else if (character == separator && depth == 0) {
                parts.add(text.substring(start, index));
                start = index + 1;
            }
            index++;
        }
        parts.add(text.substring(start));
        return parts;
    }

    /** The index of the parenthesis closing the one before {@code from}; -1 when none does. */
    private static int closing(String source, int from) {
        int depth = 1;
        int index = from;
        while (index < source.length()) {
            char character = source.charAt(index);
            if (character == '"') {
                index = afterLiteral(source, index);
                continue;
            }
            if (character == '(') {
                depth++;
            } else if (character == ')' && --depth == 0) {
                return index;
            }
            index++;
        }
        return -1;
    }

    /** The index after the string literal or text block that opens at {@code quote}. */
    private static int afterLiteral(String text, int quote) {
        boolean block = text.startsWith(TEXT_BLOCK, quote);
        int index = quote + (block ? TEXT_BLOCK.length() : 1);
        while (index < text.length()) {
            char character = text.charAt(index);
            if (character == '\\') {
                index += 2;
            } else if (block && text.startsWith(TEXT_BLOCK, index)) {
                return index + TEXT_BLOCK.length();
            } else if (!block && character == '"') {
                return index + 1;
            } else {
                index++;
            }
        }
        return text.length();
    }
}
