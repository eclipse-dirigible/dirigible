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
 * Root of the {@code .intent} YAML document. Every collection defaults to an empty list so partial
 * intents (e.g. entities-only) parse cleanly. The whole tree is intentionally shallow and uniform
 * so generators can dispatch by collection rather than by tree-walk.
 */
public class IntentModel {

    /** Optional intent identifier; defaults to the file's base name. */
    private String name;

    /** Optional one-line description shown in the IDE preview pane. */
    private String description;

    /**
     * Optional brand icon (a Lucide icon name, e.g. {@code book}) for the generated app's shell header.
     */
    private String icon;

    /** Schema version of the intent format. {@code 1} for the current draft. */
    private int version = 1;

    /** Other intent models this one references cross-model (see {@link UsesIntent}). */
    private List<UsesIntent> uses = new ArrayList<>();
    /**
     * Optional data-language codes the app offers (e.g. {@code [en, bg]}, short lowercase codes;
     * {@code en} - the base data - when omitted). Emitted onto the {@code .model} root; the Harmonia
     * shell's Region &amp; Language setting lists them and sends the choice as {@code
     * Accept-Language} on every call, which the generated multilingual repositories translate by.
     */
    private List<String> languages = new ArrayList<>();

    private List<EntityIntent> entities = new ArrayList<>();
    private List<ProcessIntent> processes = new ArrayList<>();
    private List<FormIntent> forms = new ArrayList<>();
    private List<ReportIntent> reports = new ArrayList<>();
    /** Custom dashboard widgets — developer-supplied REST KPIs and embedded pages. */
    private List<CustomWidgetIntent> widgets = new ArrayList<>();
    private List<PermissionIntent> permissions = new ArrayList<>();
    private List<SeedIntent> seeds = new ArrayList<>();
    private List<NotificationIntent> notifications = new ArrayList<>();
    private List<ScheduleIntent> schedules = new ArrayList<>();
    private List<IntegrationIntent> integrations = new ArrayList<>();
    private List<InboundIntent> inbound = new ArrayList<>();
    /** File imports: an uploaded file (CSV, MT940, camt.053) read into the rows of an entity. */
    private List<ImportIntent> imports = new ArrayList<>();
    /** Document captures: an uploaded scan or photo read by a vision model into a new record. */
    private List<CaptureIntent> captures = new ArrayList<>();
    /** Outbound departures: a record emitted on a queue or a topic when an event fires. */
    private List<OutboundIntent> outbound = new ArrayList<>();
    /** Declared exports: a file in an exacting format over a query, recorded on a ledger per run. */
    private List<ExportIntent> exports = new ArrayList<>();
    private List<RollupIntent> rollups = new ArrayList<>();
    /** Period expansions: a master's date span generated into child rows (days / weeks / months). */
    private List<ExpansionIntent> expansions = new ArrayList<>();
    private List<SettlementIntent> settlements = new ArrayList<>();
    /** Developer-declared on-demand action buttons contributed onto entity views. */
    private List<ActionIntent> actions = new ArrayList<>();
    /** Create-from (document generation) actions - clone a source record into a new target record. */
    private List<GeneratesIntent> generates = new ArrayList<>();
    /**
     * Manual Reverse actions - a booked document's negated twin, linked both ways (issue #7886). The
     * parser expands each into a {@link #generates} entry.
     */
    private List<ReversalIntent> reversals = new ArrayList<>();
    /** Declarative postings: source-document status → generated local document + items. */
    private List<PostingIntent> postings = new ArrayList<>();
    /** Declarative on-demand status transitions - guarded per-record buttons (void/cancel/close). */
    private List<TransitionIntent> transitions = new ArrayList<>();
    /**
     * Declarative event-driven row posts - emit mapped rows into a target entity on a document event.
     */
    private List<PostIntent> posts = new ArrayList<>();
    /**
     * Keyed cross-entity aggregates - a running sum/count grouped by FKs, materialised into a target.
     */
    private List<AggregateIntent> aggregates = new ArrayList<>();
    /**
     * Effective-dated register lookups - fill a to-one from the register row valid on a record's date.
     */
    private List<ResolveIntent> resolves = new ArrayList<>();
    /**
     * Settings of the properties the generator adds on its own (dirigible #8692) - e.g. who the pages
     * show {@code ProcessId} to. Absent (the default), nothing changes.
     */
    private SystemPropertiesIntent systemProperties;
    /**
     * What the application offers to assistants (dirigible #9351): each entry a task-shaped tool over
     * an entity, a report or a hand-written endpoint. Absent (the default), the application offers
     * none.
     */
    private List<ToolIntent> tools = new ArrayList<>();

    public List<ToolIntent> getTools() {
        return tools;
    }

    public void setTools(List<ToolIntent> tools) {
        this.tools = tools == null ? new ArrayList<>() : tools;
    }

    public List<ActionIntent> getActions() {
        return actions;
    }

    public SystemPropertiesIntent getSystemProperties() {
        return systemProperties;
    }

    public void setSystemProperties(SystemPropertiesIntent systemProperties) {
        this.systemProperties = systemProperties;
    }

    public List<ResolveIntent> getResolves() {
        return resolves;
    }

    public void setResolves(List<ResolveIntent> resolves) {
        this.resolves = resolves == null ? new ArrayList<>() : resolves;
    }

    public List<AggregateIntent> getAggregates() {
        return aggregates;
    }

    public void setAggregates(List<AggregateIntent> aggregates) {
        this.aggregates = aggregates == null ? new ArrayList<>() : aggregates;
    }

