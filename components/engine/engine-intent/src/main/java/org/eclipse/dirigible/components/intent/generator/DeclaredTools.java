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
 * name, title and description (dirigible #9351), and the roles that may call it (dirigible #9805) -
 * the {@code @Roles} of the tool's own operation, or the class's when the operation carries none,
 * as the dispatcher reads them.
 *
 * <p>
 * The application offers what the class's annotations say, not what the intent says, so a Generate
 * that leaves the class alone still has to tell the developer when the two differ. The source is
 * read as text - the class may not compile yet, and nothing here loads it. A name, a title or a
 * description that is not written as string literals (a constant, a method call) is not read, and
 * is answered as {@code null}: unknown, never a difference. Roles are read the same way. Comments
 * are not code: an annotation written inside one declares nothing.
 */
final class DeclaredTools {

    private static final Pattern TOOL_ANNOTATION = Pattern.compile("@(?:[\\w.]+\\.)?Tool\\s*\\(");

    /** {@code @Roles}, with or without arguments; the look-ahead keeps {@code @RolesAllowed} out. */
    private static final Pattern ROLES_ANNOTATION = Pattern.compile("@(?:[\\w.]+\\.)?Roles(?![\\w$.])\\s*(\\()?");

    private static final String TEXT_BLOCK = "\"\"\"";

    /**
     * One {@code @Tool} annotation.
     *
     * @param name the name it declares, {@code null} when it declares none or one that is not a literal
     * @param title the title it declares, empty when it declares none, {@code null} when it is not a
     *        literal
     * @param description the description it declares, {@code null} when it is not a literal
     * @param roles the roles that may call the operation carrying it - empty when neither the operation
     *        nor the class restricts it, {@code null} when they are not written as string literals
     */
    record Declared(String name, String title, String description, List<String> roles) {
    }

    private DeclaredTools() {}

    /**
     * Reads every {@code @Tool} annotation of a Java source.
     *
     * @param source the source
     * @return the annotations, in the order they are written
     */
    static List<Declared> read(String source) {
        String code = withoutComments(source);
        List<Declared> declared = new ArrayList<>();
        Matcher annotations = TOOL_ANNOTATION.matcher(code);
        while (annotations.find()) {
            int close = closing(code, annotations.end());
            if (close < 0) {
                break;
            }
            declared.add(declared(code.substring(annotations.end(), close), rolesOf(code, annotations.start(), close)));
        }
        return declared;
    }

    private static Declared declared(String arguments, List<String> roles) {
        String name = null;
        String title = "";
        String description = null;
        for (String argument : split(arguments, ',')) {
            int equals = assignment(argument);
            String key = equals < 0 ? "value"
                    : argument.substring(0, equals)
                              .trim();
            String value = text(equals < 0 ? argument : argument.substring(equals + 1));
            if ("name".equals(key)) {
                name = value;
            } else if ("title".equals(key)) {
                // a unicode escape is the compiler's to translate, before any literal is read: not compared
                title = argument.contains("\\u") ? null : value;
            } else if ("value".equals(key)) {
                description = value;
            }
        }
        return new Declared(name, title, description, roles);
    }

    /**
     * The roles that may call the operation whose {@code @Tool} stands at {@code tool}: its own
     * {@code @Roles}, which overrides the class's even when it lists nobody, else the class's.
     */
    private static List<String> rolesOf(String code, int tool, int toolClose) {
        Roles own = roles(code, declarationStart(code, tool), declarationEnd(code, toolClose + 1));
        if (own.present()) {
            return own.names();
        }
        int typeBody = enclosingBody(code, tool);
        return typeBody < 0 ? List.of() : roles(code, declarationStart(code, typeBody), typeBody).names();
    }

    /**
     * Where the body of the type that declares the operation at {@code position} opens: the innermost
     * brace still open there, outside every literal and every annotation's arguments; -1 without one.
     * The dispatcher reads the roles of that type only - never an enclosing type's, never a sibling's.
     */
    private static int enclosingBody(String code, int position) {
        java.util.Deque<Integer> open = new java.util.ArrayDeque<>();
        int depth = 0;
        int index = 0;
        while (index < position) {
            char character = code.charAt(index);
            if (character == '"') {
                index = afterLiteral(code, index);
                continue;
            }
            if (character == '\'') {
                index = afterCharacter(code, index);
                continue;
            }
            if (character == '(') {
                depth++;
            } else if (character == ')') {
                depth--;
            } else if (depth == 0 && character == '{') {
                open.push(index);
            } else if (depth == 0 && character == '}' && !open.isEmpty()) {
                open.pop();
            }
            index++;
        }
        return open.isEmpty() ? -1 : open.peek();
    }

    /**
     * A {@code @Roles} annotation of one declaration.
     *
     * @param present whether the declaration carries the annotation
     * @param names the roles it lists - empty without the annotation, {@code null} when not literals
     */
    private record Roles(boolean present, List<String> names) {
    }

    private static Roles roles(String code, int from, int to) {
        Matcher annotation = ROLES_ANNOTATION.matcher(code)
                                             .region(from, to);
        while (annotation.find()) {
            if (insideLiteral(code, from, annotation.start())) {
                continue;
            }
            if (annotation.group(1) == null) {
                return new Roles(true, List.of());
            }
            int close = closing(code, annotation.end());
            return new Roles(true, close < 0 ? null : roleNames(code.substring(annotation.end(), close)));
        }
        return new Roles(false, List.of());
    }

    /**
     * The roles an annotation's arguments list: {@code "A"}, {@code {"A", "B"}} or {@code value = ...}.
     */
    private static List<String> roleNames(String arguments) {
        String value = arguments.trim();
        int equals = assignment(value);
        if (equals >= 0) {
            if (!"value".equals(value.substring(0, equals)
                                     .trim())) {
                return null;
            }
            value = value.substring(equals + 1)
                         .trim();
        }
        if (value.startsWith("{") && value.endsWith("}")) {
            value = value.substring(1, value.length() - 1);
        }
        List<String> names = new ArrayList<>();
        if (value.isBlank()) {
            return names;
        }
        for (String element : split(value, ',')) {
            if (element.isBlank()) {
                // the trailing comma an array initializer may end with
                continue;
            }
            // a unicode escape is the compiler's to translate, before any literal is read: not compared
            String name = element.contains("\\u") ? null : text(element);
            if (name == null) {
                return null;
            }
            names.add(name);
        }
        return names;
    }

    /** Whether {@code position} stands inside a string literal that opens at or after {@code from}. */
    private static boolean insideLiteral(String code, int from, int position) {
        int index = from;
        while (index < position) {
            if (code.charAt(index) == '"') {
                index = afterLiteral(code, index);
                if (index > position) {
                    return true;
                }
            } else {
                index++;
            }
        }
        return false;
    }

    /**
     * Where the declaration that carries the annotation at {@code position} begins: after the last
     * {@code ;} or brace before it that stands outside every literal and every annotation's arguments.
     */
    private static int declarationStart(String code, int position) {
        int start = 0;
        int depth = 0;
        int index = 0;
        while (index < position) {
            char character = code.charAt(index);
            if (character == '"') {
                index = afterLiteral(code, index);
                continue;
            }
            if (character == '\'') {
                index = afterCharacter(code, index);
                continue;
            }
            if (character == '(') {
                depth++;
            } else if (character == ')') {
                depth--;
            } else if (depth == 0 && (character == ';' || character == '{' || character == '}')) {
                start = index + 1;
            }
            index++;
        }
        return start;
    }

    /**
     * Where the declaration running through {@code from} ends: at its body's opening brace or its
     * {@code ;}, outside every literal and every annotation's arguments; the source's end without one.
     */
    private static int declarationEnd(String code, int from) {
        int depth = 0;
        int index = from;
        while (index < code.length()) {
            char character = code.charAt(index);
            if (character == '"') {
                index = afterLiteral(code, index);
                continue;
            }
            if (character == '\'') {
                index = afterCharacter(code, index);
                continue;
            }
            if (character == '(') {
                depth++;
            } else if (character == ')') {
                depth--;
            } else if (depth == 0 && (character == '{' || character == ';')) {
                return index;
            }
            index++;
        }
        return code.length();
    }

    /** The index after the character literal that opens at {@code quote}. */
    private static int afterCharacter(String code, int quote) {
        int index = quote + 1;
        while (index < code.length()) {
            char character = code.charAt(index);
            if (character == '\\') {
                index += 2;
            } else if (character == '\'') {
                return index + 1;
            } else {
                index++;
            }
        }
        return code.length();
    }

    /**
     * The source with every comment blanked, each character of one replaced by a space so that every
     * position still names the same place. A comment marker inside a string literal is text.
     */
    private static String withoutComments(String source) {
        StringBuilder code = new StringBuilder(source);
        int index = 0;
        while (index < source.length()) {
            char character = source.charAt(index);
            if (character == '"') {
                index = afterLiteral(source, index);
            } else if (character == '\'') {
                index = afterCharacter(source, index);
            } else if (source.startsWith("//", index)) {
                int end = source.indexOf('\n', index);
                end = end < 0 ? source.length() : end;
                blank(code, index, end);
                index = end;
            } else if (source.startsWith("/*", index)) {
                int end = source.indexOf("*/", index + 2);
                end = end < 0 ? source.length() : end + 2;
                blank(code, index, end);
                index = end;
            } else {
                index++;
            }
        }
        return code.toString();
    }

    private static void blank(StringBuilder code, int from, int to) {
        for (int index = from; index < to; index++) {
            if (code.charAt(index) != '\n') {
                code.setCharAt(index, ' ');
            }
        }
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
