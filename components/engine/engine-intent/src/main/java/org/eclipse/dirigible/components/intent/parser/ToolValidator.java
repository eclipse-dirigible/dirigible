/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.parser;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.intent.generator.IntentEntities;
import org.eclipse.dirigible.components.intent.generator.ToolSupport;
import org.eclipse.dirigible.components.intent.generator.ToolSupport.Kind;
import org.eclipse.dirigible.components.intent.generator.ToolSupport.Member;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.LifecycleStages;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.ReportIntent;
import org.eclipse.dirigible.components.intent.model.ToolIntent;

/**
 * The rules of the {@code tools:} block (dirigible #9351): what an application offers to
 * assistants.
 *
 * <p>
 * A tool that names something the intent does not declare is refused here, as is one that would
 * answer a field or relation declared {@code tools: false} - in its result, as an argument, or
 * through the report it reads. Nothing about a tool is decided later than this: the generators
 * write what passed.
 */
final class ToolValidator {

    /** A fully qualified Java class name - what an {@code endpoint:} names. */
    private static final Pattern QUALIFIED_CLASS_NAME = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+");

    private static final String TRANSITION = "a transition";

    /** What a {@code title:} that says nothing is refused with, after the tool's name. */
    private static final String EMPTY_TITLE = " declares an empty `title` - write what a person reads for the tool, or remove the key";

    private static final String EMPTY_ROLES = " declares an empty `roles` - list the roles that may call the tool, or remove the key";

    private ToolValidator() {}

    /**
     * Validates every tool of the intent.
     *
     * @param model the typed model
     * @param issues the issues collected so far, appended to
     */
    static void validate(IntentModel model, List<String> issues) {
        Map<String, EntityIntent> entities = IntentEntities.byName(model);
        Map<String, ReportIntent> reports = new HashMap<>();
        model.getReports()
             .stream()
             .filter(report -> report.getName() != null)
             .forEach(report -> reports.put(report.getName(), report));
        rejectKeptOutKeys(model, issues);
        Map<String, String> actions = actionNames(model);
        Set<String> names = new HashSet<>();
        Map<String, String> endpoints = new HashMap<>();
        for (ToolIntent tool : model.getTools()) {
            if (tool.getName() == null || tool.getName()
                                              .isBlank()) {
                issues.add("tool has no name");
                continue;
            }
            String name = tool.getName();
            String subject = "tool [" + name + "]";
            if (!names.add(name)) {
                issues.add("duplicate tool [" + name + "]");
            }
            if (name.length() > ToolSupport.MAX_NAME_LENGTH || !ToolSupport.NAME.matcher(name)
                                                                                .matches()) {
                issues.add(subject + " is not a tool name - lower-case words joined by single underscores, each starting with a"
                        + " letter, at most " + ToolSupport.MAX_NAME_LENGTH + " characters (find_customers)");
            }
            if (tool.getDescription() == null || tool.getDescription()
                                                     .isBlank()) {
                issues.add(subject + " has no description - the description is what an assistant chooses the tool by");
            }
            if (tool.getTitle() != null && tool.getTitle()
                                               .isBlank()) {
                issues.add(subject + EMPTY_TITLE);
            }
            List<Kind> kinds = ToolSupport.kinds(tool);
            if (kinds.size() != 1) {
                issues.add(subject + (kinds.isEmpty() ? " offers nothing"
                        : " declares " + kinds.stream()
                                              .map(Kind::key)
                                              .collect(Collectors.joining(", ")))
                        + " - a tool offers exactly one of read, search, aggregate, report, endpoint, create, update or action");
                continue;
            }
            Kind kind = kinds.get(0);
            rejectKeysOfOtherKinds(tool, kind, subject, issues);
            switch (kind) {
                case READ -> validateEntityTool(tool, kind, subject, entities, model, issues);
                case SEARCH -> validateEntityTool(tool, kind, subject, entities, model, issues);
                case AGGREGATE -> validateAggregateTool(tool, subject, entities, model, issues);
                case REPORT -> validateReportTool(tool, subject, reports, model, issues);
                case ENDPOINT -> validateEndpointTool(tool, subject, endpoints, IntentParser.declaredRoles(model), issues);
                case CREATE -> validateWriteTool(tool, kind, subject, entities, model, issues);
                case UPDATE -> validateWriteTool(tool, kind, subject, entities, model, issues);
                case ACTION -> validateActionTool(tool, subject, actions, issues);
            }
        }
    }

