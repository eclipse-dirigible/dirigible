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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FormIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.ProcessIntent;
import org.eclipse.dirigible.components.intent.model.ProcessVarIntent;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.StepIntent;

/**
 * A chain of steps run once per row (#9891): {@code kind: forEach} with {@code rows: <Entity>} and
 * {@code step: <first step>}, on a process whose trigger record the rows point at.
 *
 * <pre>
 * - { name: lines,   kind: forEach,     args: { rows: OrderLine, step: reserve, next: done } }
 * - { name: reserve, kind: serviceTask, args: { delegate: custom.ReserveLine, onError: ask, next: join } }
 * - { name: ask,     kind: userTask,    args: { assignee: warehouse, form: ResolveLine, next: reserve } }
 * </pre>
 *
 * The chain is what {@code step} reaches through the steps' own routing, exactly as a
 * {@code parallel} branch is, and {@code join} ends it for the row. It becomes a BPMN
 * multi-instance subprocess.
 *
 * <p>
 * Inside the chain a step is about the ROW: a condition reads its fields, {@code setField} writes
 * it, a task shows it. {@code record.<field>} is the document. Everything the generator derives
 * from a process is therefore derived per <b>scope</b> ({@link #scopes}): the process without its
 * row chains, on the trigger entity, and each chain as a process of its own, on the row entity. A
 * scope is an ordinary {@link ProcessIntent}, so nothing downstream has to know about rows: in a
 * row scope {@code join} is already {@code end} and {@code record.} the row's relation to the
 * document.
 */
public final class RowFlowSupport {

    /** The step kind running a chain once per row. */
    public static final String KIND = "forEach";

    /** The arg naming the entity whose rows the chain runs for. */
    public static final String ROWS = "rows";

    /** The arg naming the first step of the chain. */
    public static final String STEP = "step";

    /** How a step of the chain addresses the document its row belongs to. */
    public static final String RECORD = "record";

    /** The values {@code <step>Result} takes. */
    public static final Set<String> RESULTS = Set.of("complete", "exhausted");

    private static final String END_TARGET = "end";

    /** A path into the document as a whole value: {@code record.Total}. */
    private static final Pattern RECORD_PATH = Pattern.compile(RECORD + "(\\.[A-Za-z_][A-Za-z0-9_]*+)+");

    /** A quoted literal, or a reference to the document outside of one. */
    private static final Pattern CONDITION_RECORD = Pattern.compile("'[^']*+'|\"[^\"]*+\"|(?<![A-Za-z0-9_.])" + RECORD + "\\.");

    private RowFlowSupport() {}

    /**
     * One row chain to generate the delegates and the deleted-row listener of.
     *
     * @param process the owning process
     * @param step the step running the chain
     * @param variablePrefix what the step's variables are named after
     * @param rowsHandler the delegate reading the rows
     * @param openHandler the delegate opening the chain of one row
     * @param deletedHandler the listener ending the chain of a deleted row
     * @param owner the trigger entity
     * @param rowEntity the entity whose rows the chain runs for
     * @param relation the row's relation to the trigger record
     * @param scope the chain as a process on the row entity
     * @param written the variables the chain writes besides those the platform knows of, which each row
     *        keeps to itself
     */
    public record RowFlow(String process, String step, String variablePrefix, String rowsHandler, String openHandler, String deletedHandler,
            EntityIntent owner, EntityIntent rowEntity, RelationIntent relation, ProcessIntent scope, List<String> written) {
    }

    /**
     * Whether the step runs a chain once per row.
     *
     * @param step the step
     * @return true for {@code kind: forEach}
     */
    public static boolean isRowFlow(StepIntent step) {
        return KIND.equals(step.getKind());
    }

    /**
     * Whether the step may run a chain for each row: one of kind {@code forEach}, or a wait per row,
     * whose {@code timeout} leads to one.
     *
     * @param step the step
     * @return true when the step's chain, if it has one, is about a row
     */
    public static boolean ownsRows(StepIntent step) {
        return isRowFlow(step) || RowWaitSupport.isRowWait(step);
    }