    public List<PostIntent> getPosts() {
        return posts;
    }

    public void setPosts(List<PostIntent> posts) {
        this.posts = posts == null ? new ArrayList<>() : posts;
    }

    public List<TransitionIntent> getTransitions() {
        return transitions;
    }

    public void setTransitions(List<TransitionIntent> transitions) {
        this.transitions = transitions == null ? new ArrayList<>() : transitions;
    }

    public void setActions(List<ActionIntent> actions) {
        this.actions = actions == null ? new ArrayList<>() : actions;
    }

    public List<GeneratesIntent> getGenerates() {
        return generates;
    }

    public List<PostingIntent> getPostings() {
        return postings;
    }

    public void setPostings(List<PostingIntent> postings) {
        this.postings = postings == null ? new ArrayList<>() : postings;
    }

    public void setGenerates(List<GeneratesIntent> generates) {
        this.generates = generates == null ? new ArrayList<>() : generates;
    }

    public List<ReversalIntent> getReversals() {
        return reversals;
    }

    public void setReversals(List<ReversalIntent> reversals) {
        this.reversals = reversals == null ? new ArrayList<>() : reversals;
    }

    public List<SettlementIntent> getSettlements() {
        return settlements;
    }

    public void setSettlements(List<SettlementIntent> settlements) {
        this.settlements = settlements;
    }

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

    public String getIcon() {
        return icon;
    }

    public void setIcon(String icon) {
        this.icon = icon;
    }

    public int getVersion() {
        return version;
    }

    public void setVersion(int version) {
        this.version = version;
    }

    public List<UsesIntent> getUses() {
        return uses;
    }

    public void setUses(List<UsesIntent> uses) {
        this.uses = uses == null ? new ArrayList<>() : uses;
    }

    public List<EntityIntent> getEntities() {
        return entities;
    }

    public void setEntities(List<EntityIntent> entities) {
        this.entities = entities == null ? new ArrayList<>() : entities;
    }

    public List<ProcessIntent> getProcesses() {
        return processes;
    }

    public void setProcesses(List<ProcessIntent> processes) {
        this.processes = processes == null ? new ArrayList<>() : processes;
    }

    public List<FormIntent> getForms() {
        return forms;
    }

    public void setForms(List<FormIntent> forms) {
        this.forms = forms == null ? new ArrayList<>() : forms;
    }

    public List<ReportIntent> getReports() {
        return reports;
    }

    public void setReports(List<ReportIntent> reports) {
        this.reports = reports == null ? new ArrayList<>() : reports;
    }

    public List<CustomWidgetIntent> getWidgets() {
        return widgets;
    }

    public void setWidgets(List<CustomWidgetIntent> widgets) {
        this.widgets = widgets == null ? new ArrayList<>() : widgets;
    }

    public List<PermissionIntent> getPermissions() {
        return permissions;
    }

    public void setPermissions(List<PermissionIntent> permissions) {
        this.permissions = permissions == null ? new ArrayList<>() : permissions;
    }

    public List<SeedIntent> getSeeds() {
        return seeds;
    }

    public void setSeeds(List<SeedIntent> seeds) {
        this.seeds = seeds == null ? new ArrayList<>() : seeds;
    }

    public List<NotificationIntent> getNotifications() {
        return notifications;
    }

    public void setNotifications(List<NotificationIntent> notifications) {
        this.notifications = notifications == null ? new ArrayList<>() : notifications;
    }

    public List<ScheduleIntent> getSchedules() {
        return schedules;
    }

    public void setSchedules(List<ScheduleIntent> schedules) {
        this.schedules = schedules == null ? new ArrayList<>() : schedules;
    }

    public List<IntegrationIntent> getIntegrations() {
        return integrations;
    }

    public void setIntegrations(List<IntegrationIntent> integrations) {
        this.integrations = integrations == null ? new ArrayList<>() : integrations;
    }

    public List<InboundIntent> getInbound() {
        return inbound;
    }

    public void setInbound(List<InboundIntent> inbound) {
        this.inbound = inbound == null ? new ArrayList<>() : inbound;
    }

    public List<ExportIntent> getExports() {
        return exports;
    }

    public void setExports(List<ExportIntent> exports) {
        this.exports = exports == null ? new ArrayList<>() : exports;
    }

    public List<CaptureIntent> getCaptures() {
        return captures;
    }

    public void setCaptures(List<CaptureIntent> captures) {
        this.captures = captures == null ? new ArrayList<>() : captures;
    }

    public List<ImportIntent> getImports() {
        return imports;
    }

    public void setImports(List<ImportIntent> imports) {
        this.imports = imports == null ? new ArrayList<>() : imports;
    }

    public List<OutboundIntent> getOutbound() {
        return outbound;
    }

    public void setOutbound(List<OutboundIntent> outbound) {
        this.outbound = outbound == null ? new ArrayList<>() : outbound;
    }

    public List<RollupIntent> getRollups() {
        return rollups;
    }

    public void setRollups(List<RollupIntent> rollups) {
        this.rollups = rollups == null ? new ArrayList<>() : rollups;
    }

    public List<ExpansionIntent> getExpansions() {
        return expansions;
    }

    public void setExpansions(List<ExpansionIntent> expansions) {
        this.expansions = expansions == null ? new ArrayList<>() : expansions;
    }

    public List<String> getLanguages() {
        return languages;
    }

    public void setLanguages(List<String> languages) {
        this.languages = languages;
    }
}
