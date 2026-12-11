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
import java.util.Collection;
import java.util.Map;
import java.util.Optional;

/**
 * The one rule for what a condition of a page file takes as true, so that
 * {@code <!--ssr:if product.badge-->} reads as "when there is a badge": nothing, {@code false}, an
 * empty text, zero and an empty collection are false, everything else is true.
 */
final class Truthiness {

    private Truthiness() {}

    /**
     * Whether a value counts as true.
     *
     * @param value the value, may be {@code null}
     * @return false for {@code null}, {@code false}, an empty text, zero, an empty collection, map,
     *         array or {@code Optional}; true otherwise
     */
    static boolean of(Object value) {
        return switch (value) {
            case null -> false;
            case Boolean bool -> bool;
            case CharSequence text -> !text.isEmpty();
            case BigDecimal decimal -> decimal.signum() != 0;
            case Number number -> number.doubleValue() != 0;
            case Collection<?> collection -> !collection.isEmpty();
            case Map<?, ?> map -> !map.isEmpty();
            case Optional<?> optional -> optional.isPresent();
            default -> !value.getClass()
                             .isArray()
                    || Array.getLength(value) > 0;
        };
    }
}
