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

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.springframework.expression.Expression;

/**
 * Renders a compiled page file with the data of one request.
 *
 * <p>
 * The page is built in memory and handed over whole: an expression that fails stops the render with
 * the file and the line, and nothing of the page has been sent by then.
 */
final class TemplateRenderer {

    /** The name a page file reads the description of its page by. */
    static final String PAGE = "page";

    /** Deep enough for any honest page, shallow enough to stop a file that includes itself. */
    private static final int MAX_INCLUDE_DEPTH = 20;

    /**
     * Where the render currently is.
     *
     * @param project the project whose files are rendered
     * @param path the registry path of the file whose nodes are rendered, for error messages
     * @param blocks what the page contributes to the slots of the layout being rendered
     * @param depth how many includes lead here
     */
    private record Frame(String project, String path, Map<String, Block> blocks, int depth) {
    }

    /**
     * What a page contributes to one slot of its layout.
     *
     * @param path the registry path of the page file the nodes come from
     * @param nodes the nodes
     */
    private record Block(String path, List<Node> nodes) {
    }

    private final TemplateStore store;

    private final PageExpressions expressions;

    /**
     * Creates the renderer.
     *
     * @param store the compiled page files
     * @param expressions the evaluator of their expressions
     */
    TemplateRenderer(TemplateStore store, PageExpressions expressions) {
        this.store = store;
        this.expressions = expressions;
    }

    /**
     * Renders a page.
     *
     * @param project the project the page file belongs to
     * @param view the page file, relative to the project
     * @param model the page's data by name
     * @param context what the render knows beyond the data
     * @return the page
     * @throws PageTemplateException when a file is missing, does not compile, or an expression fails
     */
    String render(String project, String view, Map<String, Object> model, RenderContext context) {
        CompiledTemplate page = store.get(project, view);
        if (model.containsKey(PAGE)) {
            throw new PageTemplateException(page.path(), 0, "the name [" + PAGE + "] is the platform's and cannot be given a value", null);
        }
        Map<String, Object> values = new HashMap<>(model);
        values.put(PAGE, context.page());
        Scope scope = Scope.root(context, values);
        StringBuilder out = new StringBuilder(8192);
        if (page.layout() == null) {
            render(page.body(), scope, new Frame(project, page.path(), Map.of(), 0), out);
        } else {
            CompiledTemplate layout = load(project, page.layout(), page.path(), 0);
            if (layout.layout() != null) {
                throw new PageTemplateException(layout.path(), 0, "a layout cannot have a layout of its own", null);
            }
            render(layout.body(), scope, new Frame(project, layout.path(), blocksOf(page, layout), 0), out);
        }
        return out.toString();
    }

    private Map<String, Block> blocksOf(CompiledTemplate page, CompiledTemplate layout) {
        Map<String, Block> blocks = new HashMap<>();
        page.blocks()
            .forEach((name, nodes) -> {
                requireSlot(layout, page, name);
                blocks.put(name, new Block(page.path(), nodes));
            });
        boolean implicitContent = !page.blocks()
                                       .containsKey(CompiledTemplate.CONTENT)
                && !isBlank(page.body());
        if (implicitContent) {
            requireSlot(layout, page, CompiledTemplate.CONTENT);
            blocks.put(CompiledTemplate.CONTENT, new Block(page.path(), page.body()));
        }
        return blocks;
    }

    private static void requireSlot(CompiledTemplate layout, CompiledTemplate page, String name) {
        if (!layout.slots()
                   .contains(name)) {
            throw new PageTemplateException(page.path(), 0, "the layout [" + layout.path() + "] declares no slot [" + name + "]", null);
        }
    }

    private void render(List<Node> nodes, Scope scope, Frame frame, StringBuilder out) {
        for (Node node : nodes) {
            switch (node) {
                case Node.Text text -> out.append(text.value());
                case Node.Print print -> print(print, scope, frame, out);
                case Node.If conditional -> render(chosen(conditional, scope, frame), scope, frame, out);
                case Node.For loop -> loop(loop, scope, frame, out);
                case Node.Include include -> include(include, scope, frame, out);
                case Node.Slot slot -> slot(slot, scope, frame, out);
            }
        }
    }

    private void print(Node.Print print, Scope scope, Frame frame, StringBuilder out) {
        String text = textOf(evaluate(print.expression(), print.source(), print.line(), scope, frame));
        out.append(print.raw() ? text : PageEscapes.html(text));
    }

    /** The text of a value: nothing for nothing, and a decimal without an exponent. */
    private static String textOf(Object value) {
        return switch (value) {
            case null -> "";
            case BigDecimal decimal -> decimal.toPlainString();
            default -> value.toString();
        };
    }

