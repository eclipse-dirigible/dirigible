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
import org.eclipse.dirigible.components.intent.model.RelationIntent;
import org.eclipse.dirigible.components.intent.model.StepIntent;

/**
 * A wait that waits <b>once per row</b> of an entity related to the trigger record (#9891) - a
 * request to several parties, closed when enough of them have answered or the time is up:
 *
 * <pre>
 * - name: quotes
 *   kind: wait
 *   args:
 *     forEach: InvitedSupplier
 *     onCreate: Quote
 *     via: Request
 *     match: { Supplier: Supplier }
 *     completeWhen: { count: 3 }
 *     timeout: { after: P3D, then: remind }
 *     expire: { until: answerBy, then: close }
 *     next: close
 * </pre>
 *
 * The rows are the ones whose only to-one relation to the trigger entity points at the record;
 * {@code via} is the EVENT entity's, as on an ordinary wait. {@code match} says which rows an event
 * answers for: each pair compares a member of the event record with one of the row, and rows naming
 * the same party are one party. The step becomes a BPMN multi-instance subprocess with a receive
 * task in it, which the generated listener ends through the platform; how the step ended is the
 * process variable {@code <step>Result}: {@code complete} or {@code exhausted}.
 *
 * <p>
 * The steps a {@code timeout} leads to run per row like those of a {@code kind: forEach} step, and
 * are its chain in every respect ({@link RowFlowSupport}).
 */
public final class RowWaitSupport {

    /** The arg pairing the members of the event record with those of the row it answers for. */
    public static final String MATCH = "match";

    /** The arg saying which of the events answer. */
    public static final String WHEN = "when";

    /** The arg running a chain of steps for a row that has not answered in time. */
    public static final String TIMEOUT = "timeout";

    private RowWaitSupport() {}

    /**
     * One pair of a {@code match}.
     *
     * @param eventProperty the event record's property
     * @param rowProperty the row's property
     */
    public record Match(String eventProperty, String rowProperty) {
    }

    /**
     * One wait per row to generate the rows delegate and the two listeners of.
     *
     * @param event the event that answers, read as an ordinary wait's
     * @param eventRecord the entity the event is on
     * @param when which of the events answer - a comparison, a list of them, or null for all
     * @param variablePrefix what the step's variables are named after
     * @param rowsHandler the delegate reading the rows
     * @param deletedHandler the listener withdrawing a deleted row
     * @param owner the trigger entity
     * @param rowEntity the entity whose rows are waited for
     * @param relation the row's relation to the trigger record
     * @param matches the pairs that name the party
     */
    public record RowWait(ProcessWaitSupport.Wait event, EntityIntent eventRecord, Object when, String variablePrefix, String rowsHandler,
            String deletedHandler, EntityIntent owner, EntityIntent rowEntity, RelationIntent relation, List<Match> matches) {
    }

    /**
     * Whether the step waits once per row.
     *
     * @param step the step
     * @return true for a {@code wait} declaring {@code forEach}
     */
    public static boolean isRowWait(StepIntent step) {
        return "wait".equals(step.getKind()) && TaskForEachSupport.text(step, TaskForEachSupport.FOR_EACH) != null;
    }

    /**
     * The first of the steps run for a row that has not answered in time.
     *
     * @param step the step
     * @return the step's name, or null when it declares no {@code timeout}
     */
    public static String reminder(StepIntent step) {
        String then = ProcessTimerSupport.timerAttribute(step, TIMEOUT, "then");
        return then == null || then.isBlank() ? null : then.trim();
    }

    /**
     * Every wait per row in the model. One that does not resolve is skipped: the parser has already
     * named it.
     *
     * @param model the intent
     * @return the waits, in declaration order
     */
    public static List<RowWait> rowWaits(IntentModel model) {
        List<RowWait> rowWaits = new ArrayList<>();
        Map<String, EntityIntent> byName = IntentEntities.byName(model);
        for (ProcessWaitSupport.Wait wait : ProcessWaitSupport.waits(model, RowWaitSupport::isRowWait)) {
            StepIntent step = step(model, wait);
            EntityIntent owner = byName.get(wait.parentEntity());
            EntityIntent rows = RowFlowSupport.rowEntity(step, byName);
            List<RelationIntent> back = rows == null ? List.of() : TaskForEachSupport.backReferences(step, rows, owner.getName());
            if (back.size() != 1) {
                continue;
            }
            rowWaits.add(new RowWait(wait, byName.get(wait.eventEntity()), step.getArgs()
                                                                               .get(WHEN),
                    TaskForEachSupport.variablePrefix(wait.step()), TaskForEachSupport.rowsHandler(wait.process(), wait.step()),
                    wait.className() + "RowDeleted", owner, rows, back.get(0), matches(step)));
        }
        return rowWaits;
    }

    private static List<Match> matches(StepIntent step) {
        List<Match> matches = new ArrayList<>();
        if (step.getArgs()
                .get(MATCH) instanceof Map<?, ?> match) {
            match.forEach((event, row) -> matches.add(new Match(IntentNaming.pascalCase(String.valueOf(event)
                                                                                              .trim()),
                    IntentNaming.pascalCase(String.valueOf(row)
                                                  .trim()))));
        }
        return matches;
    }

    private static StepIntent step(IntentModel model, ProcessWaitSupport.Wait wait) {
        return model.getProcesses()
                    .stream()
                    .filter(process -> wait.process()
                                           .equals(process.getName()))
                    .map((ProcessIntent process) -> StepEventSupport.step(process, wait.step()))
                    .findFirst()
                    .orElseThrow();
    }
}