    /**
     * The names an {@code action:} may mean, each with what it is: a transition, which a tool may
     * propose, or an on-demand action or a create-from, which it may not.
     */
    private static Map<String, String> actionNames(IntentModel model) {
        Map<String, String> names = new HashMap<>();
        model.getActions()
             .forEach(action -> names.put(action.getName(), "an on-demand action"));
        model.getGenerates()
             .forEach(generates -> names.put(generates.getName(), "a create-from"));
        model.getTransitions()
             .forEach(transition -> names.put(transition.getName(), TRANSITION));
        names.remove(null);
        return names;
    }

    /** A record is read by its key, so the key is never kept out of tools. */
    private static void rejectKeptOutKeys(IntentModel model, List<String> issues) {
        model.getEntities()
             .forEach(entity -> entity.getFields()
                                      .stream()
                                      .filter(field -> field.isPrimaryKey() && field.isKeptOutOfTools())
                                      .forEach(field -> issues.add("entity [" + entity.getName() + "] field [" + field.getName()
                                              + "] is the primary key so it cannot be kept out of tools (a tool reads a record by it)")));
    }

    /**
     * {@code by} and {@code text} are a search's, {@code fields} a read's or a search's, and
     * {@code dimensions}, {@code measures}, {@code date}, {@code minGroup} and {@code scope} an
     * aggregate's.
     */
    private static void rejectKeysOfOtherKinds(ToolIntent tool, Kind kind, String subject, List<String> issues) {
        if (kind != Kind.AGGREGATE) {
            Map<String, Boolean> declared = new java.util.LinkedHashMap<>();
            declared.put("dimensions", !tool.getDimensions()
                                            .isEmpty());
            declared.put("measures", !tool.getMeasures()
                                          .isEmpty());
            declared.put("date", tool.getDate() != null);
            declared.put("minGroup", tool.getMinGroup() != null);
            declared.put("scope", tool.getScope() != null);
            declared.forEach((key, present) -> {
                if (present) {
                    issues.add(subject + " declares " + key + ", but only an aggregate groups and counts records");
                }
            });
        }
        if (kind != Kind.SEARCH && !tool.getBy()
                                        .isEmpty()) {
            issues.add(subject + " declares by, but only a search is narrowed by arguments");
        }
        if (kind != Kind.SEARCH && !tool.getText()
                                        .isEmpty()) {
            issues.add(subject + " declares text, but only a search looks for text");
        }
        if (kind != Kind.ENDPOINT && tool.getRoles() != null) {
            issues.add(subject + " declares roles, but only an endpoint names its own - a tool over an entity, a report or a"
                    + " transition is offered to the roles its `permissions` grant");
        }
        boolean entityTool = kind == Kind.SEARCH || kind == Kind.READ || kind == Kind.CREATE || kind == Kind.UPDATE;
        if (!entityTool && !tool.getFields()
                                .isEmpty()) {
            issues.add(subject + " declares fields, but only a read or a search of an entity chooses what it answers, and only a"
                    + " create or an update what it writes");
        }
    }

    /**
     * The entity an entity tool is over, or null with the reason reported: unknown, or an extension.
     */
    private static EntityIntent entityOf(ToolIntent tool, Kind kind, String subject, Map<String, EntityIntent> entities, IntentModel model,
            List<String> issues) {
        String entityName = ToolSupport.entityOf(tool);
        EntityIntent entity = entities.get(entityName);
        if (entity == null) {
            issues.add(subject + " references unknown entity [" + entityName + "]"
                    + UnknownKeyValidator.suggestion(String.valueOf(entityName), entities.keySet())
                    + (ownedByAnotherModel(entityName, model)
                            ? " - it is another model's entity, and a tool is declared in the model that" + " owns what it reads"
                            : ""));
            return null;
        }
        if (entity.getExtend() != null) {
            issues.add(subject + " " + kind.key() + "s [" + entityName + "], an extension of another model's entity - it has no"
                    + " records of its own to offer");
            return null;
        }
        return entity;
    }

