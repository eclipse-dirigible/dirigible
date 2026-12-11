/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * A small, typed, fluent query criteria for {@link JavaRepository#findAll(Criteria)}. It is the
 * type-safe alternative to hand-writing HQL: each condition binds its value as a named parameter,
 * so values can never be injected, and property names are validated to be plain identifiers.
 *
 * <p>
 * Example (client / generated glue code):
 * {@code repository.findAll(Criteria.create().lt("dueOn", today).eq("status", "ACTIVE").orderByDesc("dueOn"));}
 *
 * <p>
 * Conditions are combined with {@code AND} in declaration order. The criteria renders to an HQL
 * fragment ({@link #append(String)}) plus a parameter map ({@link #parameters()}); it holds no
 * database state and is reusable.
 */
public final class Criteria {

    /**
     * Property names are plain identifiers, optionally dotted for a nested path (e.g.
     * {@code member.name}).
     */
    private static final Pattern PROPERTY = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*");

    /**
     * The conditions and orderings, each kept as the text around its property, so a read can render the
     * property as another expression - a multilingual entity's translation (dirigible #9165).
     */
    private final List<Term> conditions = new ArrayList<>();
    private final List<Term> orderings = new ArrayList<>();
    private final Map<String, Object> parameters = new LinkedHashMap<>();
    private int parameterIndex;

    private Criteria() {}

    /**
     * @return a new, empty criteria
     */
    public static Criteria create() {
        return new Criteria();
    }

    /**
     * Equals ({@code property = value}); NULL-SAFE - a null value renders {@code property is null}.
     *
     * <p>
     * SQL three-valued logic makes {@code property = :p} with a null bind never true, not even for a
     * null column, so a lookup built from values that may be null used to match NOTHING rather than the
     * rows it names. That is silent by construction: an idempotency guard keyed on a nullable property
     * (dirigible #7134 - a generated schedule's {@code generate.unique:}) found nothing on every re-run
     * and created a duplicate, while its own summary reported "already existed [0]". A caller that
     * means "this property equals this value, which happens to be absent" means {@code is null}, which
     * is what this renders - and no caller means a condition that no row can ever satisfy.
     *
     * @param property the entity property name
     * @param value the value to match; null matches rows whose property is null
     * @return this criteria
     */
    public Criteria eq(String property, Object value) {
        return value == null ? isNull(property) : binary(property, "=", value);
    }

    /**
     * Equals, ignoring case and surrounding spaces
     * ({@code upper(trim(property)) = upper(trim(value))}); NULL-SAFE like {@link #eq(String, Object)}.
     * Both sides are normalised by the database, so the stored and the compared text are folded by the
     * same rules - the lookup for "the same name typed again", which in practice differs from the
     * stored one in case or a trailing space far more often than byte for byte (#7524).
     *
     * @param property the entity property name, of a text type
     * @param value the text to match; null matches rows whose property is null
     * @return this criteria
     */
    public Criteria eqNormalized(String property, String value) {
        if (value == null) {
            return isNull(property);
        }
        validate(property);
        String name = bind(value);
        conditions.add(new Term("upper(trim(", property, ")) = upper(trim(:" + name + "))"));
        return this;
    }

    /**
     * Not equals ({@code property <> value}); NULL-SAFE - a null value renders
     * {@code property is not null}, the complement of {@link #eq(String, Object)}'s null form.
     *
     * @param property the entity property name
     * @param value the value to exclude; null keeps rows whose property is not null
     * @return this criteria
     */
    public Criteria ne(String property, Object value) {
        return value == null ? isNotNull(property) : binary(property, "<>", value);
    }

    /**
     * Greater than ({@code property > value}).
     *
     * @param property the entity property name
     * @param value the lower bound (exclusive)
     * @return this criteria
     */
    public Criteria gt(String property, Object value) {
        return binary(property, ">", value);
    }

    /**
     * Greater than or equal ({@code property >= value}).
     *
     * @param property the entity property name
     * @param value the lower bound (inclusive)
     * @return this criteria
     */
    public Criteria ge(String property, Object value) {
        return binary(property, ">=", value);
    }

    /**
     * Less than ({@code property < value}).
     *
     * @param property the entity property name
     * @param value the upper bound (exclusive)
     * @return this criteria
     */
    public Criteria lt(String property, Object value) {
        return binary(property, "<", value);
    }

    /**
     * Less than or equal ({@code property <= value}).
     *
     * @param property the entity property name
     * @param value the upper bound (inclusive)
     * @return this criteria
     */
    public Criteria le(String property, Object value) {
        return binary(property, "<=", value);
    }

    /**
     * SQL {@code LIKE} ({@code property like pattern}); the pattern supplies its own wildcards.
     *
     * @param property the entity property name
     * @param pattern the LIKE pattern (e.g. {@code "%foo%"})
     * @return this criteria
     */
    public Criteria like(String property, String pattern) {
        return binary(property, "like", pattern);
    }

    /**
     * SQL {@code BETWEEN} ({@code property between lower and upper}), bounds inclusive.
     *
     * @param property the entity property name
     * @param lower the lower bound
     * @param upper the upper bound
     * @return this criteria
     */
    public Criteria between(String property, Object lower, Object upper) {
        validate(property);
        String low = bind(lower);
        String high = bind(upper);
        conditions.add(new Term(property, " between :" + low + " and :" + high));
        return this;
    }

    /**
     * SQL {@code IN} ({@code property in (values)}).
     *
     * @param property the entity property name
     * @param values the candidate values; an empty collection matches nothing
     * @return this criteria
     */
    public Criteria in(String property, Collection<?> values) {
        validate(property);
        String name = bind(values);
        conditions.add(new Term(property, " in (:" + name + ")"));
        return this;
    }

    /**
     * {@code property is null}.
     *
     * @param property the entity property name
     * @return this criteria
     */
    public Criteria isNull(String property) {
        validate(property);
        conditions.add(new Term(property, " is null"));
        return this;
    }

    /**
     * {@code property is not null}.
     *
     * @param property the entity property name
     * @return this criteria
     */
    public Criteria isNotNull(String property) {
        validate(property);
        conditions.add(new Term(property, " is not null"));
        return this;
    }

    /**
     * Add an ascending {@code ORDER BY} on the property (applied in call order).
     *
     * @param property the entity property name
     * @return this criteria
     */
    public Criteria orderByAsc(String property) {
        validate(property);
        orderings.add(new Term(property, " asc"));
        return this;
    }

    /**
     * Add a descending {@code ORDER BY} on the property (applied in call order).
     *
     * @param property the entity property name
     * @return this criteria
     */
    public Criteria orderByDesc(String property) {
        validate(property);
        orderings.add(new Term(property, " desc"));
        return this;
    }

    /**
     * Append this criteria's {@code WHERE} and {@code ORDER BY} clauses to a {@code from ...} prefix.
     *
     * @param fromClause the HQL {@code from <entity>} prefix
     * @return the full HQL query string
     */
    public String append(String fromClause) {
        return append(fromClause, UnaryOperator.identity(), UnaryOperator.identity());
    }

    /**
     * Append this criteria's clauses with each property rendered as an expression of the caller's - the
     * shape of a query whose entity carries an alias, or whose property is read through a join (a
     * multilingual entity's translation, dirigible #9165).
     *
     * @param fromClause the HQL head, e.g. {@code select e from Customer e}
     * @param conditionExpression renders a property in a condition
     * @param orderExpression renders a property in an ordering
     * @return the full HQL query string
     */
    public String append(String fromClause, UnaryOperator<String> conditionExpression, UnaryOperator<String> orderExpression) {
        StringBuilder hql = new StringBuilder(appendConditions(fromClause, conditionExpression));
        if (!orderings.isEmpty()) {
            hql.append(" order by ")
               .append(render(orderings, orderExpression, ", "));
        }
        return hql.toString();
    }

    /**
     * Append only the conditions to a query - the shape an aggregate such as a count needs, where an
     * ordering is meaningless and refused by the query language.
     *
     * @param fromClause the query's head, e.g. {@code select count(*) from Customer}
     * @return the query with the {@code where} clause appended
     */
    public String appendConditions(String fromClause) {
        return appendConditions(fromClause, UnaryOperator.identity());
    }

    /**
     * Append only the conditions, each property rendered as an expression of the caller's.
     *
     * @param fromClause the query's head, e.g. {@code select count(e) from Customer e}
     * @param conditionExpression renders a property in a condition
     * @return the query with the {@code where} clause appended
     */
    public String appendConditions(String fromClause, UnaryOperator<String> conditionExpression) {
        if (conditions.isEmpty()) {
            return fromClause;
        }
        return fromClause + " where " + render(conditions, conditionExpression, " and ");
    }

    private static String render(List<Term> terms, UnaryOperator<String> expression, String separator) {
        List<String> rendered = new ArrayList<>(terms.size());
        for (Term term : terms) {
            rendered.add(term.before() + expression.apply(term.property()) + term.after());
        }
        return String.join(separator, rendered);
    }

    /**
     * @return the named-parameter bindings collected by the conditions, in insertion order
     */
    public Map<String, Object> parameters() {
        return parameters;
    }

    private Criteria binary(String property, String operator, Object value) {
        validate(property);
        String name = bind(value);
        conditions.add(new Term(property, " " + operator + " :" + name));
        return this;
    }

    private String bind(Object value) {
        String name = "p" + parameterIndex++;
        parameters.put(name, value);
        return name;
    }

    /** A condition or ordering: the text before its property, the property, the text after it. */
    private record Term(String before, String property, String after) {

        private Term(String property, String after) {
            this("", property, after);
        }
    }

    private static void validate(String property) {
        if (property == null || !PROPERTY.matcher(property)
                                         .matches()) {
            throw new IllegalArgumentException("Invalid property name: [" + property + "]");
        }
    }
}
