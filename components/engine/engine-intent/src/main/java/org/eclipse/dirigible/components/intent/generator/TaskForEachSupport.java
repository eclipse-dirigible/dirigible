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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.ProcessIntent;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.StepIntent;

/**
 * A user task asked <b>once per row</b> of an entity related to the trigger record (#9891) - an
 * approval by several named people with a quorum:
 *
 * <pre>
 * - name: approve
 *   kind: userTask
 *   args:
 *     forEach: OrderApprover
 *     assignee: { path: Approver, fallback: manager }
 *     form: ApproveOrder
 *     stamp: { at: decidedAt }
 *     outcome: decision
 *     completeWhen: { action: approve, count: 2 }
 *     failWhen: { action: reject, count: 1 }
 * </pre>
 *
 * The rows are the ones whose to-one relation points at the record - the only such relation, or the
 * one {@code via} names. The {@code assignee} walk, the {@code stamp} and the {@code outcome}
 * resolve against the ROW. The step becomes a BPMN multi-instance user task: a generated delegate
 * right before it reads the rows, the platform counts the answers, and the step ends when
 * {@code completeWhen} or {@code failWhen} is met, or everybody has answered. How it ended is the
 * process variable {@code <step>Result}: {@code complete}, {@code failed} or {@code exhausted}.
 */
public final class TaskForEachSupport {

    /** The arg naming the entity whose rows are asked. */
    public static final String FOR_EACH = "forEach";

    /** The arg naming the row's relation to the trigger record, when it has several. */
    public static final String VIA = "via";

    /** The arg naming the row's field the chosen action is written into. */
    public static final String OUTCOME = "outcome";

    /** The arg carrying the rule that completes the step. */
    public static final String COMPLETE_WHEN = "completeWhen";

    /** The arg carrying the rule that fails the step. */
    public static final String FAIL_WHEN = "failWhen";

    /** The arg asking the rows one after another, in row order. */
    public static final String SEQUENTIAL = "sequential";

    /** The args that mean something only beside {@code forEach}. */
    public static final List<String> COMPANIONS = List.of(VIA, OUTCOME, COMPLETE_WHEN, FAIL_WHEN, SEQUENTIAL);

    /** The values {@code <step>Result} takes. */
    public static final Set<String> RESULTS = Set.of("complete", "failed", "exhausted");

    private TaskForEachSupport() {}

    /**
     * One step to generate the rows delegate and the deleted-row listener of.
     *
     * @param process the owning process
     * @param step the user task
     * @param variablePrefix what the step's variables are named after
     * @param rowsHandler the delegate reading the rows ({@code <Process><Step>Rows})
     * @param deletedHandler the listener withdrawing a deleted row ({@code <Process><Step>RowDeleted})
     * @param owner the trigger entity
     * @param ownerPerspective its perspective
     * @param rowEntity the entity whose rows are asked
     * @param rowPerspective its perspective
     * @param fkProperty the row's foreign key to the trigger record
     * @param path the authored walk to the person a row names
     * @param walk that walk, resolved off the row
     */
    public record Rows(String process, String step, String variablePrefix, String rowsHandler, String deletedHandler, EntityIntent owner,
            String ownerPerspective, EntityIntent rowEntity, String rowPerspective, String fkProperty, String path,
            ProcessAssigneeSupport.Walk walk) {
    }

    /**
     * Whether the step is a user task asked once per row.
     *
     * @param step the step
     * @return true when it declares {@code forEach}
     */
    public static boolean declaresForEach(StepIntent step) {
        return step.getName() != null && "userTask".equals(step.getKind()) && text(step, FOR_EACH) != null;
    }

    /**
     * What the step's variables are named after: {@code <prefix>Result}, {@code <prefix>Rows}, ...
     *
     * @param stepName the step
     * @return the prefix
     */
    public static String variablePrefix(String stepName) {
        return IntentNaming.camelCase(stepName);
    }

    /**
     * The delegate reading the rows of a step.
     *
     * @param process the process
     * @param step the step
     * @return the class simple name
     */
    public static String rowsHandler(String process, String step) {
        return IntentNaming.pascalCase(process) + IntentNaming.pascalCase(step) + "Rows";
    }

    /**
     * The entity whose rows a step asks, when it resolves.
     *
     * @param step the step
     * @param byName the model's entities, by name
     * @return the entity, or null
     */
    public static EntityIntent rowEntity(StepIntent step, Map<String, EntityIntent> byName) {
        String name = text(step, FOR_EACH);
        return name == null ? null : byName.get(name);
    }

