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

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks an {@link Entity} as multilingual: its {@link Translatable} properties have per-language
 * values in a sibling language table, shaped <code>GUID, Id, &lt;translated property columns&gt;,
 * Language</code> - {@code GUID} its own key, {@code Id} the base row's key, {@code Language} the
 * lower-case language code (e.g. {@code bg}), and one column per translatable property, named after
 * the property. At most one row per base row and language.
 *
 * <p>
 * The entity's repository reads it in the language of the work (the thread's bound language, else
 * the request's {@code Accept-Language}): every translatable property is read as its translation
 * where one exists, else as its base value, and an order, a page and a condition on such a property
 * apply to that value - in the database, through a join with the language table. Work without a
 * language (a job, a timer) reads the base values. Writes always store the base values; the
 * language table is read only.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Multilingual {

    /**
     * The language table's name; empty means the entity's table name followed by {@code _LANG}.
     *
     * @return the language table's name, or empty for the default
     */
    String table() default "";

}