    private static void validateEntityTool(ToolIntent tool, Kind kind, String subject, Map<String, EntityIntent> entities,
            IntentModel model, List<String> issues) {
        EntityIntent entity = entityOf(tool, kind, subject, entities, model, issues);
        if (entity == null) {
            return;
        }
        Map<String, Member> members = ToolSupport.members(entity);
        for (String by : distinct(tool.getBy(), "by", subject, issues)) {
            Member member = member(by, "by", entity, members, subject, issues);
            if (member != null && !member.isComparable()) {
                issues.add(subject + " by [" + by + "] is a subset relation - its value is a list of keys, which an argument cannot be"
                        + " compared with");
            }
        }
        for (String text : distinct(tool.getText(), "text", subject, issues)) {
            Member member = member(text, "text", entity, members, subject, issues);
            if (member != null && !member.isText()) {
                issues.add(subject + " text [" + text + "] is not a string or text field of [" + entity.getName()
                        + "] - a search looks for its query in text only");
            }
        }
        for (String field : distinct(tool.getFields(), "fields", subject, issues)) {
            member(field, "fields", entity, members, subject, issues);
        }
        if (members.values()
                   .stream()
                   .allMatch(Member::keptOutOfTools)) {
            issues.add(subject + " " + kind.key() + "s [" + entity.getName() + "], but every field of it is kept out of tools");
        }
    }

    /**
     * An aggregate answers counts, sums and averages, never a record - so what it may group by and
     * compute is declared, and each is held to what a group is: a date by its period, a to-one relation
     * of this model by its target, a field whose values name a kind of record; a sum or an average of a
     * numeric field.
     */
    private static void validateAggregateTool(ToolIntent tool, String subject, Map<String, EntityIntent> entities, IntentModel model,
            List<String> issues) {
        EntityIntent entity = entityOf(tool, Kind.AGGREGATE, subject, entities, model, issues);
        if (entity == null) {
            return;
        }
        Map<String, Member> members = ToolSupport.members(entity);
        List<String> dimensions = distinct(tool.getDimensions(), "dimensions", subject, issues);
        if (tool.getDimensions()
                .isEmpty()) {
            issues.add(subject + " aggregates [" + entity.getName() + "] by nothing - declare the dimensions it may group by"
                    + " (dimensions: [issuedOn, customer])");
        }
        for (String dimension : dimensions) {
            Member member = member(dimension, "dimensions", entity, members, subject, issues);
            if (member != null) {
                validateDimension(member, entity, entities, subject, issues);
            }
        }
        Set<String> computed = new HashSet<>();
        for (String text : distinct(tool.getMeasures(), "measures", subject, issues)) {
            ToolSupport.Measure measure = ToolSupport.measure(text);
            if (measure == null || !ToolSupport.isComputed(measure)) {
                issues.add(subject + " measures [" + text + "] is not a measure of an aggregate - sum(<field>) or avg(<field>); the"
                        + " number of records is always answered");
                continue;
            }
            Member member = member(measure.field(), "measures", entity, members, subject, issues);
            if (member != null && !member.isNumeric()) {
                issues.add(subject + " measures [" + text + "] is not over a numeric field of [" + entity.getName()
                        + "] - only a number that is not the key is summed and averaged");
            } else if (member != null && !computed.add(measure.function() + "(" + measure.field() + ")")) {
                issues.add(subject + " measures names [" + measure.function() + "(" + measure.field() + ")] more than once");
            }
        }
        if (tool.getDate() != null) {
            Member date = member(tool.getDate()
                                     .trim(),
                    "date", entity, members, subject, issues);
            if (date != null && !date.isDate()) {
                issues.add(subject + " date [" + tool.getDate()
                                                     .trim()
                        + "] is not a date or timestamp field of [" + entity.getName() + "] - the from / to window is over a date");
            }
        }
        if (tool.getMinGroup() != null && tool.getMinGroup() < 1) {
            issues.add(subject + " minGroup [" + tool.getMinGroup() + "] is not a group size - the fewest records a group has to be"
                    + " answered, 1 or more");
        }
        validateAggregateScope(tool, entity, subject, model, issues);
    }