    /**
     * The first step of the chain a step runs per row.
     *
     * @param step the step
     * @return the step's name, or null when it names none
     */
    public static String firstStep(StepIntent step) {
        return isRowFlow(step) ? TaskForEachSupport.text(step, STEP) : RowWaitSupport.reminder(step);
    }

    /**
     * The delegate reading the rows of a step.
     *
     * @param process the process
     * @param step the step
     * @return the class simple name
     */
    public static String rowsHandler(String process, String step) {
        return TaskForEachSupport.rowsHandler(process, step);
    }

    /**
     * The delegate opening the chain of one row.
     *
     * @param process the process
     * @param step the step
     * @return the class simple name
     */
    public static String openHandler(String process, String step) {
        return IntentNaming.pascalCase(process) + IntentNaming.pascalCase(step) + "RowOpen";
    }

    /**
     * The name of the entity whose rows a step runs its chain for.
     *
     * @param step the step
     * @return the authored name, or null
     */
    public static String rowEntityName(StepIntent step) {
        return TaskForEachSupport.text(step, isRowFlow(step) ? ROWS : TaskForEachSupport.FOR_EACH);
    }

    /**
     * The entity whose rows a step runs its chain for, when it resolves.
     *
     * @param step the step
     * @param byName the model's entities, by name
     * @return the entity, or null
     */
    public static EntityIntent rowEntity(StepIntent step, Map<String, EntityIntent> byName) {
        String name = rowEntityName(step);
        return name == null ? null : byName.get(name);
    }

    /**
     * The steps of a chain: everything its first step reaches through the steps' own routing, the
     * branches of a nested {@code parallel} included.
     *
     * @param steps the steps of the process
     * @param rowFlow the step running the chain
     * @return their names, the first step first; empty when it names no step
     */
    public static Set<String> chain(List<StepIntent> steps, StepIntent rowFlow) {
        return reachable(steps, firstStep(rowFlow), true);
    }

    /**
     * The steps of a chain that only the {@code then} of a {@code timeout} reaches. The timer leaves
     * its task waiting, so they run beside the row's own way through the chain.
     *
     * @param steps the steps of the process, or of the row scope
     * @param first the first step of the chain
     * @return their names
     */
    public static Set<String> timeoutOnlySteps(List<StepIntent> steps, String first) {
        Set<String> only = new LinkedHashSet<>(reachable(steps, first, true));
        only.removeAll(reachable(steps, first, false));
        return only;
    }

    private static Set<String> reachable(List<StepIntent> steps, String first, boolean withTimeout) {
        Map<String, StepIntent> byName = new LinkedHashMap<>();
        for (StepIntent step : steps) {
            if (step.getName() != null) {
                byName.putIfAbsent(step.getName(), step);
            }
        }
        Set<String> reached = new LinkedHashSet<>();
        Deque<String> pending = new ArrayDeque<>();
        if (first != null) {
            pending.add(first);
        }
        while (!pending.isEmpty()) {
            String name = pending.poll();
            StepIntent step = byName.get(name);
            if (step == null || !reached.add(name)) {
                continue; // a routing literal, an undeclared target, or a step already walked
            }
            pending.addAll(ProcessParallelSupport.routingTargets(step, withTimeout));
            if (ProcessParallelSupport.isParallel(step)) {
                for (ProcessParallelSupport.Fork fork : ProcessParallelSupport.forks(List.of(step))) {
                    pending.addAll(fork.branches());
                }
            }
        }
        return reached;
    }

    /**
     * The scopes of every process of a model: a process without a row chain is its own and only one,
     * handed over as it is.
     *
     * @param model the intent
     * @return the scopes, each process's own before those of its rows
     */
    public static List<ProcessIntent> scopes(IntentModel model) {
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        List<ProcessIntent> scopes = new ArrayList<>();
        for (ProcessIntent process : model.getProcesses()) {
            scopes.addAll(scopes(process, byName));
        }
        return scopes;
    }