    /**
     * The to-one relations of the row entity a step may select its rows by: all those pointing at the
     * trigger entity, narrowed to the one {@code via} names. Exactly one is a usable declaration.
     *
     * @param step the step
     * @param rowEntity the row entity
     * @param triggerEntity the trigger entity's name
     * @return the candidates
     */
    public static List<RelationIntent> backReferences(StepIntent step, EntityIntent rowEntity, String triggerEntity) {
        // On a wait, `via` is the relation of the event that answers, not of the row.
        String via = "wait".equals(step.getKind()) ? null : text(step, VIA);
        return rowEntity.getRelations() == null ? List.of()
                : rowEntity.getRelations()
                           .stream()
                           .filter(relation -> "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))
                           .filter(relation -> !relation.isCrossModel() && triggerEntity.equals(relation.getTo()))
                           .filter(relation -> via == null || via.equals(relation.getName()))
                           .toList();
    }

    /**
     * Every step asked per row in the model. One that does not resolve is skipped: the parser has
     * already named it.
     *
     * @param model the intent
     * @param crossModel resolver of a cross-model terminal hop, or null
     * @return the steps, in declaration order
     */
    public static List<Rows> steps(IntentModel model, ProcessAssigneeSupport.CrossModelLookup crossModel) {
        List<Rows> steps = new ArrayList<>();
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        Map<String, String> compositionParents = IntentEntities.compositionParents(model);
        Set<String> settingEntities = IntentEntities.settingEntities(byName.values());
        for (ProcessIntent process : RowFlowSupport.scopes(model)) {
            String triggerEntity = TriggerSupport.triggerEntity(process);
            EntityIntent owner = triggerEntity == null ? null : byName.get(triggerEntity);
            if (owner == null) {
                continue;
            }
            for (StepIntent step : process.getSteps()) {
                EntityIntent rowEntity = declaresForEach(step) ? rowEntity(step, byName) : null;
                ProcessAssigneeSupport.PathAssignee assignee = ProcessAssigneeSupport.pathAssignee(step);
                if (rowEntity == null || assignee == null) {
                    continue;
                }
                List<RelationIntent> back = backReferences(step, rowEntity, owner.getName());
                ProcessAssigneeSupport.Walk walk =
                        ProcessAssigneeSupport.walk(assignee.path(), rowEntity, byName, compositionParents, settingEntities, crossModel);
                if (back.size() != 1 || !walk.resolved()) {
                    continue;
                }
                steps.add(new Rows(process.getName(), step.getName(), variablePrefix(step.getName()),
                        rowsHandler(process.getName(), step.getName()),
                        IntentNaming.pascalCase(process.getName()) + IntentNaming.pascalCase(step.getName()) + "RowDeleted", owner,
                        IntentEntities.resolvePerspective(owner.getName(), compositionParents, settingEntities), rowEntity,
                        IntentEntities.resolvePerspective(rowEntity.getName(), compositionParents, settingEntities),
                        IntentNaming.pascalCase(back.get(0)
                                                    .getName()),
                        assignee.path(), walk));
            }
        }
        return steps;
    }

    /**
     * A rule as the platform reads it off the user task: {@code <action or *>:<count|percent>:<n>}.
     *
     * @param value the authored rule: {@code all}, {@code any}, or
     *        <code>{ action, count | percent }</code>
     * @return the rule, or null when there is none
     */
    public static String rule(Object value) {
        if ("all".equals(value)) {
            return "*:percent:100";
        }
        if ("any".equals(value)) {
            return "*:count:1";
        }
        if (!(value instanceof Map<?, ?> map)) {
            return null;
        }
        Object action = map.get("action");
        boolean percent = map.get("percent") != null;
        return (action == null ? "*"
                : action.toString()
                        .trim())
                + (percent ? ":percent:" + wholeNumber(map.get("percent")) : ":count:" + wholeNumber(map.get("count")));
    }

    /**
     * An authored number as a whole one - YAML hands a number inside {@code args} over in more than one
     * type.
     *
     * @param value the authored value
     * @return the number, or null when it is not a whole one
     */
    public static Integer wholeNumber(Object value) {
        try {
            return value == null ? null
                    : new BigDecimal(value.toString()
                                          .trim()).intValueExact();
        } catch (ArithmeticException | NumberFormatException notWhole) {
            return null;
        }
    }

    /**
     * The row's text field an {@code outcome} names.
     *
     * @param step the step
     * @param rowEntity the row entity
     * @return the field, or null when none is declared or it holds no text
     */
    public static FieldIntent outcomeField(StepIntent step, EntityIntent rowEntity) {
        String name = text(step, OUTCOME);
        return name == null ? null : StampSupport.textField(rowEntity, name);
    }

    /**
     * An arg of the step as text.
     *
     * @param step the step
     * @param key the arg
     * @return its trimmed text, or null when it is absent or blank
     */
    public static String text(StepIntent step, String key) {
        Object value = step.getArgs() == null ? null
                : step.getArgs()
                      .get(key);
        return value == null || value.toString()
                                     .isBlank() ? null
                                             : value.toString()
                                                    .trim();
    }
}
