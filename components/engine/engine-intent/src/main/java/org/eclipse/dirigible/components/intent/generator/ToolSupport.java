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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.ReportIntent;
import org.eclipse.dirigible.components.intent.model.ToolIntent;

/**
 * The one reading of the {@code tools:} block (dirigible #9351) the parser and the generators
 * share: what a tool offers, which members of an entity it may name, and the entries the
 * {@code .model} and the {@code .report} carry for the templates.
 *
 * <p>
 * A tool over an entity is generated into that entity's own controller, and one over a report into
 * the report's, so each is governed by the read gate the controller already applies and sits at an
 * address the generated access constraints already cover. A member declared {@code tools: false} is
 * resolved out of every tool here, once: no template decides it again.
 */
public final class ToolSupport {

    /** A tool's name: lower-case words joined by single underscores, each starting with a letter. */
    public static final Pattern NAME = Pattern.compile("[a-z][a-z0-9]*(_[a-z][a-z0-9]*)*");

    /** The longest name the tool list of an application accepts. */
    public static final int MAX_NAME_LENGTH = 64;

    /** The package of the hand-written tier, where an {@code endpoint:} class lives. */
    public static final String CUSTOM_PACKAGE = "custom.";

    /**
     * The {@code .model} / {@code .report} key the tools of an entity or a report are written under.
     */
    public static final String MODEL_KEY = "tools";

    /** A name, or a dotted path of names, inside a report expression. */
    private static final Pattern PATH = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*");

    /** The field types a search's {@code text:} may look in. */
    private static final Set<String> TEXT_TYPES = Set.of("string", "text");

    private ToolSupport() {}

    /** What a tool offers. */
    public enum Kind {
        /** One record of an entity, by its key. */
        READ("read"),
        /** A page of an entity's records. */
        SEARCH("search"),
        /** The rows of a report. */
        REPORT("report"),
        /** A hand-written controller class. */
        ENDPOINT("endpoint"),
        /** A record of an entity the tool proposes to create. */
        CREATE("create"),
        /** A record of an entity the tool proposes to change. */
        UPDATE("update"),
        /** A transition of a record the tool proposes to run. */
        ACTION("action");

        private final String key;

        Kind(String key) {
            this.key = key;
        }

        /**
         * The key the kind is authored under.
         *
         * @return the YAML key
         */
        public String key() {
            return key;
        }

        /**
         * Whether a tool of the kind proposes a change instead of reading: its call is stored for the
         * person to confirm in the application and changes nothing.
         *
         * @return true for a create, an update and an action
         */
        public boolean proposes() {
            return this == CREATE || this == UPDATE || this == ACTION;
        }
    }

    /**
     * A member of an entity a tool may name: a field, or a relation the entity holds a column for.
     *
     * @param name the authored name
     * @param property the name of the property in the generated model
     * @param field the field, or null for a relation
     * @param relation the relation, or null for a field
     */
    public record Member(String name, String property, FieldIntent field, RelationIntent relation) {

        /**
         * Whether the member is declared {@code tools: false}.
         *
         * @return true when no tool may answer it
         */
        public boolean keptOutOfTools() {
            return field != null ? field.isKeptOutOfTools() : relation.isKeptOutOfTools();
        }

        /**
         * Whether a search may look for text in the member.
         *
         * @return true for a string or text field
         */
        public boolean isText() {
            return field != null && field.getType() != null && TEXT_TYPES.contains(field.getType());
        }

        /**
         * Whether a search may compare the member for equality: a field, or a to-one relation by its
         * target's key.
         *
         * @return false for a subset relation, whose column is a list of keys
         */
        public boolean isComparable() {
            return relation == null || !"subset".equals(relation.getKind());
        }
    }

    /**
     * The kinds a tool declares, in the order of {@link Kind}. A valid tool declares exactly one.
     *
     * @param tool the tool
     * @return the declared kinds
     */
    public static List<Kind> kinds(ToolIntent tool) {
        List<Kind> kinds = new ArrayList<>();
        addIfDeclared(kinds, Kind.READ, tool.getRead());
        addIfDeclared(kinds, Kind.SEARCH, tool.getSearch());
        addIfDeclared(kinds, Kind.REPORT, tool.getReport());
        addIfDeclared(kinds, Kind.ENDPOINT, tool.getEndpoint());
        addIfDeclared(kinds, Kind.CREATE, tool.getCreate());
        addIfDeclared(kinds, Kind.UPDATE, tool.getUpdate());
        addIfDeclared(kinds, Kind.ACTION, tool.getAction());
        return kinds;
    }

    private static void addIfDeclared(List<Kind> kinds, Kind kind, String value) {
        if (value != null) {
            kinds.add(kind);
        }
    }

    /**
     * The entity a {@code read}, {@code search}, {@code create} or {@code update} tool is over.
     *
     * @param tool the tool
     * @return the entity's name, or null for another kind of tool
     */
    public static String entityOf(ToolIntent tool) {
        if (tool.getRead() != null) {
            return tool.getRead();
        }
        if (tool.getSearch() != null) {
            return tool.getSearch();
        }
        return tool.getCreate() != null ? tool.getCreate() : tool.getUpdate();
    }