    /**
     * The scopes of one process: the process without its row chains, then each chain that resolves.
     *
     * @param process the process
     * @param byName the model's entities, by name
     * @return the scopes
     */
    public static List<ProcessIntent> scopes(ProcessIntent process, Map<String, EntityIntent> byName) {
        ProcessIntent document = documentScope(process);
        if (document == process) {
            return List.of(process);
        }
        List<ProcessIntent> scopes = new ArrayList<>();
        scopes.add(document);
        for (StepIntent step : document.getSteps()) {
            ProcessIntent rows = ownsRows(step) ? rowScope(process, step, byName) : null;
            if (rows != null) {
                scopes.add(rows);
            }
        }
        return scopes;
    }

    /**
     * The process without the steps its rows run.
     *
     * @param process the process
     * @return the scope, the process itself when it has no row chain
     */
    public static ProcessIntent documentScope(ProcessIntent process) {
        Set<String> chained = new LinkedHashSet<>();
        boolean rowFlows = false;
        for (StepIntent step : process.getSteps()) {
            if (ownsRows(step)) {
                rowFlows |= isRowFlow(step) || firstStep(step) != null;
                chained.addAll(chain(process.getSteps(), step));
            }
        }
        if (!rowFlows) {
            return process;
        }
        ProcessIntent scope = scope(process, process.getTrigger(), process.getSteps()
                                                                          .stream()
                                                                          .filter(step -> !chained.contains(step.getName()))
                                                                          .toList());
        scope.setAbortOn(process.getAbortOn());
        scope.setWhenDeleted(process.getWhenDeleted());
        return scope;
    }

    /**
     * The chain a step runs per row as a process on the row entity.
     *
     * @param process the owning process
     * @param rowFlow the step running the chain
     * @param byName the model's entities, by name
     * @return the scope, or null when the step runs no chain or its rows do not resolve - the parser
     *         has already named it
     */
    public static ProcessIntent rowScope(ProcessIntent process, StepIntent rowFlow, Map<String, EntityIntent> byName) {
        EntityIntent rows = rowEntity(rowFlow, byName);
        String document = TriggerSupport.triggerEntity(process);
        List<RelationIntent> back =
                rows == null || document == null ? List.of() : TaskForEachSupport.backReferences(rowFlow, rows, document);
        Set<String> chain = chain(process.getSteps(), rowFlow);
        if (back.size() != 1 || chain.isEmpty()) {
            return null;
        }
        String first = firstStep(rowFlow);
        List<StepIntent> steps = new ArrayList<>();
        for (StepIntent step : process.getSteps()) {
            if (chain.contains(step.getName())) {
                // The process enters at its first step.
                steps.add(first.equals(step.getName()) ? 0 : steps.size(), step);
            }
        }
        ProcessParallelSupport.Regions regions = ProcessParallelSupport.regions(steps);
        String relation = back.get(0)
                              .getName();
        Map<String, Object> trigger = new LinkedHashMap<>();
        // Not onCreate: the row may stand at any status when its chain starts.
        trigger.put("onUpdate", rows.getName());
        return scope(process, trigger, steps.stream()
                                            .map(step -> inRowScope(step, relation, regions.contains(step.getName())))
                                            .toList());
    }

    /**
     * The scope a step belongs to.
     *
     * @param process the process
     * @param stepName the step
     * @param byName the model's entities, by name
     * @return the scope, the process itself when none has such a step
     */
    public static ProcessIntent scopeOf(ProcessIntent process, String stepName, Map<String, EntityIntent> byName) {
        for (ProcessIntent scope : scopes(process, byName)) {
            if (StepEventSupport.step(scope, stepName) != null) {
                return scope;
            }
        }
        return process;
    }