    private List<Node> chosen(Node.If conditional, Scope scope, Frame frame) {
        for (Node.Branch branch : conditional.branches()) {
            if (Truthiness.of(evaluate(branch.condition(), branch.source(), branch.line(), scope, frame))) {
                return branch.body();
            }
        }
        return conditional.otherwise();
    }

    private void loop(Node.For loop, Scope scope, Frame frame, StringBuilder out) {
        Iterator<?> items = iteratorOf(evaluate(loop.items(), loop.source(), loop.line(), scope, frame), loop, frame);
        if (!items.hasNext()) {
            render(loop.empty(), scope, frame, out);
            return;
        }
        for (int index = 0; items.hasNext(); index++) {
            Map<String, Object> variables;
            if (loop.index() == null) {
                variables = Collections.singletonMap(loop.item(), items.next());
            } else {
                variables = new HashMap<>();
                variables.put(loop.item(), items.next());
                variables.put(loop.index(), index);
            }
            render(loop.body(), scope.with(variables), frame, out);
        }
    }

    /**
     * What a loop runs over: the elements of a collection or an array, or the entries of a map, each
     * read as {@code entry.key} and {@code entry.value}.
     */
    private static Iterator<?> iteratorOf(Object items, Node.For loop, Frame frame) {
        if (items instanceof Iterable<?> iterable) {
            return iterable.iterator();
        }
        if (items instanceof Map<?, ?> map) {
            List<Map.Entry<Object, Object>> entries = new ArrayList<>(map.size());
            map.forEach((key, value) -> entries.add(new AbstractMap.SimpleImmutableEntry<>(key, value)));
            return entries.iterator();
        }
        if (items != null && items.getClass()
                                  .isArray()) {
            List<Object> elements = new ArrayList<>(Array.getLength(items));
            for (int index = 0; index < Array.getLength(items); index++) {
                elements.add(Array.get(items, index));
            }
            return elements.iterator();
        }
        String found = items == null ? "nothing"
                : "a [" + items.getClass()
                               .getSimpleName()
                        + "]";
        throw new PageTemplateException(frame.path(), loop.line(),
                "[" + loop.source() + "] is " + found + ", and a loop runs over a collection, an array or a map", null);
    }

    private void include(Node.Include include, Scope scope, Frame frame, StringBuilder out) {
        if (frame.depth() >= MAX_INCLUDE_DEPTH) {
            throw new PageTemplateException(frame.path(), include.line(),
                    "includes are nested deeper than " + MAX_INCLUDE_DEPTH + " files; a file probably includes itself", null);
        }
        Map<String, Object> parameters = new HashMap<>();
        for (Node.Parameter parameter : include.parameters()) {
            parameters.put(parameter.name(), evaluate(parameter.value(), parameter.source(), include.line(), scope, frame));
        }
        CompiledTemplate fragment = load(frame.project(), include.path(), frame.path(), include.line());
        if (fragment.layout() != null) {
            throw new PageTemplateException(frame.path(), include.line(), "the included file [" + fragment.path() + "] has a layout", null);
        }
        render(fragment.body(), scope.with(parameters), new Frame(frame.project(), fragment.path(), Map.of(), frame.depth() + 1), out);
    }

    private void slot(Node.Slot slot, Scope scope, Frame frame, StringBuilder out) {
        Block block = frame.blocks()
                           .get(slot.name());
        if (block == null) {
            render(slot.fallback(), scope, frame, out);
        } else {
            // A block is rendered without the page's blocks: a slot inside one shows its own content,
            // and a block can never land in itself.
            render(block.nodes(), scope, new Frame(frame.project(), block.path(), Map.of(), frame.depth()), out);
        }
    }

    /** Loads a file another one names, so that a failure names the file and the line naming it. */
    private CompiledTemplate load(String project, String path, String from, int line) {
        try {
            return store.get(project, path);
        } catch (PageTemplateException e) {
            throw new PageTemplateException(from, line, "[" + path + "] cannot be used - " + e.getMessage(), e);
        }
    }

    private Object evaluate(Expression expression, String source, int line, Scope scope, Frame frame) {
        try {
            return expressions.evaluate(expression, scope);
        } catch (RuntimeException e) {
            throw new PageTemplateException(frame.path(), line, "[" + source + "] - " + e.getMessage(), e);
        }
    }

    private static boolean isBlank(List<Node> nodes) {
        return nodes.stream()
                    .allMatch(node -> node instanceof Node.Text text && text.value()
                                                                            .isBlank());
    }
}