    /**
     * Why a tool may not write a member of an entity, or null when it may. A tool proposes what a
     * person could type into the record's form: never the key, a value the application computes or
     * owns, the status a flow or a transition moves, a file, or a list of keys.
     *
     * @param member the member
     * @param update whether the tool changes a record, as opposed to creating one
     * @return the reason, as the end of a sentence, or null
     */
    public static String notWritable(Member member, boolean update) {
        FieldIntent field = member.field();
        if (field != null) {
            if (field.isPrimaryKey()) {
                return "is the primary key";
            }
            if (field.isGenerated() || field.isCalculated() || field.isAggregate() || field.getNumber() != null
                    || field.getStampOn() != null) {
                return "is computed by the application";
            }
            if (field.isReadOnly()) {
                return "is read-only";
            }
            if (field.getFunction() != null) {
                return "is written by the application (function: " + field.getFunction() + ")";
            }
            if (update && field.isFixedAfterCreate()) {
                return "is fixed after the record is created";
            }
            return null;
        }
        RelationIntent relation = member.relation();
        if ("subset".equals(relation.getKind())) {
            return "is a subset relation, whose value is a list of keys";
        }
        if (relation.isEntityStatus() || relation.isLegacyDocumentStatus()) {
            return "is the status, which a transition or a flow moves";
        }
        if (relation.getFunction() != null) {
            return "is written by the application (function: " + relation.getFunction() + ")";
        }
        if (relation.isCalculated()) {
            return "is computed by the application";
        }
        if (relation.isReadOnly()) {
            return "is read-only";
        }
        if (update && (relation.isComposition() || relation.isFixedAfterCreate() || relation.isFixedOnceCreated())) {
            return "is fixed after the record is created";
        }
        return null;
    }

    /**
     * The tools that propose to run one transition, as its glue descriptor carries them: each with its
     * name and its description.
     *
     * @param transition the transition's name
     * @param model the intent
     * @return the entries, empty when no tool is over the transition
     */
    public static List<Map<String, Object>> transitionTools(String transition, IntentModel model) {
        List<Map<String, Object>> tools = new ArrayList<>();
        for (ToolIntent tool : model.getTools()) {
            if (transition != null && transition.equals(tool.getAction()) && kinds(tool).size() == 1) {
                tools.add(entry(tool));
            }
        }
        return tools;
    }

    /**
     * The members of an entity a tool may name, by authored name, in authored order: its fields, then
     * the relations it holds a column for (a to-one's foreign key, a subset's key list).
     *
     * @param entity the entity
     * @return the members
     */
    public static Map<String, Member> members(EntityIntent entity) {
        Map<String, Member> members = new LinkedHashMap<>();
        for (FieldIntent field : entity.getFields()) {
            if (field.getName() != null) {
                members.put(field.getName(), new Member(field.getName(), IntentNaming.pascalCase(field.getName()), field, null));
            }
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (relation.getName() != null && holdsColumn(relation)) {
                members.putIfAbsent(relation.getName(),
                        new Member(relation.getName(), IntentNaming.pascalCase(relation.getName()), null, relation));
            }
        }
        return members;
    }

    private static boolean holdsColumn(RelationIntent relation) {
        String kind = relation.getKind();
        return "manyToOne".equals(kind) || "oneToOne".equals(kind) || "subset".equals(kind);
    }

    /**
     * The tools over one entity, as its {@code .model} entry carries them: each with its name, its
     * description, its {@code kind} ({@code read}, {@code search}, {@code create} or {@code update})
     * and the properties it answers - or, for a create and an update, proposes to write - and a search
     * with the properties it is narrowed by and looks for text in. A member kept out of tools is in
     * none of the lists.
     *
     * @param entity the entity
     * @param model the intent
     * @return the entries, empty when no tool is over the entity
     */
    public static List<Map<String, Object>> entityTools(EntityIntent entity, IntentModel model) {
        List<Map<String, Object>> tools = new ArrayList<>();
        Map<String, Member> members = members(entity);
        for (ToolIntent tool : model.getTools()) {
            if (!entity.getName()
                       .equals(entityOf(tool))) {
                continue;
            }
            Map<String, Object> entry = entry(tool);
            boolean search = tool.getSearch() != null;
            if (tool.getCreate() != null || tool.getUpdate() != null) {
                // a tool that proposes writes what it names, never "every member"
                entry.put("kind", tool.getCreate() != null ? Kind.CREATE.key() : Kind.UPDATE.key());
                entry.put("fields", properties(tool.getFields(), members));
                tools.add(entry);
                continue;
            }
            entry.put("kind", search ? Kind.SEARCH.key() : Kind.READ.key());
            entry.put("fields", tool.getFields()
                                    .isEmpty() ? offered(members) : properties(tool.getFields(), members));
            if (search) {
                entry.put("by", properties(tool.getBy(), members));
                entry.put("text", properties(tool.getText(), members));
            }
            tools.add(entry);
        }
        return tools;
    }

