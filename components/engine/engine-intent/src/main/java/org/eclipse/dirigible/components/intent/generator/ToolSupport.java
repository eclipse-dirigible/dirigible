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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.LifecycleStages;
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

    /** The field types an aggregate groups by the period of. */
    private static final Set<String> PERIOD_TYPES = Set.of("date", "timestamp");

    /**
     * The field types an aggregate groups by the value of: the ones whose values name a kind of record.
     * A decimal is a quantity and a long text is prose - neither is a group.
     */
    private static final Set<String> VALUE_TYPES = Set.of("string", "integer", "int", "long", "boolean", "uuid", "month", "week");

    /** The field types an aggregate sums and averages. */
    private static final Set<String> NUMERIC_TYPES = Set.of("integer", "int", "long", "decimal", "double");

    /** A measure of an aggregate: {@code sum(total)}, {@code avg(total)}. */
    private static final Pattern MEASURE = Pattern.compile("\\s*([A-Za-z]+)\\s*\\(\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*\\)\\s*");

    /** The functions a measure of an aggregate may compute. */
    private static final Set<String> MEASURE_FUNCTIONS = Set.of("sum", "avg");

    private ToolSupport() {}

    /** What a tool offers. */
    public enum Kind {
        /** One record of an entity, by its key. */
        READ("read"),
        /** A page of an entity's records. */
        SEARCH("search"),
        /** An entity's records counted, summed and averaged by group. */
        AGGREGATE("aggregate"),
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

        /**
         * How an aggregate groups by the member: by the period of a date, by the target of a to-one
         * relation of this model, or by the value of a field that names a kind of record.
         *
         * @return the grouping, or null when the member is nothing to group by
         */
        public Grouping grouping() {
            if (relation != null) {
                return isComparable() && !relation.isCrossModel() ? Grouping.RELATION : null;
            }
            if (field.getType() == null || field.isPrimaryKey()) {
                return null;
            }
            if (PERIOD_TYPES.contains(field.getType())) {
                return Grouping.PERIOD;
            }
            return VALUE_TYPES.contains(field.getType()) ? Grouping.VALUE : null;
        }

        /**
         * Whether an aggregate may sum and average the member.
         *
         * @return true for a numeric field that is not the key
         */
        public boolean isNumeric() {
            return field != null && field.getType() != null && NUMERIC_TYPES.contains(field.getType()) && !field.isPrimaryKey();
        }

        /**
         * Whether the member is a date an aggregate's window may be over.
         *
         * @return true for a date or timestamp field
         */
        public boolean isDate() {
            return field != null && field.getType() != null && PERIOD_TYPES.contains(field.getType());
        }
    }

    /** How an aggregate groups by a dimension. */
    public enum Grouping {
        /** A date or timestamp, by the period it falls in. */
        PERIOD("period"),
        /** A to-one relation, by its target - answered by the target's label. */
        RELATION("relation"),
        /** A field, by its value. */
        VALUE("value");

        private final String key;

        Grouping(String key) {
            this.key = key;
        }

        /**
         * The word the grouping is written as in the model.
         *
         * @return the key
         */
        public String key() {
            return key;
        }
    }

    /**
     * A measure of an aggregate as authored: a function over a field.
     *
     * @param function {@code sum} or {@code avg}
     * @param field the authored name of the field
     */
    public record Measure(String function, String field) {
    }

    /**
     * Reads a measure of an aggregate: {@code sum(total)}, {@code avg(total)}.
     *
     * @param text the authored measure
     * @return the measure, or null when the text is not a function over one name
     */
    public static Measure measure(String text) {
        Matcher parts = text == null ? null : MEASURE.matcher(text);
        if (parts == null || !parts.matches()) {
            return null;
        }
        return new Measure(parts.group(1)
                                .toLowerCase(Locale.ROOT),
                parts.group(2));
    }

    /**
     * Whether an aggregate computes the function of a measure.
     *
     * @param measure the measure
     * @return true for {@code sum} and {@code avg}
     */
    public static boolean isComputed(Measure measure) {
        return MEASURE_FUNCTIONS.contains(measure.function());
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
        addIfDeclared(kinds, Kind.AGGREGATE, tool.getAggregate());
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
     * The entity a {@code read}, {@code search}, {@code aggregate}, {@code create} or {@code update}
     * tool is over.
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
        if (tool.getAggregate() != null) {
            return tool.getAggregate();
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
     * description, its {@code kind} ({@code read}, {@code search}, {@code aggregate}, {@code create} or
     * {@code update}) and the properties it answers, the primary key always among them - or, for a
     * create and an update, proposes to write -, a search with the properties it is narrowed by and
     * looks for text in, and an aggregate with what {@link #aggregate} adds. A member kept out of tools
     * is in none of the lists. A read and a search name in {@code labels} the to-one relations among
     * their properties that are answered with their target's label too (#9558); a create and an update
     * the ones their review shows by it, and an update in {@code recordLabel} the property its review
     * names the record by (#9728).
     *
     * @param entity the entity
     * @param model the intent
     * @param otherModels who may read a relation's target of another model, as that model says; null
     *        when it says nothing, and the relation is then answered without a label
     * @return the entries, empty when no tool is over the entity
     */
    public static List<Map<String, Object>> entityTools(EntityIntent entity, IntentModel model,
            Function<RelationIntent, ReadRules> otherModels) {
        List<Map<String, Object>> tools = new ArrayList<>();
        Map<String, Member> members = members(entity);
        for (ToolIntent tool : model.getTools()) {
            if (!entity.getName()
                       .equals(entityOf(tool))) {
                continue;
            }
            Map<String, Object> entry = entry(tool);
            if (tool.getAggregate() != null) {
                aggregate(entry, tool, entity, members, model);
                tools.add(entry);
                continue;
            }
            boolean search = tool.getSearch() != null;
            if (tool.getCreate() != null || tool.getUpdate() != null) {
                // a tool that proposes writes what it names, never "every member"
                entry.put("kind", tool.getCreate() != null ? Kind.CREATE.key() : Kind.UPDATE.key());
                entry.put("fields", properties(tool.getFields(), members));
                // the review names what a relation points at to the person who confirms - never to the
                // assistant, so a label kept out of tools is shown there (#9728)
                putLabels(entry, members, model, otherModels, true);
                String label = IntentEntities.viewLabelFieldOf(entity, null);
                if (tool.getUpdate() != null && !label.isEmpty()) {
                    entry.put("recordLabel", label);
                }
                tools.add(entry);
                continue;
            }
            entry.put("kind", search ? Kind.SEARCH.key() : Kind.READ.key());
            List<String> answered = tool.getFields()
                                        .isEmpty() ? offered(members) : properties(tool.getFields(), members);
            entry.put("fields", withKey(answered, entity, model));
            putLabels(entry, members, model, otherModels, false);
            if (search) {
                entry.put("by", properties(tool.getBy(), members));
                entry.put("text", properties(tool.getText(), members));
            }
            tools.add(entry);
        }
        return tools;
    }

    /**
     * What an aggregate adds to its entry: the {@code dimensions} it may group by (each a property with
     * how it is grouped), the {@code measures} it computes (each a function over a property, under the
     * name its result has), the {@code date} property its window is over, its own {@code minGroup}, and
     * - for an entity with a lifecycle - the {@code scopeProperty} and {@code scopeValues} that keep
     * the records outside the stage it counts out of every group.
     */
    private static void aggregate(Map<String, Object> entry, ToolIntent tool, EntityIntent entity, Map<String, Member> members,
            IntentModel model) {
        entry.put("kind", Kind.AGGREGATE.key());
        List<Map<String, Object>> dimensions = new ArrayList<>();
        for (String name : tool.getDimensions()) {
            Member member = name == null ? null : members.get(name.trim());
            Grouping grouping = member == null || member.keptOutOfTools() ? null : member.grouping();
            if (grouping != null) {
                Map<String, Object> dimension = new LinkedHashMap<>();
                dimension.put("name", member.property());
                dimension.put("grouping", grouping.key());
                dimensions.add(dimension);
            }
        }
        entry.put("dimensions", dimensions);
        List<Map<String, Object>> measures = new ArrayList<>();
        for (String text : tool.getMeasures()) {
            Measure measure = measure(text);
            Member member = measure == null ? null : members.get(measure.field());
            if (member != null && member.isNumeric() && !member.keptOutOfTools() && isComputed(measure)) {
                Map<String, Object> computed = new LinkedHashMap<>();
                computed.put("name", IntentNaming.pascalCase(measure.function()) + member.property());
                computed.put("function", measure.function());
                computed.put("property", member.property());
                measures.add(computed);
            }
        }
        entry.put("measures", measures);
        Member date = tool.getDate() == null ? null
                : members.get(tool.getDate()
                                  .trim());
        if (date != null && date.isDate() && !date.keptOutOfTools()) {
            entry.put("date", date.property());
        }
        if (tool.getMinGroup() != null) {
            entry.put("minGroup", tool.getMinGroup());
        }
        List<Integer> stage = scopeOf(tool, entity, model);
        if (!stage.isEmpty()) {
            entry.put("scopeProperty", IntentNaming.pascalCase(LifecycleStages.statusRelation(entity)
                                                                              .getName()));
            entry.put("scopeValues", stage);
        }
    }

    /**
     * The statuses of the records an aggregate counts, as a report's {@code scope:} reads them
     * (dirigible #6645): the seed ids of the declared stage, {@code live} when none is declared, and
     * every status - an empty list - for {@code scope: all}, for an entity without a lifecycle, and
     * where the status nomenclature classifies no row of the stage (another model's included).
     *
     * @param tool the aggregate
     * @param entity the entity it is over
     * @param model the intent
     * @return the status ids to keep, empty for every status
     */
    public static List<Integer> scopeOf(ToolIntent tool, EntityIntent entity, IntentModel model) {
        RelationIntent status = LifecycleStages.statusRelation(entity);
        String declared = normalizedScope(tool);
        if (status == null || status.getTo() == null || status.isCrossModel() || LifecycleStages.SCOPE_ALL.equals(declared)) {
            return List.of();
        }
        List<Integer> ids = LifecycleStages.stagesOf(model, status.getTo())
                                           .get(declared == null ? LifecycleStages.LIVE : declared);
        return ids == null ? List.of() : List.copyOf(ids);
    }

    /**
     * What the author of an aggregate over an entity with a lifecycle is told when nothing says which
     * of its records count: no {@code scope:} and no seed row of the status nomenclature classified as
     * live - so drafts and cancelled records are in every group, as a report's would be.
     *
     * @param entity the entity
     * @param model the intent
     * @return one sentence per such aggregate over the entity
     */
    public static List<String> unscopedAggregates(EntityIntent entity, IntentModel model) {
        List<String> advice = new ArrayList<>();
        RelationIntent status = LifecycleStages.statusRelation(entity);
        if (status == null) {
            return advice;
        }
        for (ToolIntent tool : model.getTools()) {
            if (entity.getName()
                      .equals(tool.getAggregate())
                    && normalizedScope(tool) == null && scopeOf(tool, entity, model).isEmpty()) {
                advice.add("tool [" + tool.getName() + "] aggregates [" + entity.getName() + "], which carries a lifecycle status ["
                        + status.getName() + "], but no seed row of [" + status.getTo()
                        + "] is classified as live - draft, cancelled and voided records are counted in every group. Classify the"
                        + " seed rows with `stage:` (draft/live/cancelled/void), or declare `scope: all` to count them" + " deliberately.");
            }
        }
        return advice;
    }

    /**
     * The {@code scope:} of an aggregate as compared: trimmed, in lower case.
     *
     * @param tool the aggregate
     * @return the scope, or null when none is declared
     */
    public static String normalizedScope(ToolIntent tool) {
        return tool.getScope() == null || tool.getScope()
                                              .isBlank() ? null
                                                      : tool.getScope()
                                                            .trim()
                                                            .toLowerCase(Locale.ROOT);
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
                // the Name a `label:` generates is no authored member
                return "name".equalsIgnoreCase(segments[i]) && labelExpressionReadsKeptOut(current, byName, new HashSet<>());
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
                return labelReadsKeptOut(current, member.relation(), byName);
            }
        }
        return false;
    }

    /**
     * Whether showing a to-one relation by its target's label reads a member kept out of tools.
     *
     * @param target the relation's target entity
     * @param relation the relation
     * @param byName the entities of the target's model
     * @return true when the label is, or is built from, a member declared {@code tools: false}
     */
    public static boolean labelReadsKeptOut(EntityIntent target, RelationIntent relation, Map<String, EntityIntent> byName) {
        return labelReadsKeptOut(target, IntentEntities.labelFieldOf(target, relation), byName);
    }

    /**
     * {@link #labelReadsKeptOut} for the label the generated views and an assistant are shown, which
     * may be a field a printout is not labelled by.
     *
     * @param target the relation's target entity
     * @param relation the relation
     * @param byName the entities of the target's model
     * @return true when the label is, or is built from, a member declared {@code tools: false}
     */
    public static boolean viewLabelReadsKeptOut(EntityIntent target, RelationIntent relation, Map<String, EntityIntent> byName) {
        return labelReadsKeptOut(target, IntentEntities.viewLabelFieldOf(target, relation), byName);
    }

    private static boolean labelReadsKeptOut(EntityIntent target, String label, Map<String, EntityIntent> byName) {
        if (target.getLabel() != null) {
            return labelExpressionReadsKeptOut(target, byName, new HashSet<>());
        }
        return members(target).values()
                              .stream()
                              .anyMatch(member -> member.property()
                                                        .equals(label)
                                      && member.keptOutOfTools());
    }

    /**
     * Whether the {@code Name} a {@code label:} generates is built from a member kept out of tools -
     * its own, one a relation away ({@code {customer.taxNumber}}), or one the related record's own
     * label is built from ({@code {customer.name}}).
     *
     * @param seen the entities whose label is being read already: a label may name its own entity
     */
    private static boolean labelExpressionReadsKeptOut(EntityIntent target, Map<String, EntityIntent> byName, Set<String> seen) {
        if (target.getLabel() == null || !seen.add(target.getName())) {
            return false;
        }
        Map<String, Member> members = members(target);
        Matcher parts = PATH.matcher(target.getLabel());
        while (parts.find()) {
            String[] segments = parts.group()
                                     .split("\\.");
            Member part = members.get(segments[0]);
            if (part == null) {
                continue;
            }
            if (part.keptOutOfTools()) {
                return true;
            }
            EntityIntent related = segments.length < 2 || part.relation() == null || part.relation()
                                                                                         .isCrossModel() ? null
                                                                                                 : byName.get(part.relation()
                                                                                                                  .getTo());
            if (related == null) {
                continue;
            }
            Member read = members(related).get(segments[1]);
            if (read == null ? "name".equalsIgnoreCase(segments[1]) && labelExpressionReadsKeptOut(related, byName, seen)
                    : read.keptOutOfTools()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Puts the entry's {@code labels}: the to-one relations among its {@code fields} whose target may
     * be named by its label (#9558) - not a subset, whose value is a list of keys, and, unless only the
     * person reads it, not one whose label is kept out of tools. A target of another model brings the
     * roles that may read it, which this model does not hold.
     */
    private static void putLabels(Map<String, Object> entry, Map<String, Member> members, IntentModel model,
            Function<RelationIntent, ReadRules> otherModels, boolean readByThePerson) {
        List<?> answered = (List<?>) entry.get("fields");
        List<Map<String, Object>> labels = new ArrayList<>();
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        for (Member member : members.values()) {
            RelationIntent relation = member.relation();
            if (relation == null || !member.isComparable() || !answered.contains(member.property())) {
                continue;
            }
            Map<String, Object> label = new LinkedHashMap<>();
            label.put("name", member.property());
            if (relation.isCrossModel()) {
                ReadRules rules = otherModels.apply(relation);
                if (rules == null || !readByThePerson && rules.labelKeptOutOfTools()) {
                    continue;
                }
                label.put("roleRead", rules.roleRead());
                label.put("roleWrite", rules.roleWrite());
                label.put("perspectiveRole", rules.perspectiveRole());
            } else {
                EntityIntent target = byName.get(relation.getTo());
                if (target == null || !readByThePerson && viewLabelReadsKeptOut(target, relation, byName)) {
                    continue;
                }
            }
            labels.add(label);
        }
        if (!labels.isEmpty()) {
            entry.put("labels", labels);
        }
    }

    /**
     * What another model says of who may read a relation's target.
     *
     * @param roleRead the comma-separated roles that read it, blank when nothing gates the read
     * @param roleWrite the comma-separated roles that write it, who read it too
     * @param perspectiveRole the role its perspective asks for, blank for none
     * @param labelKeptOutOfTools whether the label the relation shows it by is {@code tools: false}
     */
    public record ReadRules(String roleRead, String roleWrite, String perspectiveRole, boolean labelKeptOutOfTools) {
    }

    /**
     * The properties of an entity no tool may answer, as the comma-separated list its model carries for
     * the models that point at it (#9558): each member declared {@code tools: false}, and the
     * {@code Name} of a {@code label:} built from one.
     *
     * @param entity the entity
     * @param byName the entities of its model
     * @return the property names, empty when every member may be answered
     */
    public static String keptOutProperties(EntityIntent entity, Map<String, EntityIntent> byName) {
        Set<String> properties = new LinkedHashSet<>();
        for (Member member : members(entity).values()) {
            if (member.keptOutOfTools()) {
                properties.add(member.property());
            }
        }
        if (labelExpressionReadsKeptOut(entity, byName, new HashSet<>())) {
            properties.add("Name");
        }
        return String.join(",", properties);
    }

    private static Map<String, Object> entry(ToolIntent tool) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", tool.getName());
        if (tool.getTitle() != null) {
            entry.put("title", tool.getTitle()
                                   .strip());
        }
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

    /**
     * The properties a read or a search answers, led by the record's key when they do not name it: an
     * answered record without its id cannot be handed to another tool.
     */
    private static List<String> withKey(List<String> properties, EntityIntent entity, IntentModel model) {
        String key = keyProperty(entity, model);
        if (key != null && !properties.contains(key)) {
            properties.add(0, key);
        }
        return properties;
    }

    /**
     * The property of an entity's primary key: the declared one, or the one the model generation gives
     * a file child and an export's ledger, which declare none.
     */
    private static String keyProperty(EntityIntent entity, IntentModel model) {
        for (FieldIntent field : entity.getFields()) {
            if (field.isPrimaryKey() && field.getName() != null) {
                return IntentNaming.pascalCase(field.getName());
            }
        }
        boolean synthesized = entity.isFileChild() || ExportSupport.ledgerEntities(model)
                                                                   .contains(entity.getName());
        return synthesized ? "Id" : null;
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
