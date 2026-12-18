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
            List<Kind> kinds = ToolSupport.kinds(tool);
            if (kinds.size() != 1) {
                issues.add(subject + (kinds.isEmpty() ? " offers nothing"
                        : " declares " + kinds.stream()
                                              .map(Kind::key)
                                              .collect(Collectors.joining(", ")))
                        + " - a tool offers exactly one of read, search, report, endpoint, create, update or action");
                continue;
            }
            Kind kind = kinds.get(0);
            rejectKeysOfOtherKinds(tool, kind, subject, issues);
            switch (kind) {
                case READ -> validateEntityTool(tool, kind, subject, entities, model, issues);
                case SEARCH -> validateEntityTool(tool, kind, subject, entities, model, issues);
                case REPORT -> validateReportTool(tool, subject, reports, model, issues);
                case ENDPOINT -> validateEndpointTool(tool, subject, endpoints, issues);
                case CREATE -> validateWriteTool(tool, kind, subject, entities, model, issues);
                case UPDATE -> validateWriteTool(tool, kind, subject, entities, model, issues);
                case ACTION -> validateActionTool(tool, subject, actions, entities, issues);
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

    /** {@code by} and {@code text} are a search's, {@code fields} a read's or a search's. */
    private static void rejectKeysOfOtherKinds(ToolIntent tool, Kind kind, String subject, List<String> issues) {
        if (kind != Kind.SEARCH && !tool.getBy()
                                        .isEmpty()) {
            issues.add(subject + " declares by, but only a search is narrowed by arguments");
        }
        if (kind != Kind.SEARCH && !tool.getText()
                                        .isEmpty()) {
            issues.add(subject + " declares text, but only a search looks for text");
        }
        boolean entityTool = kind == Kind.SEARCH || kind == Kind.READ || kind == Kind.CREATE || kind == Kind.UPDATE;
        if (!entityTool && !tool.getFields()
                                .isEmpty()) {
            issues.add(subject + " declares fields, but only a read or a search of an entity chooses what it answers, and only a"
                    + " create or an update what it writes");
        }
    }

    private static void validateEntityTool(ToolIntent tool, Kind kind, String subject, Map<String, EntityIntent> entities,
            IntentModel model, List<String> issues) {
        String entityName = ToolSupport.entityOf(tool);
        EntityIntent entity = entities.get(entityName);
        if (entity == null) {
            issues.add(subject + " references unknown entity [" + entityName + "]"
                    + UnknownKeyValidator.suggestion(String.valueOf(entityName), entities.keySet())
                    + (ownedByAnotherModel(entityName, model)
                            ? " - it is another model's entity, and a tool is declared in the model that" + " owns what it reads"
                            : ""));
            return;
        }
        if (entity.getExtend() != null) {
            issues.add(subject + " " + kind.key() + "s [" + entityName + "], an extension of another model's entity - it has no"
                    + " records of its own to offer");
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
                    + " tool answers it or is narrowed by it");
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

    private static void validateEndpointTool(ToolIntent tool, String subject, Map<String, String> endpoints, List<String> issues) {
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
    private static void validateActionTool(ToolIntent tool, String subject, Map<String, String> actions, Map<String, EntityIntent> entities,
            List<String> issues) {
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
