/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.template.service.model;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The functions of the {@code org.eclipse.dirigible.sdk.utils.Calc} formula language and how many
 * arguments each of them takes.
 *
 * <p>
 * The evaluator runs on a stored record and has nobody to answer to: an argument a function does
 * not take is ignored there, and the number that comes out is stored. So the count is checked where
 * the author still reads the answer, at Generate (#9887). One table for every formula that is
 * checked - a calculated field and a {@code compare} over another record - because two copies would
 * drift.
 */
public final class FormulaFunctions {

    /** How many arguments a function takes. */
    private record Arity(int least, int most) {

        private boolean accepts(int count) {
            return count >= least && count <= most;
        }

        @Override
        public String toString() {
            if (most == Integer.MAX_VALUE) {
                return "at least " + arguments(least);
            }
            return least == most ? arguments(least) : least + " or " + arguments(most);
        }
    }

    /** An open parenthesis: the function it calls - null when it only groups - and its arguments. */
    private static final class Call {

        private final String function;
        private int commas;
        private boolean empty = true;

        private Call(String function) {
            this.function = function;
        }

        private int arguments() {
            return empty ? 0 : commas + 1;
        }
    }

    private static final Arity ONE = new Arity(1, 1);

    private static final Arity TWO = new Arity(2, 2);

    private static final Arity ANY = new Arity(1, Integer.MAX_VALUE);

    private static final Map<String, Arity> FUNCTIONS = Map.of("round", new Arity(1, 2), "abs", ONE, "min", ANY, "max", ANY, "ceil", ONE,
            "floor", ONE, "daysBetween", TWO, "businessDaysBetween", TWO, "monthsBetween", TWO);

    private FormulaFunctions() {}

    /**
     * The names of the functions a formula may call.
     *
     * @return the names
     */
    public static Set<String> names() {
        return FUNCTIONS.keySet();
    }

    /**
     * Finds the calls that pass a function a number of arguments it does not take. A name that is not a
     * function of the language is not judged here.
     *
     * @param formula the formula
     * @return one reason per such call, naming the function - empty when every count is right
     */
    public static List<String> wrongArgumentCounts(String formula) {
        List<String> problems = new ArrayList<>();
        Deque<Call> open = new ArrayDeque<>();
        String name = null;
        int at = 0;
        while (at < formula.length()) {
            char c = formula.charAt(at);
            if (Character.isWhitespace(c)) {
                at++;
                continue;
            }
            if (c == ')') {
                if (!open.isEmpty()) {
                    check(open.pop(), problems);
                }
            } else if (c == ',' && !open.isEmpty()) {
                open.peek().commas++;
                open.peek().empty = false;
            } else {
                if (!open.isEmpty()) {
                    open.peek().empty = false;
                }
                if (c == '(') {
                    open.push(new Call(name));
                }
            }
            int end = at;
            while (end < formula.length() && isNamePart(formula.charAt(end))) {
                end++;
            }
            name = end > at ? formula.substring(at, end) : null;
            at = Math.max(end, at + 1);
        }
        // A parenthesis left open reads to the end of the formula, as the evaluator reads it.
        open.forEach(call -> check(call, problems));
        return problems;
    }

    private static boolean isNamePart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '.';
    }

    private static void check(Call call, List<String> problems) {
        Arity arity = call.function == null ? null : FUNCTIONS.get(call.function);
        if (arity != null && !arity.accepts(call.arguments())) {
            problems.add("[" + call.function + "] takes " + arity + ", not " + call.arguments());
        }
    }

    private static String arguments(int count) {
        return count == 1 ? "1 argument" : count + " arguments";
    }
}