    private static void validateDimension(Member member, EntityIntent entity, Map<String, EntityIntent> entities, String subject,
            List<String> issues) {
        String named = subject + " dimensions [" + member.name() + "]";
        RelationIntent relation = member.relation();
        if (relation != null && !member.isComparable()) {
            issues.add(named + " is a subset relation - its value is a list of keys, which is no group");
        } else if (relation != null && relation.isCrossModel()) {
            issues.add(named + " is a relation to [" + relation.getTo() + "] of model [" + relation.getModel()
                    + "] - an aggregate groups by a relation of its own model, which it can name by the target's label; offer a"
                    + " report over both models as a report tool instead");
        } else if (relation != null) {
            EntityIntent target = entities.get(relation.getTo());
            if (target != null && ToolSupport.viewLabelReadsKeptOut(target, relation, entities)) {
                issues.add(named + " is answered by the label of [" + target.getName()
                        + "], which is kept out of tools (tools: false) - no tool answers it");
            }
        } else if (member.field()
                         .isPrimaryKey()) {
            issues.add(named + " is the key of [" + entity.getName() + "] - a group by it is one record, which an aggregate does"
                    + " not answer");
        } else if (member.grouping() == null) {
            issues.add(named + " is a [" + member.field()
                                                 .getType()
                    + "] field - an aggregate groups by a date, a to-one relation, or a string, whole number, boolean, month or"
                    + " week field");
        }
    }

    /**
     * An aggregate's {@code scope} is a report's (dirigible #6645): {@code all}, or a stage the status
     * nomenclature of the entity classifies in this model.
     */
    private static void validateAggregateScope(ToolIntent tool, EntityIntent entity, String subject, IntentModel model,
            List<String> issues) {
        String scope = ToolSupport.normalizedScope(tool);
        if (scope == null) {
            return;
        }
        String named = subject + " scope [" + tool.getScope()
                                                  .trim()
                + "]";
        if (!LifecycleStages.SCOPE_ALL.equals(scope) && !LifecycleStages.STAGES.contains(scope)) {
            issues.add(named + " is unknown - expected `" + LifecycleStages.SCOPE_ALL + "` or one of "
                    + new java.util.TreeSet<>(LifecycleStages.STAGES));
            return;
        }
        RelationIntent status = LifecycleStages.statusRelation(entity);
        if (status == null) {
            issues.add(named + " requires [" + entity.getName() + "] to declare a `function: EntityStatus` relation - a scope"
                    + " counts the records of a lifecycle stage");
        } else if (!LifecycleStages.SCOPE_ALL.equals(scope) && status.isCrossModel()) {
            issues.add(named + " cannot resolve: the status nomenclature [" + status.getTo() + "] belongs to model [" + status.getModel()
                    + "], so its stages are not declared here");
        } else if (!LifecycleStages.SCOPE_ALL.equals(scope) && ToolSupport.scopeOf(tool, entity, model)
                                                                          .isEmpty()) {
            issues.add(named + " matches no seed row of [" + status.getTo() + "] - classify its seed rows with `stage:`");
        }
    }

    /**
     * The named member of the entity, or null with the reason reported: unknown, or kept out of tools.
     */
    private static Member member(String name, String key, EntityIntent entity, Map<String, Member> members, String subject,
            List<String> issues) {
        Member member = members.get(name);
        if (member == null) {
            issues.add(subject + " " + key + " [" + name + "] is not a field or a to-one relation of [" + entity.getName() + "]"
                    + UnknownKeyValidator.suggestion(name, members.keySet()));
            return null;
        }
        if (member.keptOutOfTools()) {
            issues.add(subject + " " + key + " [" + name + "] is kept out of tools (tools: false on [" + entity.getName() + "]) - no"
                    + " tool answers it, is narrowed by it or computes over it");
            return null;
        }
        return member;
    }

