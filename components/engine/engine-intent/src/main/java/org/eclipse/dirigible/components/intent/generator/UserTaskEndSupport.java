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
import java.util.Map;

import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.ProcessIntent;
import org.eclipse.dirigible.components.intent.model.StepIntent;

/**
 * A user task that the outside world can overtake (#9247): {@code endOn:} lists the entity events
 * that end the task while it waits, each with the step the flow continues at - {@code endOn: [ {
 * onUpdate: PurchaseRequest, when: "Status == WITHDRAWN", next: closeRequest } ]}.
 * <p>
 * Each entry is an <b>interrupting message boundary event</b> on the task: the BPMN generator emits
 * the {@code <message>} and the {@code boundaryEvent} ({@code cancelActivity="true"}), so the task
 * leaves every Inbox when the message arrives and the flow continues at {@code next}. This support
 * derives the glue listener that sends that message - a {@code MessageHandler} on the event
 * entity's topic, built from the same vocabulary as an event {@code wait} ({@code onCreate} /
 * {@code onUpdate} / {@code onTransition}, {@code via:}, {@code when:}) and correlating on THIS
 * process's stamp in the carrier's {@code ProcessIds}.
 * <p>
 * Unlike a wait, the event is delivered only to a task that is waiting: a boundary event exists
 * while its task does, and an event from before the task was entered, or after it ended, is not
 * about it - so nothing is kept for later.
 */
public final class UserTaskEndSupport {

    /** The user-task arg listing the events that end the task. */
    public static final String ARG = "endOn";

    /** The key of an entry naming the step the flow continues at once the task has been ended. */
    public static final String NEXT = "next";

    private UserTaskEndSupport() {}

    /**
     * One task-ending listener to generate (one per {@code endOn} entry).
     *
     * @param process the owning process
     * @param task the user task the boundary event is attached to
     * @param className the generated handler class simple name base (the template appends {@code End})
     * @param messageName the BPMN message name the boundary event subscribes to and the listener
     *        correlates
     * @param eventKind the ending lifecycle event ({@code onCreate} / {@code onUpdate} /
     *        {@code onTransition})
     * @param eventEntity the entity whose event ends the task
     * @param eventPerspective the event entity's resolved perspective (its gen data subfolder)
     * @param eventKeyProperty the event entity's PK property (re-load for the direct case)
     * @param when the optional guard over the event record - a scalar or a list of terms, as a
     *        trigger's {@code when}; {@code null} when none
     * @param viaFkProperty the PascalCase FK property walked to the process-carrying record, or
     *        {@code null} when the event entity is the trigger entity itself
     * @param parentEntity the trigger entity carrying the process stamp
     * @param parentPerspective the trigger entity's resolved perspective
     */
    public record TaskEnd(String process, String task, String className, String messageName, String eventKind, String eventEntity,
            String eventPerspective, String eventKeyProperty, Object when, String viaFkProperty, String parentEntity,
            String parentPerspective) {
    }

    /** Every task-ending listener across every process in the model. */
    public static List<TaskEnd> taskEnds(IntentModel model) {
        List<TaskEnd> ends = new ArrayList<>();
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        Map<String, String> compositionParents = IntentEntities.compositionParents(model);
        for (ProcessIntent process : model.getProcesses()) {
            String triggerEntity = TriggerSupport.triggerEntity(process);
            if (process.getName() == null || triggerEntity == null || !byName.containsKey(triggerEntity)) {
                continue; // no trigger entity -> no process stamp to correlate on (parser-reported)
            }
            for (StepIntent step : process.getSteps()) {
                if (!"userTask".equals(step.getKind()) || step.getName() == null) {
                    continue;
                }
                List<Map<?, ?>> entries = entries(step);
                for (int i = 0; i < entries.size(); i++) {
                    Map<?, ?> entry = entries.get(i);
                    String eventKind = eventKind(entry);
                    String eventEntity = eventKind == null ? null : text(entry, eventKind);
                    if (eventEntity == null || !byName.containsKey(eventEntity)) {
                        continue; // parser-reported; skip so no dangling glue is emitted
                    }
                    String via = text(entry, "via");
                    boolean direct = eventEntity.equals(triggerEntity);
                    if (!direct && via == null) {
                        continue; // parser-reported
                    }
                    ends.add(new TaskEnd(process.getName(), step.getName(), className(process.getName(), step.getName(), i),
                            messageName(process.getName(), step.getName(), i), eventKind, eventEntity,
                            IntentEntities.resolvePerspective(eventEntity, compositionParents, model),
                            IntentEntities.keyFieldName(byName.get(eventEntity)), entry.get("when"),
                            direct ? null : IntentNaming.pascalCase(via), triggerEntity,
                            IntentEntities.resolvePerspective(triggerEntity, compositionParents, model)));
                }
            }
        }
        return ends;
    }

    /**
     * The {@code endOn} entries of a step, in declaration order; an entry that is not a map is left out
     * (the parser reports it).
     *
     * @param step the step
     * @return the entries, empty when the step declares none
     */
    public static List<Map<?, ?>> entries(StepIntent step) {
        Object raw = step.getArgs() == null ? null
                : step.getArgs()
                      .get(ARG);
        List<Map<?, ?>> entries = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    entries.add(map);
                }
            }
        }
        return entries;
    }

    /**
     * The steps the {@code endOn} entries of a step route to, in declaration order.
     *
     * @param step the step
     * @return the {@code next} of every entry that declares one
     */
    public static List<String> targets(StepIntent step) {
        List<String> targets = new ArrayList<>();
        for (Map<?, ?> entry : entries(step)) {
            String next = text(entry, NEXT);
            if (next != null) {
                targets.add(next);
            }
        }
        return targets;
    }

    /**
     * The lifecycle event kind an entry binds to, or {@code null} when it declares none - read through
     * the wait's own list, so the two vocabularies cannot drift apart.
     *
     * @param entry the {@code endOn} entry
     * @return the event kind, or {@code null}
     */
    public static String eventKind(Map<?, ?> entry) {
        for (String kind : ProcessWaitSupport.EVENT_KINDS) {
            if (text(entry, kind) != null) {
                return kind;
            }
        }
        return null;
    }

    /**
     * The id of the boundary event an entry is emitted as: the task name, {@code EndOn} and the 1-based
     * position of the entry.
     *
     * @param task the user task name
     * @param index the 0-based position of the entry in {@code endOn}
     * @return the boundary event id
     */
    public static String boundaryId(String task, int index) {
        return task + "EndOn" + (index + 1);
    }

    /**
     * The BPMN message name an entry's boundary event subscribes to - process, task and position.
     *
     * @param process the process name
     * @param task the user task name
     * @param index the 0-based position of the entry in {@code endOn}
     * @return the message name
     */
    public static String messageName(String process, String task, int index) {
        return IntentNaming.pascalCase(process) + IntentNaming.pascalCase(boundaryId(task, index));
    }

    /** The generated handler class simple name base - the message name, a valid Java identifier. */
    static String className(String process, String task, int index) {
        return messageName(process, task, index);
    }

    private static String text(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (value == null) {
            return null;
        }
        String text = value.toString()
                           .trim();
        return text.isEmpty() ? null : text;
    }
}
