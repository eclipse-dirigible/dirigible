/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.model;

import java.util.ArrayList;
import java.util.List;

/**
 * One entry of the {@code tools:} block (dirigible #9351): something the application offers to an
 * assistant. A tool has a name, a description written for the model that chooses it, optionally a
 * {@code title} written for the person (dirigible #9838), and exactly one thing it offers:
 *
 * <pre>{@code
 * tools:
 *   - name: find_customers
 *     title: Find customers
 *     description: Finds customers by city or by a part of their name.
 *     search: Customer
 *     by: [city]
 *     text: [name]
 *   - { name: customer, description: Reads one customer by its id., read: Customer }
 *   - { name: revenue_by_month, description: The revenue of each month., report: RevenueByMonth }
 *   - { name: open_tickets, description: The tickets still open., endpoint: custom.tools.OpenTickets, roles: [Support] }
 *   - name: sales_analysis
 *     description: Counts invoices and sums their totals by month, customer or city.
 *     aggregate: Invoice
 *     dimensions: [issuedOn, customer, city]
 *     measures: ["sum(total)", "avg(total)"]
 *     date: issuedOn
 * }</pre>
 *
 * <p>
 * {@code read} answers one record of an entity by its key and {@code search} a page of them;
 * {@code aggregate} answers the entity's records counted, summed and averaged by the dimensions the
 * call chooses among the declared ones (dirigible #9352), never a record; {@code report} answers
 * the rows of a report; {@code endpoint} names a hand-written controller class under
 * {@code custom.}, and is the one kind that names its own {@code roles} (dirigible #9805): the
 * others take theirs from what they read or write. {@code action} is known to the parser and
 * refused: every action changes data, and a tool that does is not generated.
 */
public class ToolIntent {

    private String name;
    /** What a person reads for the tool; {@code null} when the application derives it from the name. */
    private String title;
    private String description;
    private String read;
    private String search;
    /** The entity whose records an aggregate counts, sums and averages by group. */
    private String aggregate;
    private String report;
    private String endpoint;
    /**
     * The roles that may call an endpoint tool, one of which is enough; {@code null} when the key is
     * not declared, and the class's own annotation alone then decides.
     */
    private List<String> roles;
    /** The entity a record of which the tool proposes to create. */
    private String create;
    /** The entity a record of which the tool proposes to change. */
    private String update;
    /** The transition the tool proposes to run on a record. */
    private String action;
    /**
     * The fields and to-one relations a search is narrowed by, each an argument compared for equality.
     */
    private List<String> by = new ArrayList<>();
    /** The text fields a search looks for its one {@code query} argument in. */
    private List<String> text = new ArrayList<>();
    /**
     * The members of the entity a read or a search answers - every one it may offer when empty - or the
     * members a create or an update may write, which are always named.
     */
    private List<String> fields = new ArrayList<>();
    /**
     * What an aggregate may group by: a date or timestamp field (by its period), a to-one relation (by
     * its target), or a field whose values name a kind of record (a city, a type, a flag).
     */
    private List<String> dimensions = new ArrayList<>();
    /** What an aggregate computes besides the count: {@code sum(field)} or {@code avg(field)}. */
    private List<String> measures = new ArrayList<>();
    /** The date or timestamp field an aggregate's {@code from} / {@code to} window is over. */
    private String date;
    /** The fewest records a group of an aggregate has to be answered; the deployment's when absent. */
    private Integer minGroup;
    /**
     * The lifecycle stage of the records an aggregate counts ({@code live} when absent), or
     * {@code all}.
     */
    private String scope;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getRead() {
        return read;
    }

    public void setRead(String read) {
        this.read = read;
    }

    public String getSearch() {
        return search;
    }

    public void setSearch(String search) {
        this.search = search;
    }

    public String getReport() {
        return report;
    }

    public void setReport(String report) {
        this.report = report;
    }

    public String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }

    public List<String> getRoles() {
        return roles;
    }

    public void setRoles(List<String> roles) {
        this.roles = roles;
    }

    public String getCreate() {
        return create;
    }

    public void setCreate(String create) {
        this.create = create;
    }

    public String getUpdate() {
        return update;
    }

    public void setUpdate(String update) {
        this.update = update;
    }

    public String getAction() {
        return action;
    }

    public void setAction(String action) {
        this.action = action;
    }

    public List<String> getBy() {
        return by == null ? List.of() : by;
    }

    public void setBy(List<String> by) {
        this.by = by == null ? new ArrayList<>() : by;
    }

    public List<String> getText() {
        return text == null ? List.of() : text;
    }

    public void setText(List<String> text) {
        this.text = text == null ? new ArrayList<>() : text;
    }

    public List<String> getFields() {
        return fields == null ? List.of() : fields;
    }

    public void setFields(List<String> fields) {
        this.fields = fields == null ? new ArrayList<>() : fields;
    }

    public String getAggregate() {
        return aggregate;
    }

    public void setAggregate(String aggregate) {
        this.aggregate = aggregate;
    }

    public List<String> getDimensions() {
        return dimensions == null ? List.of() : dimensions;
    }

    public void setDimensions(List<String> dimensions) {
        this.dimensions = dimensions == null ? new ArrayList<>() : dimensions;
    }

    public List<String> getMeasures() {
        return measures == null ? List.of() : measures;
    }

    public void setMeasures(List<String> measures) {
        this.measures = measures == null ? new ArrayList<>() : measures;
    }

    public String getDate() {
        return date;
    }

    public void setDate(String date) {
        this.date = date;
    }

    public Integer getMinGroup() {
        return minGroup;
    }

    public void setMinGroup(Integer minGroup) {
        this.minGroup = minGroup;
    }

    public String getScope() {
        return scope;
    }

    public void setScope(String scope) {
        this.scope = scope;
    }
}