    /** The entries of a list, each once: a blank or repeated entry is reported and left out. */
    private static List<String> distinct(List<String> entries, String key, String subject, List<String> issues) {
        Set<String> seen = new HashSet<>();
        List<String> distinct = new java.util.ArrayList<>();
        for (String entry : entries) {
            if (entry == null || entry.isBlank()) {
                issues.add(subject + " " + key + " lists a blank entry");
            } else if (!seen.add(entry.trim())) {
                issues.add(subject + " " + key + " names [" + entry.trim() + "] more than once");
            } else {
                distinct.add(entry.trim());
            }
        }
        return distinct;
    }

    private static boolean ownedByAnotherModel(String entityName, IntentModel model) {
        return model.getEntities()
                    .stream()
                    .flatMap(entity -> entity.getRelations()
                                             .stream())
                    .anyMatch(relation -> relation.isCrossModel() && relation.getTo() != null && relation.getTo()
                                                                                                         .equals(entityName));
    }

    private static void validateReportTool(ToolIntent tool, String subject, Map<String, ReportIntent> reports, IntentModel model,
            List<String> issues) {
        ReportIntent report = reports.get(tool.getReport());
        if (report == null) {
            issues.add(subject + " references unknown report [" + tool.getReport() + "]"
                    + UnknownKeyValidator.suggestion(String.valueOf(tool.getReport()), reports.keySet()));
            return;
        }
        List<String> keptOut = ToolSupport.keptOutReads(report, model);
        if (!keptOut.isEmpty()) {
            issues.add(subject + " offers report [" + report.getName() + "], which reads " + keptOut
                    + " - kept out of tools (tools: false), so no tool answers a report over it");
        }
    }

    private static void validateEndpointTool(ToolIntent tool, String subject, Map<String, String> endpoints, Set<String> declaredRoles,
            List<String> issues) {
        validateEndpointRoles(tool, subject, declaredRoles, issues);
        String endpoint = tool.getEndpoint()
                              .trim();
        if (!QUALIFIED_CLASS_NAME.matcher(endpoint)
                                 .matches()
                || !endpoint.startsWith(ToolSupport.CUSTOM_PACKAGE)) {
            issues.add(subject + " endpoint [" + endpoint + "] is not a class under custom. - a hand-written tool is a controller"
                    + " class of the project's own custom/ folder, named with its package (custom.tools.OpenTickets)");
            return;
        }
        String other = endpoints.putIfAbsent(endpoint, tool.getName());
        if (other != null) {
            issues.add(subject + " names the endpoint [" + endpoint + "] of tool [" + other + "] - one class is scaffolded for one"
                    + " tool; a class that offers more declares them itself");
        }
    }

    /**
     * A {@code roles:} key written without a value is refused on the raw tree: the typed mapping cannot
     * tell it from an absent key, so a tool its author meant to restrict would be generated open, and
     * the key would be accepted on a tool of any kind. A {@code title:} without a value is refused as a
     * blank one is.
     *
     * @param tree the raw YAML tree
     * @param issues the issues collected so far, appended to
     */
    static void rejectValuelessKeys(Object tree, List<String> issues) {
        if (!(tree instanceof Map<?, ?> root) || !(root.get("tools") instanceof List<?> tools)) {
            return;
        }
        for (Object node : tools) {
            if (!(node instanceof Map<?, ?> tool)) {
                continue;
            }
            if (tool.containsKey("roles") && tool.get("roles") == null) {
                issues.add("tool [" + tool.get("name") + "]" + EMPTY_ROLES);
            }
            if (tool.containsKey("title") && tool.get("title") == null) {
                issues.add("tool [" + tool.get("name") + "]" + EMPTY_TITLE);
            }
        }
    }

