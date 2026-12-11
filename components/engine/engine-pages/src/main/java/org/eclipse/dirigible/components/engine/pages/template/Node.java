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

import java.util.List;

import org.springframework.expression.Expression;

/**
 * One node of a compiled page file. Every expression is parsed once, at compile time; its source
 * and line travel with it so a failure while rendering names both.
 */
sealed interface Node {

    /**
     * Markup that reaches the browser as written.
     *
     * @param value the markup
     */
    record Text(String value) implements Node {
    }

    /**
     * An interpolation.
     *
     * @param expression the parsed expression
     * @param raw true when the value is trusted markup and is not escaped
     * @param source the expression as written
     * @param line the line it is on
     */
    record Print(Expression expression, boolean raw, String source, int line) implements Node {
    }

    /**
     * A conditional: the first branch whose condition holds is rendered, else the rest.
     *
     * @param branches the {@code if} and its {@code elseif}s, in order
     * @param otherwise what {@code else} holds, empty without one
     */
    record If(List<Branch> branches, List<Node> otherwise) implements Node {
    }

    /**
     * One condition of a conditional with what it guards.
     *
     * @param condition the parsed condition
     * @param source the condition as written
     * @param line the line it is on
     * @param body what is rendered when it holds
     */
    record Branch(Expression condition, String source, int line, List<Node> body) {
    }

    /**
     * A loop.
     *
     * @param item the name each element is read by
     * @param index the name the zero-based position is read by, {@code null} when not asked for
     * @param items the parsed expression of what is looped over
     * @param source that expression as written
     * @param line the line the loop starts on
     * @param body what is rendered per element
     * @param empty what is rendered when there is no element
     */
    record For(String item, String index, Expression items, String source, int line, List<Node> body, List<Node> empty) implements Node {
    }

    /**
     * Another page file rendered in place.
     *
     * @param path the file, relative to the project
     * @param parameters the values handed to it, by the names it reads them by
     * @param line the line the include is on
     */
    record Include(String path, List<Parameter> parameters, int line) implements Node {
    }

    /**
     * One value handed to an included file.
     *
     * @param name the name the file reads it by
     * @param value the parsed expression of the value
     * @param source that expression as written
     */
    record Parameter(String name, Expression value, String source) {
    }

    /**
     * The place in a layout where a page's block of the same name lands.
     *
     * @param name the slot's name
     * @param fallback what is rendered when the page has no such block
     */
    record Slot(String name, List<Node> fallback) implements Node {
    }
}
