/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.bpmn;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import java.util.function.Function;
import java.util.regex.Pattern;

import org.eclipse.dirigible.components.intent.LoggedValue;
import org.eclipse.dirigible.components.intent.generator.CheckSupport;
import org.eclipse.dirigible.components.intent.generator.IntentEntities;
import org.eclipse.dirigible.components.intent.generator.IntentGenerationContext;
import org.eclipse.dirigible.components.intent.generator.ClaimSupport;
import org.eclipse.dirigible.components.intent.generator.StampSupport;
import org.eclipse.dirigible.components.intent.generator.TaskForEachSupport;
import org.eclipse.dirigible.components.intent.generator.IntentNaming;
import org.eclipse.dirigible.components.intent.generator.form.FormIntentGenerator;
import org.eclipse.dirigible.components.intent.generator.IntentTargetGenerator;
import org.eclipse.dirigible.components.intent.generator.ProcessAssigneeSupport;
import org.eclipse.dirigible.components.intent.generator.ProcessFieldLoadSupport;
import org.eclipse.dirigible.components.intent.generator.ProcessFieldLoadSupport.FieldLoad;
import org.eclipse.dirigible.components.intent.generator.ProcessResolverSupport;
import org.eclipse.dirigible.components.intent.generator.ProcessResolverSupport.Resolver;
import org.eclipse.dirigible.components.intent.generator.ProcessAbortSupport;
import org.eclipse.dirigible.components.intent.generator.ProcessParallelSupport;
import org.eclipse.dirigible.components.intent.generator.ProcessResilienceSupport;
import org.eclipse.dirigible.components.intent.generator.ProcessTimerSupport;
import org.eclipse.dirigible.components.intent.generator.ProcessTimerSupport.TimerLoad;
import org.eclipse.dirigible.components.intent.generator.ProcessWaitSupport;
import org.eclipse.dirigible.components.intent.generator.UserTaskEndSupport;
import org.eclipse.dirigible.components.intent.generator.WriterSupport;
import org.eclipse.dirigible.components.intent.generator.WriterSupport.Writer;
import org.eclipse.dirigible.components.intent.generator.NotifySupport;
import org.eclipse.dirigible.components.intent.generator.RowFlowSupport;
import org.eclipse.dirigible.components.intent.generator.RowWaitSupport;
import org.eclipse.dirigible.components.intent.generator.SetFieldSupport;
import org.eclipse.dirigible.components.intent.generator.StepEventSupport;
import org.eclipse.dirigible.components.intent.generator.TriggerSupport;
import org.eclipse.dirigible.components.intent.model.CheckIntent;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.FieldIntent;
import org.eclipse.dirigible.components.intent.model.FormIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.PermissionIntent;
import org.eclipse.dirigible.components.intent.model.ProcessIntent;
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.StepIntent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Emits one {@code <process>.bpmn} (at the project root) per {@link ProcessIntent} declared in the
 * intent. The output is a minimal Flowable-flavoured BPMN 2.0 document:
 * <ul>
 * <li>one {@code <startEvent>} and one {@code <endEvent>} per process</li>
 * <li>{@code userTask} ->
 * {@code <userTask flowable:candidateGroups="..." flowable:formKey="..."/>}</li>
 * <li>{@code serviceTask} / {@code script} with a {@code args.call} -> the
 * {@code <serviceTask flowable:class="...">} a {@code delegate} emits when the call names a Java
 * class, or the deprecated {@code <serviceTask flowable:delegateExpression="${JSTask}">} with the
 * {@code handler} extension element pointing at it when it names a TypeScript/JavaScript
 * handler</li>
 * <li>{@code decision} -> {@code <exclusiveGateway>} with a conditioned outgoing flow to
 * {@code args.then} and a default flow to {@code args.else} (falling back to the next step in the
 * chain when {@code else} is omitted) - so "big orders need CFO review, small ones skip it" is
 * expressible</li>
 * <li>{@code end} -> the canonical end event (no separate element; the outgoing flow targets the
 * single {@code <endEvent>})</li>
 * </ul>
 *
 * <p>
 * The <b>{@code bpmndi:BPMNDiagram}</b> block IS emitted (see {@link #appendBpmnDiagram}): the
 * Flowable/Oryx modeler renders the canvas only from the diagram interchange, so a process with no
 * shapes opens empty. Nodes are laid out with a deterministic layered (Sugiyama-style) placement -
 * column by longest-path distance from the start event, lane by predecessor barycentre - with
 * orthogonally-routed edges, so branching processes read cleanly without manual reordering; the
 * output stays byte-stable and the modeler re-routes on first manual edit.
 *
 * <p>
 * <b>{@code flowable:formKey} is the form page URL.</b> The Inbox / Process perspective opens a
 * task's form by navigating straight to its {@code formKey} (plus
 * {@code ?taskId=&processInstanceId=}), so the key must be the served path of the generated form
 * page, not a bare name (a bare name resolves relative to the inbox and 404s). It is therefore
 * {@code /services/web/<project>/gen/<form>/forms/<form>/index.html} - the layout the form-builder
 * template emits ({@code gen/{genFolderName}/forms/{fileName}/index.html}) for the
 * {@code <form>.form} this intent produced. This is a deliberate, documented exception to the "no
 * template-engine paths" rule: a user task cannot reference its form without naming where that form
 * is rendered, and this is the canonical Dirigible form-key convention. A service task's
 * {@code args.call} naming a project-relative JS handler path (such as
 * {@code custom/notify-member.ts}) is likewise qualified with the project name, because the
 * {@code ${JSTask}} delegate resolves it relative to the registry root; it should reference a
 * hand-authored handler under {@code custom/}.
 *
 * <p>
 * A {@code relation.field} of the trigger entity referenced by a {@code decision} condition (e.g.
 * {@code customer.creditLimit > 10000}) <b>or by a user-task form</b> (a {@code book.price} field
 * on an approval form) gets a {@code JavaTask} resolver service task inserted before the earliest
 * step that needs it; decision conditions are rewritten to test the resolved variable
 * ({@code customer_creditLimit}) and form controls bind to it. The resolver handler itself is
 * generated from the {@code .glue} file (see
 * {@link org.eclipse.dirigible.components.intent.generator.ProcessResolverSupport}). The trigger
 * {@code onCreate} block similarly drives the {@code .glue} file - the BPMN keeps a plain
 * none-start event; the generated {@code @Listener} starts the process on the entity's create
 * event.
 *
 * <p>
 * Idempotent: identical input always produces byte-identical output.
 */
@Component
@Order(300)
public class BpmnIntentGenerator implements IntentTargetGenerator {

    private static final Logger LOGGER = LoggerFactory.getLogger(BpmnIntentGenerator.class);

    private static final String START_ID = "start";
    /** The start event's id in a process that has a step of its own named {@link #START_ID}. */
    private static final String START_EVENT_FALLBACK_ID = "startEvent";
    private static final String END_ID = "end";
    /** The kind of the synthesized step ending a row's chain. */
    private static final String ROW_DONE = "rowDone";
    /** The step kind of the receive task a wait per row waits at in each row (#9891). */
    private static final String ROW_ANSWER = "rowAnswer";
    /** The step kind of the end event a row's reminder ends at, beside the row's own (#9891). */
    private static final String ROW_REMINDED = "rowReminded";
    /** The arg, and the BPMN property, of a synthesized step the steps after it cannot go without. */
    private static final String STEP_REQUIRED = "stepRequired";
    /** A {@code call:} the {@code ${JSTask}} delegate runs - see {@link #isScriptHandler}. */
    private static final Pattern SCRIPT_HANDLER = Pattern.compile(".*\\.(?:m?js|ts)(?:/\\w*)?(?:/\\w*)?");
    private static final String JAVA_SOURCE_EXTENSION = ".java";
    /*
     * The engine-bpm-flowable EarlyMessages bean (a string contract, like ${JavaTask}): an event that
     * reaches an instance before it is parked on its wait is kept, and the wait continues on it once
     * armed (#8106).
     */
    private static final String EARLY_MESSAGES_CHECK = "${EarlyMessages.checkWhenArmed(execution)}";
    private static final String EARLY_MESSAGES_CONSUMED = "${EarlyMessages.consumed(execution)}";
    private static final String EARLY_MESSAGES_DISCARD = "${EarlyMessages.discardAll(execution)}";

    @Override
    public String name() {
        return "bpmn";
    }

    @Override
    public void generate(IntentGenerationContext context) {
        IntentModel model = context.getModel();
        if (model.getProcesses()
                 .isEmpty()) {
            return;
        }
        // A user task's assignee names a role (lower-camel in the intent, e.g. "librarian"); the
        // Process Inbox matches a task's flowable:candidateGroups against the user's role names
        // (TaskServiceImpl: taskCandidateGroupIn(UserFacade.getUserRoles())), which are the declared
        // role names ("Librarian"). Resolve the assignee to the actual role name so the casing lines
        // up - otherwise the task is started but never shows up for anyone.
        Map<String, String> rolesByLowerName = buildRoleIndex(model.getPermissions());
        // Decision resolvers: a relation.field reference (book.price) becomes a service task before the
        // decision that loads the related entity and a condition rewritten to test the resolved
        // variable (book_price). The handler itself is generated from the .glue file, not here.
        List<Resolver> allResolvers = ProcessResolverSupport.resolvers(model);
        // Field loaders: a decision on the trigger entity's own field gets a JavaDelegate inserted before
        // the gateway that loads the owner by id and publishes the referenced fields (clear-D id-only).
        List<FieldLoad> allFieldLoads = ProcessFieldLoadSupport.fieldLoads(model);
        // Expire date loaders: a user task with `expire: { until: <date field> }` gets a JavaDelegate
        // inserted before it that re-reads the trigger entity's date field at task entry and publishes
        // the process variable the boundary timer's timeDate binds to.
        List<TimerLoad> allTimerLoads = ProcessTimerSupport.timerLoads(model);
        // Step events: a notification/integration bound to onStepReached/onStepCompleted gets a
        // JavaDelegate inserted at that step's boundary which publishes the trigger record on the step
        // topic those consumers bind to. Deduplicated per moment, so N consumers still publish once.
        List<StepEventSupport.Emitter> allStepEvents = StepEventSupport.emitters(model);
        // Writers: a user task with editable fields gets a JavaDelegate (gen.events.<Process><Task>Write)
        // inserted after it to persist the reviewer's edits. Index by process+task so render() can place
        // it right after the matching user task.
        Map<String, String> writerByProcessTask = new HashMap<>();
        // What a completion of each user task may write besides its action: the writer's editable
        // fields, never the key the delegates find the record by (#8094).
        Map<String, List<String>> writesByProcessTask = new HashMap<>();
        for (Writer writer : WriterSupport.writers(model)) {
            String processTask = writer.process() + "/" + writer.userTask();
            writerByProcessTask.put(processTask, writer.className());
            writesByProcessTask.put(processTask, writer.fields()
                                                       .stream()
                                                       .map(WriterSupport.WriteField::property)
                                                       .filter(property -> !property.equals(writer.keyProperty()))
                                                       .toList());
        }
        // Relation setters declared on a user task get a JavaDelegate (gen.events.<Process><Task>)
        // inserted right after the task (like the writer) to set the relation FK once the task completes;
        // a setRelationField on a serviceTask is bound directly by appendServiceTask instead, so only the
        // user-task setters go in this map. Built from the validated setter list so an unknown relation
        // (which SetFieldSupport skips with a warning) never gets a dangling BPMN reference.
        Set<String> userTaskKeys = new HashSet<>();
        for (ProcessIntent process : model.getProcesses()) {
            for (StepIntent step : process.getSteps()) {
                if ("userTask".equals(step.getKind()) && step.getName() != null) {
                    userTaskKeys.add(process.getName() + "/" + step.getName());
                }
            }
        }
        List<SetFieldSupport.Setter> setters = SetFieldSupport.setters(model);
        Map<String, String> setterByProcessTask = new HashMap<>();
        for (SetFieldSupport.Setter setter : setters) {
            String key = setter.process() + "/" + setter.step();
            // Only relation writes run after a user task (parser-enforced), alone or as a set: map.
            if (userTaskKeys.contains(key)) {
                setterByProcessTask.put(key, setter.className());
            }
        }
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        // What an ungated, status-conditioned requiredWhen takes its gate from (#7595) - the same rule
        // the EDM generator routes that check into the repository by, so a step writing a derived gate
        // status is kept synchronous exactly when the repository will refuse it.
        Map<String, Set<Integer>> statusTargets = CheckSupport.systemStatusTargets(model, setters);
        // The status writes a checks: gate stands in front of run INSIDE the completing transaction
        // (no flowable:async), so their rejection reaches the person who acted - see
        // synchronousNodes.
        Map<String, Set<String>> synchronousByProcess = synchronousNodes(setters, byName, statusTargets, userTaskKeys, writerByProcessTask);
        // The authored steps whose status write a gate stands in front of - what render() walks BACK
        // from, to pull the rest of the completing transaction (the delegates a reaching user task
        // inserts, the resolvers of the nodes between) in with them.
        Map<String, Set<String>> gatedStepsByProcess = gatedSteps(setters, byName, statusTargets);
        // Extra candidate groups from the .settings (defaults to ADMINISTRATOR) appended to every user
        // task, so an administrator can always claim a task in addition to the task's own role - but
        // never the deployment's access.extraRoles (a multitenant app's Owner / User, i.e. EVERY tenant
        // member), which made every signed-in user a candidate for every task, the submitter included,
        // unless the step opts in with `extraRoles: true` (#8111).
        List<String> extraRoles = context.getSettings()
                                         .extraRoles();
        List<String> candidateGroupsExtra = context.getSettings()
                                                   .candidateGroupsExtra()
                                                   .stream()
                                                   .filter(group -> !extraRoles.contains(group))
                                                   .toList();
        Map<String, List<String>> completingActionsByForm = completingActionsByForm(model);
        Map<String, FormIntent> formsByName = new HashMap<>();
        for (FormIntent form : model.getForms()) {
            if (form.getName() != null) {
                formsByName.putIfAbsent(form.getName(), form);
            }
        }
        Set<String> seenFiles = new HashSet<>();
        for (ProcessIntent process : model.getProcesses()) {
            if (process.getName() == null || process.getName()
                                                    .isBlank()) {
                LOGGER.warn("Skipping unnamed process in intent [{}]", LoggedValue.of(IntentNaming.baseName(context)));
                continue;
            }
            String fileName = process.getName() + ".bpmn";
            if (!seenFiles.add(fileName)) {
                LOGGER.warn("Duplicate process [{}] in intent [{}] - keeping the first occurrence", LoggedValue.of(process.getName()),
                        LoggedValue.of(IntentNaming.baseName(context)));
                continue;
            }
            reportScriptCalls(context, process);
            reportUncountedActions(context, process, completingActionsByForm);
            if (!process.getTrigger()
                        .isEmpty()) {
                LOGGER.info(
                        "Process [{}] declares a trigger; the BPMN keeps a none-start event - auto-start (listener/handler under gen/events) is generated separately, so for now start it explicitly",
                        LoggedValue.of(process.getName()));
            }
            String taskPrefix = process.getName() + "/";
            Map<String, String> writerByTask = stripProcessPrefix(writerByProcessTask, taskPrefix);
            Map<String, String> setterByTask = stripProcessPrefix(setterByProcessTask, taskPrefix);
            // A chain run once per row (#9891) is a scope of its own: its steps are about the row, and what
            // is inserted around them reads the row entity.
            List<ScopeInput> scopes = new ArrayList<>();
            for (ProcessIntent scope : RowFlowSupport.scopes(process, byName)) {
                TaskAccess access = new TaskAccess(candidateGroupsExtra, extraRoles, userTaskNames(process), documentLabel(scope),
                        documentLabelKey(scope, model, context), formsByName);
                EntityIntent record = byName.get(TriggerSupport.triggerEntity(scope));
                scopes.add(new ScopeInput(scope, record == null ? null : IntentEntities.keyFieldName(record),
                        ownFieldPascalCase(scope, byName), access, ofScope(allResolvers, scope, Resolver::process, Resolver::beforeStep),
                        ofScope(allFieldLoads, scope, FieldLoad::process, FieldLoad::beforeStep),
                        ofScope(allTimerLoads, scope, TimerLoad::process, TimerLoad::beforeStep),
                        ofScope(allStepEvents, scope, StepEventSupport.Emitter::process, StepEventSupport.Emitter::step)));
            }
            reportUnclaimableTasks(context, process, rolesByLowerName, scopes.get(0)
                                                                             .access());
            context.writeModelFile(fileName,
                    render(process, scopes, rolesByLowerName, context.getProjectName(), IntentNaming.eventsPackage(context), writerByTask,
                            setterByTask, IntentNaming.processTaskCatalog(context.getProjectName(), context),
                            synchronousByProcess.getOrDefault(process.getName(), Set.of()),
                            gatedStepsByProcess.getOrDefault(process.getName(), Set.of()), completingActionsByForm,
                            stripProcessPrefix(writesByProcessTask, taskPrefix)));
        }
    }

    /**
     * What one scope of a process ({@link RowFlowSupport#scopes}) is rendered from: its steps and the
     * delegates inserted around them.
     */
    private record ScopeInput(ProcessIntent process, String keyVariable, Map<String, String> ownFieldPascalCase, TaskAccess access,
            List<Resolver> resolvers, List<FieldLoad> fieldLoads, List<TimerLoad> timerLoads, List<StepEventSupport.Emitter> stepEvents) {
    }

    /** The entries of a scope: those of its process that name one of its steps. */
    private static <T> List<T> ofScope(List<T> entries, ProcessIntent scope, Function<T, String> processOf, Function<T, String> stepOf) {
        return entries.stream()
                      .filter(entry -> scope.getName()
                                            .equals(processOf.apply(entry)))
                      .filter(entry -> StepEventSupport.step(scope, stepOf.apply(entry)) != null)
                      .toList();
    }

    /**
     * The BPMN nodes that must run <b>inside the transaction of the action that reached them</b>,
     * indexed by process - i.e. emitted without {@code flowable:async}.
     *
     * <p>
     * A {@code checks:} gate is enforced by the generated repository when the document is persisted
     * carrying the gate status, and the whole point of the gate is that the person who moved the
     * document there is told why it was refused. An asynchronous status-set cannot do that: Flowable
     * commits the user-task completion, schedules the setter as a detached job, and the
     * {@code ValidationException} the gate raises then fails <em>that job</em> - it dead-letters as a
     * process incident, the task is already gone from the Inbox, and the approver sees nothing (issue
     * #7014). Run in the completing transaction instead, the rejection rolls the completion back and
     * travels out of {@code POST /services/inbox/tasks/&lt;id&gt;} carrying the authored message.
     *
     * <p>
     * A setter declared on the {@code serviceTask} itself is that one node. A setter declared on a
     * {@code userTask} is the delegate inserted after the task - and the writer that persists the
     * reviewer's edits is inserted <em>before</em> it, so that one has to stay in the transaction too
     * or its own async boundary commits the completion before the gate is ever reached. Everything else
     * on the chain (number stamping, snapshots, mail) keeps its async boundary - unless it stands
     * between a completing user task and a gate, which is {@link #completingTransactionNodes}' walk.
     *
     * @param setters every validated field setter of the model
     * @param byName the model's entities, by name
     * @param statusTargets the status ids a system writer moves each entity to
     *        ({@link CheckSupport#systemStatusTargets})
     * @param userTaskKeys the {@code <process>/<step>} keys of the authored user tasks
     * @param writerByProcessTask the writer delegate class per {@code <process>/<task>} key
     * @return the node ids to emit synchronously, per process name
     */
    private static Map<String, Set<String>> synchronousNodes(List<SetFieldSupport.Setter> setters, Map<String, EntityIntent> byName,
            Map<String, Set<Integer>> statusTargets, Set<String> userTaskKeys, Map<String, String> writerByProcessTask) {
        Map<String, Set<String>> byProcess = new HashMap<>();
        for (SetFieldSupport.Setter setter : setters) {
            if (!gatesACheck(setter, byName, statusTargets)) {
                continue;
            }
            String key = setter.process() + "/" + setter.step();
            Set<String> nodes = byProcess.computeIfAbsent(setter.process(), process -> new HashSet<>());
            if (userTaskKeys.contains(key)) {
                nodes.add(IntentNaming.camelCase(setter.className()));
                String writer = writerByProcessTask.get(key);
                if (writer != null) {
                    nodes.add(IntentNaming.camelCase(writer));
                }
            } else {
                nodes.add(setter.step());
            }
        }
        // Every writer runs in the completing transaction too (#7552): it validates the reviewer's edits
        // with the entity's own rules before writing them, and a refusal has to roll the completion back
        // and reach the person who submitted the form - behind an async boundary it failed in a
        // background job instead, after the task had already gone, stranding the record.
        for (Map.Entry<String, String> writer : writerByProcessTask.entrySet()) {
            String process = writer.getKey()
                                   .substring(0, writer.getKey()
                                                       .indexOf('/'));
            byProcess.computeIfAbsent(process, name -> new HashSet<>())
                     .add(IntentNaming.camelCase(writer.getValue()));
        }
        return byProcess;
    }

    /**
     * The authored steps that carry a check-gated status write, per process name.
     *
     * <p>
     * {@link #synchronousNodes} answers <em>which nodes</em> must lose their async boundary from the
     * setter's own position; this answers <em>where the gate is</em>, so {@link #render} can walk back
     * from it to the user task whose completion the refusal has to roll back and take everything in
     * between along (issue #7063).
     *
     * @param setters every validated field setter of the model
     * @param byName the model's entities, by name
     * @param statusTargets the status ids a system writer moves each entity to
     * @return the authored step names carrying a gated status write, per process name
     */
    private static Map<String, Set<String>> gatedSteps(List<SetFieldSupport.Setter> setters, Map<String, EntityIntent> byName,
            Map<String, Set<Integer>> statusTargets) {
        Map<String, Set<String>> byProcess = new HashMap<>();
        for (SetFieldSupport.Setter setter : setters) {
            if (gatesACheck(setter, byName, statusTargets)) {
                byProcess.computeIfAbsent(setter.process(), process -> new HashSet<>())
                         .add(setter.step());
            }
        }
        return byProcess;
    }

    /**
     * Whether any relation write of the setter is a check-gated status write ({@link #gatesACheck}).
     */
    private static boolean gatesACheck(SetFieldSupport.Setter setter, Map<String, EntityIntent> byName,
            Map<String, Set<Integer>> statusTargets) {
        EntityIntent entity = byName.get(setter.writtenEntity());
        for (SetFieldSupport.Assignment assignment : setter.assignments()) {
            if (assignment.relation() && gatesACheck(entity, assignment.field(), assignment.value(), statusTargets)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a setter writes the entity's {@code function: EntityStatus} FK to a status one of its
     * document-level {@code checks:} gates on - the only writes whose failure a person is waiting for.
     *
     * @param entity the entity the setter writes (the trigger, or a one-hop target), may be
     *        {@code null}
     * @param field the PascalCase property the setter assigns
     * @param value the assigned value (a status seed id for a relation setter)
     * @param statusTargets the status ids a system writer moves each entity to - a check's gate may be
     *        derived from its condition ({@link CheckSupport#effectiveGate})
     * @return {@code true} when the write is gated by a check
     */
    private static boolean gatesACheck(EntityIntent entity, String field, String value, Map<String, Set<Integer>> statusTargets) {
        if (entity == null || entity.getChecks() == null) {
            return false;
        }
        RelationIntent status = IntentEntities.entityStatusRelation(entity);
        if (status == null || !IntentNaming.pascalCase(status.getName())
                                           .equals(field)) {
            return false;
        }
        Integer target = seedId(value);
        if (target == null) {
            return false;
        }
        for (CheckIntent check : entity.getChecks()) {
            // Only the document-level kinds carry a status gate; a guard's own status is its rejection
            // outcome (setStatus), not a precondition on the write.
            if (target.equals(CheckSupport.effectiveGate(entity, check, statusTargets.get(entity.getName())))) {
                return true;
            }
        }
        return false;
    }

    /** The setter's value as a status seed id, or {@code null} when it is not an integer. */
    private static Integer seedId(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(value.trim());
        } catch (NumberFormatException e) {
            LOGGER.debug("Setter value [{}] is not a status seed id", LoggedValue.of(value), e);
            return null;
        }
    }

    /** The {@code <process>/<task>}-keyed entries for one process, re-keyed by the bare task name. */
    private static <V> Map<String, V> stripProcessPrefix(Map<String, V> byProcessTask, String processPrefix) {
        Map<String, V> byTask = new HashMap<>();
        for (Map.Entry<String, V> entry : byProcessTask.entrySet()) {
            if (entry.getKey()
                     .startsWith(processPrefix)) {
                byTask.put(entry.getKey()
                                .substring(processPrefix.length()),
                        entry.getValue());
            }
        }
        return byTask;
    }

    /**
     * The trigger entity's own field names mapped camelCase -> PascalCase (the process-variable names).
     */
    private static Map<String, String> ownFieldPascalCase(ProcessIntent process, Map<String, EntityIntent> byName) {
        Map<String, String> rewrites = new LinkedHashMap<>();
        String triggerEntity = TriggerSupport.triggerEntity(process);
        EntityIntent entity = triggerEntity == null ? null : byName.get(triggerEntity);
        if (entity != null) {
            for (FieldIntent field : entity.getFields()) {
                if (field.getName() != null) {
                    rewrites.put(field.getName(), IntentNaming.pascalCase(field.getName()));
                }
            }
            // ...and its to-one relations (#7648): the loader publishes their foreign key under the same
            // PascalCase name a field gets, so the gateway's condition has to be rewritten to match.
            if (entity.getRelations() != null) {
                for (RelationIntent relation : entity.getRelations()) {
                    boolean toOne = "manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind());
                    if (toOne && relation.getName() != null) {
                        rewrites.put(relation.getName(), IntentNaming.pascalCase(relation.getName()));
                    }
                }
            }
        }
        return rewrites;
    }

    /** Index of declared role names by their lower-cased form, for resolving a user-task assignee. */
    private static Map<String, String> buildRoleIndex(List<PermissionIntent> permissions) {
        Map<String, String> index = new HashMap<>();
        for (PermissionIntent permission : permissions) {
            String role = permission.getRole();
            if (role != null && !role.isBlank()) {
                index.put(role.toLowerCase(Locale.ROOT), role);
            }
        }
        return index;
    }

    /**
     * The candidate group for a user task's {@code assignee}: the matching declared role name
     * (case-insensitive), or PascalCase of the assignee when no role is declared - so the group still
     * matches the role convention the {@code .roles} generator would produce.
     */
    private static String resolveCandidateGroup(String assignee, Map<String, String> rolesByLowerName) {
        String match = rolesByLowerName.get(assignee.toLowerCase(Locale.ROOT));
        return match != null ? match : IntentNaming.pascalCase(assignee);
    }

    /**
     * A user task's {@code flowable:candidateGroups}: each authored name as its candidate group, in
     * declaration order (#9250), then the extra groups - or nothing when no name is authored.
     */
    private static void appendCandidateGroups(StringBuilder sb, List<String> names, Map<String, String> rolesByLowerName,
            String candidateGroupsExtra) {
        if (names.isEmpty()) {
            return;
        }
        String candidateGroups = String.join(",", names.stream()
                                                       .map(name -> resolveCandidateGroup(name, rolesByLowerName))
                                                       .toList());
        if (candidateGroupsExtra != null && !candidateGroupsExtra.isBlank()) {
            candidateGroups = candidateGroups + "," + candidateGroupsExtra;
        }
        sb.append(" flowable:candidateGroups=\"")
          .append(escapeXmlAttribute(candidateGroups))
          .append("\"");
    }

    /**
     * The served URL of a form's generated page, used as the user task's {@code flowable:formKey}. The
     * form-builder template renders {@code <form>.form} to {@code gen/<form>/forms/<form>/index.html},
     * served under {@code /services/web/<project>/}.
     */
    private static String formPageUrl(String projectName, String form) {
        return "/services/web/" + projectName + "/gen/" + form + "/forms/" + form + "/index.html";
    }

    /**
     * Every node that must run <b>inside the transaction of the user action that reaches a
     * {@code checks:} gate</b> - the setter nodes {@link #synchronousNodes} already found, plus
     * everything the execution passes through on its way from the completing user task to the gate.
     *
     * <p>
     * #7014 took the async boundary off the gated status set itself, and off the writer when the setter
     * was declared on the very user task that completes. A gate one hop further down - the shape every
     * approve/reject flow has, where the user task falls through a {@code decision} into the
     * {@code serviceTask} that sets the status (BusinessIntents' four billing documents, issue #7063) -
     * still had a boundary in front of it: the writer that persists the reviewer's edits, a resolver
     * inserted before the decision, a step-completed emitter. Any one of them commits the user-task
     * completion, and the gate then fails a detached job: the task is gone from the Inbox, the document
     * never moved, the refusal shows up as a dead-letter incident in Monitoring, and only an
     * administrator can retry it. So the walk goes back from the gate to the user tasks that reach it
     * through routing alone, and every node on the way loses its boundary too.
     *
     * <p>
     * The walk crosses authored service tasks too (issue #7371). A custom {@code delegate:} between the
     * decision and the setter - {@code base-inventory}'s posting flows are the shape - used to stop it,
     * on the reasoning that its own completion is what the person waited for; measured, that is not how
     * it reads to them. Its boundary commits the completion, so the gate refuses a detached job:
     * {@code 200} with an empty body, the task consumed, the document never moved, and once the job's
     * retries are exhausted the instance is stranded with no task in anyone's Inbox. So the whole
     * stretch from the completing task to the gate runs in one transaction, and the step's own work
     * rolls back with the refusal.
     *
     * <p>
     * The walk still stops at anything the completing transaction cannot span - see
     * {@link #joinsTheCompletingTransaction}: a second user task or a {@code wait} is its own wait
     * state, {@code end} is the end, and a step declaring {@code retry:} needs the job its boundary
     * creates.
     *
     * @param process the authored process
     * @param gatedSteps the authored step names carrying a check-gated status write
     * @param nodesByStep the node ids each authored step expands to, in flow order
     * @param synchronousSetterNodes the setter/writer nodes already resolved from the setter's own
     *        position
     * @return every node id to emit without {@code flowable:async}
     */
    private static Set<String> completingTransactionNodes(ProcessIntent process, Set<String> gatedSteps,
            Map<String, List<String>> nodesByStep, Set<String> synchronousSetterNodes) {
        Set<String> synchronous = new HashSet<>(synchronousSetterNodes);
        if (gatedSteps.isEmpty()) {
            return synchronous;
        }
        Map<String, StepIntent> byName = new LinkedHashMap<>();
        for (StepIntent step : process.getSteps()) {
            if (step.getName() != null && !step.getName()
                                               .isBlank()) {
                byName.put(step.getName(), step);
            }
        }
        for (StepIntent step : process.getSteps()) {
            if (!"userTask".equals(step.getKind()) || step.getName() == null) {
                continue;
            }
            // The nodes of the user task itself, minus everything up to and including the wait state: the
            // delegates inserted BEFORE it ran when the execution arrived, in the previous transaction.
            List<String> ownNodes = nodesByStep.getOrDefault(step.getName(), List.of(step.getName()));
            List<String> afterTheWait = ownNodes.subList(Math.min(ownNodes.indexOf(step.getName()) + 1, ownNodes.size()), ownNodes.size());
            Set<String> onGateRoutes = gateReachingSteps(step, byName, process.getSteps(), gatedSteps, false);
            warnAboutGatesBehindARetryingStep(process, step, byName, gatedSteps, onGateRoutes);
            if (onGateRoutes.isEmpty()) {
                continue;
            }
            synchronous.addAll(afterTheWait);
            for (String node : onGateRoutes) {
                synchronous.addAll(nodesByStep.getOrDefault(node, List.of(node)));
            }
        }
        return synchronous;
    }

    /**
     * The union of the authored steps lying on <b>every</b> route from a user task to a gated step -
     * the steps strictly between the two, plus the gates themselves. Empty when no gate is reachable
     * through {@code decision} steps alone.
     *
     * <p>
     * A gate is regularly reachable through more than one decision route (an amount threshold that
     * short-circuits a rating check, say), and the completing user rides exactly one of them. Each
     * route carries its own decisions and the resolver / field-loader delegates inserted in front of
     * them, so the nodes of all of them lose their boundary - not only the ones on the first route
     * walked, which is what a single visited set across the routes leaves behind (issue #7139). Hence
     * the two passes: a forward walk collects the decision sub-graph reachable from the task, and a
     * backward walk from the gates inside it keeps the steps a gate is really reachable from. A
     * decision route that reaches no gate keeps its async boundary.
     *
     * @param userTask the completing user task
     * @param byName the authored steps by name
     * @param authored the authored steps, in declaration order
     * @param gatedSteps the authored step names carrying a check-gated status write
     * @return the authored step names on the gate-reaching routes
     */
    private static Set<String> gateReachingSteps(StepIntent userTask, Map<String, StepIntent> byName, List<StepIntent> authored,
            Set<String> gatedSteps, boolean crossRetryingSteps) {
        Map<String, List<String>> continuationsByStep = new LinkedHashMap<>();
        Set<String> reachable = new LinkedHashSet<>();
        Deque<String> forward = new ArrayDeque<>(continuations(userTask, authored));
        while (!forward.isEmpty()) {
            String name = forward.poll();
            if (!reachable.add(name)) {
                continue; // already collected, through this route or another one
            }
            if (gatedSteps.contains(name)) {
                continue; // the gate is where the completing transaction ends
            }
            StepIntent step = byName.get(name);
            if (step == null || !(joinsTheCompletingTransaction(step) || crossRetryingSteps && "serviceTask".equals(step.getKind()))) {
                continue; // a wait state, a retrying step, or `end` - the transaction ends here
            }
            List<String> targets = continuations(step, authored);
            continuationsByStep.put(name, targets);
            forward.addAll(targets);
        }
        Map<String, List<String>> predecessors = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> continuation : continuationsByStep.entrySet()) {
            for (String target : continuation.getValue()) {
                predecessors.computeIfAbsent(target, name -> new ArrayList<>())
                            .add(continuation.getKey());
            }
        }
        Deque<String> backward = new ArrayDeque<>();
        for (String name : reachable) {
            if (gatedSteps.contains(name)) {
                backward.add(name);
            }
        }
        Set<String> onGateRoutes = new LinkedHashSet<>();
        while (!backward.isEmpty()) {
            String name = backward.poll();
            if (onGateRoutes.add(name)) {
                backward.addAll(predecessors.getOrDefault(name, List.of()));
            }
        }
        return onGateRoutes;
    }

    /**
     * Log the gates a {@code retry:} step shuts the completing transaction out of - the one shape
     * {@link #joinsTheCompletingTransaction} cannot repair.
     *
     * <p>
     * Its refusal will reach nobody: the boundary the retry cycle needs commits the completion first,
     * so the gate fails a detached job and the person who acted gets a {@code 200} with an empty body
     * (issue #7371). Nothing about that is visible in the generated output, so it is said here, at the
     * one moment both halves are known. The author's way out is to drop the {@code retry:} (the step
     * then runs in the completing transaction like any other), or to move the retrying work off the
     * route between the task and the gate.
     *
     * @param process the authored process
     * @param userTask the completing user task
     * @param byName the authored steps by name
     * @param gatedSteps the authored step names carrying a check-gated status write
     * @param onGateRoutes the steps the completing transaction does reach
     */
    private static void warnAboutGatesBehindARetryingStep(ProcessIntent process, StepIntent userTask, Map<String, StepIntent> byName,
            Set<String> gatedSteps, Set<String> onGateRoutes) {
        if (!LOGGER.isWarnEnabled()) {
            return;
        }
        Set<String> shutOut = new LinkedHashSet<>(gateReachingSteps(userTask, byName, process.getSteps(), gatedSteps, true));
        shutOut.retainAll(gatedSteps);
        shutOut.removeAll(onGateRoutes);
        for (String gate : shutOut) {
            LOGGER.warn(
                    "Process [{}]: the check-gated status write of step [{}] is reachable from user task [{}] only across a step declaring `retry:`,"
                            + " whose async boundary commits the task completion - a refusal there will dead-letter instead of reaching the person who acted."
                            + " Drop the `retry:` from that step, or move it off the route between the task and the gate.",
                    process.getName(), gate, userTask.getName());
        }
    }

    /**
     * Whether the execution can carry the completing transaction <b>through</b> this step on its way to
     * a gate - i.e. whether the step may lose its {@code flowable:async} boundary.
     *
     * <p>
     * A {@code decision} is pure routing and always can. An authored {@code serviceTask} can too: the
     * work it does (posting stock movements, stamping a number, sending a mail) belongs to the very
     * action the gate is about to refuse, and its async boundary commits the user-task completion
     * before the gate is ever reached - the task is consumed, the refusal fails a detached job, and the
     * approver gets a 200 with an empty body (issue #7371). Run in the completing transaction, the
     * step's own work rolls back with the refusal and the 400 carries the authored message out of
     * {@code POST /services/inbox/tasks/&lt;id&gt;}.
     *
     * <p>
     * The one service task that keeps its boundary is one declaring {@code retry:}: a Flowable
     * failed-job retry cycle re-runs a <em>job</em>, and there is no job without the boundary, so
     * crossing it would silently drop the declared re-attempts. (An {@code onError:} route needs no job
     * - {@code IntentStepResilience} converts a synchronous first-and-final failure to the caught BPMN
     * error just as it does an exhausted asynchronous one - so a step that only routes its failure is
     * crossed like any other.) A gate reachable only across a retrying step therefore still refuses
     * into a dead-letter incident; the generator says so in the log rather than silently.
     *
     * <p>
     * Everything else stops the walk: a second {@code userTask} is its own wait state, a {@code wait}
     * is one by definition, and {@code end} is where the process stops - nobody's completing action is
     * waiting on a gate behind them.
     *
     * @param step the authored step the route passes through
     * @return {@code true} when the step may be emitted without its async boundary
     */
    private static boolean joinsTheCompletingTransaction(StepIntent step) {
        if ("decision".equals(step.getKind())) {
            return true;
        }
        return "serviceTask".equals(step.getKind()) && ProcessResilienceSupport.retryCycle(step) == null;
    }

    /**
     * The authored steps a step continues into: its declared {@code then} / {@code else} / {@code next}
     * routing, or - when it declares none - the step that follows it in declaration order, which is
     * what the linear chain falls through to. A boundary timer's branch and a delegate's
     * {@code onError} route are deliberately not continuations: they are taken when a wait expires or a
     * step fails, and nobody's completing action is waiting on the gate behind them.
     */
    private static List<String> continuations(StepIntent step, List<StepIntent> authored) {
        List<String> targets = ProcessParallelSupport.continuationTargets(step);
        if (!targets.isEmpty()) {
            return targets;
        }
        int index = authored.indexOf(step);
        for (int i = index + 1; index >= 0 && i < authored.size(); i++) {
            String name = authored.get(i)
                                  .getName();
            if (name != null && !name.isBlank()) {
                return List.of(name);
            }
        }
        return List.of();
    }

    /**
     * One scope laid out as BPMN: the elements to emit, the flows between them, and the ids of its
     * start and end events. {@code endListener} is an expression the end event evaluates as it is
     * reached, or null.
     */
    private record Scope(ScopeInput input, List<StepIntent> steps, List<SequenceFlow> flows, List<String> effectiveSteps, String startId,
            String endId, List<BoundaryTimer> boundaryTimers, List<BoundaryMessage> boundaryMessages, List<BoundaryError> boundaryErrors,
            TargetResolver targets, Set<String> synchronousNodes, StepIntent abortCleanup, boolean endsInJob, String endListener) {
    }

    /**
     * Build one scope.
     *
     * @param input the scope's steps and what is inserted around them
     * @param rowFlow the step running the scope once per row, or {@code null} for the process itself
     * @param takenIds the ids no element of a row scope may take, extended by the ones it takes
     */
    private static Scope scope(ScopeInput input, StepIntent rowFlow, String eventsPackage, Map<String, String> writerByTask,
            Map<String, String> setterByTask, Set<String> synchronousSetterNodes, Set<String> gatedSteps, Set<String> takenIds) {
        ProcessIntent process = input.process();
        String rowsOf = rowFlow == null ? null : TaskForEachSupport.variablePrefix(rowFlow.getName());
        // Insert each resolver service task before its anchor step (the earliest decision or user-task
        // form that needs it) and rewrite the decision conditions - on a COPY of the step list, never
        // mutating the shared model (the glue generator runs after this one and must still see the
        // original relation.field condition). Also insert a field-loader service task before an
        // own-field decision, an expire-date-loader service task before a user task with an `expire:`
        // timer, and writer/setter service tasks after a user task with editable fields or a
        // setRelationField.
        // The parallel branch REGIONS are computed from the AUTHORED steps, before augmentation: a user
        // task's `next` is transferred onto its trailing writer/setter delegate, which would break the
        // walk that follows the authored routing.
        ProcessParallelSupport.Regions regions = ProcessParallelSupport.regions(process.getSteps());
        AugmentedSteps augmented = augmentWithResolvers(input, rowsOf, eventsPackage, writerByTask, setterByTask);
        List<StepIntent> steps = augmented.steps();
        // The gate's rejection has to roll back the ACTION that reached it, so nothing between the user
        // task and the gate may commit first - see completingTransactionNodes.
        Set<String> synchronousNodes = completingTransactionNodes(process, gatedSteps, augmented.nodesByStep(), synchronousSetterNodes);
        // abortOn: a -transitioned into a listed status cancels the in-flight instance via an
        // interrupting message event subprocess (below). Its optional `then` cleanup is an abort-only
        // serviceTask - pull it out of the main flow (it is emitted inside the event subprocess), and
        // hold a reference so it can be appended there.
        boolean hasAbort = !ProcessAbortSupport.statuses(process)
                                               .isEmpty();
        String abortThenName = hasAbort ? ProcessAbortSupport.thenStep(process) : null;
        StepIntent abortThenStep = null;
        if (abortThenName != null) {
            for (StepIntent step : steps) {
                if (abortThenName.equals(step.getName())) {
                    abortThenStep = step;
                }
            }
            steps.removeIf(step -> abortThenName.equals(step.getName()));
        }
        // parallel (fork/join): a `kind: parallel` step fans to its branch chains and joins before
        // `next`. Synthesize the converging join gateway as a step (so it is emitted + laid out), and
        // treat every step inside a branch region + the join as OFF the linear chain (like decision
        // branches) - the fork/branch/join flows are wired explicitly in buildSequenceFlows.
        List<ProcessParallelSupport.Fork> forks = ProcessParallelSupport.forks(steps);
        for (ProcessParallelSupport.Fork fork : forks) {
            StepIntent join = new StepIntent();
            join.setName(fork.joinId());
            join.setKind("parallelJoin");
            steps.add(join);
        }
        TargetResolver targets = new TargetResolver(steps, regions, augmented.nodesByStep());
        String startId = startEventId(steps, abortThenName);
        List<String> effectiveSteps = buildEffectiveStepIds(steps, startId);
        Set<String> parallelOffLinear = new HashSet<>(ProcessParallelSupport.joinIds(forks));
        for (String regionStep : regions.steps()) {
            parallelOffLinear.addAll(targets.nodesOf(regionStep));
        }
        // Dedupe AFTER the filter: pulling the off-linear nodes out can leave the end event adjacent to
        // itself (an author-declared `end` step, then the join steps, then the implicit end), and a
        // sequence flow out of the end event is invalid BPMN.
        List<String> linearSteps = dedupeConsecutive(effectiveSteps.stream()
                                                                   .filter(id -> !parallelOffLinear.contains(id))
                                                                   .collect(java.util.stream.Collectors.toList()));
        List<SequenceFlow> flows = buildSequenceFlows(steps, linearSteps, forks, targets);
        // Boundary timers on user tasks (timeout: non-cancelling reminder; expire: cancelling,
        // date-field-driven). Their outgoing flow to `then` joins the sequence flows; the branch steps
        // are declared steps the author routes around with `next`, like decision branches.
        List<BoundaryTimer> boundaryTimers = collectBoundaryTimers(steps);
        for (BoundaryTimer timer : boundaryTimers) {
            flows.add(new SequenceFlow("flow_" + timer.id() + "_then", timer.id(),
                    targets.resolve(timer.thenTarget(), regions.joinOf(timer.attachedTo())), null));
        }
        // Message boundary events on user tasks (endOn:, #9247) - interrupting: an entity event the glue
        // correlates ends the waiting task, and the flow continues at the entry's `next`, routed like a
        // decision branch.
        List<BoundaryMessage> boundaryMessages = collectBoundaryMessages(process.getName(), steps);
        for (BoundaryMessage message : boundaryMessages) {
            flows.add(new SequenceFlow("flow_" + message.id() + "_next", message.id(),
                    targets.resolve(message.nextTarget(), regions.joinOf(message.attachedTo())), null));
        }
        // Error boundary events on delegate service tasks (onError:) - the exhausted (or non-retried)
        // failure is converted to the INTENT_STEP_FAILED BPMN error by the engine-bpm-flowable runtime
        // and routed here, like a decision branch.
        List<BoundaryError> boundaryErrors = collectBoundaryErrors(steps);
        for (BoundaryError error : boundaryErrors) {
            flows.add(new SequenceFlow("flow_" + error.id() + "_then", error.id(),
                    targets.resolve(error.thenTarget(), regions.joinOf(error.attachedTo())), null));
        }
        Map<String, String> sourceSteps = sourceSteps(augmented.nodesByStep(), forks, boundaryTimers, boundaryMessages, boundaryErrors);
        Set<String> extraTokenSources = extraTokenSources(process, boundaryTimers);
        flows = convergeOncePerBranch(flows, forks, regions, sourceSteps, extraTokenSources, steps, effectiveSteps);
        Scope scope = new Scope(input, steps, flows, effectiveSteps, startId, END_ID, boundaryTimers, boundaryMessages, boundaryErrors,
                targets, synchronousNodes, abortThenStep, false, null);
        if (rowFlow == null) {
            return scope;
        }
        return RowWaitSupport.isRowWait(rowFlow) ? reminderPerRow(scope, rowFlow, eventsPackage, takenIds)
                : perRow(scope, rowFlow, sourceSteps, extraTokenSources, eventsPackage, takenIds);
    }

    /**
     * Turns a built scope into the inside of a multi-instance subprocess (#9891). A row starts in a job
     * of its own, so that it fails and is retried by itself; a delegate opens it - the record the steps
     * work on becomes the row - and a row that is gone by then goes straight to the end. The end of the
     * chain is a job of its own too: it counts the row as answered before the row's scope closes. A
     * token running beside the row's own - the chain of a {@code timeout} - ends without counting, but
     * in a job as well: two tokens ending in transactions of their own would each find the other still
     * running, and nobody would end the step.
     */
    private static Scope perRow(Scope chain, StepIntent rowFlow, Map<String, String> sourceSteps, Set<String> extraTokenSources,
            String eventsPackage, Set<String> takenIds) {
        ProcessIntent process = chain.input()
                                     .process();
        String prefix = TaskForEachSupport.variablePrefix(rowFlow.getName());
        String startId = freeId(prefix + "Start", takenIds);
        String endId = freeId(prefix + "End", takenIds);
        StepIntent open = requiredServiceTaskStep(freeId(prefix + "Open", takenIds),
                eventsPackage + "." + RowFlowSupport.openHandler(process.getName(), rowFlow.getName()));
        StepIntent found = new StepIntent();
        found.setName(freeId(prefix + "Found", takenIds));
        found.setKind("decision");
        StepIntent done = new StepIntent();
        done.setName(freeId(prefix + "Done", takenIds));
        done.setKind(ROW_DONE);
        done.getArgs()
            .put(RowFlowSupport.STEP, prefix);

        Set<String> besideTheRow = new HashSet<>(extraTokenSources);
        besideTheRow.addAll(RowFlowSupport.timeoutOnlySteps(process.getSteps(), process.getSteps()
                                                                                       .get(0)
                                                                                       .getName()));
        boolean endsBesideTheRow = false;
        List<SequenceFlow> flows = new ArrayList<>();
        flows.add(flow(startId, open.getName()));
        flows.add(flow(open.getName(), found.getName()));
        flows.add(new SequenceFlow("flow_" + found.getName() + "_then", found.getName(), endId, chain.input()
                                                                                                     .keyVariable()
                + " == null"));
        for (SequenceFlow flow : chain.flows()) {
            if (chain.startId()
                     .equals(flow.source())) {
                flows.add(new SequenceFlow("flow_" + found.getName() + "_default", found.getName(), flow.target(), null));
            } else if (END_ID.equals(flow.target())) {
                boolean beside = besideTheRow.contains(flow.source())
                        || besideTheRow.contains(sourceSteps.getOrDefault(flow.source(), flow.source()));
                endsBesideTheRow |= beside;
                String target = beside ? endId : done.getName();
                String id = flow.id()
                                .equals("flow_" + flow.source() + "_" + END_ID) ? "flow_" + flow.source() + "_" + target : flow.id();
                flows.add(new SequenceFlow(id, flow.source(), target, flow.condition()));
            } else {
                flows.add(flow);
            }
        }
        flows.add(flow(done.getName(), endId));

        List<StepIntent> steps = new ArrayList<>(List.of(open, found));
        steps.addAll(chain.steps());
        steps.add(done);
        List<String> effectiveSteps = new ArrayList<>(List.of(startId, open.getName(), found.getName()));
        for (String id : chain.effectiveSteps()) {
            if (!chain.startId()
                      .equals(id)
                    && !END_ID.equals(id)) {
                effectiveSteps.add(id);
            }
        }
        effectiveSteps.add(done.getName());
        effectiveSteps.add(endId);
        return new Scope(chain.input(), steps, flows, effectiveSteps, startId, endId, chain.boundaryTimers(), chain.boundaryMessages(),
                chain.boundaryErrors(), chain.targets(), chain.synchronousNodes(), null, endsBesideTheRow, null);
    }

    /**
     * Turns a built scope into what a wait per row runs beside the waiting (#9891), when its
     * {@code timeout} is due: opened as the chain of a row is, and ended at an end event of its own, in
     * a job, because the row goes on waiting.
     */
    private static Scope reminderPerRow(Scope chain, StepIntent rowWait, String eventsPackage, Set<String> takenIds) {
        String prefix = TaskForEachSupport.variablePrefix(rowWait.getName());
        StepIntent open = requiredServiceTaskStep(freeId(prefix + "Open", takenIds),
                eventsPackage + "." + RowFlowSupport.openHandler(chain.input()
                                                                      .process()
                                                                      .getName(),
                        rowWait.getName()));
        StepIntent found = new StepIntent();
        found.setName(freeId(prefix + "Found", takenIds));
        found.setKind("decision");
        StepIntent reminded = new StepIntent();
        reminded.setName(freeId(prefix + "Reminded", takenIds));
        reminded.setKind(ROW_REMINDED);

        List<SequenceFlow> flows = new ArrayList<>();
        flows.add(flow(open.getName(), found.getName()));
        flows.add(new SequenceFlow("flow_" + found.getName() + "_then", found.getName(), reminded.getName(), chain.input()
                                                                                                                  .keyVariable()
                + " == null"));
        for (SequenceFlow flow : chain.flows()) {
            boolean entry = chain.startId()
                                 .equals(flow.source());
            boolean leaves = END_ID.equals(flow.target());
            String source = entry ? found.getName() : flow.source();
            String target = leaves ? reminded.getName() : flow.target();
            String id = entry ? "flow_" + found.getName() + "_default"
                    : leaves && flow.id()
                                    .equals("flow_" + flow.source() + "_" + END_ID) ? "flow_" + source + "_" + target : flow.id();
            flows.add(new SequenceFlow(id, source, target, flow.condition()));
        }

        List<StepIntent> steps = new ArrayList<>(List.of(open, found));
        steps.addAll(chain.steps());
        steps.add(reminded);
        List<String> effectiveSteps = new ArrayList<>(List.of(open.getName(), found.getName()));
        chain.effectiveSteps()
             .stream()
             .filter(id -> !chain.startId()
                                 .equals(id)
                     && !END_ID.equals(id))
             .forEach(effectiveSteps::add);
        effectiveSteps.add(reminded.getName());
        return new Scope(chain.input(), steps, flows, effectiveSteps, open.getName(), reminded.getName(), chain.boundaryTimers(),
                chain.boundaryMessages(), chain.boundaryErrors(), chain.targets(), chain.synchronousNodes(), null, false, null);
    }

    /**
     * The inside of a wait per row (#9891): a receive task the platform ends when the row's party
     * answers, with the reminder, if there is one, beside it. It ends in a job, so what follows the
     * step never runs with an answer, which is repeated when it loses to another transaction. No
     * message: whether an event answers, and for which row, is decided by the generated listener and
     * counted by the platform.
     */
    private static Scope waitPerRow(Scope reminder, ScopeInput document, StepIntent rowWait, Set<String> takenIds) {
        String prefix = TaskForEachSupport.variablePrefix(rowWait.getName());
        String startId = freeId(prefix + "Start", takenIds);
        String endId = freeId(prefix + "End", takenIds);
        StepIntent answer = new StepIntent();
        answer.setName(freeId(prefix + "Answer", takenIds));
        answer.setKind(ROW_ANSWER);
        answer.getArgs()
              .put(RowFlowSupport.STEP, rowWait.getName());

        List<StepIntent> steps = new ArrayList<>(List.of(answer));
        List<SequenceFlow> flows = new ArrayList<>(List.of(flow(startId, answer.getName()), flow(answer.getName(), endId)));
        List<String> effectiveSteps = new ArrayList<>(List.of(startId, answer.getName()));
        List<BoundaryTimer> timers = new ArrayList<>();
        ScopeInput input = document;
        Set<String> synchronousNodes = Set.of();
        List<BoundaryError> errors = List.of();
        ProcessParallelSupport.Regions regions = ProcessParallelSupport.regions(List.of());
        Map<String, List<String>> nodesByStep = Map.of();
        if (reminder != null) {
            BoundaryTimer timeout = new BoundaryTimer(freeId(prefix + "Timeout", takenIds), answer.getName(), false, "timeDuration",
                    ProcessTimerSupport.timerAttribute(rowWait, RowWaitSupport.TIMEOUT, "after")
                                       .trim(),
                    reminder.startId());
            timers.add(timeout);
            timers.addAll(reminder.boundaryTimers());
            flows.add(flow(timeout.id(), reminder.startId()));
            flows.addAll(reminder.flows());
            steps.addAll(reminder.steps());
            effectiveSteps.addAll(reminder.effectiveSteps());
            input = reminder.input();
            synchronousNodes = reminder.synchronousNodes();
            errors = reminder.boundaryErrors();
            regions = reminder.targets()
                              .regions();
            nodesByStep = reminder.targets()
                                  .nodesByStep();
        }
        effectiveSteps.add(endId);
        // The party's own view of the decision: only the one whose answer decided leaves the step on it.
        String decided = "execution.setVariable('" + prefix + "Decided', __over_" + prefix + ")";
        return new Scope(input, steps, flows, effectiveSteps, startId, endId, timers, List.of(), errors,
                new TargetResolver(steps, regions, nodesByStep), synchronousNodes, null, true, decided);
    }

    private static SequenceFlow flow(String source, String target) {
        return new SequenceFlow("flow_" + source + "_" + target, source, target, null);
    }

    /** An element id nothing of the process carries yet, taken from now on. */
    private static String freeId(String preferred, Set<String> taken) {
        String id = preferred;
        for (int suffix = 2; !taken.add(id); suffix++) {
            id = preferred + suffix;
        }
        return id;
    }

    private static String render(ProcessIntent process, List<ScopeInput> inputs, Map<String, String> rolesByLowerName, String projectName,
            String eventsPackage, Map<String, String> writerByTask, Map<String, String> setterByTask, String taskLabelCatalog,
            Set<String> synchronousSetterNodes, Set<String> gatedSteps, Map<String, List<String>> completingActionsByForm,
            Map<String, List<String>> writesByTask) {
        Scope document =
                scope(inputs.get(0), null, eventsPackage, writerByTask, setterByTask, synchronousSetterNodes, gatedSteps, Set.of());
        Map<String, Scope> rows =
                rowScopes(process, inputs, document, eventsPackage, writerByTask, setterByTask, synchronousSetterNodes, gatedSteps);
        boolean hasAbort = !ProcessAbortSupport.statuses(process)
                                               .isEmpty();
        boolean hasErrorRoutes = !document.boundaryErrors()
                                          .isEmpty()
                || rows.values()
                       .stream()
                       .anyMatch(scope -> !scope.boundaryErrors()
                                                .isEmpty());
        ElementContext elements =
                new ElementContext(rolesByLowerName, projectName, process.getName(), eventsPackage, completingActionsByForm, writesByTask);
        String processId = process.getName();
        StringBuilder sb = new StringBuilder(4096);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<definitions xmlns=\"http://www.omg.org/spec/BPMN/20100524/MODEL\"");
        sb.append(" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"");
        sb.append(" xmlns:xsd=\"http://www.w3.org/2001/XMLSchema\"");
        sb.append(" xmlns:flowable=\"http://flowable.org/bpmn\"");
        sb.append(" xmlns:bpmndi=\"http://www.omg.org/spec/BPMN/20100524/DI\"");
        sb.append(" xmlns:omgdc=\"http://www.omg.org/spec/DD/20100524/DC\"");
        sb.append(" xmlns:omgdi=\"http://www.omg.org/spec/DD/20100524/DI\"");
        sb.append(" typeLanguage=\"http://www.w3.org/2001/XMLSchema\"");
        sb.append(" expressionLanguage=\"http://www.w3.org/1999/XPath\"");
        sb.append(" targetNamespace=\"http://www.flowable.org/processdef\">\n");
        // Message definitions live at the definitions level; each wait step's catch event references
        // one by id. The name is process + step (unique per file; correlation additionally scopes by
        // process-instance id, so the compound name is for readability, not disambiguation). A timed
        // wait catches a timer, not a message.
        boolean hasEventWait = false;
        for (StepIntent step : document.steps()) {
            if ("wait".equals(step.getKind()) && step.getName() != null && !ProcessWaitSupport.isTimed(step)) {
                hasEventWait = true;
                if (RowWaitSupport.isRowWait(step)) {
                    continue; // the platform counts its answers - there is no one message to subscribe to
                }
                String message = ProcessWaitSupport.messageName(processId, step.getName());
                sb.append("  <message id=\"")
                  .append(escapeXmlAttribute(message))
                  .append("\" name=\"")
                  .append(escapeXmlAttribute(message))
                  .append("\"></message>\n");
            }
        }
        // The messages the endOn boundary events subscribe to - one per entry, correlated by its own
        // glue listener while the task waits.
        for (BoundaryMessage message : document.boundaryMessages()) {
            sb.append("  <message id=\"")
              .append(escapeXmlAttribute(message.messageName()))
              .append("\" name=\"")
              .append(escapeXmlAttribute(message.messageName()))
              .append("\"></message>\n");
        }
        // The abort message the event subprocess (and the correlating glue listener) subscribes to.
        if (hasAbort) {
            String abortMessage = ProcessAbortSupport.messageName(processId);
            sb.append("  <message id=\"")
              .append(escapeXmlAttribute(abortMessage))
              .append("\" name=\"")
              .append(escapeXmlAttribute(abortMessage))
              .append("\"></message>\n");
        }
        // The error the onError boundary events catch - raised by the engine-bpm-flowable conversion
        // for a delegate's final failed attempt (a string contract, like ${JavaTask}).
        if (hasErrorRoutes) {
            sb.append("  <error id=\"")
              .append(ProcessResilienceSupport.ERROR_ID)
              .append("\" name=\"")
              .append(escapeXmlAttribute(IntentNaming.humanize(ProcessResilienceSupport.ERROR_ID)))
              .append("\" errorCode=\"")
              .append(ProcessResilienceSupport.ERROR_CODE)
              .append("\"></error>\n");
        }
        sb.append("  <process id=\"")
          .append(escapeXmlAttribute(processId))
          .append("\" name=\"")
          .append(escapeXmlAttribute(IntentNaming.humanize(processId)))
          .append("\" isExecutable=\"true\">\n");
        // Where this module's user-task labels are translated. The Inbox, the notification bell and
        // the task-form dialog are shared across every deployed app, so a task has to carry the key of
        // its own module's catalog - this declares it once for the whole process, and the task's BPMN
        // id (the authored step name) keys the entry within it.
        sb.append("    <extensionElements>\n");
        sb.append("      <flowable:property name=\"taskLabelCatalog\" value=\"")
          .append(escapeXmlAttribute(taskLabelCatalog))
          .append("\"></flowable:property>\n");
        sb.append("    </extensionElements>\n");
        appendScopeElements(sb, document, rows, elements, hasEventWait);
        if (hasAbort) {
            appendAbortHandler(sb, processId, document.abortCleanup(), projectName, eventsPackage, clearsByStep(document, false));
        }
        writeSequenceFlows(sb, document.flows());
        sb.append("  </process>\n");
        appendBpmnDiagram(sb, processId, document, rows, hasAbort);
        sb.append("</definitions>\n");
        return sb.toString();
    }

    /** What each step of the process runs or waits for once per row, by step. */
    private static Map<String, Scope> rowScopes(ProcessIntent process, List<ScopeInput> inputs, Scope document, String eventsPackage,
            Map<String, String> writerByTask, Map<String, String> setterByTask, Set<String> synchronousSetterNodes,
            Set<String> gatedSteps) {
        Map<String, Scope> rows = new LinkedHashMap<>();
        Set<String> takenIds = new HashSet<>(document.effectiveSteps());
        takenIds.add(process.getName());
        process.getSteps()
               .forEach(step -> takenIds.add(step.getName()));
        for (StepIntent step : document.steps()) {
            if (!RowFlowSupport.ownsRows(step)) {
                continue;
            }
            String first = RowFlowSupport.firstStep(step);
            for (ScopeInput input : first == null ? List.<ScopeInput>of() : inputs.subList(1, inputs.size())) {
                if (StepEventSupport.step(input.process(), first) != null) {
                    rows.put(step.getName(),
                            scope(input, step, eventsPackage, writerByTask, setterByTask, synchronousSetterNodes, gatedSteps, takenIds));
                }
            }
            if (RowWaitSupport.isRowWait(step)) {
                rows.put(step.getName(), waitPerRow(rows.get(step.getName()), document.input(), step, takenIds));
            }
        }
        return rows;
    }

    /** What every element of a process is rendered with, whichever scope it is in. */
    private record ElementContext(Map<String, String> rolesByLowerName, String projectName, String processName, String eventsPackage,
            Map<String, List<String>> completingActionsByForm, Map<String, List<String>> writesByTask) {
    }

    private static void appendScopeElements(StringBuilder sb, Scope scope, Map<String, Scope> rows, ElementContext context,
            boolean hasEventWait) {
        Map<String, List<String>> clearsByStep = clearsByStep(scope, !END_ID.equals(scope.endId()));
        sb.append("    <startEvent id=\"")
          .append(escapeXmlAttribute(scope.startId()))
          .append("\"></startEvent>\n");
        for (StepIntent step : scope.steps()) {
            if (step.getName() == null || step.getName()
                                              .isBlank()) {
                continue;
            }
            if (rows.containsKey(step.getName())) {
                appendRowFlow(sb, step, rows.get(step.getName()), context);
                continue;
            }
            appendStepElement(sb, step, context.rolesByLowerName(), context.projectName(), context.processName(), context.eventsPackage(),
                    scope.input()
                         .access(),
                    clearsByStep, scope.synchronousNodes(), context.completingActionsByForm(), context.writesByTask(), hasEventWait);
        }
        for (BoundaryTimer timer : scope.boundaryTimers()) {
            appendBoundaryTimer(sb, timer);
        }
        for (BoundaryMessage message : scope.boundaryMessages()) {
            appendBoundaryMessage(sb, message);
        }
        for (BoundaryError error : scope.boundaryErrors()) {
            appendBoundaryError(sb, error);
        }
        sb.append("    <endEvent id=\"")
          .append(escapeXmlAttribute(scope.endId()))
          .append(scope.endsInJob() ? "\" flowable:async=\"true\">" : "\">");
        if (scope.endListener() != null) {
            sb.append("\n      <extensionElements>\n        <flowable:executionListener event=\"start\" expression=\"${")
              .append(escapeXmlAttribute(scope.endListener()))
              .append("}\"></flowable:executionListener>\n      </extensionElements>\n    ");
        }
        sb.append("</endEvent>\n");
    }

    /**
     * A chain, or a wait, run once per row: a parallel multi-instance subprocess over the rows the
     * delegate before it published. The one of a wait carries the rule its answers are counted by.
     */
    private static void appendRowFlow(StringBuilder sb, StepIntent step, Scope scope, ElementContext context) {
        String prefix = escapeXmlAttribute(TaskForEachSupport.variablePrefix(step.getName()));
        sb.append("    <subProcess id=\"")
          .append(escapeXmlAttribute(step.getName()))
          .append("\" name=\"")
          .append(escapeXmlAttribute(IntentNaming.humanize(step.getName())))
          .append("\">\n");
        boolean waits = RowWaitSupport.isRowWait(step);
        if (waits) {
            sb.append("      <extensionElements>\n");
            appendProperty(sb, "taskRows", TaskForEachSupport.variablePrefix(step.getName()));
            appendProperty(sb, "taskCompleteWhen", TaskForEachSupport.rule(step.getArgs()
                                                                               .get(TaskForEachSupport.COMPLETE_WHEN)));
            sb.append("      </extensionElements>\n");
        }
        sb.append("      <multiInstanceLoopCharacteristics isSequential=\"false\" flowable:collection=\"${")
          .append(prefix)
          .append("Rows}\" flowable:elementVariable=\"")
          .append(prefix)
          .append("Row\">");
        if (waits) {
            sb.append("<completionCondition>${")
              .append(prefix)
              .append("Decided}</completionCondition>");
        }
        sb.append("</multiInstanceLoopCharacteristics>\n");
        appendScopeElements(sb, scope, Map.of(), context, false);
        writeSequenceFlows(sb, scope.flows());
        sb.append("    </subProcess>\n");
    }

    /**
     * The expressions clearing declared vars ({@code clearAfter:}) once their step completes. A row
     * empties its value instead of removing it: the variable is what keeps the row's steps from reading
     * the process's.
     */
    private static Map<String, List<String>> clearsByStep(Scope scope, boolean perRow) {
        Map<String, List<String>> clears = new LinkedHashMap<>();
        ProcessResilienceSupport.clearsByStep(scope.input()
                                                   .process())
                                .forEach((step, variables) -> clears.put(step, variables.stream()
                                                                                        .map(variable -> perRow
                                                                                                ? "execution.setVariable('" + variable
                                                                                                        + "', null)"
                                                                                                : "execution.removeVariable('" + variable
                                                                                                        + "')")
                                                                                        .toList()));
        return clears;
    }

    /**
     * A boundary timer attached to a user task: {@code timeout:} is non-cancelling (the task stays; a
     * reminder/escalation branch runs alongside) with a literal {@code timeDuration}; {@code expire:}
     * is cancelling (the task is withdrawn) with a {@code timeDate} bound to the process variable the
     * expire date loader publishes at task entry.
     */
    private record BoundaryTimer(String id, String attachedTo, boolean cancelActivity, String timerType, String timeExpression,
            String thenTarget) {
    }

    /** The boundary timers declared across the (augmented) step list, in declaration order. */
    private static List<BoundaryTimer> collectBoundaryTimers(List<StepIntent> steps) {
        List<BoundaryTimer> timers = new ArrayList<>();
        for (StepIntent step : steps) {
            boolean rowWait = RowWaitSupport.isRowWait(step);
            if ((!"userTask".equals(step.getKind()) && !rowWait) || step.getName() == null) {
                continue;
            }
            // The timeout of a wait per row is each row's, inside the step.
            String after = rowWait ? null : ProcessTimerSupport.timerAttribute(step, "timeout", "after");
            String timeoutThen = ProcessTimerSupport.timerAttribute(step, "timeout", "then");
            if (after != null && timeoutThen != null) {
                timers.add(new BoundaryTimer(step.getName() + "Timeout", step.getName(), false, "timeDuration", after, timeoutThen));
            }
            String until = ProcessTimerSupport.timerAttribute(step, "expire", "until");
            String expireThen = ProcessTimerSupport.timerAttribute(step, "expire", "then");
            if (until != null && expireThen != null) {
                timers.add(new BoundaryTimer(step.getName() + "Expire", step.getName(), true, "timeDate",
                        "${" + ProcessTimerSupport.expireVariable(step.getName()) + "}", expireThen));
            }
        }
        return timers;
    }

    private static void appendBoundaryTimer(StringBuilder sb, BoundaryTimer timer) {
        sb.append("    <boundaryEvent id=\"")
          .append(escapeXmlAttribute(timer.id()))
          .append("\" attachedToRef=\"")
          .append(escapeXmlAttribute(timer.attachedTo()))
          .append("\" cancelActivity=\"")
          .append(timer.cancelActivity())
          .append("\">\n");
        sb.append("      <timerEventDefinition>\n");
        sb.append("        <")
          .append(timer.timerType())
          .append(">")
          .append(escapeXmlAttribute(timer.timeExpression()))
          .append("</")
          .append(timer.timerType())
          .append(">\n");
        sb.append("      </timerEventDefinition>\n");
        sb.append("    </boundaryEvent>\n");
    }

    /**
     * A message boundary event on a user task ({@code endOn:}, #9247): always interrupting - the task
     * is withdrawn when the entity event the glue correlates arrives, and the flow continues at the
     * entry's {@code next}.
     */
    private record BoundaryMessage(String id, String attachedTo, String messageName, String nextTarget) {
    }

    /**
     * The {@code endOn} boundary events declared across the (augmented) step list, in declaration
     * order.
     */
    private static List<BoundaryMessage> collectBoundaryMessages(String processName, List<StepIntent> steps) {
        List<BoundaryMessage> messages = new ArrayList<>();
        for (StepIntent step : steps) {
            if (!"userTask".equals(step.getKind()) || step.getName() == null) {
                continue;
            }
            List<Map<?, ?>> entries = UserTaskEndSupport.entries(step);
            for (int i = 0; i < entries.size(); i++) {
                Object next = entries.get(i)
                                     .get(UserTaskEndSupport.NEXT);
                if (next != null && !next.toString()
                                         .isBlank()) {
                    messages.add(new BoundaryMessage(UserTaskEndSupport.boundaryId(step.getName(), i), step.getName(),
                            UserTaskEndSupport.messageName(processName, step.getName(), i), next.toString()
                                                                                                .trim()));
                }
            }
        }
        return messages;
    }

    private static void appendBoundaryMessage(StringBuilder sb, BoundaryMessage message) {
        sb.append("    <boundaryEvent id=\"")
          .append(escapeXmlAttribute(message.id()))
          .append("\" attachedToRef=\"")
          .append(escapeXmlAttribute(message.attachedTo()))
          .append("\" cancelActivity=\"true\">\n");
        sb.append("      <messageEventDefinition messageRef=\"")
          .append(escapeXmlAttribute(message.messageName()))
          .append("\"></messageEventDefinition>\n");
        sb.append("    </boundaryEvent>\n");
    }

    /**
     * An error boundary event on a delegate service task ({@code onError:}): always cancelling - the
     * failed task's token leaves through the boundary - catching the {@code INTENT_STEP_FAILED} error
     * the runtime raises for the final failed attempt, and routing to the declared target like a
     * decision branch.
     */
    private record BoundaryError(String id, String attachedTo, String thenTarget) {
    }

    /** The error boundary events declared across the (augmented) step list, in declaration order. */
    private static List<BoundaryError> collectBoundaryErrors(List<StepIntent> steps) {
        List<BoundaryError> errors = new ArrayList<>();
        for (StepIntent step : steps) {
            if (step.getName() == null || (!"serviceTask".equals(step.getKind()) && !"script".equals(step.getKind()))) {
                continue;
            }
            String onError = ProcessResilienceSupport.onError(step);
            if (onError != null) {
                errors.add(new BoundaryError(ProcessResilienceSupport.errorBoundaryId(step.getName()), step.getName(), onError));
            }
        }
        return errors;
    }

    private static void appendBoundaryError(StringBuilder sb, BoundaryError error) {
        sb.append("    <boundaryEvent id=\"")
          .append(escapeXmlAttribute(error.id()))
          .append("\" attachedToRef=\"")
          .append(escapeXmlAttribute(error.attachedTo()))
          .append("\" cancelActivity=\"true\">\n");
        sb.append("      <errorEventDefinition errorRef=\"")
          .append(ProcessResilienceSupport.ERROR_ID)
          .append("\"></errorEventDefinition>\n");
        sb.append("    </boundaryEvent>\n");
    }

    // ----- abortOn: interrupting message event subprocess --------------------------------------

    /** The element ids of a process's abort event subprocess (derived from the process id). */
    private static String abortHandlerId(String processId) {
        return processId + "AbortHandler";
    }

    private static String abortStartId(String processId) {
        return processId + "AbortStart";
    }

    private static String abortEndId(String processId) {
        return processId + "AbortEnd";
    }

    /**
     * Emit the {@code abortOn} event subprocess: a {@code triggeredByEvent} subprocess whose
     * <b>interrupting</b> message start event ({@code <Process>Abort}) runs an optional cleanup
     * serviceTask and then a <b>terminate</b> end event - cancelling the whole instance (its pending
     * user tasks, parked waits and armed timers) when the correlating glue fires the message. Placing
     * the interruption in an event subprocess avoids wrapping the main flow in a subprocess.
     */
    private static void appendAbortHandler(StringBuilder sb, String processId, StepIntent cleanup, String projectName, String eventsPackage,
            Map<String, List<String>> clearsByStep) {
        String startId = abortStartId(processId);
        String endId = abortEndId(processId);
        sb.append("    <subProcess id=\"")
          .append(escapeXmlAttribute(abortHandlerId(processId)))
          .append("\" name=\"")
          .append(escapeXmlAttribute(IntentNaming.humanize(processId) + " Abort"))
          .append("\" triggeredByEvent=\"true\">\n");
        sb.append("      <startEvent id=\"")
          .append(escapeXmlAttribute(startId))
          .append("\" isInterrupting=\"true\">\n");
        sb.append("        <messageEventDefinition messageRef=\"")
          .append(escapeXmlAttribute(ProcessAbortSupport.messageName(processId)))
          .append("\"></messageEventDefinition>\n");
        sb.append("      </startEvent>\n");
        String afterStart = endId;
        if (cleanup != null) {
            appendServiceTask(sb, cleanup, projectName, processId, eventsPackage, clearsFor(cleanup, clearsByStep), true);
            afterStart = cleanup.getName();
        }
        sb.append("      <endEvent id=\"")
          .append(escapeXmlAttribute(endId))
          .append("\">\n        <terminateEventDefinition></terminateEventDefinition>\n      </endEvent>\n");
        sb.append("      <sequenceFlow id=\"flow_")
          .append(escapeXmlAttribute(startId + "_" + afterStart))
          .append("\" sourceRef=\"")
          .append(escapeXmlAttribute(startId))
          .append("\" targetRef=\"")
          .append(escapeXmlAttribute(afterStart))
          .append("\"></sequenceFlow>\n");
        if (cleanup != null) {
            sb.append("      <sequenceFlow id=\"flow_")
              .append(escapeXmlAttribute(cleanup.getName() + "_" + endId))
              .append("\" sourceRef=\"")
              .append(escapeXmlAttribute(cleanup.getName()))
              .append("\" targetRef=\"")
              .append(escapeXmlAttribute(endId))
              .append("\"></sequenceFlow>\n");
        }
        sb.append("    </subProcess>\n");
    }

    /**
     * Produce a render-only step list: before each step that anchors a {@code relation.field} resolver
     * (a decision condition or a user-task form referencing the path), the Java service task (the
     * resolver) is inserted; every decision is replaced by a copy whose condition is rewritten to test
     * the resolved variables. A resolver is inserted once - at its anchor step - and the variable it
     * sets persists, so a decision downstream of the inserting step still resolves correctly even
     * though its own condition is what is rewritten. A user task whose {@code assignee} is a relation
     * walk gets its own delegate inserted the same way, publishing the login the task binds to.
     * Original steps otherwise pass through untouched.
     */
    private static AugmentedSteps augmentWithResolvers(ScopeInput input, String rowsOf, String eventsPackage,
            Map<String, String> writerByTask, Map<String, String> setterByTask) {
        String processName = input.process()
                                  .getName();
        List<StepIntent> steps = input.process()
                                      .getSteps();
        List<Resolver> resolvers = input.resolvers();
        List<FieldLoad> fieldLoads = input.fieldLoads();
        List<TimerLoad> timerLoads = input.timerLoads();
        List<StepEventSupport.Emitter> stepEvents = input.stepEvents();
        Map<String, String> ownFieldPascalCase = input.ownFieldPascalCase();
        List<StepIntent> result = new ArrayList<>(steps.size());
        Map<String, List<String>> nodesByStep = new LinkedHashMap<>();
        for (StepIntent step : steps) {
            // The nodes this authored step expands to, in flow order: the delegates inserted before it,
            // the step itself, then the delegates inserted after it. Off the linear chain (inside a
            // parallel branch) they no longer connect by adjacency, so the group is what the generator
            // wires up - and what an incoming/outgoing flow must enter/leave the step at.
            int from = result.size();
            for (Resolver resolver : resolvers) {
                if (step.getName() != null && step.getName()
                                                  .equals(resolver.beforeStep())) {
                    // The task id is the lower-camel form of the handler so it matches the casing of the
                    // authored step ids; the delegate still resolves the PascalCase handler class.
                    // A resolver is named after what it reads, which several scopes of a process may.
                    String id = rowsOf == null ? IntentNaming.camelCase(resolver.handler()) : rowsOf + resolver.handler();
                    result.add(javaServiceTaskStep(id, eventsPackage + "." + resolver.handler()));
                }
            }
            for (FieldLoad load : fieldLoads) {
                if (step.getName() != null && step.getName()
                                                  .equals(load.beforeStep())) {
                    // Load the trigger entity's own fields the decision tests, right before the gateway.
                    result.add(javaServiceTaskStep(IntentNaming.camelCase(load.handler()), eventsPackage + "." + load.handler()));
                }
            }
            for (TimerLoad load : timerLoads) {
                if (step.getName() != null && step.getName()
                                                  .equals(load.beforeStep())) {
                    // Re-read the expire date field at task entry, so the boundary timer arms fresh.
                    result.add(javaServiceTaskStep(IntentNaming.camelCase(load.handler()), eventsPackage + "." + load.handler()));
                }
            }
            if (TaskForEachSupport.declaresForEach(step) || RowFlowSupport.isRowFlow(step)) {
                // The rows are read, and the person each names resolved, when the step is entered (#9891).
                String handler = TaskForEachSupport.rowsHandler(processName, step.getName());
                result.add(requiredServiceTaskStep(IntentNaming.camelCase(handler), eventsPackage + "." + handler));
            } else if (step.getName() != null && ProcessAssigneeSupport.pathAssignee(step) != null) {
                // Walk the trigger record's relations to the person this task belongs to and publish
                // their login, at task ENTRY - so a relation an earlier step of this very process set is
                // already visible, which a start-time seeding (assignee: personal) could never see.
                String handler = ProcessAssigneeSupport.handler(processName, step.getName());
                result.add(javaServiceTaskStep(IntentNaming.camelCase(handler), eventsPackage + "." + handler));
            }
            // A wait per row reads its rows last, in the transaction that enters it: an answer finds the step
            // either not reached or waiting, never in between.
            boolean rowWait = RowWaitSupport.isRowWait(step);
            for (StepEventSupport.Emitter emitter : stepEvents) {
                if (!emitter.completed() && emitter.step()
                                                   .equals(step.getName())) {
                    // onStepReached: publish the trigger record the instant the execution arrives here -
                    // last of the before-group, so it sits as close to the step as the flow allows.
                    result.add(javaServiceTaskStep(IntentNaming.camelCase(emitter.className()), eventsPackage + "." + emitter.className()));
                }
            }
            if (rowWait) {
                String handler = TaskForEachSupport.rowsHandler(processName, step.getName());
                result.add(requiredServiceTaskStep(IntentNaming.camelCase(handler), eventsPackage + "." + handler));
            }
            boolean userTask = "userTask".equals(step.getKind()) && step.getName() != null;
            // Delegates that run right after a step, in order: the writer (persist the reviewer's
            // edits), the setter (set a relation FK) - both user-task only - then the step-completed
            // event emitter, LAST so it publishes a record that already carries those writes. Each falls
            // through linearly into the next, and the original `next` is carried onto the LAST one so
            // downstream routing can't be bypassed.
            List<String> afterTask = new ArrayList<>(3);
            if (userTask && writerByTask.get(step.getName()) != null) {
                afterTask.add(writerByTask.get(step.getName()));
            }
            if (userTask && setterByTask.get(step.getName()) != null) {
                afterTask.add(setterByTask.get(step.getName()));
            }
            for (StepEventSupport.Emitter emitter : stepEvents) {
                if (emitter.completed() && emitter.step()
                                                  .equals(step.getName())) {
                    afterTask.add(emitter.className());
                }
            }
            if (!afterTask.isEmpty()) {
                String next = stringArg(step, "next");
                result.add(next == null ? step : withoutNext(step));
                for (int i = 0; i < afterTask.size(); i++) {
                    String handler = afterTask.get(i);
                    StepIntent delegateStep = javaServiceTaskStep(IntentNaming.camelCase(handler), eventsPackage + "." + handler);
                    if (i == afterTask.size() - 1 && next != null && !next.isBlank()) {
                        delegateStep.getArgs()
                                    .put("next", next);
                    }
                    result.add(delegateStep);
                }
            } else {
                // Rewrite a decision against ALL process resolvers (the variables are process-global), not
                // just those anchored at this step - the path may have been resolved by an earlier step.
                result.add("decision".equals(step.getKind()) ? rewriteDecision(step, resolvers, ownFieldPascalCase) : step);
            }
            if (step.getName() != null) {
                List<String> group = new ArrayList<>(result.size() - from);
                for (StepIntent node : result.subList(from, result.size())) {
                    group.add(node.getName());
                }
                nodesByStep.put(step.getName(), group);
            }
        }
        return new AugmentedSteps(result, nodesByStep);
    }

    /**
     * The augmented step list plus, per authored step, the node ids it expands to in flow order (the
     * delegates inserted before it, the step, the delegates inserted after it).
     */
    private record AugmentedSteps(List<StepIntent> steps, Map<String, List<String>> nodesByStep) {
    }

    /**
     * Resolves an authored routing target to the BPMN element id a flow must point at, and an authored
     * step to the node its flows enter ({@link #entry}) and leave ({@link #exit}) at.
     *
     * <p>
     * Outside a parallel branch this is the identity (plus the {@code end} translation) - the linear
     * chain already connects a step's inserted delegates by adjacency. Inside a branch region nothing
     * is adjacent, so a flow into a step must land on its first node and a flow out of it must start
     * from its last, and the literal {@link ProcessParallelSupport#JOIN_TARGET} (or no target at all -
     * a branch terminal) resolves to the enclosing join gateway.
     */
    private record TargetResolver(List<StepIntent> steps, ProcessParallelSupport.Regions regions, Map<String, List<String>> nodesByStep) {

        String resolve(String target, String enclosingJoin) {
            if (target == null || target.isBlank() || ProcessParallelSupport.JOIN_TARGET.equalsIgnoreCase(target)) {
                return enclosingJoin != null ? enclosingJoin : END_ID;
            }
            String effective = effectiveTarget(target, steps);
            return END_ID.equals(effective) ? END_ID : entry(effective);
        }

        /**
         * The nodes an authored step expands to, in flow order (the step itself when it expands to none).
         */
        List<String> nodesOf(String step) {
            List<String> nodes = nodesByStep.get(step);
            return nodes == null || nodes.isEmpty() ? List.of(step) : nodes;
        }

        /**
         * A flow into a step must land on the FIRST node the step expands to, never on the step itself: the
         * delegates inserted before it (a relation.field resolver, an own-field loader, an expire re-read,
         * an assignee walk) are what make the step evaluable, and an explicit jump - a decision's
         * {@code then}/{@code else}, another step's {@code next} - would otherwise sail past them. Inside a
         * branch region nothing is adjacent so this was always so; on the linear chain the adjacency flow
         * covers the fall-through case, and this covers the jumps.
         */
        String entry(String step) {
            return nodesOf(step).get(0);
        }

        String exit(String step) {
            List<String> nodes = nodesOf(step);
            return regions.contains(step) ? nodes.get(nodes.size() - 1) : step;
        }
    }

    /** A copy of a user-task step with its {@code next} routing removed (transferred to the writer). */
    private static StepIntent withoutNext(StepIntent step) {
        StepIntent copy = new StepIntent();
        copy.setName(step.getName());
        copy.setKind(step.getKind());
        Map<String, Object> args = new LinkedHashMap<>(step.getArgs());
        args.remove("next");
        copy.setArgs(args);
        return copy;
    }

    /**
     * A synthetic service-task step bound to the {@code JavaTask} delegate + a client-class handler
     * FQN.
     */
    private static StepIntent javaServiceTaskStep(String name, String handlerFqn) {
        StepIntent step = new StepIntent();
        step.setName(name);
        step.setKind("serviceTask");
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("javaHandler", handlerFqn);
        step.setArgs(args);
        return step;
    }

    /**
     * A {@link #javaServiceTaskStep} that only prepares the steps after it. An operator can retry it
     * but not pass it over: they would run without the rows, or on the document instead of the row.
     */
    private static StepIntent requiredServiceTaskStep(String name, String handlerFqn) {
        StepIntent step = javaServiceTaskStep(name, handlerFqn);
        step.getArgs()
            .put(STEP_REQUIRED, true);
        return step;
    }

    /**
     * A copy of the decision step whose {@code if} condition is rewritten to the resolved variables.
     */
    private static StepIntent rewriteDecision(StepIntent decision, List<Resolver> resolvers, Map<String, String> ownFieldPascalCase) {
        StepIntent copy = new StepIntent();
        copy.setName(decision.getName());
        copy.setKind(decision.getKind());
        Map<String, Object> args = new LinkedHashMap<>(decision.getArgs());
        Object condition = args.get("if");
        if (condition != null) {
            args.put("if", rewriteCondition(condition.toString(), resolvers, ownFieldPascalCase));
        }
        copy.setArgs(args);
        return copy;
    }

    /**
     * Rewrite a decision condition for the BPMN: each {@code relation.field} token becomes its resolved
     * variable, then the trigger entity's own fields are upper-cased to the PascalCase process-variable
     * names (the entity JSON seeds the process with PascalCase keys). Word boundaries keep the
     * already-substituted {@code relation_field} variable from being touched by the field pass.
     */
    private static String rewriteCondition(String condition, List<Resolver> resolvers, Map<String, String> ownFieldPascalCase) {
        String result = condition;
        for (Resolver resolver : resolvers) {
            result = result.replace(resolver.token(), resolver.variable());
        }
        for (Map.Entry<String, String> field : ownFieldPascalCase.entrySet()) {
            if (!field.getKey()
                      .equals(field.getValue())) {
                result = result.replaceAll("\\b" + Pattern.quote(field.getKey()) + "\\b",
                        java.util.regex.Matcher.quoteReplacement(field.getValue()));
            }
        }
        return result;
    }

    /**
     * Build the list of step IDs that participate in the default linear flow. {@code decision} steps
     * participate (they are an exclusiveGateway with a default outgoing edge), but {@code end} steps
     * are translated to the canonical end event - their IDs are replaced by {@link #END_ID} in the
     * sequence. The chain opens with the start event, {@code startId}.
     */
    private static List<String> buildEffectiveStepIds(List<StepIntent> steps, String startId) {
        List<String> ids = new ArrayList<>();
        ids.add(startId);
        for (StepIntent step : steps) {
            if (step.getName() == null || step.getName()
                                              .isBlank()) {
                continue;
            }
            if ("end".equalsIgnoreCase(step.getKind())) {
                ids.add(END_ID);
            } else {
                ids.add(step.getName());
            }
        }
        ids.add(END_ID);
        return dedupeConsecutive(ids);
    }

    /**
     * The start event's id: {@link #START_ID}, unless an element of the process already carries it.
     * Every step becomes an element whose id is its name, and {@code start} is a natural step name -
     * two elements sharing an id make the whole document fail to deploy. Only a colliding process moves
     * its start event aside, so every other generated {@code .bpmn} keeps its bytes.
     *
     * @param steps every element the process emits as a step, synthesized ones included
     * @param abortThenName the abort cleanup step, already pulled out of {@code steps}, or {@code null}
     */
    private static String startEventId(List<StepIntent> steps, String abortThenName) {
        Set<String> taken = new HashSet<>();
        for (StepIntent step : steps) {
            taken.add(step.getName());
        }
        taken.add(abortThenName);
        if (!taken.contains(START_ID)) {
            return START_ID;
        }
        String id = START_EVENT_FALLBACK_ID;
        for (int suffix = 2; taken.contains(id); suffix++) {
            id = START_EVENT_FALLBACK_ID + suffix;
        }
        return id;
    }

    /**
     * Collapse repeated IDs (an author-declared {@code end} step followed by the implicit end leaves a
     * duplicate {@link #END_ID} entry). One end target is enough.
     */
    private static List<String> dedupeConsecutive(List<String> ids) {
        List<String> out = new ArrayList<>(ids.size());
        String previous = null;
        for (String id : ids) {
            if (!Objects.equals(id, previous)) {
                out.add(id);
            }
            previous = id;
        }
        return out;
    }

    private static void appendStepElement(StringBuilder sb, StepIntent step, Map<String, String> rolesByLowerName, String projectName,
            String processName, String eventsPackage, TaskAccess access, Map<String, List<String>> clearsByStep,
            Set<String> synchronousNodes, Map<String, List<String>> completingActionsByForm, Map<String, List<String>> writesByTask,
            boolean hasEventWait) {
        String kind = step.getKind() == null ? "userTask" : step.getKind();
        List<String> clears = clearsFor(step, clearsByStep);
        List<String> writes = writesByTask.getOrDefault(step.getName(), List.of());
        switch (kind) {
            case "userTask":
                appendUserTask(sb, step, rolesByLowerName, projectName, processName, eventsPackage, access, clears, completingActionsByForm,
                        writes, hasEventWait);
                break;
            case "serviceTask":
            case "script":
                appendServiceTask(sb, step, projectName, processName, eventsPackage, clears, !synchronousNodes.contains(step.getName()));
                break;
            case "decision":
                appendExclusiveGateway(sb, step);
                break;
            case "wait":
                appendWaitCatchEvent(sb, step, processName);
                break;
            case "parallel":
            case "parallelJoin":
                appendParallelGateway(sb, step);
                break;
            case "branchMerge":
                appendMergeGateway(sb, step);
                break;
            case ROW_DONE:
                appendRowDone(sb, step);
                break;
            case ROW_ANSWER:
                appendRowAnswer(sb, step);
                break;
            case ROW_REMINDED:
                appendRowReminded(sb, step);
                break;
            case "end":
                break;
            default:
                LOGGER.warn("Unknown step kind [{}] for step [{}] - rendering as userTask", LoggedValue.of(kind),
                        LoggedValue.of(step.getName()));
                appendUserTask(sb, step, rolesByLowerName, projectName, processName, eventsPackage, access, clears, completingActionsByForm,
                        writes, hasEventWait);
                break;
        }
    }

    /**
     * The expressions clearing the declared vars once this step completes ({@code clearAfter}), or
     * none.
     */
    private static List<String> clearsFor(StepIntent step, Map<String, List<String>> clearsByStep) {
        List<String> clears = step.getName() == null ? null : clearsByStep.get(step.getName());
        return clears == null ? List.of() : clears;
    }

    /**
     * The {@code event="end"} execution listeners removing {@code clearAfter}-declared variables from
     * the instance data once the step completes normally, so a generated credential does not survive in
     * the process history. Plain expression listeners - no delegate class to generate or load.
     */
    private static void appendClearVariableListeners(StringBuilder sb, List<String> clears) {
        for (String expression : clears) {
            sb.append("        <flowable:executionListener event=\"end\" expression=\"${")
              .append(expression)
              .append("}\"></flowable:executionListener>\n");
        }
    }

    private static void appendUserTask(StringBuilder sb, StepIntent step, Map<String, String> rolesByLowerName, String projectName,
            String processName, String eventsPackage, TaskAccess access, List<String> clears,
            Map<String, List<String>> completingActionsByForm, List<String> writes, boolean discardEarlyEvents) {
        Object assignee = step.getArgs() == null ? null
                : step.getArgs()
                      .get("assignee");
        String form = stringArg(step, "form");
        String candidateGroupsExtra = String.join(",", access.candidateGroupsExtra(step));
        sb.append("    <userTask id=\"")
          .append(escapeXmlAttribute(step.getName()))
          .append("\" name=\"")
          .append(escapeXmlAttribute(IntentNaming.humanize(step.getName())))
          .append("\"");
        ProcessAssigneeSupport.PathAssignee pathAssignee = ProcessAssigneeSupport.pathAssignee(step);
        boolean perRow = TaskForEachSupport.declaresForEach(step);
        String rowsOf = perRow ? TaskForEachSupport.variablePrefix(step.getName()) : null;
        if (perRow && pathAssignee != null) {
            // One task per person the rows name (#9891): the delegate before this task published their
            // logins in the order of the rows. An empty one leaves the task to the candidate group.
            sb.append(" flowable:assignee=\"${__assignees_")
              .append(escapeXmlAttribute(rowsOf))
              .append("[loopCounter]}\"");
            appendCandidateGroups(sb, pathAssignee.fallback(), rolesByLowerName, candidateGroupsExtra);
        } else if (pathAssignee != null) {
            // A relation walk off the trigger record: the delegate inserted before this task published
            // the resolved login into the variable bound here. Both attributes are emitted - the
            // candidate group is what keeps the task claimable when the walk resolved to nobody.
            sb.append(" flowable:assignee=\"${")
              .append(escapeXmlAttribute(ProcessAssigneeSupport.variable(step.getName())))
              .append("}\"");
            appendCandidateGroups(sb, pathAssignee.fallback(), rolesByLowerName, candidateGroupsExtra);
        } else if ("personal".equals(assignee)) {
            // The record's owner, resolved at start time by the trigger listener (identity mapping)
            // into the __personalUser variable - a per-user assignment, not a claimable group.
            sb.append(" flowable:assignee=\"${__personalUser}\"");
        } else {
            appendCandidateGroups(sb, ProcessAssigneeSupport.candidateGroups(assignee), rolesByLowerName, candidateGroupsExtra);
        }
        if (form != null && !form.isBlank()) {
            sb.append(" flowable:formKey=\"")
              .append(escapeXmlAttribute(formPageUrl(projectName, form)))
              .append("\"");
        }
        List<String> actions = form == null ? List.of() : completingActionsByForm.getOrDefault(form, List.of());
        List<String> separateFrom = access.separateFrom(step, actions);
        sb.append(">\n      <extensionElements>\n");
        if (!separateFrom.isEmpty()) {
            // Separation of duties (#8111): the platform refuses to let whoever completed one of these
            // tasks of the same instance claim or complete this one - the submitter never approves.
            sb.append("        <flowable:property name=\"taskSeparateFrom\" value=\"")
              .append(escapeXmlAttribute(String.join(",", separateFrom)))
              .append("\"></flowable:property>\n");
            // The refusal is the platform's catalog sentence (#8734), naming the document and the action
            // by the catalog keys of their labels, so it reads in the user's language.
            if (access.documentKey() != null) {
                sb.append("        <flowable:property name=\"taskSeparationDocument\" value=\"")
                  .append(escapeXmlAttribute(access.documentKey()))
                  .append("\"></flowable:property>\n");
            }
            sb.append("        <flowable:property name=\"taskSeparationDocumentText\" value=\"")
              .append(escapeXmlAttribute(access.document()))
              .append("\"></flowable:property>\n");
            if (!actions.isEmpty()) {
                sb.append("        <flowable:property name=\"taskActionLabelKeys\" value=\"")
                  .append(escapeXmlAttribute(String.join(",", actions.stream()
                                                                     .map(action -> FormIntentGenerator.actionButtonLabelKey(projectName,
                                                                             access.forms()
                                                                                   .get(form),
                                                                             action))
                                                                     .toList())))
                  .append("\"></flowable:property>\n");
                sb.append("        <flowable:property name=\"taskActionLabels\" value=\"")
                  .append(escapeXmlAttribute(String.join(",", actions.stream()
                                                                     // The list is comma-separated, so a caption gives up its own.
                                                                     .map(action -> FormIntentGenerator.actionButtonLabel(access.forms()
                                                                                                                                .get(form),
                                                                             action)
                                                                                                       .replace(",", ""))
                                                                     .toList())))
                  .append("\"></flowable:property>\n");
            }
        }
        if (!actions.isEmpty()) {
            // The actions the form completes this task with. The inbox refuses a completion whose
            // `action` is not one of them before the task completes - a decision after it branches
            // on that value, and one the form does not offer took whatever branch was left (#7551).
            sb.append("        <flowable:property name=\"taskActions\" value=\"")
              .append(escapeXmlAttribute(String.join(",", actions)))
              .append("\"></flowable:property>\n");
        }
        // The variables a completion may write besides its action - its form's editable fields, so
        // possibly none. Every delegate finds the record by the key variable and the Inbox presents it
        // through the __ locators, so a completion that wrote them moved the process onto another
        // record; one that wrote a field its form does not offer planted it for a later step (#8094).
        sb.append("        <flowable:property name=\"taskWrites\" value=\"")
          .append(escapeXmlAttribute(String.join(",", writes)))
          .append("\"></flowable:property>\n");
        if (perRow) {
            // The step's answers are counted by the platform, over the rows published under this name,
            // until one of the rules is met (#9891).
            appendProperty(sb, "taskRows", rowsOf);
            appendProperty(sb, "taskCompleteWhen", TaskForEachSupport.rule(step.getArgs()
                                                                               .get(TaskForEachSupport.COMPLETE_WHEN)));
            appendProperty(sb, "taskFailWhen", TaskForEachSupport.rule(step.getArgs()
                                                                           .get(TaskForEachSupport.FAIL_WHEN)));
        }
        if (ClaimSupport.declaresClaim(step)) {
            // onClaim / onUnclaim (#8461): the record moves while the task is claimed, so a completion
            // that never claimed it would decide over a record nothing froze - the platform refuses it.
            // Flowable fires "assignment" on a claim and on an unclaim (and on creation with an
            // assignee), whatever path claims the task.
            sb.append("        <flowable:property name=\"taskClaimRequired\" value=\"true\"></flowable:property>\n");
            sb.append("        <flowable:taskListener event=\"assignment\" class=\"")
              .append(escapeXmlAttribute(eventsPackage + "." + ClaimSupport.className(processName, step.getName())))
              .append("\"></flowable:taskListener>\n");
        }
        if (StampSupport.declaresStamp(step)) {
            // stamp (#9248): who completed the task, and when, written on the record inside the
            // completion - so a stamp that cannot be written fails the completion rather than going
            // missing. Flowable fires "complete" after it has applied the completion's variables.
            sb.append("        <flowable:taskListener event=\"complete\" class=\"")
              .append(escapeXmlAttribute(eventsPackage + "." + StampSupport.className(processName, step.getName())))
              .append("\"></flowable:taskListener>\n");
        }
        appendClearVariableListeners(sb, clears);
        if (discardEarlyEvents) {
            // Only an event that arrives after this task completes may resume a later wait (#8106).
            sb.append("        <flowable:executionListener event=\"end\" expression=\"")
              .append(EARLY_MESSAGES_DISCARD)
              .append("\"></flowable:executionListener>\n");
        }
        sb.append("      </extensionElements>\n");
        if (perRow) {
            boolean sequential = Boolean.TRUE.equals(step.getArgs()
                                                         .get(TaskForEachSupport.SEQUENTIAL));
            sb.append("      <multiInstanceLoopCharacteristics isSequential=\"")
              .append(sequential)
              .append("\" flowable:collection=\"${")
              .append(escapeXmlAttribute(rowsOf))
              .append("Rows}\" flowable:elementVariable=\"")
              .append(escapeXmlAttribute(rowsOf))
              .append("Row\">\n        <completionCondition>${")
              .append(escapeXmlAttribute(rowsOf))
              .append("Decided}</completionCondition>\n      </multiInstanceLoopCharacteristics>\n");
        }
        sb.append("    </userTask>\n");
    }

    private static void appendProperty(StringBuilder sb, String name, String value) {
        if (value != null) {
            sb.append("        <flowable:property name=\"")
              .append(name)
              .append("\" value=\"")
              .append(escapeXmlAttribute(value))
              .append("\"></flowable:property>\n");
        }
    }

    /**
     * A step asked per row whose rule counts any answer completes on a refusal as readily as on an
     * approval. That may be what the author means - "everybody has seen it" - so it is an advisory.
     */
    private static void reportUncountedActions(IntentGenerationContext context, ProcessIntent process,
            Map<String, List<String>> completingActionsByForm) {
        for (StepIntent step : process.getSteps()) {
            if (!TaskForEachSupport.declaresForEach(step) || step.getArgs()
                                                                 .get(TaskForEachSupport.FAIL_WHEN) != null) {
                continue;
            }
            String rule = TaskForEachSupport.rule(step.getArgs()
                                                      .get(TaskForEachSupport.COMPLETE_WHEN));
            List<String> actions = completingActionsByForm.getOrDefault(stringArg(step, "form"), List.of());
            if (rule != null && rule.startsWith("*:") && actions.size() > 1) {
                context.addAdvisory("process [" + process.getName() + "] step [" + step.getName() + "] completeWhen counts every answer, "
                        + "whichever of the actions " + actions + " it is - name the `action` it counts, or add a `failWhen`");
            }
        }
    }

    /**
     * What a process's user tasks admit besides their own assignee, and whom they keep out (#8111).
     *
     * @param candidateGroupsExtra {@code userTasks.candidateGroupsExtra} without the deployment's
     *        {@code access.extraRoles} - appended to every task's candidate groups
     * @param extraRoles the deployment's {@code access.extraRoles} - appended only to a step declaring
     *        {@code extraRoles: true}
     * @param userTasks the process's user tasks, by name
     * @param document what the refusal calls the trigger record ({@code expense claim})
     * @param documentKey the catalog key of that name, or {@code null}
     * @param forms the forms the actions' captions are read from, by name - the first of a name wins
     */
    record TaskAccess(List<String> candidateGroupsExtra, List<String> extraRoles, List<String> userTasks, String document,
            String documentKey, Map<String, FormIntent> forms) {

        /** The groups appended to the step's own candidate group. */
        List<String> candidateGroupsExtra(StepIntent step) {
            if (!optsIntoExtraRoles(step)) {
                return candidateGroupsExtra;
            }
            List<String> groups = new ArrayList<>(candidateGroupsExtra);
            groups.addAll(extraRoles);
            return groups;
        }

        /**
         * The user tasks whose completer may not complete this one: the authored {@code separateFrom} (a
         * name or a list, {@code []} for none), else - for a task its form completes with {@code approve} -
         * every other user task of the process.
         */
        List<String> separateFrom(StepIntent step, List<String> actions) {
            Object declared = step.getArgs() == null ? null
                    : step.getArgs()
                          .get("separateFrom");
            if (declared instanceof List<?> names) {
                return names.stream()
                            .map(name -> String.valueOf(name)
                                               .trim())
                            .toList();
            }
            if (declared != null) {
                return List.of(declared.toString()
                                       .trim());
            }
            if (actions.stream()
                       .noneMatch("approve"::equalsIgnoreCase)) {
                return List.of();
            }
            return userTasks.stream()
                            .filter(name -> !name.equals(step.getName()))
                            .toList();
        }
    }

    private static boolean optsIntoExtraRoles(StepIntent step) {
        return step.getArgs() != null && Boolean.TRUE.equals(step.getArgs()
                                                                 .get("extraRoles"));
    }

    private static List<String> userTaskNames(ProcessIntent process) {
        return process.getSteps()
                      .stream()
                      .filter(step -> isUserTask(step) && step.getName() != null)
                      .map(StepIntent::getName)
                      .toList();
    }

    /**
     * The trigger record's label in the default language ({@code ExpenseClaim} ->
     * {@code Expense Claim}).
     */
    private static String documentLabel(ProcessIntent process) {
        String entity = TriggerSupport.triggerEntity(process);
        return entity == null ? "Record" : IntentNaming.humanize(entity);
    }

    /**
     * The catalog key of the trigger record's label - in this model's catalog, so only for an entity
     * this model declares; another model's entity is named by its label alone.
     */
    private static String documentLabelKey(ProcessIntent process, IntentModel model, IntentGenerationContext context) {
        String entity = TriggerSupport.triggerEntity(process);
        boolean own = entity != null && model.getEntities()
                                             .stream()
                                             .anyMatch(candidate -> entity.equals(candidate.getName()));
        return own ? IntentNaming.entityLabelTranslationKey(context.getProjectName(), context, entity) : null;
    }

    /**
     * A role-literal task whose role the intent does not declare is claimable by no tenant member of a
     * deployment with {@code access.extraRoles}, since those are not a user task's candidates (#8111) -
     * say which assignee the task needs instead of leaving it to nobody without a sound.
     */
    private static void reportUnclaimableTasks(IntentGenerationContext context, ProcessIntent process, Map<String, String> rolesByLowerName,
            TaskAccess access) {
        if (access.extraRoles()
                  .isEmpty()) {
            return;
        }
        for (StepIntent step : process.getSteps()) {
            Object assignee = step.getArgs() == null ? null
                    : step.getArgs()
                          .get("assignee");
            if (!isUserTask(step) || assignee instanceof Map<?, ?> || "personal".equals(assignee) || optsIntoExtraRoles(step)) {
                continue;
            }
            for (String role : ProcessAssigneeSupport.candidateGroups(assignee)) {
                if (rolesByLowerName.containsKey(role.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                context.addAdvisory("process [" + process.getName() + "] step [" + step.getName() + "] assignee [" + role
                        + "] names no declared role, and the deployment's access.extraRoles " + access.extraRoles()
                        + " are not candidates of a user task - assign the record's owner with `assignee: personal`, a person the record"
                        + " names with `assignee: { path: ..., fallback: ... }`, or let every tenant member take it with `extraRoles: true`");
            }
        }
    }

    private static boolean isUserTask(StepIntent step) {
        return step.getKind() == null || "userTask".equals(step.getKind());
    }

    /**
     * The actions each form's buttons complete a task with, by form name: its declared {@code actions:}
     * minus {@code close}, which only closes the form and leaves the task open. The first form of a
     * name wins, as it does for the generated {@code .form}. A form declaring none maps to nothing, so
     * its task declares no actions and the inbox leaves its completion unchecked.
     */
    private static Map<String, List<String>> completingActionsByForm(IntentModel model) {
        Map<String, List<String>> byForm = new HashMap<>();
        for (FormIntent form : model.getForms()) {
            if (form.getName() == null || byForm.containsKey(form.getName())) {
                continue;
            }
            List<String> actions = form.getActions()
                                       .stream()
                                       .filter(action -> action != null && !action.isBlank() && !"close".equalsIgnoreCase(action))
                                       .toList();
            if (!actions.isEmpty()) {
                byForm.put(form.getName(), actions);
            }
        }
        return byForm;
    }

    /**
     * A {@code call:} naming a TypeScript/JavaScript handler is the one service task an intent still
     * emits for the JavaScript engine (#8009), so the author is told before that path is ever removed.
     * Reported as an advisory, not an issue: moving the step to {@code delegate:} needs the Java class
     * written first, which no change to the document can provide - the assistant's repair loop must not
     * rewrite the step to a delegate that does not exist.
     */
    private static void reportScriptCalls(IntentGenerationContext context, ProcessIntent process) {
        for (StepIntent step : process.getSteps()) {
            String call = stringArg(step, "call");
            if ((!"serviceTask".equals(step.getKind()) && !"script".equals(step.getKind())) || call == null || call.isBlank()
                    || !isScriptHandler(call)) {
                continue;
            }
            String advisory = "process [" + process.getName() + "] step [" + step.getName() + "] call [" + call.trim()
                    + "] names a TypeScript/JavaScript handler, which is deprecated - implement it as a Java JavaDelegate and bind it"
                    + " with `delegate:`";
            LOGGER.warn("Intent [{}]: {}", LoggedValue.of(IntentNaming.baseName(context)), LoggedValue.of(advisory));
            context.addAdvisory(advisory);
        }
    }

    private static void appendServiceTask(StringBuilder sb, StepIntent step, String projectName, String processName, String eventsPackage,
            List<String> clears, boolean async) {
        // `async` is false for every node completingTransactionNodes marked - a check-gated status
        // write, and everything the completing execution passes through on its way to it, a
        // `delegate:` step included (#7371). Everything else keeps the async boundary.
        // Five service-task shapes:
        // - a generator-synthesized resolver carries a javaHandler (a client JavaDelegate FQN) -> JavaTask;
        // - an author-declared serviceTask with a `setField` (or its `clearField` erasure twin) ->
        // JavaTask bound to the <events pkg>.<Handler>
        // JavaDelegate the glue generator emits (sets a field of the trigger entity to a literal value,
        // or clears it);
        // - an author-declared serviceTask with a `setRelationField` -> JavaTask bound to the same
        // <events pkg>.<Handler> JavaDelegate (sets a to-one relation's FK to a seed id);
        // - an author-declared serviceTask with a `set:` map -> JavaTask bound to the same delegate,
        // which writes every member of the map in one updateProperties (#8042);
        // - an author-declared serviceTask with a `notify` block -> JavaTask bound to the generated
        // <events pkg>.<Process><Step>Send JavaDelegate (mails about the trigger record, optionally
        // attaching its rendered document);
        // - an author-declared serviceTask with a `call` naming a Java class -> exactly what a `delegate`
        // naming that class emits (#8009), so a Java application needs no JavaScript engine for it;
        // - an author-declared serviceTask with a `call` naming a TS/JS handler -> JSTask, the path
        // qualified with the project name (the JSTask delegate resolves relative to the registry root) -
        // deprecated, and reported as such by generate;
        // - an author-declared serviceTask with none of the above -> JavaTask bound to a custom.<Step> Java
        // handler that ServiceTaskHandlerGenerator scaffolds once under custom/ for the developer.
        // - an author-declared serviceTask with a `delegate` -> a client JavaDelegate FQN bound via
        // flowable:class (NOT ${JavaTask}), so Flowable injects the author's `fields` as delegate fields;
        // this is how a reusable, parameterized delegate (e.g. a document number generator) is invoked.
        String delegate = stringArg(step, "delegate");
        if (delegate != null && !delegate.isBlank()) {
            appendDelegateServiceTask(sb, step, moduleScopedDelegate(delegate.trim(), eventsPackage), clears, async);
            return;
        }
        String javaHandler = stringArg(step, "javaHandler");
        String call = stringArg(step, "call");
        boolean sends = step.getArgs() != null && step.getArgs()
                                                      .get("notify") instanceof Map;
        boolean java;
        String handlerValue;
        if (javaHandler != null && !javaHandler.isBlank()) {
            java = true;
            handlerValue = javaHandler;
        } else if (SetFieldSupport.isSetterStep(step)) {
            java = true;
            handlerValue = eventsPackage + "." + SetFieldSupport.className(processName, step.getName());
        } else if (sends) {
            // A sending step: the generated <Process><Step>Send delegate mails about the trigger record
            // (with its rendered document attached when the notify block asks for it).
            java = true;
            handlerValue = eventsPackage + "." + NotifySupport.className(processName, step.getName());
        } else if (call != null && !call.isBlank()) {
            if (!isScriptHandler(call)) {
                appendDelegateServiceTask(sb, step, moduleScopedDelegate(javaCallClass(call), eventsPackage), clears, async);
                return;
            }
            java = false;
            handlerValue = qualifyHandlerPath(projectName, call);
        } else {
            java = true;
            handlerValue = "custom." + IntentNaming.pascalCase(step.getName());
        }
        sb.append("    <serviceTask id=\"")
          .append(escapeXmlAttribute(step.getName()))
          .append("\" name=\"")
          .append(escapeXmlAttribute(IntentNaming.humanize(step.getName())))
          .append(async ? "\" flowable:async=\"true\" flowable:delegateExpression=\"" : "\" flowable:delegateExpression=\"")
          .append(java ? "${JavaTask}" : "${JSTask}")
          .append("\">\n");
        boolean hasHandler = handlerValue != null && !handlerValue.isBlank();
        // retry: { count, every } -> the Flowable failed-job retry cycle, exactly as on the
        // flowable:class path (appendDelegateServiceTask): the cycle is read off the flow element, so it
        // is implementation-agnostic. It re-runs the failed job only because the task keeps its async
        // boundary - which it does: completingTransactionNodes never crosses a step declaring retry:
        // (#7371), and the DSL refuses the key on a setter step for that very reason (dirigible #7056).
        String retryCycle = ProcessResilienceSupport.retryCycle(step);
        if (hasHandler || retryCycle != null || !clears.isEmpty()) {
            sb.append("      <extensionElements>\n");
            if (hasHandler) {
                sb.append("        <flowable:field name=\"handler\">\n");
                sb.append("          <flowable:string><![CDATA[")
                  .append(handlerValue)
                  .append("]]></flowable:string>\n");
                sb.append("        </flowable:field>\n");
            }
            if (retryCycle != null) {
                sb.append("        <flowable:failedJobRetryTimeCycle>")
                  .append(escapeXmlAttribute(retryCycle))
                  .append("</flowable:failedJobRetryTimeCycle>\n");
            }
            if (step.getArgs() != null && step.getArgs()
                                              .containsKey(STEP_REQUIRED)) {
                sb.append("        <flowable:property name=\"")
                  .append(STEP_REQUIRED)
                  .append("\" value=\"true\"></flowable:property>\n");
            }
            appendClearVariableListeners(sb, clears);
            sb.append("      </extensionElements>\n");
        }
        sb.append("    </serviceTask>\n");
    }

    /**
     * Resolve an authored {@code delegate:} FQN against the module-scoped events package. A bare
     * {@code gen.events.<ClassName>} reference (no further package segment - class names cannot contain
     * dots) means "the generated events class of THIS module" and is rewritten to
     * {@code <events pkg>.<ClassName>}, so intents that bind a generated delegate (e.g.
     * {@code delegate: gen.events.SalesInvoiceSnapshotGenerator}) keep working unchanged and stay
     * portable across module renames. Any other FQN - including an explicit
     * {@code gen.events.<module>.<ClassName>} - is the author's own class and passes through verbatim.
     */
    private static String moduleScopedDelegate(String delegateClass, String eventsPackage) {
        String legacyPrefix = "gen.events.";
        if (delegateClass.startsWith(legacyPrefix) && delegateClass.indexOf('.', legacyPrefix.length()) < 0) {
            return eventsPackage + delegateClass.substring(legacyPrefix.length() - 1);
        }
        return delegateClass;
    }

    /**
     * Emit a service task bound to an author-named client
     * {@link org.flowable.engine.delegate.JavaDelegate} via {@code flowable:class} (resolved through
     * the client class loader by {@code BpmFlowableConfig}'s {@code ClientAwareClassLoader}). Unlike
     * the {@code ${JavaTask}} dispatcher - which only forwards the {@code handler} field -
     * {@code flowable:class} lets Flowable inject the declared {@code fields} into the delegate, so a
     * reusable, parameterized delegate can be configured per step. (The delegate's own collaborators
     * are wired by the client bean container on both paths.)
     */
    private static void appendDelegateServiceTask(StringBuilder sb, StepIntent step, String delegateClass, List<String> clears,
            boolean async) {
        sb.append("    <serviceTask id=\"")
          .append(escapeXmlAttribute(step.getName()))
          .append("\" name=\"")
          .append(escapeXmlAttribute(IntentNaming.humanize(step.getName())))
          .append(async ? "\" flowable:async=\"true\" flowable:class=\"" : "\" flowable:class=\"")
          .append(escapeXmlAttribute(delegateClass))
          .append("\">\n");
        Map<String, String> fields = delegateFields(step);
        // retry: { count, every } -> the Flowable failed-job retry cycle (R<count+1>/<every> - the R
        // number counts TOTAL attempts). The cycle re-runs the failed JOB with the declared spacing, so
        // it needs the async boundary - which a retrying step always keeps, since
        // joinsTheCompletingTransaction refuses to cross one (#7371). Exhaustion dead-letters (an
        // incident) unless an onError boundary converts it.
        String retryCycle = ProcessResilienceSupport.retryCycle(step);
        if (!fields.isEmpty() || retryCycle != null || !clears.isEmpty()) {
            sb.append("      <extensionElements>\n");
            for (Map.Entry<String, String> field : fields.entrySet()) {
                sb.append("        <flowable:field name=\"")
                  .append(escapeXmlAttribute(field.getKey()))
                  .append("\">\n");
                sb.append("          <flowable:string><![CDATA[")
                  .append(field.getValue())
                  .append("]]></flowable:string>\n");
                sb.append("        </flowable:field>\n");
            }
            if (retryCycle != null) {
                sb.append("        <flowable:failedJobRetryTimeCycle>")
                  .append(escapeXmlAttribute(retryCycle))
                  .append("</flowable:failedJobRetryTimeCycle>\n");
            }
            appendClearVariableListeners(sb, clears);
            sb.append("      </extensionElements>\n");
        }
        sb.append("    </serviceTask>\n");
    }

    /**
     * The delegate {@code fields} map (name -> literal string value) an author declared on a
     * {@code delegate} service task, preserving declaration order. A non-map {@code fields} arg
     * (already rejected by the parser) yields an empty map.
     */
    private static Map<String, String> delegateFields(StepIntent step) {
        Map<String, String> fields = new LinkedHashMap<>();
        Object raw = step.getArgs() == null ? null
                : step.getArgs()
                      .get("fields");
        if (raw instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    fields.put(entry.getKey()
                                    .toString(),
                            entry.getValue()
                                 .toString());
                }
            }
        }
        return fields;
    }

    /**
     * Whether a {@code call:} names a TypeScript/JavaScript handler - the paths the {@code ${JSTask}}
     * delegate accepts: a {@code .ts}, {@code .js} or {@code .mjs} module, optionally followed by
     * {@code /<method>} or {@code /<Class>/<method>}. A string contract with that delegate's own
     * pattern, like the {@code ${JSTask}} literal - no module dependency.
     *
     * @param call the authored value
     * @return whether it names a script
     */
    public static boolean isScriptHandler(String call) {
        return SCRIPT_HANDLER.matcher(call.trim())
                             .matches();
    }

    /**
     * The client class a Java {@code call:} names, spelled the way {@code delegate:} takes it: a
     * project-relative source path ({@code custom/ArchiveInvoice.java}, the leading slash and the
     * extension optional) becomes its fully qualified name ({@code custom.ArchiveInvoice}), the package
     * mirroring the folder as it does for every client class; a name already written with dots passes
     * through.
     */
    private static String javaCallClass(String call) {
        String path = call.trim();
        if (path.startsWith("/")) {
            path = path.substring(1);
        }
        if (path.endsWith(JAVA_SOURCE_EXTENSION)) {
            path = path.substring(0, path.length() - JAVA_SOURCE_EXTENSION.length());
        }
        return path.replace('/', '.');
    }

    /**
     * Qualify a project-relative JS handler path (e.g. {@code custom/notify-member.ts}) with the
     * project name, since the {@code ${JSTask}} delegate resolves it relative to the registry root
     * ({@code /registry/public}). Paths that already start with the project segment are left as-is.
     */
    private static String qualifyHandlerPath(String projectName, String call) {
        if (call == null || call.isBlank() || projectName == null || projectName.isBlank()) {
            return call;
        }
        String trimmed = call.startsWith("/") ? call.substring(1) : call;
        if (trimmed.equals(projectName) || trimmed.startsWith(projectName + "/")) {
            return trimmed;
        }
        return projectName + "/" + trimmed;
    }

    /**
     * A {@code wait} step: a message intermediate catch event that parks the process until the
     * generated wait listener (see
     * {@link org.eclipse.dirigible.components.intent.generator.ProcessWaitSupport}) correlates the
     * message on the resuming entity event. The message definition itself is emitted at the definitions
     * level by {@code render}. A timed wait ({@code after:}) is a timer intermediate catch event
     * instead: the engine resumes it, so it needs neither a message nor a listener.
     */
    private static void appendWaitCatchEvent(StringBuilder sb, StepIntent step, String processName) {
        sb.append("    <intermediateCatchEvent id=\"")
          .append(escapeXmlAttribute(step.getName()))
          .append("\" name=\"")
          .append(escapeXmlAttribute(IntentNaming.humanize(step.getName())))
          .append("\">\n");
        if (ProcessWaitSupport.isTimed(step)) {
            sb.append("      <timerEventDefinition><timeDuration>")
              .append(escapeXmlAttribute(stringArg(step, ProcessWaitSupport.AFTER)))
              .append("</timeDuration></timerEventDefinition>\n");
        } else {
            // An event that arrives before the process reaches the wait is kept on the instance by the
            // wait listener (#8106): the start listener delivers it once the wait is armed, the end
            // listener spends it, whatever resumed the wait.
            sb.append("      <extensionElements>\n");
            sb.append("        <flowable:executionListener event=\"start\" expression=\"")
              .append(EARLY_MESSAGES_CHECK)
              .append("\"></flowable:executionListener>\n");
            sb.append("        <flowable:executionListener event=\"end\" expression=\"")
              .append(EARLY_MESSAGES_CONSUMED)
              .append("\"></flowable:executionListener>\n");
            sb.append("      </extensionElements>\n");
            sb.append("      <messageEventDefinition messageRef=\"")
              .append(escapeXmlAttribute(ProcessWaitSupport.messageName(processName, step.getName())))
              .append("\"></messageEventDefinition>\n");
        }
        sb.append("    </intermediateCatchEvent>\n");
    }

    /**
     * A {@code parallelGateway} - the diverging fork (a {@code parallel} step) or the synthesized
     * converging join ({@code parallelJoin}). Unlike an exclusive gateway it carries no {@code default}
     * flow: every outgoing branch fires, and every incoming branch must arrive before the join
     * proceeds.
     */
    private static void appendParallelGateway(StringBuilder sb, StepIntent step) {
        sb.append("    <parallelGateway id=\"")
          .append(escapeXmlAttribute(step.getName()))
          .append("\" name=\"")
          .append(escapeXmlAttribute(IntentNaming.humanize(step.getName())))
          .append("\"></parallelGateway>\n");
    }

    /**
     * The exclusive gateway that collects a branch's several ways into its join ({@code branchMerge},
     * #9882): it passes on whichever single token arrives, so the join sees the branch once.
     */
    private static void appendMergeGateway(StringBuilder sb, StepIntent step) {
        sb.append("    <exclusiveGateway id=\"")
          .append(escapeXmlAttribute(step.getName()))
          .append("\"></exclusiveGateway>\n");
    }

    /** The job ending a row's chain (#9891): the platform counts the row before its scope closes. */
    private static void appendRowDone(StringBuilder sb, StepIntent step) {
        sb.append("    <serviceTask id=\"")
          .append(escapeXmlAttribute(step.getName()))
          .append("\" name=\"")
          .append(escapeXmlAttribute(IntentNaming.humanize(step.getName())))
          .append("\" flowable:async=\"true\" flowable:expression=\"${RowFlows.completed(execution, '")
          .append(escapeXmlAttribute(stringArg(step, RowFlowSupport.STEP)))
          .append("')}\"></serviceTask>\n");
    }

    /** Where a wait per row (#9891) waits for one party; its shape carries the step's own name. */
    private static void appendRowAnswer(StringBuilder sb, StepIntent step) {
        sb.append("    <receiveTask id=\"")
          .append(escapeXmlAttribute(step.getName()))
          .append("\" name=\"")
          .append(escapeXmlAttribute(IntentNaming.humanize(stringArg(step, RowFlowSupport.STEP))))
          .append("\"></receiveTask>\n");
    }

    /**
     * The end of a row's reminder (#9891), a job like every other token that ends beside a row's own.
     */
    private static void appendRowReminded(StringBuilder sb, StepIntent step) {
        sb.append("    <endEvent id=\"")
          .append(escapeXmlAttribute(step.getName()))
          .append("\" flowable:async=\"true\"></endEvent>\n");
    }

    private static void appendExclusiveGateway(StringBuilder sb, StepIntent step) {
        sb.append("    <exclusiveGateway id=\"")
          .append(escapeXmlAttribute(step.getName()))
          .append("\" name=\"")
          .append(escapeXmlAttribute(IntentNaming.humanize(step.getName())))
          .append("\" default=\"")
          .append(escapeXmlAttribute("flow_" + step.getName() + "_default"))
          .append("\"></exclusiveGateway>\n");
    }

    /** A resolved sequence flow: stable id, source/target element ids, and an optional condition. */
    private record SequenceFlow(String id, String source, String target, String condition) {
    }

    /**
     * Build the sequence flows. The default is a linear chain through {@link #buildEffectiveStepIds}.
     * Decision steps emit a conditioned flow to {@code args.then} and route their gateway-default flow
     * to {@code args.else} when declared (so the conditioned branch can actually be skipped); without
     * an {@code else} the default falls through to the next step in the chain. A non-decision step with
     * an explicit {@code args.next} routes its outgoing flow to that step (or {@code end}) instead of
     * the next in the chain - this is how two branch steps of a decision converge on a common successor
     * (e.g. {@code activate} and {@code reject} both flowing to {@code done}) without the first
     * silently falling through into the second.
     */
    private static List<SequenceFlow> buildSequenceFlows(List<StepIntent> steps, List<String> effectiveIds,
            List<ProcessParallelSupport.Fork> forks, TargetResolver targets) {
        List<SequenceFlow> flows = new ArrayList<>();
        for (int i = 0; i < effectiveIds.size() - 1; i++) {
            String source = effectiveIds.get(i);
            String target = effectiveIds.get(i + 1);
            // A parallel fork does not fall through linearly - it fans to its branches (wired below).
            if ("parallel".equalsIgnoreCase(kindOf(source, steps))) {
                continue;
            }
            String flowId;
            StepIntent decision = decisionOf(source, steps);
            if (decision != null) {
                flowId = "flow_" + source + "_default";
                String elseTarget = stringArg(decision, "else");
                if (elseTarget != null && !elseTarget.isBlank()) {
                    target = targets.entry(effectiveTarget(elseTarget, steps));
                }
            } else {
                StepIntent sourceStep = stepByName(source, steps);
                String next = sourceStep == null ? null : stringArg(sourceStep, "next");
                if (next != null && !next.isBlank()) {
                    target = targets.entry(effectiveTarget(next, steps));
                }
                flowId = "flow_" + source + "_" + target;
            }
            flows.add(new SequenceFlow(flowId, source, target, null));
        }
        for (StepIntent step : steps) {
            if (!"decision".equalsIgnoreCase(step.getKind())) {
                continue;
            }
            String condition = stringArg(step, "if");
            String thenTarget = stringArg(step, "then");
            if (condition == null || condition.isBlank() || thenTarget == null || thenTarget.isBlank()) {
                LOGGER.warn("Decision [{}] is missing `if` or `then` - skipping conditioned outgoing flow", LoggedValue.of(step.getName()));
                continue;
            }
            flows.add(new SequenceFlow("flow_" + step.getName() + "_then", step.getName(), targets.resolve(thenTarget, targets.regions()
                                                                                                                              .joinOf(step.getName())),
                    condition));
        }
        // parallel fork/join: the fork fans an unconditioned flow to each branch chain, and the join
        // flows once to `next` (a nested fork with no `next` joins into its own enclosing join). All
        // flows are unconditioned - every branch runs, and the join waits for all of them.
        for (ProcessParallelSupport.Fork fork : forks) {
            for (String branch : fork.branches()) {
                flows.add(new SequenceFlow("flow_" + fork.forkId() + "_" + branch, fork.forkId(), targets.entry(branch), null));
            }
            String joinTarget = targets.resolve(fork.next(), targets.regions()
                                                                    .joinOf(fork.forkId()));
            flows.add(new SequenceFlow("flow_" + fork.joinId() + "_" + joinTarget, fork.joinId(), joinTarget, null));
        }
        flows.addAll(branchChainFlows(steps, targets));
        return flows;
    }

    /**
     * The flows inside the parallel branch regions. A branch is a chain and its steps are off the
     * linear chain, so each step's routing is wired explicitly here: the delegates inserted around a
     * step chain into it, and the outgoing flow leaves the last of them for the step's {@code next} (a
     * decision: its {@code else}; the conditioned {@code then} flow is emitted with every other
     * decision above) - or for the enclosing join when the step declares no routing at all, which is
     * what makes it a branch terminal. There is deliberately no positional fall-through inside a
     * branch: a step either routes explicitly or joins.
     */
    private static List<SequenceFlow> branchChainFlows(List<StepIntent> steps, TargetResolver targets) {
        List<SequenceFlow> flows = new ArrayList<>();
        for (Map.Entry<String, String> region : targets.regions()
                                                       .joinByStep()
                                                       .entrySet()) {
            String join = region.getValue();
            List<String> nodes = targets.nodesOf(region.getKey());
            for (int i = 0; i < nodes.size() - 1; i++) {
                flows.add(new SequenceFlow("flow_" + nodes.get(i) + "_" + nodes.get(i + 1), nodes.get(i), nodes.get(i + 1), null));
            }
            String exit = nodes.get(nodes.size() - 1);
            StepIntent step = stepByName(exit, steps);
            if (step == null || ProcessParallelSupport.isParallel(step)) {
                continue; // a nested fork's outgoing flow belongs to its join, wired with the forks above
            }
            StepIntent decision = decisionOf(exit, steps);
            String target = targets.resolve(stringArg(step, decision != null ? "else" : "next"), join);
            String flowId = decision != null ? "flow_" + exit + "_default" : "flow_" + exit + "_" + target;
            flows.add(new SequenceFlow(flowId, exit, target, null));
        }
        return flows;
    }

    /**
     * Gives every join exactly one incoming flow per branch of its fork (#9882). A parallel join waits
     * for as many tokens as it has incoming flows, and a branch delivers one token - but a branch with
     * several ways out (a decision rejoining from both arms, an {@code expire}, {@code endOn} or
     * {@code onError} route) reaches the join along several flows, of which only one is ever taken, so
     * the join waited for ever. Such a branch's flows are collected in an exclusive gateway of its own,
     * and that gateway is the one flow into the join. The chain of a non-cancelling {@code timeout} is
     * a token beside the branch's own, so its arrival ends at the end event instead of counting as the
     * branch.
     *
     * @param flows every flow of the process
     * @param forks the parallel forks
     * @param regions the branch regions of the authored steps
     * @param sourceSteps the authored step each node or boundary event belongs to
     * @param extraTokenSources the nodes and authored steps whose token is not the branch's own
     * @param steps the emitted steps, to which the merge gateways are added
     * @param effectiveSteps the laid-out node ids, to which the merge gateways are added
     * @return the flows with every join reached once per branch
     */
    private static List<SequenceFlow> convergeOncePerBranch(List<SequenceFlow> flows, List<ProcessParallelSupport.Fork> forks,
            ProcessParallelSupport.Regions regions, Map<String, String> sourceSteps, Set<String> extraTokenSources, List<StepIntent> steps,
            List<String> effectiveSteps) {
        Map<String, String> forkByJoin = new HashMap<>();
        for (ProcessParallelSupport.Fork fork : forks) {
            forkByJoin.put(fork.joinId(), fork.forkId());
        }
        Set<SequenceFlow> extraTokens = new HashSet<>();
        Map<SequenceFlow, String> mergeOf = new HashMap<>();
        Map<String, List<SequenceFlow>> arrivalsByMerge = new LinkedHashMap<>();
        for (SequenceFlow flow : flows) {
            if (!forkByJoin.containsKey(flow.target())) {
                continue;
            }
            String source = sourceSteps.getOrDefault(flow.source(), flow.source());
            String branch = branchTowards(source, flow.target(), regions, forkByJoin);
            if (extraTokenSources.contains(flow.source()) || extraTokenSources.contains(source)) {
                extraTokens.add(flow);
            } else if (branch != null) {
                String merge = mergeId(flow.target() + "_" + branch.substring(branch.indexOf('/') + 1), steps);
                arrivalsByMerge.computeIfAbsent(merge, key -> new ArrayList<>())
                               .add(flow);
                mergeOf.put(flow, merge);
            }
        }
        List<SequenceFlow> converged = new ArrayList<>(flows.size());
        for (SequenceFlow flow : flows) {
            String merge = mergeOf.get(flow);
            if (extraTokens.contains(flow)) {
                // A decision's default flow keeps its id: the gateway's `default` attribute names it.
                String id = flow.id()
                                .endsWith("_default") ? flow.id() : "flow_" + flow.source() + "_" + END_ID;
                converged.add(new SequenceFlow(id, flow.source(), END_ID, flow.condition()));
            } else if (merge != null && arrivalsByMerge.get(merge)
                                                       .size() > 1) {
                converged.add(new SequenceFlow(flow.id(), flow.source(), merge, flow.condition()));
            } else {
                converged.add(flow);
            }
        }
        for (Map.Entry<String, List<SequenceFlow>> arrivals : arrivalsByMerge.entrySet()) {
            if (arrivals.getValue()
                        .size() < 2) {
                continue;
            }
            String merge = arrivals.getKey();
            String join = arrivals.getValue()
                                  .get(0)
                                  .target();
            StepIntent gateway = new StepIntent();
            gateway.setName(merge);
            gateway.setKind("branchMerge");
            steps.add(gateway);
            effectiveSteps.add(effectiveSteps.indexOf(join), merge);
            converged.add(new SequenceFlow("flow_" + merge + "_" + join, merge, join, null));
        }
        return converged;
    }

    /**
     * A merge gateway id no authored step already carries - two elements sharing an id fail the
     * deployment.
     */
    private static String mergeId(String preferred, List<StepIntent> steps) {
        String id = preferred;
        for (int suffix = 2; stepByName(id, steps) != null; suffix++) {
            id = preferred + suffix;
        }
        return id;
    }

    /**
     * The branch of the join's fork a step lies in ({@code <fork>/<branch>}), climbing out of nested
     * forks: a step of a nested branch belongs to the outer branch its fork lies in. {@code null} when
     * the step lies in no branch of that fork.
     */
    private static String branchTowards(String step, String join, ProcessParallelSupport.Regions regions, Map<String, String> forkByJoin) {
        String current = step;
        while (current != null && regions.contains(current) && !join.equals(regions.joinOf(current))) {
            current = forkByJoin.get(regions.joinOf(current));
        }
        return current != null && join.equals(regions.joinOf(current)) ? regions.branchByStep()
                                                                                .get(current)
                : null;
    }

    /**
     * The authored step behind every node a flow can leave from: the delegates inserted around a step,
     * a boundary event (its host task's step) and a join (its fork step).
     */
    private static Map<String, String> sourceSteps(Map<String, List<String>> nodesByStep, List<ProcessParallelSupport.Fork> forks,
            List<BoundaryTimer> timers, List<BoundaryMessage> messages, List<BoundaryError> errors) {
        Map<String, String> sources = new HashMap<>();
        for (Map.Entry<String, List<String>> step : nodesByStep.entrySet()) {
            for (String node : step.getValue()) {
                sources.put(node, step.getKey());
            }
        }
        for (ProcessParallelSupport.Fork fork : forks) {
            sources.put(fork.joinId(), fork.forkId());
        }
        for (BoundaryTimer timer : timers) {
            sources.put(timer.id(), sources.getOrDefault(timer.attachedTo(), timer.attachedTo()));
        }
        for (BoundaryMessage message : messages) {
            sources.put(message.id(), sources.getOrDefault(message.attachedTo(), message.attachedTo()));
        }
        for (BoundaryError error : errors) {
            sources.put(error.id(), sources.getOrDefault(error.attachedTo(), error.attachedTo()));
        }
        return sources;
    }

    /**
     * What carries a token beside its branch's own: a non-cancelling {@code timeout} boundary and the
     * steps only its chain reaches.
     */
    private static Set<String> extraTokenSources(ProcessIntent process, List<BoundaryTimer> timers) {
        Set<String> sources = new HashSet<>(ProcessParallelSupport.timeoutOnlySteps(process.getSteps()));
        for (BoundaryTimer timer : timers) {
            if (!timer.cancelActivity()) {
                sources.add(timer.id());
            }
        }
        return sources;
    }

    /** The kind of the step with the given id, or {@code null} when the id is not a declared step. */
    private static String kindOf(String stepId, List<StepIntent> steps) {
        StepIntent step = stepByName(stepId, steps);
        return step == null ? null : step.getKind();
    }

    private static void writeSequenceFlows(StringBuilder sb, List<SequenceFlow> flows) {
        for (SequenceFlow flow : flows) {
            sb.append("    <sequenceFlow id=\"")
              .append(escapeXmlAttribute(flow.id()))
              .append("\" sourceRef=\"")
              .append(escapeXmlAttribute(flow.source()))
              .append("\" targetRef=\"")
              .append(escapeXmlAttribute(flow.target()))
              .append("\">");
            if (flow.condition() != null) {
                sb.append("\n      <conditionExpression xsi:type=\"tFormalExpression\"><![CDATA[${")
                  .append(flow.condition())
                  .append("}]]></conditionExpression>\n    ");
            }
            sb.append("</sequenceFlow>\n");
        }
    }

    /**
     * Resolve a {@code then}/{@code else} target to its BPMN element id: the literal {@code end} or a
     * step of kind {@code end} maps to the canonical end event.
     */
    private static String effectiveTarget(String targetName, List<StepIntent> steps) {
        if (END_ID.equalsIgnoreCase(targetName)) {
            return END_ID;
        }
        for (StepIntent step : steps) {
            if (targetName.equals(step.getName()) && "end".equalsIgnoreCase(step.getKind())) {
                return END_ID;
            }
        }
        return targetName;
    }

    /** The decision step with the given id, or null when the id is not a decision. */
    private static StepIntent decisionOf(String stepId, List<StepIntent> steps) {
        for (StepIntent step : steps) {
            if (stepId.equals(step.getName()) && "decision".equalsIgnoreCase(step.getKind())) {
                return step;
            }
        }
        return null;
    }

    // ----- BPMN diagram interchange (bpmndi) ---------------------------------------------------

    /** X of the first (start) column's centre. */
    private static final int FIRST_NODE_CENTER_X = 100;
    /** Horizontal distance between the centres of adjacent rank columns (task width 100 + gap). */
    private static final int COLUMN_PITCH = 180;
    /** Width of a task's shape. */
    private static final int TASK_WIDTH = 100;
    /** Y of the centre lane (lane offset 0); branches fan out above and below it. */
    private static final int CENTER_Y = 260;
    /** Vertical distance between adjacent lanes. */
    private static final int LANE_HEIGHT = 130;

    /**
     * Append the {@code bpmndi:BPMNDiagram} block. The Flowable/Oryx modeler renders the canvas
     * <b>only</b> from this diagram interchange (a process with no {@code BPMNShape}s opens empty), so
     * it is mandatory.
     *
     * <p>
     * The layout is a deterministic <b>layered (Sugiyama-style) placement</b> rather than a single
     * line: each node's <b>column</b> (X) is its longest-path distance from the start event, so
     * parallel branches of a gateway share a column and the flow always reads left-to-right; each
     * node's <b>lane</b> (Y) is assigned per column by the barycentre of its predecessors' lanes and
     * centred on {@link #CENTER_Y}, so branches fan out above and below the main line instead of piling
     * onto one of two fixed lanes. Edges are routed <b>orthogonally</b> (an L/Z of right-angle
     * segments) when the endpoints are on different lanes, and as a straight segment when they line up
     * - the same shape a modeler draws by hand. The whole computation is a pure function of the step
     * graph, so re-generation stays byte-stable; the modeler re-routes on first manual edit.
     */
    private static void appendBpmnDiagram(StringBuilder sb, String processId, Scope document, Map<String, Scope> rows, boolean hasAbort) {
        // The inside of each per-row subprocess is laid out first: its extent is the size of its box.
        Map<String, Map<String, int[]>> insides = new LinkedHashMap<>();
        Map<String, int[]> boxes = new LinkedHashMap<>();
        rows.forEach((step, scope) -> {
            Map<String, int[]> inside = scopeBounds(scope, Map.of());
            insides.put(step, inside);
            boxes.put(step, extent(inside));
        });
        Map<String, int[]> bounds = scopeBounds(document, boxes);
        placeRowFlows(bounds, boxes, hasAbort);

        sb.append("  <bpmndi:BPMNDiagram id=\"BPMNDiagram_")
          .append(escapeXmlAttribute(processId))
          .append("\">\n");
        sb.append("    <bpmndi:BPMNPlane bpmnElement=\"")
          .append(escapeXmlAttribute(processId))
          .append("\" id=\"BPMNPlane_")
          .append(escapeXmlAttribute(processId))
          .append("\">\n");
        appendScopeShapes(sb, document, bounds, boxes.keySet());
        rows.forEach((step, scope) -> {
            // The children of an expanded subprocess carry absolute coordinates.
            int[] box = bounds.get(step);
            int[] extent = boxes.get(step);
            Map<String, int[]> inside = new LinkedHashMap<>();
            insides.get(step)
                   .forEach((id, b) -> inside.put(id, new int[] {b[0] - extent[0] + box[0], b[1] - extent[1] + box[1], b[2], b[3]}));
            appendScopeShapes(sb, scope, inside, Set.of());
        });
        if (hasAbort) {
            appendAbortHandlerShapes(sb, processId, document.abortCleanup());
        }
        sb.append("    </bpmndi:BPMNPlane>\n");
        sb.append("  </bpmndi:BPMNDiagram>\n");
    }

    /** The box around the shapes of a subprocess, with a margin: {@code [x, y, width, height]}. */
    private static int[] extent(Map<String, int[]> bounds) {
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (int[] b : bounds.values()) {
            minX = Math.min(minX, b[0]);
            minY = Math.min(minY, b[1]);
            maxX = Math.max(maxX, b[0] + b[2]);
            maxY = Math.max(maxY, b[1] + b[3]);
        }
        return new int[] {minX - BOX_MARGIN, minY - BOX_MARGIN, maxX - minX + 2 * BOX_MARGIN, maxY - minY + 2 * BOX_MARGIN};
    }

    /**
     * Move the boxes of the per-row subprocesses below the rest of the process, one under the other: a
     * box is as high as what it holds, so in a lane it would cover its neighbours.
     */
    private static void placeRowFlows(Map<String, int[]> bounds, Map<String, int[]> boxes, boolean hasAbort) {
        int y = hasAbort ? ABORT_ROW_Y + 70 : 0;
        for (Map.Entry<String, int[]> entry : bounds.entrySet()) {
            if (!boxes.containsKey(entry.getKey())) {
                y = Math.max(y, entry.getValue()[1] + entry.getValue()[3]);
            }
        }
        for (String step : boxes.keySet()) {
            int[] box = bounds.get(step);
            box[1] = y + BOX_MARGIN;
            y = box[1] + box[3];
        }
    }

    /** The bounds of every element of a scope, its boundary events included. */
    private static Map<String, int[]> scopeBounds(Scope scope, Map<String, int[]> boxes) {
        TargetResolver targets = scope.targets();
        // A boundary event has no column of its own - it rides its host task's border. For the layered
        // layout its outgoing branch still needs a rank, so each boundary flow contributes a pseudo-flow
        // from the HOST task to the branch target (the real boundary flow is invisible to the layout:
        // its source is not a laid-out node). The real flow keeps its own edge, drawn from the boundary
        // shape added after the layout.
        List<SequenceFlow> layoutFlows = new ArrayList<>(scope.flows());
        for (BoundaryTimer timer : scope.boundaryTimers()) {
            layoutFlows.add(new SequenceFlow(
                    "layout_" + timer.id(), timer.attachedTo(), targets.resolve(timer.thenTarget(), targets.regions()
                                                                                                           .joinOf(timer.attachedTo())),
                    null));
        }
        for (BoundaryMessage message : scope.boundaryMessages()) {
            layoutFlows.add(new SequenceFlow("layout_" + message.id(), message.attachedTo(),
                    targets.resolve(message.nextTarget(), targets.regions()
                                                                 .joinOf(message.attachedTo())),
                    null));
        }
        for (BoundaryError error : scope.boundaryErrors()) {
            layoutFlows.add(new SequenceFlow(
                    "layout_" + error.id(), error.attachedTo(), targets.resolve(error.thenTarget(), targets.regions()
                                                                                                           .joinOf(error.attachedTo())),
                    null));
        }
        Map<String, int[]> bounds = layout(scope.effectiveSteps(), layoutFlows, scope.steps(), scope.endId(), boxes);
        // Boundary shapes overlap the host task's bottom edge (the modeler convention), fanning left
        // from the bottom-right corner when a task carries more than one boundary event.
        Map<String, Integer> boundariesOnHost = new HashMap<>();
        for (BoundaryTimer timer : scope.boundaryTimers()) {
            placeBoundaryShape(bounds, boundariesOnHost, timer.id(), timer.attachedTo());
        }
        for (BoundaryMessage message : scope.boundaryMessages()) {
            placeBoundaryShape(bounds, boundariesOnHost, message.id(), message.attachedTo());
        }
        for (BoundaryError error : scope.boundaryErrors()) {
            placeBoundaryShape(bounds, boundariesOnHost, error.id(), error.attachedTo());
        }
        return bounds;
    }

    private static void appendScopeShapes(StringBuilder sb, Scope scope, Map<String, int[]> bounds, Set<String> expanded) {
        for (Map.Entry<String, int[]> entry : bounds.entrySet()) {
            int[] b = entry.getValue();
            sb.append("      <bpmndi:BPMNShape bpmnElement=\"")
              .append(escapeXmlAttribute(entry.getKey()))
              .append("\" id=\"BPMNShape_")
              .append(escapeXmlAttribute(entry.getKey()))
              .append(expanded.contains(entry.getKey()) ? "\" isExpanded=\"true\">\n" : "\">\n")
              .append("        <omgdc:Bounds height=\"")
              .append(b[3])
              .append("\" width=\"")
              .append(b[2])
              .append("\" x=\"")
              .append(b[0])
              .append("\" y=\"")
              .append(b[1])
              .append("\"/>\n      </bpmndi:BPMNShape>\n");
        }
        for (SequenceFlow flow : scope.flows()) {
            int[] source = bounds.get(flow.source());
            int[] target = bounds.get(flow.target());
            if (source == null || target == null) {
                continue;
            }
            sb.append("      <bpmndi:BPMNEdge bpmnElement=\"")
              .append(escapeXmlAttribute(flow.id()))
              .append("\" id=\"BPMNEdge_")
              .append(escapeXmlAttribute(flow.id()))
              .append("\">\n");
            for (int[] point : edgeWaypoints(source, target)) {
                sb.append("        <omgdi:waypoint x=\"")
                  .append(point[0])
                  .append("\" y=\"")
                  .append(point[1])
                  .append("\"/>\n");
            }
            sb.append("      </bpmndi:BPMNEdge>\n");
        }
    }

    /** Place a boundary event's shape on its host task's bottom edge, fanning left per host. */
    private static void placeBoundaryShape(Map<String, int[]> bounds, Map<String, Integer> boundariesOnHost, String id, String attachedTo) {
        int[] host = bounds.get(attachedTo);
        if (host == null) {
            return;
        }
        int index = boundariesOnHost.merge(attachedTo, 1, Integer::sum) - 1;
        bounds.put(id, new int[] {host[0] + host[2] - 15 - index * 40, host[1] + host[3] - 15, 31, 31});
    }

    /** The margin inside a per-row subprocess's box, and above it. */
    private static final int BOX_MARGIN = 40;
    /** Y of the abort event subprocess row, below the main flow's lanes. */
    private static final int ABORT_ROW_Y = 470;

    /**
     * Fixed-placement DI for the {@code abortOn} event subprocess: a container box on the same plane
     * (BPMN 2.0 expanded-subprocess children carry absolute coordinates) holding the interrupting
     * message start event, an optional cleanup task and the terminate end event, laid left-to-right
     * below the main flow. Deterministic, so re-generation stays byte-stable; the modeler re-lays-out
     * on first manual edit.
     */
    private static void appendAbortHandlerShapes(StringBuilder sb, String processId, StepIntent cleanup) {
        String startId = abortStartId(processId);
        String endId = abortEndId(processId);
        int x = FIRST_NODE_CENTER_X;
        Map<String, int[]> shapes = new LinkedHashMap<>();
        shapes.put(abortHandlerId(processId), null); // container, sized after its children
        shapes.put(startId, new int[] {x - 15, ABORT_ROW_Y - 15, 30, 30});
        String afterStart = endId;
        if (cleanup != null) {
            x += COLUMN_PITCH;
            shapes.put(cleanup.getName(), new int[] {x - 50, ABORT_ROW_Y - 40, 100, 80});
            afterStart = cleanup.getName();
        }
        x += COLUMN_PITCH;
        shapes.put(endId, new int[] {x - 14, ABORT_ROW_Y - 14, 28, 28});
        // The container box wraps its children with padding.
        int minX = FIRST_NODE_CENTER_X - 40;
        int maxX = x + 40;
        int[] container = {minX, ABORT_ROW_Y - 70, maxX - minX, 140};
        shapes.put(abortHandlerId(processId), container);
        for (Map.Entry<String, int[]> entry : shapes.entrySet()) {
            int[] b = entry.getValue();
            boolean expanded = entry.getKey()
                                    .equals(abortHandlerId(processId));
            sb.append("      <bpmndi:BPMNShape bpmnElement=\"")
              .append(escapeXmlAttribute(entry.getKey()))
              .append("\" id=\"BPMNShape_")
              .append(escapeXmlAttribute(entry.getKey()))
              .append(expanded ? "\" isExpanded=\"true\">\n" : "\">\n")
              .append("        <omgdc:Bounds height=\"")
              .append(b[3])
              .append("\" width=\"")
              .append(b[2])
              .append("\" x=\"")
              .append(b[0])
              .append("\" y=\"")
              .append(b[1])
              .append("\"/>\n      </bpmndi:BPMNShape>\n");
        }
        appendAbortEdge(sb, startId + "_" + afterStart, shapes.get(startId), shapes.get(afterStart));
        if (cleanup != null) {
            appendAbortEdge(sb, cleanup.getName() + "_" + endId, shapes.get(cleanup.getName()), shapes.get(endId));
        }
    }

    private static void appendAbortEdge(StringBuilder sb, String flowSuffix, int[] source, int[] target) {
        sb.append("      <bpmndi:BPMNEdge bpmnElement=\"flow_")
          .append(escapeXmlAttribute(flowSuffix))
          .append("\" id=\"BPMNEdge_flow_")
          .append(escapeXmlAttribute(flowSuffix))
          .append("\">\n");
        for (int[] point : edgeWaypoints(source, target)) {
            sb.append("        <omgdi:waypoint x=\"")
              .append(point[0])
              .append("\" y=\"")
              .append(point[1])
              .append("\"/>\n");
        }
        sb.append("      </bpmndi:BPMNEdge>\n");
    }

    /**
     * Compute the {@code [x, y, width, height]} bounds of every node with a layered layout: column by
     * longest-path rank from the start event, lane by predecessor-barycentre within the column. The
     * returned map preserves {@code effectiveIds} order so the emitted shapes are byte-stable.
     */
    private static Map<String, int[]> layout(List<String> effectiveIds, List<SequenceFlow> flows, List<StepIntent> steps, String endId,
            Map<String, int[]> boxes) {
        // Forward adjacency and predecessor lists, restricted to nodes that actually have a shape.
        Set<String> nodes = new LinkedHashSet<>(effectiveIds);
        Map<String, List<String>> predecessors = new LinkedHashMap<>();
        for (String id : effectiveIds) {
            predecessors.put(id, new ArrayList<>());
        }
        for (SequenceFlow flow : flows) {
            if (nodes.contains(flow.source()) && nodes.contains(flow.target()) && !flow.source()
                                                                                       .equals(flow.target())) {
                predecessors.get(flow.target())
                            .add(flow.source());
            }
        }

        Map<String, Integer> rank = rankByLongestPath(effectiveIds, flows, nodes, endId);
        // Group nodes by rank in a stable (effectiveIds) order, then compress ranks to contiguous
        // columns so an empty rank leaves no visual gap.
        Map<Integer, List<String>> byRank = new java.util.TreeMap<>();
        for (String id : effectiveIds) {
            byRank.computeIfAbsent(rank.get(id), k -> new ArrayList<>())
                  .add(id);
        }
        Map<Integer, Integer> centerOf = new HashMap<>();
        int center = FIRST_NODE_CENTER_X;
        for (Map.Entry<Integer, List<String>> columnNodes : byRank.entrySet()) {
            // The box of a per-row subprocess is wider than a task: its column grows by the difference.
            int extra = columnNodes.getValue()
                                   .stream()
                                   .filter(boxes::containsKey)
                                   .mapToInt(id -> Math.max(0, boxes.get(id)[2] - TASK_WIDTH))
                                   .max()
                                   .orElse(0);
            centerOf.put(columnNodes.getKey(), center + extra / 2);
            center += COLUMN_PITCH + extra;
        }

        // Lane assignment, one column at a time in rank order: sort a column's nodes by the average
        // lane of their already-placed predecessors (barycentre - the classic crossing-reduction
        // heuristic), then spread them symmetrically around the centre lane (offset 0).
        Map<String, Double> laneOf = new HashMap<>();
        for (List<String> columnNodes : byRank.values()) {
            columnNodes.sort(java.util.Comparator.<String>comparingDouble(id -> barycentre(id, predecessors, laneOf))
                                                 .thenComparingInt(effectiveIds::indexOf));
            double first = -(columnNodes.size() - 1) / 2.0;
            for (int i = 0; i < columnNodes.size(); i++) {
                laneOf.put(columnNodes.get(i), first + i);
            }
        }

        // The chain opens with the start event (buildEffectiveStepIds).
        String startId = effectiveIds.get(0);
        Map<String, int[]> bounds = new LinkedHashMap<>();
        for (String id : effectiveIds) {
            if (bounds.containsKey(id)) {
                continue;
            }
            int[] size = boxes.containsKey(id) ? new int[] {boxes.get(id)[2], boxes.get(id)[3]} : nodeSize(id, startId, endId, steps);
            int centerX = centerOf.get(rank.get(id));
            int centerY = CENTER_Y + (int) Math.round(laneOf.get(id) * LANE_HEIGHT);
            bounds.put(id, new int[] {centerX - size[0] / 2, centerY - size[1] / 2, size[0], size[1]});
        }
        return bounds;
    }

    /**
     * Longest-path rank of each node from the start event, computed by Bellman-Ford-style relaxation
     * (bounded to {@code |nodes|} passes so a stray back edge cannot loop forever). The end event is
     * pinned to the deepest rank so nothing sits to its right.
     */
    private static Map<String, Integer> rankByLongestPath(List<String> effectiveIds, List<SequenceFlow> flows, Set<String> nodes,
            String endId) {
        Map<String, Integer> rank = new HashMap<>();
        for (String id : effectiveIds) {
            rank.put(id, 0);
        }
        for (int pass = 0; pass < nodes.size(); pass++) {
            boolean changed = false;
            for (SequenceFlow flow : flows) {
                Integer source = rank.get(flow.source());
                Integer target = rank.get(flow.target());
                if (source == null || target == null || flow.source()
                                                            .equals(flow.target())) {
                    continue;
                }
                if (target < source + 1) {
                    rank.put(flow.target(), source + 1);
                    changed = true;
                }
            }
            if (!changed) {
                break;
            }
        }
        int deepest = rank.values()
                          .stream()
                          .mapToInt(Integer::intValue)
                          .max()
                          .orElse(0);
        rank.put(endId, deepest);
        return rank;
    }

    /** Average lane of a node's already-placed predecessors, or {@code 0} when none are placed yet. */
    private static double barycentre(String id, Map<String, List<String>> predecessors, Map<String, Double> laneOf) {
        double sum = 0;
        int count = 0;
        for (String predecessor : predecessors.getOrDefault(id, List.of())) {
            Double lane = laneOf.get(predecessor);
            if (lane != null) {
                sum += lane;
                count++;
            }
        }
        return count == 0 ? 0 : sum / count;
    }

    /**
     * Waypoints for an edge from the {@code source} bounds to the {@code target} bounds: a straight
     * right-to-left segment when the two shapes share a lane, otherwise an orthogonal L/Z stepping out
     * of the source's right side, across to the midpoint column, up or down to the target's lane, and
     * into the target's left side.
     */
    private static List<int[]> edgeWaypoints(int[] source, int[] target) {
        int x1 = source[0] + source[2];
        int y1 = source[1] + source[3] / 2;
        int x2 = target[0];
        int y2 = target[1] + target[3] / 2;
        if (y1 == y2) {
            return List.of(new int[] {x1, y1}, new int[] {x2, y2});
        }
        int midX = (x1 + x2) / 2;
        return List.of(new int[] {x1, y1}, new int[] {midX, y1}, new int[] {midX, y2}, new int[] {x2, y2});
    }

    /** Width/height of a node's shape by its element id / step kind. */
    private static int[] nodeSize(String id, String startId, String endId, List<StepIntent> steps) {
        if (startId.equals(id)) {
            return new int[] {30, 30};
        }
        if (endId.equals(id)) {
            return new int[] {28, 28};
        }
        StepIntent step = stepByName(id, steps);
        String kind = step == null ? "userTask" : step.getKind();
        if ("decision".equalsIgnoreCase(kind) || "parallel".equalsIgnoreCase(kind) || "parallelJoin".equalsIgnoreCase(kind)
                || "branchMerge".equalsIgnoreCase(kind)) {
            return new int[] {40, 40};
        }
        if (ROW_REMINDED.equals(kind)) {
            return new int[] {28, 28};
        }
        if ("wait".equalsIgnoreCase(kind)) {
            return new int[] {31, 31};
        }
        return new int[] {TASK_WIDTH, 80};
    }

    private static StepIntent stepByName(String name, List<StepIntent> steps) {
        for (StepIntent step : steps) {
            if (name.equals(step.getName())) {
                return step;
            }
        }
        return null;
    }

    private static String stringArg(StepIntent step, String key) {
        Map<String, Object> args = step.getArgs();
        if (args == null) {
            return null;
        }
        Object value = args.get(key);
        return value == null ? null : value.toString();
    }

    private static String escapeXmlAttribute(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '&':
                    sb.append("&amp;");
                    break;
                case '<':
                    sb.append("&lt;");
                    break;
                case '>':
                    sb.append("&gt;");
                    break;
                case '"':
                    sb.append("&quot;");
                    break;
                case '\'':
                    sb.append("&apos;");
                    break;
                default:
                    sb.append(c);
                    break;
            }
        }
        return sb.toString();
    }
}
