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

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.dirigible.components.intent.generator.NotifySupport;
import org.eclipse.dirigible.components.intent.generator.ProcessAbortSupport;
import org.eclipse.dirigible.components.intent.generator.ProcessParallelSupport;
import org.eclipse.dirigible.components.intent.generator.ProcessWaitSupport;
import org.eclipse.dirigible.components.intent.generator.RowFlowSupport;
import org.eclipse.dirigible.components.intent.generator.RowWaitSupport;
import org.eclipse.dirigible.components.intent.generator.SetFieldSupport;
import org.eclipse.dirigible.components.intent.generator.TaskForEachSupport;
import org.eclipse.dirigible.components.intent.generator.TriggerSupport;
import org.eclipse.dirigible.components.intent.generator.UserTaskEndSupport;
import org.eclipse.dirigible.components.intent.generator.bpmn.BpmnIntentGenerator;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.FormIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.NotificationIntent;
import org.eclipse.dirigible.components.intent.model.ProcessIntent;
import org.eclipse.dirigible.components.intent.model.ProcessVarIntent;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.StepIntent;

/**
 * The shape of a process's {@code kind: forEach} steps, and of what its waits per row are asked of
 * and remind with (#9891): that the rows are the document's, that the chain each runs is closed,
 * and that no step of it asks for what one row cannot answer. What the steps of the chain may name
 * is checked afterwards, by the rules every process is held to, on the row entity
 * ({@link RowFlowSupport#scopes}).
 */
final class RowFlowValidator {

    private static final String END_TARGET = "end";

    /**
     * An identifier of a condition with the member it reads, outside of a path another one started.
     */
    private static final Pattern REFERENCE =
            Pattern.compile("(?<![A-Za-z0-9_.])([A-Za-z_][A-Za-z0-9_]*+)(?:\\.([A-Za-z_][A-Za-z0-9_]*+)(\\.)?)?");

    private static final Pattern LITERAL = Pattern.compile("'[^']*+'|\"[^\"]*+\"");

    /**
     * A reference to the document in a path or a text: {@code record.Total},
     * <code>{record.Total}</code>.
     */
    private static final Pattern RECORD_MEMBER = Pattern.compile("(?:^\\s*+|\\{)" + RowFlowSupport.RECORD + "\\.([A-Za-z_][A-Za-z0-9_]*+)");

    /** The same reference standing for a value: all of it, or a placeholder in it. */
    private static final Pattern RECORD_VALUE = Pattern.compile(
            "\\s*+" + RowFlowSupport.RECORD + "(?:\\.[A-Za-z_][A-Za-z0-9_]*+)++\\s*+|.*?\\{" + RowFlowSupport.RECORD + "\\..*+",
            Pattern.DOTALL);

    /**
     * The args of a step whose texts are paths or are filled in when the step runs; a {@code record.}
     * reference anywhere else stays the text it is. Of {@code set}, the keys are the paths.
     */
    private static final Set<String> RECORD_ARGS = Set.of("if", "setField", "clearField", "setRelationField", "notify");

    /** What the expression language itself puts into a condition. */
    private static final Set<String> EXPRESSION_WORDS =
            Set.of("true", "false", "null", "empty", "not", "and", "or", "eq", "ne", "lt", "gt", "le", "ge", "div", "mod", "instanceof");

    /** The chosen action of the row's last task. */
    private static final String ACTION = "action";

    private final ProcessIntent process;
    private final IntentModel model;
    private final Map<String, EntityIntent> byName;
    private final Map<String, StepIntent> stepsByName = new LinkedHashMap<>();
    /**
     * The chain each {@code forEach} step runs, and each wait per row for its {@code timeout}, by the
     * step's name; empty for a wait without one.
     */
    private final Map<String, Set<String>> chains = new LinkedHashMap<>();
    private final List<String> issues = new ArrayList<>();

    private RowFlowValidator(ProcessIntent process, IntentModel model, Map<String, EntityIntent> byName) {
        this.process = process;
        this.model = model;
        this.byName = byName;
        for (StepIntent step : process.getSteps()) {
            step.setArgs(step.getArgs()); // an empty `args:` reads as null
            if (step.getName() != null) {
                stepsByName.putIfAbsent(step.getName(), step);
            }
        }
        for (StepIntent step : stepsByName.values()) {
            if (RowFlowSupport.ownsRows(step)) {
                chains.put(step.getName(), RowFlowSupport.chain(process.getSteps(), step));
            }
        }
    }

