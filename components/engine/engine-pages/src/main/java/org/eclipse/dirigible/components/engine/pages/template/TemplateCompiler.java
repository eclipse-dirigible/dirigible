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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.expression.Expression;

/**
 * Turns a page file into the tree it is rendered from. Everything that can be found wrong without
 * the page's data is found here: a block that is not closed, a tag in the wrong place, an
 * expression that does not parse, a path that leaves the project.
 */
final class TemplateCompiler {

    private static final String NAME = "[A-Za-z_][A-Za-z0-9_]*";

    private static final Pattern FOR_HEAD = Pattern.compile("(" + NAME + ")(?:\\s*,\\s*(" + NAME + "))?\\s+of\\s+(.+)", Pattern.DOTALL);

    private static final Pattern INCLUDE_HEAD = Pattern.compile("(['\"])(.+?)\\1(?:\\s+with\\s+(.+))?", Pattern.DOTALL);

    private static final Pattern PARAMETER = Pattern.compile("(" + NAME + ")\\s*=(?!=)\\s*(.+)", Pattern.DOTALL);

    private static final Pattern QUOTED_PATH = Pattern.compile("(['\"])(.+)\\1", Pattern.DOTALL);

    private static final Pattern SLOT_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_-]*");

    private static final String END = "end";

    private static final String ELSE = "else";

    private static final String ELSE_IF = "elseif";

    private final PageExpressions expressions;

    /**
     * Creates the compiler.
     *
     * @param expressions the parser of the page files' expressions
     */
    TemplateCompiler(PageExpressions expressions) {
        this.expressions = expressions;
    }

    /**
     * Compiles a page file.
     *
     * @param path the registry path of the file, for error messages
     * @param source the content of the file
     * @return the compiled file
     * @throws PageTemplateException when the file is not a well-formed page file
     */
    CompiledTemplate compile(String path, String source) {
        return new Parser(path, TemplateLexer.tokenize(path, source)).parse();
    }

    /** One compilation: a cursor over the tokens of one file. */
    private final class Parser {

        private final String path;

        private final List<Token> tokens;

        private final Map<String, List<Node>> blocks = new LinkedHashMap<>();

        private final Set<String> slots = new LinkedHashSet<>();

        private int position;

        private String layout;

        private int firstBlockLine;

        private Parser(String path, List<Token> tokens) {
            this.path = path;
            this.tokens = tokens;
        }

        private CompiledTemplate parse() {
            List<Node> body = nodes(true);
            if (position < tokens.size()) {
                Token.Tag stray = (Token.Tag) tokens.get(position);
                throw error(stray.line(), "[" + stray.keyword() + "] has no open block to belong to");
            }
            if (layout == null && !blocks.isEmpty()) {
                throw error(firstBlockLine, "a block needs a layout: start the file with a layout tag");
            }
            if (blocks.containsKey(CompiledTemplate.CONTENT) && !isBlank(body)) {
                throw error(0, "the file declares a [" + CompiledTemplate.CONTENT + "] block, so nothing may stand outside its blocks");
            }
            return new CompiledTemplate(path, layout, Map.copyOf(blocks), List.copyOf(body), Set.copyOf(slots));
        }

        /**
         * Reads nodes up to the end of the file or to a tag that ends the enclosing block - which is left
         * for the caller.
         */
        private List<Node> nodes(boolean topLevel) {
            List<Node> nodes = new ArrayList<>();
            while (position < tokens.size()) {
                switch (tokens.get(position)) {
                    case Token.Text text -> {
                        nodes.add(new Node.Text(text.value()));
                        position++;
                    }
                    case Token.Print print -> {
                        nodes.add(new Node.Print(expression(print.expression(), print.line()), print.raw(), print.expression(),
                                print.line()));
                        position++;
                    }
                    case Token.Tag tag -> {
                        if (END.equals(tag.keyword()) || ELSE.equals(tag.keyword()) || ELSE_IF.equals(tag.keyword())) {
                            return nodes;
                        }
                        position++;
                        switch (tag.keyword()) {
                            case "if" -> nodes.add(conditional(tag));
                            case "for" -> nodes.add(loop(tag));
                            case "include" -> nodes.add(include(tag));
                            case "slot" -> nodes.add(slot(tag));
                            case "block" -> block(tag, topLevel);
                            case "layout" -> layout(tag, topLevel, nodes);
                            default -> throw error(tag.line(), "[" + tag.keyword() + "] is not a tag");
                        }
                    }
                }
            }
            return nodes;
        }

        private Node conditional(Token.Tag opening) {
            List<Node.Branch> branches = new ArrayList<>();
            branches.add(branch(opening));
            while (true) {
                Token.Tag next = closing(opening);
                if (ELSE_IF.equals(next.keyword())) {
                    branches.add(branch(next));
                } else if (ELSE.equals(next.keyword())) {
                    requireNoArguments(next);
                    List<Node> otherwise = nodes(false);
                    end(opening);
                    return new Node.If(List.copyOf(branches), List.copyOf(otherwise));
                } else {
                    return new Node.If(List.copyOf(branches), List.of());
                }
            }
        }

        private Node.Branch branch(Token.Tag tag) {
            if (tag.arguments()
                   .isEmpty()) {
                throw error(tag.line(), "[" + tag.keyword() + "] needs a condition");
            }
            Expression condition = expression(tag.arguments(), tag.line());
            return new Node.Branch(condition, tag.arguments(), tag.line(), List.copyOf(nodes(false)));
        }

        private Node loop(Token.Tag opening) {
            Matcher head = FOR_HEAD.matcher(opening.arguments());
            if (!head.matches()) {
                throw error(opening.line(), "a loop is written [for item of items] or [for item, index of items]");
            }
            String item = head.group(1);
            String index = head.group(2);
            if (item.equals(index)) {
                throw error(opening.line(), "the element and its position need different names");
            }
            String source = head.group(3)
                                .strip();
            Expression items = expression(source, opening.line());
            List<Node> body = nodes(false);
            List<Node> empty = List.of();
            Token.Tag next = closing(opening);
            if (ELSE.equals(next.keyword())) {
                requireNoArguments(next);
                empty = nodes(false);
                end(opening);
            } else if (ELSE_IF.equals(next.keyword())) {
                throw error(next.line(), "a loop takes [else], for when there is nothing to loop over, and no [elseif]");
            }
            return new Node.For(item, index, items, source, opening.line(), List.copyOf(body), List.copyOf(empty));
        }

        private Node include(Token.Tag tag) {
            Matcher head = INCLUDE_HEAD.matcher(tag.arguments());
            if (!head.matches()) {
                throw error(tag.line(), "an include is written [include 'path'] or [include 'path' with name = value, ...]");
            }
            List<Node.Parameter> parameters = new ArrayList<>();
            Set<String> names = new LinkedHashSet<>();
            if (head.group(3) != null) {
                for (String written : splitAtCommas(head.group(3))) {
                    Matcher parameter = PARAMETER.matcher(written.strip());
                    if (!parameter.matches()) {
                        throw error(tag.line(), "an include's value is written [name = value]: [" + written.strip() + "]");
                    }
                    if (!names.add(parameter.group(1))) {
                        throw error(tag.line(), "the include gives [" + parameter.group(1) + "] twice");
                    }
                    String source = parameter.group(2)
                                             .strip();
                    parameters.add(new Node.Parameter(parameter.group(1), expression(source, tag.line()), source));
                }
            }
            return new Node.Include(templatePath(head.group(2), tag.line()), List.copyOf(parameters), tag.line());
        }

        private Node slot(Token.Tag opening) {
            String name = name(opening);
            if (!slots.add(name)) {
                throw error(opening.line(), "the slot [" + name + "] is declared twice");
            }
            List<Node> fallback = nodes(false);
            end(opening);
            return new Node.Slot(name, List.copyOf(fallback));
        }

        private void block(Token.Tag opening, boolean topLevel) {
            if (!topLevel) {
                throw error(opening.line(), "a block cannot stand inside another tag");
            }
            String name = name(opening);
            List<Node> body = nodes(false);
            end(opening);
            if (blocks.putIfAbsent(name, List.copyOf(body)) != null) {
                throw error(opening.line(), "the block [" + name + "] is declared twice");
            }
            if (firstBlockLine == 0) {
                firstBlockLine = opening.line();
            }
        }

        private void layout(Token.Tag tag, boolean topLevel, List<Node> before) {
            if (!topLevel || layout != null || !isBlank(before) || !blocks.isEmpty()) {
                throw error(tag.line(), "the layout tag is the first thing in a file, and there is one at most");
            }
            Matcher quoted = QUOTED_PATH.matcher(tag.arguments());
            if (!quoted.matches()) {
                throw error(tag.line(), "a layout is written [layout 'path']");
            }
            layout = templatePath(quoted.group(2), tag.line());
        }

        /**
         * Consumes the tag that follows the body of a block: the one closing it, or one continuing it.
         */
        private Token.Tag closing(Token.Tag opening) {
            if (position >= tokens.size()) {
                throw error(opening.line(), "the [" + opening.keyword() + "] block is not closed with [end]");
            }
            return (Token.Tag) tokens.get(position++);
        }

        /** Consumes the tag that follows the last body of a block, which can only close it. */
        private void end(Token.Tag opening) {
            Token.Tag next = closing(opening);
            if (!END.equals(next.keyword())) {
                throw error(next.line(), "[" + next.keyword() + "] cannot follow here: the [" + opening.keyword()
                        + "] block opened on line " + opening.line() + " is closed with [end]");
            }
        }

        private void requireNoArguments(Token.Tag tag) {
            if (!tag.arguments()
                    .isEmpty()) {
                throw error(tag.line(), "[" + tag.keyword() + "] takes no condition; write [" + ELSE_IF + "] for one");
            }
        }

        private String name(Token.Tag tag) {
            if (!SLOT_NAME.matcher(tag.arguments())
                          .matches()) {
                throw error(tag.line(), "[" + tag.keyword() + "] needs a name: letters, digits, [_] and [-]");
            }
            return tag.arguments();
        }

        private String templatePath(String written, int line) {
            try {
                return TemplatePaths.normalize(written);
            } catch (IllegalArgumentException e) {
                throw new PageTemplateException(path, line, e.getMessage(), e);
            }
        }

        private Expression expression(String source, int line) {
            try {
                return expressions.parse(source);
            } catch (IllegalArgumentException e) {
                throw new PageTemplateException(path, line, "[" + source + "] - " + e.getMessage(), e);
            }
        }

        private PageTemplateException error(int line, String detail) {
            return new PageTemplateException(path, line, detail, null);
        }
    }

    private static boolean isBlank(List<Node> nodes) {
        return nodes.stream()
                    .allMatch(node -> node instanceof Node.Text text && text.value()
                                                                            .isBlank());
    }

    /** Splits at the commas that separate values: outside a quoted string and outside brackets. */
    private static List<String> splitAtCommas(String written) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        int index = 0;
        while (index < written.length()) {
            char current = written.charAt(index);
            if (current == '\'' || current == '"') {
                int close = written.indexOf(current, index + 1);
                index = close < 0 ? written.length() : close + 1;
                continue;
            }
            if (current == '(' || current == '[' || current == '{') {
                depth++;
            } else if (current == ')' || current == ']' || current == '}') {
                depth--;
            } else if (current == ',' && depth == 0) {
                parts.add(written.substring(start, index));
                start = index + 1;
            }
            index++;
        }
        parts.add(written.substring(start));
        return parts;
    }
}
