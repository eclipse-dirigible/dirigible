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

    /** A to-one that takes the target whose field holds the longest proper prefix of a typed text. */
    public static final String LONGEST_PREFIX = "longestPrefix";

    /** A to-one that takes the one target whose field equals a typed text, or a part of it. */
    public static final String LOOKUP = "lookup";

    /** A to-one that takes the target another of the record's to-one relations points at. */
    public static final String PATH = "path";

    private static final String SUBSTRING = "substring";

    private static final Pattern LONGEST_PREFIX_EXPRESSION =
            Pattern.compile("^\\s*" + LONGEST_PREFIX + "\\(\\s*(" + NAME + ")\\s*(?:,\\s*(" + NAME + ")\\s*)?\\)\\s*$");

    private static final Pattern LOOKUP_EXPRESSION = Pattern.compile("^\\s*" + LOOKUP + "\\(\\s*(" + NAME + ")\\s*,\\s*(?:(" + NAME + ")|"
            + SUBSTRING + "\\(\\s*(" + NAME + ")\\s*,\\s*(\\d{1,4})\\s*,\\s*(\\d{1,4})\\s*\\))\\s*\\)\\s*$");

    private static final Pattern PATH_EXPRESSION = Pattern.compile("^\\s*(" + NAME + ")\\.(" + NAME + ")\\s*$");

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

    /**
     * A to-one's {@code follows:} expression taken apart (dirigible #9326).
     *
     * @param kind {@link #LONGEST_PREFIX}, {@link #LOOKUP} or {@link #PATH}
     * @param input the record's own text field the target is looked up by, as authored; {@code null}
     *        for a {@link #PATH}
     * @param targetField the target's field compared with it, as authored (the same name as the input
     *        for a {@code longestPrefix} that names one operand); {@code null} for a {@link #PATH}
     * @param partial whether only a part of the input is compared ({@code substring(...)})
     * @param from the 1-based first character of the input compared, when {@code partial}
     * @param length how many characters from {@code from}, when {@code partial}
     * @param relation the record's to-one relation a {@link #PATH} goes through; {@code null} otherwise
     * @param through the to-one of that relation's target a {@link #PATH} reads; {@code null} otherwise
     */
    public record RelationFollows(String kind, String input, String targetField, boolean partial, int from, int length, String relation,
            String through) {

        /**
         * @return whether the value is a part of the input rather than all of it
         */
        public boolean partial() {
            return partial;
        }
    }

    /**
     * Reads the {@code follows:} expression of a to-one relation apart.
     *
     * @param authored the authored expression
     * @return its operands, or {@code null} when it is none of {@code longestPrefix(<field>[,
     *         <target field>])}, {@code lookup(<target field>, <field>)}, {@code lookup(<target field>,
     *         substring(<field>, <from>, <length>))} and {@code <to-one>.<to-one>}
     */
    public static RelationFollows parseRelation(String authored) {
        if (authored == null) {
            return null;
        }
        Matcher prefix = LONGEST_PREFIX_EXPRESSION.matcher(authored);
        if (prefix.matches()) {
            String target = prefix.group(2) == null ? prefix.group(1) : prefix.group(2);
            return new RelationFollows(LONGEST_PREFIX, prefix.group(1), target, false, 0, 0, null, null);
        }
        Matcher lookup = LOOKUP_EXPRESSION.matcher(authored);
        if (lookup.matches()) {
            if (lookup.group(2) != null) {
                return new RelationFollows(LOOKUP, lookup.group(2), lookup.group(1), false, 0, 0, null, null);
            }
            return new RelationFollows(LOOKUP, lookup.group(3), lookup.group(1), true, Integer.parseInt(lookup.group(4)),
                    Integer.parseInt(lookup.group(5)), null, null);
        }
        Matcher path = PATH_EXPRESSION.matcher(authored);
        if (path.matches()) {
            return new RelationFollows(PATH, null, null, false, 0, 0, path.group(1), path.group(2));
        }
        return null;
    }
}
