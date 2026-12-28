/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.flowable.bpmn.model.MultiInstanceLoopCharacteristics;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.bpmn.model.UserTask;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.impl.util.ProcessDefinitionUtil;
import org.springframework.stereotype.Component;

/**
 * The state of a flow run once per row of a related entity - an intent's {@code kind: forEach} step
 * (issue #9891).
 *
 * <p>
 * The step is a BPMN multi-instance subprocess, one execution per row. Every delegate finds its
 * record through process variables (the key, the locators the Inbox reads), so a row's flow works
 * on the row because its execution carries those variables <b>itself</b>, over the document's of
 * the same name. The same holds for everything a step of the chain writes: the engine sets a
 * variable where the name is already declared and otherwise on the process instance, where the rows
 * would overwrite each other - so {@link #enter} declares every such name on the row's execution
 * first.
 *
 * <p>
 * What the process sees of the step after it is kept on the instance:
 * <ul>
 * <li>{@code <step>Rows} - the ids of the rows, the multi-instance collection;</li>
 * <li>{@code <step>Result} - {@link TaskRows#COMPLETE} when at least one row went through its flow,
 * {@link TaskRows#EXHAUSTED} when none did (no rows, or all of them deleted meanwhile);</li>
 * <li>{@code __completer_<task>:<task id>} - who completed a user task of the chain, one variable
 * per completion, so rows answered at the same moment do not wait for each other; read by the tasks
 * after the step that are kept separate from it.</li>
 * </ul>
 *
 * <p>
 * Every token of a row's flow ends in an exclusive job - the last step of the row's own way, bound
 * to {@link #completed}, the end event a timeout's chain leads to beside it, or the
 * {@link RowWithdrawalJobHandler} of a deleted row - so the engine ends the rows of one instance
 * one after another: two rows ending at the same moment would otherwise count each other as still
 * running. Who completed a task is recorded when it is completed, not here: a row may be deleted
 * afterwards, and a timeout's chain never comes past {@link #completed}.
 */
@Component(RowFlows.BEAN_NAME)
public class RowFlows {

    /** The bean name the generated BPMN uses. */
    public static final String BEAN_NAME = "RowFlows";

    /** What the element variable of the subprocess, the row's id, is called after the step's name. */
    static final String ROW_SUFFIX = "Row";

    /** The variables every row's flow keeps for itself, whatever its steps are. */
    private static final List<String> OWN_VARIABLES = List.of("action", "__errorMessage");

    /** The acting user of the last completion: a row starts with the document's and keeps its own. */
    private static final List<String> INHERITED_VARIABLES =
            List.of(BpmProviderFlowable.LAST_COMPLETED_BY, BpmProviderFlowable.LAST_COMPLETED_LANGUAGE);

    /**
     * Publishes the rows a step runs its flow for, at its entry. What an earlier pass of the same step
     * left is replaced.
     *
     * @param execution the execution of the delegate right before the step
     * @param step the step, as its variables are named
     * @param rows the ids of the rows, in order
     * @throws IllegalStateException when there are more rows than
     *         {@code DIRIGIBLE_BPM_FOR_EACH_MAX_ROWS} allows
     */
    public static void publish(DelegateExecution execution, String step, Collection<? extends Number> rows) {
        TaskRows.requireAllowed(execution, step, rows.size());
        execution.setVariable(TaskRows.rowsVariable(step), rows.stream()
                                                               .map(String::valueOf)
                                                               .toList());
        execution.setVariable(TaskRows.resultVariable(step), TaskRows.EXHAUSTED);
        for (UserTask task : userTasks(subProcessOf(execution, step))) {
            execution.getVariableNames()
                     .stream()
                     .filter(name -> name.startsWith(completerVariable(task.getId(), "")))
                     .toList()
                     .forEach(execution::removeVariable);
        }
    }

    /** The variable of the process instance naming who completed one task of a row's flow. */
    static String completerVariable(String step, String taskId) {
        return "__completer_" + step + ":" + taskId;
    }