    private static ProcessIntent scope(ProcessIntent process, Map<String, Object> trigger, List<StepIntent> steps) {
        ProcessIntent scope = new ProcessIntent();
        scope.setName(process.getName());
        scope.setDescription(process.getDescription());
        scope.setTrigger(trigger);
        scope.setVars(process.getVars());
        scope.setSteps(steps);
        return scope;
    }

    /**
     * A copy of a step as the row scope reads it: leaving the chain is the end of the row, and the
     * document is one relation away. A step of a nested {@code parallel} branch keeps its {@code join},
     * which is that branch's.
     */
    private static StepIntent inRowScope(StepIntent step, String relation, boolean inBranch) {
        Map<String, Object> args = new LinkedHashMap<>(step.getArgs());
        if (!inBranch) {
            if ("decision".equals(step.getKind())) {
                args.computeIfPresent("then", (key, target) -> endOfRow(target));
                args.put("else", endOfRow(args.get("else")));
            } else {
                args.put("next", endOfRow(args.get("next")));
            }
            args.computeIfPresent("onError", (key, target) -> endOfRow(target));
            for (String timer : List.of("timeout", "expire")) {
                args.computeIfPresent(timer, (key, value) -> {
                    if (!(value instanceof Map<?, ?> map) || !map.containsKey("then")) {
                        return value;
                    }
                    Map<Object, Object> ending = new LinkedHashMap<>(map);
                    ending.put("then", endOfRow(map.get("then")));
                    return ending;
                });
            }
        }
        args.computeIfPresent("if", (key, condition) -> condition instanceof String text ? conditionOnRelation(text, relation) : condition);
        for (String key : List.of("assignee", "setField", "clearField", "setRelationField", "notify")) {
            args.computeIfPresent(key, (name, value) -> onRelation(value, relation));
        }
        if (args.get(SetFieldSupport.SET_ARG) instanceof Map<?, ?> set) {
            Map<Object, Object> members = new LinkedHashMap<>();
            set.forEach((member, value) -> members.put(onRelation(member, relation), value));
            args.put(SetFieldSupport.SET_ARG, members);
        }
        StepIntent copy = new StepIntent();
        copy.setName(step.getName());
        copy.setKind(step.getKind());
        copy.setArgs(args);
        return copy;
    }

    private static Object endOfRow(Object target) {
        String text = target == null ? ""
                : target.toString()
                        .trim();
        return text.isEmpty() || ProcessParallelSupport.JOIN_TARGET.equalsIgnoreCase(text) ? END_TARGET : target;
    }

    private static String conditionOnRelation(String condition, String relation) {
        return CONDITION_RECORD.matcher(condition)
                               .replaceAll(match -> Matcher.quoteReplacement(match.group()
                                                                                  .startsWith(RECORD) ? relation + "." : match.group()));
    }

