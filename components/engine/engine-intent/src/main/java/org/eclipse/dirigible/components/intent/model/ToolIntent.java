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
 * assistant. A tool has a name, a description written for the model that chooses it, and exactly
 * one thing it offers:
 *
 * <pre>{@code
 * tools:
 *   - name: find_customers
 *     description: Finds customers by city or by a part of their name.
 *     search: Customer
 *     by: [city]
 *     text: [name]
 *   - { name: customer, description: Reads one customer by its id., read: Customer }
 *   - { name: revenue_by_month, description: The revenue of each month., report: RevenueByMonth }
 *   - { name: open_tickets, description: The tickets still open., endpoint: custom.tools.OpenTickets }
 * }</pre>
 *
 * <p>
 * {@code read} answers one record of an entity by its key and {@code search} a page of them;
 * {@code report} answers the rows of a report; {@code endpoint} names a hand-written controller
 * class under {@code custom.}. {@code action} is known to the parser and refused: every action
 * changes data, and a tool that does is not generated.
 */
public class ToolIntent {

    private String name;
    private String description;
    private String read;
    private String search;
    private String report;
    private String endpoint;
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

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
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
}