    /** Whether the user task belongs to a flow run once per row, not to an ordinary subprocess. */
    static boolean isInFlow(UserTask task) {
        MultiInstanceLoopCharacteristics rows = task.getSubProcess() == null ? null
                : task.getSubProcess()
                      .getLoopCharacteristics();
        // The generator's own names: the row <step>Row of the rows <step>Rows.
        return rows != null && rows.getElementVariable() != null && rows.getElementVariable()
                                                                        .endsWith(ROW_SUFFIX)
                && ("${" + rows.getElementVariable() + "s}").equals(rows.getInputDataItem());
    }

    /**
     * The id of the row whose flow the execution belongs to.
     *
     * @param execution an execution inside the step
     * @param step the step, as its variables are named
     * @return the id
     */
    public static Long rowOf(DelegateExecution execution, String step) {
        return Long.valueOf(String.valueOf(execution.getVariable(step + ROW_SUFFIX)));
    }

    /**
     * Makes the row's flow work on the row: its execution gets the variables naming the record, and
     * declares every name a step of the chain may write, so none of them is written to the process
     * instance the other rows share.
     *
     * @param execution the execution of the first delegate of the row's flow
     * @param record the variables naming the row, over the document's of the same name; a null value
     *        hides the document's
     * @param written the further names the chain's steps write
     */
    public static void enter(DelegateExecution execution, Map<String, ?> record, Collection<String> written) {
        DelegateExecution row = execution.getParent();
        List<String> declared = new ArrayList<>(written);
        declared.addAll(OWN_VARIABLES);
        for (UserTask task : userTasks(execution.getCurrentFlowElement()
                                                .getSubProcess())) {
            declared.add(BpmProviderFlowable.COMPLETED_BY_PREFIX + task.getId());
            declared.addAll(BpmProviderFlowable.writesOf(task));
        }
        INHERITED_VARIABLES.forEach(name -> row.setVariableLocal(name, execution.getVariable(name)));
        declared.forEach(name -> row.setVariableLocal(name, null));
        record.forEach(row::setVariableLocal);
    }

    /**
     * Ends the flow of a row that went through it. Safe to repeat, as the job carrying it may be: it
     * writes to the process instance alone, inside the transaction that ends the row.
     *
     * @param execution the execution reaching the end of the row's flow
     * @param step the step, as its variables are named
     */
    public void completed(DelegateExecution execution, String step) {
        execution.setVariable(TaskRows.resultVariable(step), TaskRows.COMPLETE);
    }

    /** Whether a variable of the instance is the collection of rows of some step. */
    static boolean isRowsVariable(String name) {
        return !name.startsWith("__") && name.endsWith(TaskRows.rowsVariable(""));
    }

    static SubProcess subProcessOf(DelegateExecution execution, String step) {
        Process process = ProcessDefinitionUtil.getProcess(execution.getProcessDefinitionId());
        return findSubProcess(process, step).orElseThrow(
                () -> new IllegalStateException("Process [" + process.getId() + "] runs no flow per row for step [" + step + "]"));
    }

    /**
     * The subprocess a step runs once per row, found by the element variable it hands each row; empty
     * for a definition deployed before the step existed or was given its name.
     */
    static Optional<SubProcess> findSubProcess(Process process, String step) {
        return process.findFlowElementsOfType(SubProcess.class, true)
                      .stream()
                      .filter(subProcess -> subProcess.getLoopCharacteristics() != null
                              && (step + ROW_SUFFIX).equals(subProcess.getLoopCharacteristics()
                                                                      .getElementVariable()))
                      .findFirst();
    }

    private static List<UserTask> userTasks(SubProcess subProcess) {
        return subProcess.getFlowElements()
                         .stream()
                         .filter(UserTask.class::isInstance)
                         .map(UserTask.class::cast)
                         .toList();
    }
}
