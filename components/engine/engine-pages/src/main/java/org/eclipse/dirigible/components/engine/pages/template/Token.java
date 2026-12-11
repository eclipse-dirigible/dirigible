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

/** One piece of a page file, as the lexer hands it to the compiler. */
sealed interface Token {

    /**
     * Markup that reaches the browser as written.
     *
     * @param value the markup
     */
    record Text(String value) implements Token {
    }

    /**
     * An interpolation.
     *
     * @param expression the expression between the braces, trimmed
     * @param raw true for the triple-brace form, whose value is trusted markup
     * @param line the line the interpolation starts on
     */
    record Print(String expression, boolean raw, int line) implements Token {
    }

    /**
     * A control tag.
     *
     * @param keyword the word after {@code ssr:}
     * @param arguments what follows the keyword, trimmed; empty when nothing does
     * @param line the line the tag starts on
     */
    record Tag(String keyword, String arguments, int line) implements Token {
    }
}
