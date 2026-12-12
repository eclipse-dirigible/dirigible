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
 * Maps a field to a database column. All attributes are optional.
 *
 * <p>
 * Signatures mirror {@code jakarta.persistence.Column}. When {@link #name()} is blank, the field
 * name is used verbatim (case preserved).
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface Column {

    String name() default "";

    boolean nullable() default true;

    boolean unique() default false;

    int length() default 255;

    int precision() default 0;

    /**
     * The scale of a decimal column; the default {@code -1} leaves it to the database, an explicit
     * {@code 0} declares none.
     */
    int scale() default -1;

    String columnDefinition() default "";

}