    /**
     * The issues of the row chains of a process.
     *
     * @param process the process
     * @param model the parsed model
     * @param byName the model's entities, by name
     * @return the issues, empty for a process without a row chain
     */
    static List<String> validate(ProcessIntent process, IntentModel model, Map<String, EntityIntent> byName) {
        RowFlowValidator validator = new RowFlowValidator(process, model, byName);
        if (!validator.chains.isEmpty()) {
            validator.validate();
        }
        return validator.issues;
    }

    private void validate() {
        ProcessParallelSupport.Regions regions = ProcessParallelSupport.regions(process.getSteps());
        EntityIntent document = byName.get(Objects.requireNonNullElse(TriggerSupport.triggerEntity(process), ""));
        for (Map.Entry<String, Set<String>> chain : chains.entrySet()) {
            StepIntent step = stepsByName.get(chain.getKey());
            String subject = subject(step);
            EntityIntent rows = validateRows(step, subject, document);
            validateFirstStep(step, subject);
            validateNext(step, subject, regions.contains(step.getName()));
            for (String name : chain.getValue()) {
                validateChainStep(stepsByName.get(name), step, rows, document, regions.contains(name));
            }
            validateTimeoutChains(step);
            validatePublishedNames(step, subject, rows, document);
            validateResultComparisons(step);
        }
        validateChainsAreClosed();
        validateStepData();
    }

    private String subject(StepIntent step) {
        return "process [" + process.getName() + "] step [" + step.getName() + "]";
    }

    // ----- the forEach step -------------------------------------------------------------------

    private EntityIntent validateRows(StepIntent step, String subject, EntityIntent document) {
        boolean waits = RowWaitSupport.isRowWait(step);
        String declares = waits ? " declares forEach" : " is of kind forEach";
        String arg = waits ? TaskForEachSupport.FOR_EACH : RowFlowSupport.ROWS;
        if (!waits && step.getArgs()
                          .containsKey(TaskForEachSupport.FOR_EACH)) {
            issues.add(subject + " declares arg [forEach] but is of kind forEach - name the entity whose rows it runs for with `rows`");
        }
        if (document == null) {
            issues.add(
                    subject + declares + " but the process has no trigger entity whose rows it could " + (waits ? "wait" : "run") + " for");
            return null;
        }
        String name = RowFlowSupport.rowEntityName(step);
        if (name == null) {
            issues.add(subject + " is of kind forEach and needs `rows`, the entity whose rows it runs for");
            return null;
        }
        EntityIntent rows = byName.get(name);
        if (rows == null) {
            issues.add(subject + " " + arg + " references unknown entity [" + name + "] - the rows are of an entity this model declares");
            return null;
        }
        // On a wait, `via` is the relation of the event that answers.
        String via = waits ? null : TaskForEachSupport.text(step, TaskForEachSupport.VIA);
        int candidates = TaskForEachSupport.backReferences(step, rows, document.getName())
                                           .size();
        if (via != null && candidates != 1) {
            issues.add(subject + " via [" + via + "] is not a to-one relation of [" + rows.getName() + "] to [" + document.getName() + "]");
        } else if (candidates == 0) {
            issues.add(subject + " " + arg + " [" + rows.getName() + "] has no to-one relation to [" + document.getName()
                    + "] - that relation is what selects the rows");
        } else if (candidates > 1) {
            issues.add(subject + " " + arg + " [" + rows.getName() + "] has several to-one relations to [" + document.getName()
                    + (waits ? "] - a wait cannot tell which of them selects the rows"
                            : "] - name the one that selects the rows with `via`"));
        }
        if (RowFlowSupport.firstStep(step) != null
                && (field(rows, RowFlowSupport.RECORD) != null || toOne(rows, RowFlowSupport.RECORD) != null)) {
            issues.add(subject + " " + arg + " [" + rows.getName() + "] declares a member named [" + RowFlowSupport.RECORD
                    + "] - in the steps of a row that name is the document; rename the member");
        }
        return rows;
    }

    private void validateFirstStep(StepIntent step, String subject) {
        String first = RowFlowSupport.firstStep(step);
        if (RowWaitSupport.isRowWait(step)) {
            if (first != null && !stepsByName.containsKey(first)) {
                issues.add(subject + " timeout `then` [" + first
                        + "] is not a declared step - it is the first step run for a row that has not answered in time");
            }
            return;
        }
        if (first == null) {
            issues.add(subject + " is of kind forEach and needs `step`, the first step each row runs");
        } else if (!stepsByName.containsKey(first)) {
            issues.add(subject + " step [" + first + "] is not a declared step");
        }
    }

