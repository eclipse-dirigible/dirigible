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
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.ProcessIntent;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.StepIntent;

/**
 * Reads the {@code stamp} arg of a {@code userTask} (#9248) and turns each task declaring it into a
 * <b>stamp listener</b>: a Flowable {@code TaskListener} on the task's {@code complete} event that
 * writes who completed the task, and when, into fields of the process's trigger record.
 * <p>
 * {@code stamp: { by: decidedBy, at: decidedAt }} puts the approver and the moment of the decision
 * on the record it decided, for its page, a list, a report or a notify body, with no hand-written
 * delegate reading the engine's variables. {@code by} names a string field (the completer's login)
 * or a to-one relation to an entity declaring {@code identity:} (the completer's record);
 * {@code at} names a timestamp field. Either may stand alone. The parser enforces the shapes.
 */
public final class StampSupport {

    /** The user-task arg naming the fields a completion stamps. */
    public static final String STAMP = "stamp";

    /** The stamp key naming the member written with who completed the task. */
    public static final String BY = "by";

    /** The stamp key naming the field written with when the task was completed. */
    public static final String AT = "at";

    private StampSupport() {}

    /**
     * One stamp listener to generate.
     *
     * @param process the owning process
     * @param step the {@code userTask} declaring {@code stamp}
     * @param className the generated listener class simple name ({@code <Process><Step>StampListener})
     * @param entity the trigger entity whose fields are written
     * @param perspective the entity's resolved perspective (its gen data subfolder)
     * @param keyProperty the process variable holding the entity's PK
     * @param keyAccessor the {@link Number} accessor matching the PK type
     * @param byField the PascalCase string property written with the completer's login, or null
     * @param byRelation the to-one relation written with the completer's identity record, or null
     * @param atField the PascalCase timestamp property written with the moment of completion, or null
     * @param rowsOf what the variables of a step asked per row are named after - the entity is then the
     *        row's and every row of the person is written - or null for a step deciding the record
     * @param outcomeField the PascalCase text property written with the chosen action (a step asked per
     *        row only), or null
     */
    public record Stamp(String process, String step, String className, String entity, String perspective, String keyProperty,
            String keyAccessor, String byField, RelationIntent byRelation, String atField, String rowsOf, String outcomeField) {
    }

    /**
     * Every stamp listener across every process in the model. A task whose declaration does not resolve
     * (no trigger entity, a member the trigger does not declare) is skipped - the parser has already
     * named it.
     *
     * @param model the intent
     * @return the stamp listeners, in declaration order
     */
    public static List<Stamp> stamps(IntentModel model) {
        List<Stamp> stamps = new ArrayList<>();
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        Map<String, String> compositionParents = IntentEntities.compositionParents(model);
        for (ProcessIntent process : RowFlowSupport.scopes(model)) {
            String triggerEntity = TriggerSupport.triggerEntity(process);
            EntityIntent trigger = triggerEntity == null ? null : byName.get(triggerEntity);
            if (trigger == null) {
                continue;
            }
            for (StepIntent step : process.getSteps()) {
                if (step.getName() == null || !declaresStamp(step)) {
                    continue;
                }
                boolean perRow = TaskForEachSupport.declaresForEach(step);
                EntityIntent owner = perRow ? TaskForEachSupport.rowEntity(step, byName) : trigger;
                if (owner == null) {
                    continue;
                }
                Map<?, ?> stamp = stampOf(step) == null ? Map.of() : stampOf(step);
                FieldIntent outcome = perRow ? TaskForEachSupport.outcomeField(step, owner) : null;
                String by = text(stamp, BY);
                String at = text(stamp, AT);
                FieldIntent byField = by == null ? null : textField(owner, by);
                RelationIntent byRelation = by == null || byField != null ? null : toOneRelation(owner, by);
                FieldIntent atField = at == null ? null : timestampField(owner, at);
                if ((by != null && byField == null && byRelation == null) || (at != null && atField == null)
                        || (by == null && at == null && outcome == null)) {
                    continue;
                }
                stamps.add(new Stamp(process.getName(), step.getName(), className(process.getName(), step.getName()), owner.getName(),
                        IntentEntities.resolvePerspective(owner.getName(), compositionParents, model), IntentEntities.keyFieldName(owner),
                        idAccessor(owner), byField == null ? null : IntentNaming.pascalCase(byField.getName()), byRelation,
                        atField == null ? null : IntentNaming.pascalCase(atField.getName()),
                        perRow ? TaskForEachSupport.variablePrefix(step.getName()) : null,
                        outcome == null ? null : IntentNaming.pascalCase(outcome.getName())));
            }
        }
        return stamps;
    }

