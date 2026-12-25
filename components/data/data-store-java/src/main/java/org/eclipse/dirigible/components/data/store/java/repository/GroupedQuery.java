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

import java.time.LocalDate;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The rows of an entity counted, summed and averaged by group, in the database (dirigible #9352):
 * what {@link JavaRepository#groups(GroupedQuery)} reads. A group is the rows sharing the value of
 * up to a few properties - a property as it is, or a date reduced to the period it falls in - and a
 * group of fewer rows than {@link #minimumGroupSize(long)} is not answered, nor is a sum or an
 * average of fewer values, so that an aggregate cannot be read as the value of one record.
 *
 * <pre>{@code
 * Groups revenue = repository.groups(GroupedQuery.create()
 *                                                .byPeriod("IssuedOn", GroupedQuery.Period.MONTH)
 *                                                .sum("Total")
 *                                                .where("e.IssuedOn >= :from", Map.of("from", from))
 *                                                .minimumGroupSize(5)
 *                                                .limit(100));
 * }</pre>
 */
public final class GroupedQuery {

    private static final Pattern PROPERTY = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private final List<Key> keys = new ArrayList<>();

    private final List<Measure> measures = new ArrayList<>();

    private final Map<String, Object> parameters = new LinkedHashMap<>();

    private String where;

    private long minimumGroupSize = 1;

    private int limit;

    private int orderMeasure = -1;

    private GroupedQuery() {}

    /**
     * Starts a query that, until told otherwise, answers one group: every row, counted.
     *
     * @return a new query
     */
    public static GroupedQuery create() {
        return new GroupedQuery();
    }

    /** The period a date is reduced to. */
    public enum Period {
        /** The calendar day, {@code 2026-03-14}. */
        DAY,
        /** The ISO week, from Monday, named by its week-based year: {@code 2026-W11}. */
        WEEK,
        /** The calendar month, {@code 2026-03}. */
        MONTH,
        /** The calendar quarter, {@code 2026-Q1}. */
        QUARTER,
        /** The calendar year, {@code 2026}. */
        YEAR;

        /**
         * The period of a date as one whole number that grows with time, in HQL: the database computes it,
         * so the rows are grouped and ordered there.
         *
         * @param reference the HQL expression of the date
         * @return the HQL expression of the period's number
         */
        public String expression(String reference) {
            String year = "extract(year from " + reference + ")";
            String month = "extract(month from " + reference + ")";
            String week = "extract(week from " + reference + ")";
            return switch (this) {
                case DAY -> "(" + year + " * 10000 + " + month + " * 100 + extract(day from " + reference + "))";
                // The first days of January may belong to the last week of the year before, and the last
                // days of December to the first week of the year after: the week is named by that year.
                case WEEK -> "((" + year + " + case when " + month + " = 1 and " + week + " >= 52 then -1 when " + month + " = 12 and "
                        + week + " = 1 then 1 else 0 end) * 100 + " + week + ")";
                case MONTH -> "(" + year + " * 100 + " + month + ")";
                case QUARTER -> "(" + year + " * 10 + extract(quarter from " + reference + "))";
                case YEAR -> year;
            };
        }

        /**
         * The number {@link #expression(String)} answers for the period a day is in, so a condition can
         * compare the two: a window bounded by days then ends where a group of days does.
         *
         * @param day the day
         * @return the number of its period
         */
        public long number(LocalDate day) {
            return switch (this) {
                case DAY -> day.getYear() * 10000L + day.getMonthValue() * 100L + day.getDayOfMonth();
                case WEEK -> day.get(IsoFields.WEEK_BASED_YEAR) * 100L + day.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR);
                case MONTH -> day.getYear() * 100L + day.getMonthValue();
                case QUARTER -> day.getYear() * 10L + day.get(IsoFields.QUARTER_OF_YEAR);
                case YEAR -> day.getYear();
            };
        }

        /**
         * The name of a period, from the number {@link #expression(String)} answered for it.
         *
         * @param number the period's number
         * @return the name a reader recognises, e.g. {@code 2026-03}
         */
        public String label(long number) {
            return switch (this) {
                case DAY -> String.format(Locale.ROOT, "%04d-%02d-%02d", number / 10000, number / 100 % 100, number % 100);
                case WEEK -> String.format(Locale.ROOT, "%04d-W%02d", number / 100, number % 100);
                case MONTH -> String.format(Locale.ROOT, "%04d-%02d", number / 100, number % 100);
                case QUARTER -> String.format(Locale.ROOT, "%04d-Q%d", number / 10, number % 10);
                case YEAR -> String.format(Locale.ROOT, "%04d", number);
            };
        }
    }

    /** What a measure computes over the rows of a group. */
    public enum Function {
        /** The sum of a numeric property. */
        SUM("sum"),
        /** The average of a numeric property. */
        AVERAGE("avg");

        private final String hql;

        Function(String hql) {
            this.hql = hql;
        }

        /**
         * The HQL function.
         *
         * @return its name
         */
        public String hql() {
            return hql;
        }
    }

    /**
     * One property the rows are grouped by.
     *
     * @param property the property's name
     * @param period the period its date is reduced to, or {@code null} for the value as it is
     */
    public record Key(String property, Period period) {
    }

    /**
     * One number computed over the rows of a group.
     *
     * @param function what is computed
     * @param property the numeric property it is computed over
     */
    public record Measure(Function function, String property) {
    }

    /**
     * Groups by the value of a property.
     *
     * @param property the property's name
     * @return this query
     */
    public GroupedQuery by(String property) {
        keys.add(new Key(known(property), null));
        return this;
    }

    /**
     * Groups by the period a date or timestamp property falls in.
     *
     * @param property the property's name
     * @param period the period
     * @return this query
     */
    public GroupedQuery byPeriod(String property, Period period) {
        if (period == null) {
            throw new IllegalArgumentException("A period is required to group [" + property + "] by");
        }
        keys.add(new Key(known(property), period));
        return this;
    }

    /**
     * Adds the sum of a numeric property to every group.
     *
     * @param property the property's name
     * @return this query
     */
    public GroupedQuery sum(String property) {
        measures.add(new Measure(Function.SUM, known(property)));
        return this;
    }

    /**
     * Adds the average of a numeric property to every group.
     *
     * @param property the property's name
     * @return this query
     */
    public GroupedQuery average(String property) {
        measures.add(new Measure(Function.AVERAGE, known(property)));
        return this;
    }

    /**
     * Counts only the rows matching a condition - HQL over the alias {@code e}, as
     * {@link JavaRepository#findWhere(String, Map, String, int, int)} takes it.
     *
     * @param condition the condition, without the keyword; blank means every row
     * @param values the condition's named parameters; may be {@code null}
     * @return this query
     */
    public GroupedQuery where(String condition, Map<String, Object> values) {
        this.where = condition;
        parameters.clear();
        if (values != null) {
            parameters.putAll(values);
        }
        return this;
    }

    /**
     * Leaves out every group of fewer rows than this, and every sum or average of an answered group
     * that fewer rows than this have a value for.
     *
     * @param size the fewest rows a group answered has; less than one means one
     * @return this query
     */
    public GroupedQuery minimumGroupSize(long size) {
        this.minimumGroupSize = Math.max(1, size);
        return this;
    }

    /**
     * Answers at most this many groups.
     *
     * @param groups the most groups; non-positive means every group
     * @return this query
     */
    public GroupedQuery limit(int groups) {
        this.limit = groups;
        return this;
    }

    /**
     * Orders the groups by one of the measures, largest first, where no period orders them: without it
     * such groups are ordered by their size.
     *
     * @param index the measure's position, in the order the measures were added
     * @return this query
     */
    public GroupedQuery largestFirstBy(int index) {
        if (index < 0 || index >= measures.size()) {
            throw new IllegalArgumentException("There is no measure [" + index + "] to order by");
        }
        this.orderMeasure = index;
        return this;
    }

    /**
     * What the rows are grouped by.
     *
     * @return the keys, in the order added
     */
    public List<Key> keys() {
        return List.copyOf(keys);
    }

    /**
     * What is computed over each group besides its size.
     *
     * @return the measures, in the order added
     */
    public List<Measure> measures() {
        return List.copyOf(measures);
    }

    /**
     * The condition the counted rows match.
     *
     * @return the HQL condition, or {@code null} for every row
     */
    public String where() {
        return where;
    }

    /**
     * The named parameters of {@link #where()}.
     *
     * @return the parameters
     */
    public Map<String, Object> parameters() {
        return new LinkedHashMap<>(parameters);
    }

    /**
     * The fewest rows a group answered has.
     *
     * @return the minimum, one or more
     */
    public long minimumGroupSize() {
        return minimumGroupSize;
    }

    /**
     * The most groups answered.
     *
     * @return the limit; non-positive means every group
     */
    public int limit() {
        return limit;
    }

    /**
     * The measure the groups are ordered by where no period orders them.
     *
     * @return the measure's position, or a negative number for the size of the group
     */
    public int orderMeasure() {
        return orderMeasure;
    }

    private static String known(String property) {
        if (property == null || !PROPERTY.matcher(property)
                                         .matches()) {
            throw new IllegalArgumentException("[" + property + "] is not a property name");
        }
        return property;
    }
}