    private void validateNext(StepIntent step, String subject, boolean inBranch) {
        String next = TaskForEachSupport.text(step, "next");
        if (next == null) {
            if (!inBranch) {
                issues.add(subject + " needs a `next` step to go on to once every row is through");
            }
        } else if (!isLiteral(next) && !stepsByName.containsKey(next)) {
            issues.add(subject + " next [" + next + "] is not a declared step or `end`");
        }
    }

    /** What the step publishes must not carry the name of anything the process or its rows hold. */
    private void validatePublishedNames(StepIntent step, String subject, EntityIntent rows, EntityIntent document) {
        String prefix = TaskForEachSupport.variablePrefix(step.getName());
        Set<String> taken = new LinkedHashSet<>();
        for (EntityIntent entity : new EntityIntent[] {document, rows}) {
            if (entity != null) {
                entity.getFields()
                      .forEach(field -> taken.add(field.getName()));
                relations(entity).forEach(relation -> taken.add(relation.getName()));
            }
        }
        process.getVars()
               .forEach(variable -> taken.add(variable.getName()));
        boolean waits = RowWaitSupport.isRowWait(step);
        for (String suffix : waits ? List.of("Rows", "Row", "Decided", "Result") : List.of("Rows", "Row", "Result")) {
            for (String name : taken) {
                if ((prefix + suffix).equalsIgnoreCase(name)) {
                    issues.add(subject + (waits ? " declares" : " is of kind") + " forEach, which publishes the process variable [" + prefix
                            + suffix + "] - rename the step, or the [" + name + "] that already carries that name");
                }
            }
        }
        for (StepIntent other : stepsByName.values()) {
            if (other != step && (RowFlowSupport.ownsRows(other) || TaskForEachSupport.declaresForEach(other))
                    && prefix.equalsIgnoreCase(TaskForEachSupport.variablePrefix(other.getName()))) {
                issues.add(
                        subject + " publishes its variables under the same names as step [" + other.getName() + "] - rename one of them");
            }
        }
    }

    private void validateResultComparisons(StepIntent step) {
        String result = TaskForEachSupport.variablePrefix(step.getName()) + "Result";
        Pattern comparison = Pattern.compile("\\b" + Pattern.quote(result) + "\\s*(?:==|!=|eq|ne)\\s*(['\"])(.*?)\\1");
        for (StepIntent decision : stepsByName.values()) {
            String condition = condition(decision);
            Matcher matcher = condition == null ? null : comparison.matcher(condition);
            while (matcher != null && matcher.find()) {
                if (!RowFlowSupport.RESULTS.contains(matcher.group(2))) {
                    issues.add("process [" + process.getName() + "] decision [" + decision.getName() + "] compares [" + result + "] with ["
                            + matcher.group(2) + "] - it is one of complete, exhausted");
                }
            }
        }
    }

    // ----- the steps of a chain ---------------------------------------------------------------

    private void validateChainStep(StepIntent step, StepIntent rowFlow, EntityIntent rows, EntityIntent document, boolean inBranch) {
        String subject = subject(step);
        String inside = ", which step [" + rowFlow.getName() + "] runs per row";
        String kind = step.getKind() == null ? "userTask" : step.getKind();
        if (ProcessParallelSupport.JOIN_TARGET.equalsIgnoreCase(step.getName())) {
            issues.add(subject + " uses the reserved name `join` - that is what ends the steps of a row");
        }
        for (String target : ProcessParallelSupport.routingTargets(step)) {
            StepIntent next = stepsByName.get(target);
            if (END_TARGET.equalsIgnoreCase(target) || (next != null && END_TARGET.equalsIgnoreCase(next.getKind()))) {
                issues.add(subject + inside + ", routes to `end` - one row cannot end the process; route to `join`, which ends the row");
            }
        }
        if (!inBranch) {
            validateChainRouting(step, subject + inside, kind);
        }
        switch (kind) {
            case RowFlowSupport.KIND -> issues.add(
                    subject + inside + ", is itself of kind forEach - a chain run per row cannot run another one per row");
            case "script" -> issues.add(
                    subject + inside + ", is a script - a script reads the process, not the row; use a serviceTask with" + " a `delegate`");
            case "wait" -> {
                if (!ProcessWaitSupport.isTimed(step)) {
                    issues.add(subject + inside + ", waits for an event - only a timed wait (`after`) is supported per row");
                }
            }
            case "userTask" -> validateChainTask(step, subject, inside, rows);
            case "serviceTask" -> validateChainServiceTask(step, subject, inside);
            case "decision" -> validateChainCondition(step, subject, rows, document);
            default -> {
                // parallel is held to its own rules, on the row's scope
            }
        }
        if (document != null) {
            validateRecordMembers(step, subject, document);
        }
        step.getArgs()
            .forEach((arg, value) -> {
                if (!RECORD_ARGS.contains(arg)) {
                    validateValue(subject + inside, arg, value);
                }
            });
    }