    /**
     * Whether the step is a user task declaring a stamp - or, asked per row, an {@code outcome} - what
     * gives it a {@code complete} listener.
     *
     * @param step the step
     * @return true when its completion writes something
     */
    public static boolean declaresStamp(StepIntent step) {
        return stampOf(step) != null
                || (TaskForEachSupport.declaresForEach(step) && TaskForEachSupport.text(step, TaskForEachSupport.OUTCOME) != null);
    }

    /**
     * The generated listener class name: process plus step plus {@code StampListener}, all PascalCase,
     * so it never meets the claim listener or the setter the same task may generate.
     *
     * @param process the process name
     * @param step the step name
     * @return the class simple name
     */
    public static String className(String process, String step) {
        return IntentNaming.pascalCase(process) + IntentNaming.pascalCase(step) + "StampListener";
    }

    /**
     * The field of the entity a {@code by} names, when it holds text - a login is written into it. A
     * field declared without a type is a string.
     *
     * @param entity the trigger entity
     * @param name the authored field name
     * @return the field, or null when the entity has no such text field
     */
    public static FieldIntent textField(EntityIntent entity, String name) {
        FieldIntent field = field(entity, name);
        return field != null && isText(field) ? field : null;
    }

    /**
     * The field of the entity an {@code at} names, when it is a timestamp.
     *
     * @param entity the trigger entity
     * @param name the authored field name
     * @return the field, or null when the entity has no such timestamp field
     */
    public static FieldIntent timestampField(EntityIntent entity, String name) {
        FieldIntent field = field(entity, name);
        return field != null && "timestamp".equals(field.getType()) ? field : null;
    }

    /**
     * The field of the entity with the given authored name, whatever its type.
     *
     * @param entity the entity
     * @param name the authored field name
     * @return the field, or null
     */
    public static FieldIntent field(EntityIntent entity, String name) {
        if (entity.getFields() == null) {
            return null;
        }
        return entity.getFields()
                     .stream()
                     .filter(candidate -> name.equals(candidate.getName()))
                     .findFirst()
                     .orElse(null);
    }

    /**
     * The to-one relation of the entity with the given name.
     *
     * @param entity the entity
     * @param name the relation name
     * @return the relation, or null
     */
    public static RelationIntent toOneRelation(EntityIntent entity, String name) {
        if (entity.getRelations() == null) {
            return null;
        }
        return entity.getRelations()
                     .stream()
                     .filter(candidate -> name.equals(candidate.getName())
                             && ("manyToOne".equals(candidate.getKind()) || "oneToOne".equals(candidate.getKind())))
                     .findFirst()
                     .orElse(null);
    }

    private static boolean isText(FieldIntent field) {
        String type = field.getType() == null ? "string"
                : field.getType()
                       .toLowerCase(Locale.ROOT);
        return "string".equals(type) || "text".equals(type);
    }

    private static Map<?, ?> stampOf(StepIntent step) {
        if (step.getArgs() == null || (step.getKind() != null && !"userTask".equals(step.getKind()))) {
            return null;
        }
        Object value = step.getArgs()
                           .get(STAMP);
        return value instanceof Map<?, ?> map ? map : null;
    }

    private static String idAccessor(EntityIntent entity) {
        FieldIntent pk = IntentEntities.primaryKeyOf(entity);
        return pk != null && "long".equals(pk.getType()) ? "longValue" : "intValue";
    }

    private static String text(Map<?, ?> map, String key) {
        Object value = map.get(key);
        return value == null || value.toString()
                                     .isBlank() ? null
                                             : value.toString()
                                                    .trim();
    }
}
