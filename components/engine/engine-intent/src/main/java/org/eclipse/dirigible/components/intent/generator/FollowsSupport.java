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

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A date field that follows another date plus a number of days until the user edits it
 * ({@code follows: addDays(Date, Customer.DueDays)}, dirigible #9210).
 *
 * <p>
 * {@code dependsOn} copies a value, {@code Calc} yields numbers, a create-time calculated action
 * fills once and an update-time one makes the field read-only - none of them says "the due date is
 * the document date plus the customer's days, unless the user sets another". The expression is one
 * function over two operands: the record's own date field, and the days - the record's own integer
 * field, or an integer field of the record one of its to-one relations points at. The generated
 * form previews it while the user has not typed a value of their own, and the generated repository
 * fills the field only when it arrives empty.
 *
 * <p>
 * The class only reads the expression apart; the operands are resolved by its callers (the parser
 * against the declared entities, the generator through {@link ResolvePathSupport}).
 */
public final class FollowsSupport {

    /** The one function the expression knows. */
    public static final String ADD_DAYS = "addDays";

    private static final String NAME = "[A-Za-z_][A-Za-z0-9_]*";

    private static final Pattern EXPRESSION =
            Pattern.compile("^\\s*" + ADD_DAYS + "\\(\\s*(" + NAME + ")\\s*,\\s*(" + NAME + "(?:\\." + NAME + ")?)\\s*\\)\\s*$");

    private FollowsSupport() {}

    /**
     * The expression taken apart.
     *
     * @param date the record's own date field, as authored
     * @param days the days operand, as authored: an own field, or {@code <to-one relation>.<field>}
     */
    public record Follows(String date, String days) {

        /**
         * @return the to-one relation the days are read through, or {@code null} for an own field
         */
        public String daysRelation() {
            int dot = days.indexOf('.');
            return dot < 0 ? null : days.substring(0, dot);
        }
    }

    /**
     * Reads a {@code follows:} expression apart.
     *
     * @param authored the authored expression
     * @return its operands, or {@code null} when it is not {@code addDays(<date field>, <days>)}
     */
    public static Follows parse(String authored) {
        if (authored == null) {
            return null;
        }
        Matcher matcher = EXPRESSION.matcher(authored);
        return matcher.matches() ? new Follows(matcher.group(1), matcher.group(2)) : null;
    }
}