    /**
     * Where a step of a chain goes on is said on the step: left out, the row would end there, and the
     * steps written after it would be the document's.
     */
    private void validateChainRouting(StepIntent step, String subject, String kind) {
        String missing = null;
        if ("decision".equals(kind)) {
            missing = TaskForEachSupport.text(step, "else") == null ? "an `else`" : null;
        } else if (!END_TARGET.equals(kind) && TaskForEachSupport.text(step, "next") == null) {
            missing = "a `next`";
        }
        if (missing != null) {
            issues.add(subject + ", needs " + missing + " - the row's next step, or `join`, which ends the row");
        }
    }

    /**
     * Most args are taken as they stand, so naming the document in one would write or address the name.
     */
    private void validateValue(String subject, String arg, Object value) {
        if (value instanceof Map<?, ?> map) {
            map.forEach((key, nested) -> {
                if (!"assignee".equals(arg) || !"path".equals(key)) {
                    validateValue(subject, arg + "." + key, nested);
                }
            });
        } else if (value instanceof Collection<?> list) {
            list.forEach(nested -> validateValue(subject, arg, nested));
        } else if (value instanceof String text && RECORD_VALUE.matcher(text)
                                                               .matches()) {
            issues.add(subject + ", " + arg + " holds [" + text.trim()
                    + "], which is not looked up there - only a condition, the path of a setter"
                    + " or an assignee, and a notify read the document; let a `delegate` do it");
        }
    }

    private void validateChainTask(StepIntent step, String subject, String inside, EntityIntent rows) {
        if (step.getArgs()
                .containsKey(TaskForEachSupport.FOR_EACH)) {
            issues.add(subject + inside + ", declares forEach - a chain run per row cannot ask a task once per row again");
        }
        if (step.getArgs()
                .containsKey(UserTaskEndSupport.ARG)) {
            issues.add(subject + inside + ", declares " + UserTaskEndSupport.ARG
                    + " - an event that ends a task is not supported per row yet");
        }
        FormIntent form = RowFlowSupport.formOf(step, model);
        if (form != null && rows != null && form.getForEntity() != null && !form.getForEntity()
                                                                                .equals(rows.getName())) {
            issues.add(subject + inside + ", opens form [" + form.getName() + "] for [" + form.getForEntity()
                    + "] - its task is about one [" + rows.getName() + "]");
        }
    }

    private void validateChainServiceTask(StepIntent step, String subject, String inside) {
        NotificationIntent notify = NotifySupport.stepNotify(step);
        if (notify != null && notify.getForEach() != null && !notify.getForEach()
                                                                    .isBlank()) {
            issues.add(subject + inside + ", fans its notify out with forEach - send one message per row here, or fan out in a step of the"
                    + " document");
        }
        String call = TaskForEachSupport.text(step, "call");
        if (call != null && BpmnIntentGenerator.isScriptHandler(call)) {
            issues.add(subject + inside + ", calls the script [" + call + "] - a script reads the process, not the row; use a `delegate`");
        }
    }

    /**
     * A condition names what the row holds: its own members, one hop away, the document's fields, the
     * action of its last task, declared step data and the result of a step asked per row. Anything else
     * would be looked up in the process, where a member of the same name is the document's.
     */
    private void validateChainCondition(StepIntent step, String subject, EntityIntent rows, EntityIntent document) {
        String condition = condition(step);
        if (condition == null || rows == null || document == null) {
            return;
        }
        Matcher matcher = REFERENCE.matcher(LITERAL.matcher(condition)
                                                   .replaceAll("''"));
        while (matcher.find()) {
            String name = matcher.group(1);
            String member = matcher.group(2);
            if (matcher.group(3) != null) {
                issues.add(subject + " if reads [" + matcher.group() + "...] - a condition reads one relation away at most");
            } else if (member != null) {
                validateChainPath(subject, name, member, rows, document);
            } else if (field(rows, name) == null && toOne(rows, name) == null && !EXPRESSION_WORDS.contains(name) && !ACTION.equals(name)
                    && !isStepData(name) && !isResult(name)) {
                issues.add(subject + " if names [" + name + "], which is not a member of the row's entity [" + rows.getName()
                        + "] - a field of the document is `" + RowFlowSupport.RECORD + ".<field>`");
            }
        }
    }