    /** A path or a text of a step, its references to the document led over the row's relation to it. */
    private static Object onRelation(Object value, String relation) {
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> rewritten = new LinkedHashMap<>();
            map.forEach((key, nested) -> rewritten.put(key, onRelation(nested, relation)));
            return rewritten;
        }
        if (value instanceof List<?> list) {
            List<Object> rewritten = new ArrayList<>(list.size());
            list.forEach(nested -> rewritten.add(onRelation(nested, relation)));
            return rewritten;
        }
        if (!(value instanceof String text)) {
            return value;
        }
        if (RECORD_PATH.matcher(text.trim())
                       .matches()) {
            return relation + text.trim()
                                  .substring(RECORD.length());
        }
        return text.replace("{" + RECORD + ".", "{" + relation + ".");
    }

    /**
     * Every row chain in the model that a given kind of step runs. One that does not resolve is
     * skipped: the parser has already named it.
     *
     * @param model the intent
     * @param owning which steps' chains, {@link #isRowFlow} or {@link RowWaitSupport#isRowWait}
     * @param resolvers the {@code relation.field} resolvers of the model
     * @return the chains, in declaration order
     */
    public static List<RowFlow> rowFlows(IntentModel model, Predicate<StepIntent> owning,
            Collection<ProcessResolverSupport.Resolver> resolvers) {
        List<RowFlow> flows = new ArrayList<>();
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        for (ProcessIntent process : model.getProcesses()) {
            String document = TriggerSupport.triggerEntity(process);
            EntityIntent owner = document == null ? null : byName.get(document);
            for (StepIntent step : owner == null ? List.<StepIntent>of() : process.getSteps()) {
                ProcessIntent scope = owning.test(step) ? rowScope(process, step, byName) : null;
                if (scope == null) {
                    continue;
                }
                EntityIntent rows = rowEntity(step, byName);
                String classPrefix = IntentNaming.pascalCase(process.getName()) + IntentNaming.pascalCase(step.getName());
                flows.add(
                        new RowFlow(process.getName(), step.getName(), TaskForEachSupport.variablePrefix(step.getName()),
                                rowsHandler(process.getName(), step.getName()), openHandler(process.getName(), step.getName()),
                                classPrefix + "RowDeleted", owner, rows, TaskForEachSupport.backReferences(step, rows, document)
                                                                                           .get(0),
                                scope, written(model, scope, resolvers)));
            }
        }
        return flows;
    }

    /**
     * The variables the generated delegates and the declared step data of a row scope are written into.
     * Each row starts with them empty, so that what one row wrote is never read by another.
     */
    private static List<String> written(IntentModel model, ProcessIntent scope, Collection<ProcessResolverSupport.Resolver> resolvers) {
        Set<String> written = new LinkedHashSet<>();
        IntentModel rows = new IntentModel();
        rows.setEntities(model.getEntities());
        rows.setProcesses(List.of(scope));
        ProcessFieldLoadSupport.fieldLoads(rows)
                               .forEach(load -> written.addAll(load.fields()));
        for (StepIntent step : scope.getSteps()) {
            for (ProcessResolverSupport.Resolver resolver : resolvers) {
                if (scope.getName()
                         .equals(resolver.process())
                        && step.getName()
                               .equals(resolver.beforeStep())) {
                    written.add(resolver.variable());
                }
            }
            if (ProcessTimerSupport.timerAttribute(step, "expire", "until") != null) {
                written.add(ProcessTimerSupport.expireVariable(step.getName()));
            }
            if (ProcessAssigneeSupport.pathAssignee(step) != null) {
                written.add(ProcessAssigneeSupport.variable(step.getName()));
            }
            written.addAll(produced(scope, step));
        }
        return List.copyOf(written);
    }

    /**
     * The declared step data a step produces.
     *
     * @param process the process, or a scope of it
     * @param step the step
     * @return the names, those the process declares only
     */
    public static Set<String> produced(ProcessIntent process, StepIntent step) {
        return named(process, step, "produces");
    }

    /**
     * The declared step data a step names under a key.
     *
     * @param process the process, or a scope of it
     * @param step the step
     * @param key {@code produces} or {@code uses}
     * @return the names, those the process declares only
     */
    public static Set<String> named(ProcessIntent process, StepIntent step, String key) {
        Set<String> names = new LinkedHashSet<>();
        if (step.getArgs() != null && step.getArgs()
                                          .get(key) instanceof List<?> entries) {
            for (Object entry : entries) {
                String name = String.valueOf(entry)
                                    .trim();
                for (ProcessVarIntent variable : process.getVars()) {
                    if (variable.getName() != null && name.equals(variable.getName()
                                                                          .trim())) {
                        names.add(name);
                    }
                }
            }
        }
        return names;
    }

    /**
     * The form of a user task.
     *
     * @param step the step
     * @param model the intent
     * @return the form, or null when the step names none the model declares
     */
    public static FormIntent formOf(StepIntent step, IntentModel model) {
        String name = TaskForEachSupport.text(step, "form");
        return name == null ? null
                : model.getForms()
                       .stream()
                       .filter(form -> name.equals(form.getName()))
                       .findFirst()
                       .orElse(null);
    }
}