    /**
     * The tools over one report, as its {@code .report} carries them: each with its name and its
     * description.
     *
     * @param report the report
     * @param model the intent
     * @return the entries, empty when no tool is over the report
     */
    public static List<Map<String, Object>> reportTools(ReportIntent report, IntentModel model) {
        List<Map<String, Object>> tools = new ArrayList<>();
        for (ToolIntent tool : model.getTools()) {
            if (report.getName() != null && report.getName()
                                                  .equals(tool.getReport())) {
                tools.add(entry(tool));
            }
        }
        return tools;
    }

    /**
     * What a report reads that is kept out of tools, as the authored paths: a field or relation
     * declared {@code tools: false} that a dimension, a column, a measure, a condition or a parameter
     * of the report names, on its source or one to-one hop away. A report over another model's entity
     * is not looked into - that model declares its own tools.
     *
     * @param report the report
     * @param model the intent
     * @return the paths, in the order they are met, each once
     */
    public static List<String> keptOutReads(ReportIntent report, IntentModel model) {
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        List<String> reads = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        texts.addAll(report.getDimensions());
        texts.addAll(report.getColumns());
        texts.addAll(report.getMeasures());
        addAll(texts, report.getFilter(), report.getHaving(), report.getDate(), report.getDebit(), report.getCredit(), report.getAccount(),
                report.getCorrespondence());
        if (report.getAging() != null) {
            addAll(texts, report.getAging()
                                .getDue(),
                    report.getAging()
                          .getAmount(),
                    report.getAging()
                          .getDate());
        }
        report.getParameters()
              .forEach(parameter -> addAll(texts, parameter.getTarget()));
        collectKeptOut(texts, byName.get(report.getSource()), byName, reads);
        report.getUnion()
              .forEach(member -> {
                  List<String> memberTexts = new ArrayList<>(member.getColumns()
                                                                   .values());
                  addAll(memberTexts, member.getCounterparty(), member.getDate(), member.getDue(), member.getAmount(), member.getDebit(),
                          member.getCredit(), member.getFilter());
                  collectKeptOut(memberTexts, member.getModel() == null ? byName.get(member.getSource()) : null, byName, reads);
              });
        return reads;
    }

    private static void addAll(List<String> texts, String... values) {
        for (String value : values) {
            if (value != null) {
                texts.add(value);
            }
        }
    }

    private static void collectKeptOut(List<String> texts, EntityIntent source, Map<String, EntityIntent> byName, List<String> reads) {
        if (source == null) {
            return;
        }
        for (String text : texts) {
            if (text == null) {
                continue;
            }
            java.util.regex.Matcher paths = PATH.matcher(text);
            while (paths.find()) {
                String path = paths.group();
                if (readsKeptOut(path.split("\\."), source, byName) && !reads.contains(path)) {
                    reads.add(path);
                }
            }
        }
    }

    /** Whether a dotted path, read from an entity, reaches a member kept out of tools. */
    private static boolean readsKeptOut(String[] segments, EntityIntent entity, Map<String, EntityIntent> byName) {
        EntityIntent current = entity;
        for (int i = 0; i < segments.length && current != null; i++) {
            Member member = members(current).get(segments[i]);
            if (member == null) {
                return false;
            }
            if (member.keptOutOfTools()) {
                return true;
            }
            if (member.relation() == null || member.relation()
                                                   .isCrossModel()) {
                return false;
            }
            current = byName.get(member.relation()
                                       .getTo());
            if (i == segments.length - 1 && current != null) {
                // a bare to-one relation shows its target by the target's label
                return labelReadsKeptOut(current, member.relation());
            }
        }
        return false;
    }

    private static boolean labelReadsKeptOut(EntityIntent target, RelationIntent relation) {
        Map<String, Member> members = members(target);
        if (target.getLabel() != null) {
            java.util.regex.Matcher parts = PATH.matcher(target.getLabel());
            while (parts.find()) {
                Member part = members.get(parts.group()
                                               .split("\\.")[0]);
                if (part != null && part.keptOutOfTools()) {
                    return true;
                }
            }
            return false;
        }
        String label = IntentEntities.labelFieldOf(target, relation);
        return members.values()
                      .stream()
                      .anyMatch(member -> member.property()
                                                .equals(label)
                              && member.keptOutOfTools());
    }

    private static Map<String, Object> entry(ToolIntent tool) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", tool.getName());
        entry.put("description", tool.getDescription()
                                     .strip());
        return entry;
    }

    /** Every member a tool may answer, as property names. */
    private static List<String> offered(Map<String, Member> members) {
        List<String> properties = new ArrayList<>();
        for (Member member : members.values()) {
            if (!member.keptOutOfTools()) {
                properties.add(member.property());
            }
        }
        return properties;
    }

    /** The named members as property names; one kept out of tools, or unknown, is left out. */
    private static List<String> properties(List<String> names, Map<String, Member> members) {
        List<String> properties = new ArrayList<>();
        for (String name : names) {
            Member member = name == null ? null : members.get(name.trim());
            if (member != null && !member.keptOutOfTools() && !properties.contains(member.property())) {
                properties.add(member.property());
            }
        }
        return properties;
    }
}
