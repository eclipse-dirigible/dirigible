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

import java.util.HashMap;
import java.util.Map;

/**
 * The names an expression can read at one point of a page: the page's data, and on top of it the
 * variables of the loops and the parameters of the includes around that point. A frame never
 * changes; a loop iteration or an include adds a frame over the one it runs in.
 *
 * <p>
 * It is the root object of every expression, which is what lets a page file write a bare
 * {@code product.name}. It deliberately has no public member: the expression language would offer
 * each one to page files as a name of its own.
 */
final class Scope {

    private final Scope parent;

    private final Map<String, Object> values;

    private final RenderContext context;

    private Scope(Scope parent, Map<String, Object> values, RenderContext context) {
        this.parent = parent;
        this.values = values;
        this.context = context;
    }

    /**
     * The outermost frame of a render.
     *
     * @param context what the render knows beyond the page's data
     * @param values the page's data by name
     * @return the frame
     */
    static Scope root(RenderContext context, Map<String, Object> values) {
        return new Scope(null, new HashMap<>(values), context);
    }

    /**
     * A frame over this one.
     *
     * @param added the names the frame adds; a name of an outer frame is hidden by it
     * @return the frame
     */
    Scope with(Map<String, Object> added) {
        return new Scope(this, added, context);
    }

    /**
     * Whether a name can be read here. A name whose value is {@code null} can.
     *
     * @param name the name
     * @return true when this frame or one around it declares the name
     */
    boolean has(String name) {
        for (Scope frame = this; frame != null; frame = frame.parent) {
            if (frame.values.containsKey(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The value of a name, from the innermost frame declaring it.
     *
     * @param name the name
     * @return the value, {@code null} when it is {@code null} or the name is not declared
     */
    Object get(String name) {
        for (Scope frame = this; frame != null; frame = frame.parent) {
            if (frame.values.containsKey(name)) {
                return frame.values.get(name);
            }
        }
        return null;
    }

    /**
     * What the render knows beyond the page's data.
     *
     * @return the render context
     */
    RenderContext context() {
        return context;
    }
}