    private void validateChainPath(String subject, String name, String member, EntityIntent rows, EntityIntent document) {
        EntityIntent target = document;
        if (!RowFlowSupport.RECORD.equals(name)) {
            RelationIntent relation = toOne(rows, name);
            if (relation == null) {
                issues.add(subject + " if reads [" + name + "." + member + "] but [" + name + "] is not a to-one relation of ["
                        + rows.getName() + "]");
                return;
            }
            target = relation.isCrossModel() ? null : byName.get(relation.getTo());
        }
        if (target != null && toOne(target, member) != null) {
            issues.add(subject + " if compares [" + name + "." + member + "], a relation of [" + target.getName()
                    + "] - only its fields can be compared here");
        } else if (target != null && field(target, member) == null) {
            issues.add(
                    subject + " if reads [" + name + "." + member + "] but [" + member + "] is not a field of [" + target.getName() + "]");
        }
    }

    /** {@code record.<member>} in a path or a text of the step names a member of the document. */
    private void validateRecordMembers(StepIntent step, String subject, EntityIntent document) {
        for (String key : List.of("assignee", "setField", "clearField", "setRelationField", "notify", SetFieldSupport.SET_ARG)) {
            Object value = step.getArgs()
                               .get(key);
            for (String member : recordMembers(
                    SetFieldSupport.SET_ARG.equals(key) && value instanceof Map<?, ?> set ? set.keySet() : value)) {
                if (field(document, member) == null && toOne(document, member) == null) {
                    issues.add(subject + " " + key + " names [" + RowFlowSupport.RECORD + "." + member + "] but [" + member
                            + "] is not a member of the document [" + document.getName() + "]");
                }
            }
        }
    }

    private static Set<String> recordMembers(Object value) {
        Set<String> members = new LinkedHashSet<>();
        if (value instanceof Map<?, ?> map) {
            map.values()
               .forEach(nested -> members.addAll(recordMembers(nested)));
        } else if (value instanceof Collection<?> list) {
            list.forEach(nested -> members.addAll(recordMembers(nested)));
        } else if (value instanceof String text) {
            Matcher matcher = RECORD_MEMBER.matcher(text);
            while (matcher.find()) {
                members.add(matcher.group(1));
            }
        }
        return members;
    }

    /**
     * A {@code timeout} leaves its task waiting, so its chain runs beside the row's own steps and must
     * not enter them: they would run twice.
     */
    private void validateTimeoutChains(StepIntent rowFlow) {
        String first = RowFlowSupport.firstStep(rowFlow);
        Set<String> chain = chains.get(rowFlow.getName());
        Set<String> reminders = RowFlowSupport.timeoutOnlySteps(process.getSteps(), first);
        for (String name : chain) {
            StepIntent step = stepsByName.get(name);
            List<String> targets = new ArrayList<>();
            if (reminders.contains(name)) {
                targets.addAll(ProcessParallelSupport.routingTargets(step));
            } else if (step.getArgs()
                           .get("timeout") instanceof Map<?, ?> timer
                    && timer.get("then") != null) {
                targets.add(timer.get("then")
                                 .toString()
                                 .trim());
            }
            for (String target : targets) {
                if (chain.contains(target) && !reminders.contains(target)) {
                    issues.add(subject(step) + " routes the chain of a `timeout` to [" + target
                            + "], which the row runs anyway - the timeout" + " does not withdraw its task, so [" + target
                            + "] would run twice; end the timeout's chain at `join` instead");
                }
            }
        }
    }

    // ----- the chains and the rest of the process ---------------------------------------------