    /**
     * {@code roles: [Role, ...]} of an endpoint tool (dirigible #9805): the roles one of which a caller
     * holds. Each is declared in {@code permissions}, as every other role list of an intent is - a role
     * no permission declares is a typo or one the application never issues, and the tool would then
     * answer nobody. An empty list is refused: on the class it would be an annotation that restricts
     * nothing, the opposite of what a list of nobody says.
     */
    private static void validateEndpointRoles(ToolIntent tool, String subject, Set<String> declaredRoles, List<String> issues) {
        if (tool.getRoles() == null) {
            return;
        }
        if (tool.getRoles()
                .isEmpty()) {
            issues.add(subject + EMPTY_ROLES);
            return;
        }
        for (String role : distinct(tool.getRoles(), "roles", subject, issues)) {
            if (!declaredRoles.contains(role)) {
                List<String> known = new java.util.ArrayList<>(declaredRoles);
                known.sort(null);
                issues.add(subject + " roles names role [" + role + "], which the intent does not declare - add it to `permissions`"
                        + (known.isEmpty() ? " (the intent declares no roles at all)" : " (declared: " + String.join(", ", known) + ")"));
            }
        }
    }

    /**
     * A tool that proposes to create or to change a record: over an entity of this model that takes
     * writes, naming the members it may write - each one a person could type into the record's form.
     */
    private static void validateWriteTool(ToolIntent tool, Kind kind, String subject, Map<String, EntityIntent> entities, IntentModel model,
            List<String> issues) {
        String entityName = ToolSupport.entityOf(tool);
        EntityIntent entity = entities.get(entityName);
        if (entity == null) {
            issues.add(subject + " references unknown entity [" + entityName + "]"
                    + UnknownKeyValidator.suggestion(String.valueOf(entityName), entities.keySet())
                    + (ownedByAnotherModel(entityName, model)
                            ? " - it is another model's entity, and a tool is declared in the model that owns what it writes"
                            : ""));
            return;
        }
        if (entity.getExtend() != null) {
            issues.add(subject + " " + kind.key() + "s [" + entityName + "], an extension of another model's entity - it has no"
                    + " records of its own to write");
            return;
        }
        if (entity.isSystemWritten() || entity.isSnapshot() || entity.isAttachment() || entity.isFileChild()) {
            issues.add(subject + " " + kind.key() + "s [" + entityName + "], whose records the application writes itself"
                    + (entity.isSystemWritten() ? " (systemWritten: true)" : " (it holds files or snapshots)")
                    + " - a tool proposes what a person could enter");
            return;
        }
        if (kind == Kind.UPDATE && Boolean.TRUE.equals(entity.getImmutable())) {
            issues.add(subject + " updates [" + entityName + "], which is immutable - its records are never changed");
            return;
        }
        if (tool.getFields()
                .isEmpty()) {
            issues.add(subject + " " + kind.key() + "s [" + entityName + "] without fields - a tool that proposes a change names every"
                    + " field and to-one relation it may write (fields: [name, email])");
            return;
        }
        Map<String, Member> members = ToolSupport.members(entity);
        for (String field : distinct(tool.getFields(), "fields", subject, issues)) {
            Member member = member(field, "fields", entity, members, subject, issues);
            String reason = member == null ? null : ToolSupport.notWritable(member, kind == Kind.UPDATE);
            if (reason != null) {
                issues.add(subject + " fields [" + field + "] " + reason + " - no tool proposes a value for it");
            }
        }
    }

    /**
     * A tool that proposes to run a transition on a record. An on-demand action opens a page or runs
     * code of the application's own, and a create-from writes a second document: neither is offered.
     */
    private static void validateActionTool(ToolIntent tool, String subject, Map<String, String> actions, List<String> issues) {
        String what = actions.get(tool.getAction());
        if (what == null) {
            issues.add(subject + " references unknown action [" + tool.getAction() + "]"
                    + UnknownKeyValidator.suggestion(String.valueOf(tool.getAction()), actions.keySet()));
            return;
        }
        if (!TRANSITION.equals(what)) {
            issues.add(subject + " offers action [" + tool.getAction() + "], " + what + " - a tool proposes a transition of a record"
                    + " (transitions:), which its person confirms in the application; " + what + " is not offered as a tool");
        }
    }
}