    /** A chain is entered through its {@code forEach} step only, and shares no step with another. */
    private void validateChainsAreClosed() {
        Map<String, String> chainOf = new HashMap<>();
        for (Map.Entry<String, Set<String>> chain : chains.entrySet()) {
            for (String name : chain.getValue()) {
                String other = chainOf.putIfAbsent(name, chain.getKey());
                if (name.equals(chain.getKey())) {
                    issues.add(subject(stepsByName.get(name)) + " is reachable from its own chain - the steps of a row end at `join`");
                } else if (other != null) {
                    issues.add(subject(stepsByName.get(name)) + " is reachable from both forEach steps [" + other + "] and ["
                            + chain.getKey() + "] - each has steps of its own");
                }
            }
        }
        for (StepIntent step : stepsByName.values()) {
            String own = chainOf.get(step.getName());
            List<String> targets = new ArrayList<>(ProcessParallelSupport.routingTargets(step));
            if (ProcessParallelSupport.isParallel(step)) {
                ProcessParallelSupport.forks(List.of(step))
                                      .forEach(fork -> targets.addAll(fork.branches()));
            }
            for (String target : targets) {
                String entered = chainOf.get(target);
                if (entered != null && !entered.equals(own)) {
                    issues.add(subject(step) + " routes to [" + target + "], which step [" + entered
                            + "] runs per row - it is entered through that step only");
                }
            }
        }
        String cleanup = ProcessAbortSupport.thenStep(process);
        if (cleanup != null && chainOf.containsKey(cleanup)) {
            issues.add("process [" + process.getName() + "] abortOn `then` names [" + cleanup + "], which step [" + chainOf.get(cleanup)
                    + "] runs per row");
        }
    }

    /**
     * Step data a chain produces is the row's: one row never reads another's, and nothing after the
     * rows could say whose value it reads.
     */
    private void validateStepData() {
        for (Map.Entry<String, Set<String>> chain : chains.entrySet()) {
            Set<String> produced = new LinkedHashSet<>();
            for (String name : chain.getValue()) {
                produced.addAll(RowFlowSupport.produced(process, stepsByName.get(name)));
            }
            for (String variable : produced) {
                String reason = "] - each row has a value of its own, which only the steps run per row can read";
                for (StepIntent step : stepsByName.values()) {
                    if (chain.getValue()
                             .contains(step.getName())) {
                        continue;
                    }
                    boolean named = RowFlowSupport.named(process, step, "uses")
                                                  .contains(variable)
                            || RowFlowSupport.produced(process, step)
                                             .contains(variable)
                            || names(condition(step), variable);
                    if (named) {
                        issues.add(subject(step) + " names var [" + variable + "], produced by the steps of [" + chain.getKey() + reason);
                    }
                }
                for (ProcessVarIntent declared : process.getVars()) {
                    String clearAfter = declared.getClearAfter() == null ? ""
                            : declared.getClearAfter()
                                      .trim();
                    if (variable.equals(declared.getName()) && !clearAfter.isEmpty() && !chain.getValue()
                                                                                              .contains(clearAfter)) {
                        issues.add("process [" + process.getName() + "] var [" + variable + "] is cleared after [" + clearAfter
                                + "] but produced by the steps of [" + chain.getKey() + reason);
                    }
                }
            }
        }
    }

    private static boolean names(String condition, String variable) {
        if (condition == null) {
            return false;
        }
        Matcher matcher = REFERENCE.matcher(LITERAL.matcher(condition)
                                                   .replaceAll("''"));
        while (matcher.find()) {
            if (variable.equals(matcher.group(1))) {
                return true;
            }
        }
        return false;
    }

    private boolean isStepData(String name) {
        return process.getVars()
                      .stream()
                      .anyMatch(variable -> name.equals(variable.getName()));
    }

    private boolean isResult(String name) {
        return stepsByName.values()
                          .stream()
                          .filter(step -> RowFlowSupport.ownsRows(step) || TaskForEachSupport.declaresForEach(step))
                          .anyMatch(step -> name.equals(TaskForEachSupport.variablePrefix(step.getName()) + "Result"));
    }

    private static boolean isLiteral(String target) {
        return END_TARGET.equalsIgnoreCase(target) || ProcessParallelSupport.JOIN_TARGET.equalsIgnoreCase(target);
    }

    private static String condition(StepIntent step) {
        return "decision".equals(step.getKind()) ? TaskForEachSupport.text(step, "if") : null;
    }

    private static List<RelationIntent> relations(EntityIntent entity) {
        return entity.getRelations() == null ? List.of() : entity.getRelations();
    }

    private static RelationIntent toOne(EntityIntent entity, String name) {
        return relations(entity).stream()
                                .filter(relation -> "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))
                                .filter(relation -> name.equals(relation.getName()))
                                .findFirst()
                                .orElse(null);
    }

    private static FieldIntent field(EntityIntent entity, String name) {
        return entity.getFields()
                     .stream()
                     .filter(field -> name.equals(field.getName()))
                     .findFirst()
                     .orElse(null);
    }
}
