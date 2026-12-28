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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.EarlyMessages;
import org.flowable.bpmn.model.BoundaryEvent;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.ReceiveTask;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.persistence.entity.ExecutionEntityImpl;
import org.flowable.engine.impl.persistence.entity.ExecutionEntityManager;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.flowable.engine.impl.util.ProcessDefinitionUtil;
import org.flowable.variable.service.impl.persistence.entity.VariableInstanceEntity;

/**
 * A wait that waits once per row of a related entity - an intent's {@code forEach} on a
 * {@code kind: wait} step (issue #9891): a request to several parties, closed when enough of them
 * have answered.
 *
 * <p>
 * The step is a BPMN multi-instance subprocess like the one of {@link RowFlows}, with a receive
 * task in it that nothing but {@link #deliver} triggers. Its variables are those of a task asked
 * per row ({@link TaskRows}) and mean the same: {@code <step>Rows}, {@code __rows_<step>},
 * {@code __answers_<step>}, {@code <step>Decided} and {@code <step>Result}. Rows naming the same
 * party are one party, asked and counted once.
 *
 * <p>
 * An answer is recorded, counted against the rule and ends the party's wait in one transaction, and
 * the withdrawal of a deleted row is recorded in one. Each holds the row of the instance before it
 * reads anything of it, as every exclusive job of the instance does, so those that arrive together
 * wait for each other instead of failing: a repeat alone runs out of attempts when many do. Neither
 * moves the process on: that is left to an exclusive job of the instance, so an answer that is
 * repeated after all - a deletion of the instance takes the rows in another order - runs no step of
 * the process twice.
 *
 * <p>
 * Only the job of the party whose answer decided the step leaves it. The one of another party may
 * see that answer arrive halfway: leaving on it, it would remove what the answer has just changed,
 * fail and be repeated together with what follows the step. So the decision is kept in
 * {@code __over_<step>}, hidden from the other parties by a value of their own, and the end event
 * of the subprocess copies what its own party sees into {@code <step>Decided}.
 *
 * <p>
 * An answer reaching a running instance before the step does is kept for its party, as a message
 * for an ordinary wait is ({@link EarlyMessages}): the step counts it when it is entered, unless a
 * person completes a task before that. One that arrives once the step is over is an answer to what
 * the step asked, so it is not kept for the next time the process enters it - until a person has
 * completed a task after the step, which is when the process may ask anew.
 */
public final class RowWaits {

    /** Ends the name of the variable keeping the answers that arrived before the step, by party. */
    private static final String KEPT_SUFFIX = "#";

    /** Ends the name of the variable telling that the step has asked. */
    private static final String ASKED_SUFFIX = "!";

    private RowWaits() {}

    /**
     * Publishes the parties a step waits for, at its entry, and counts the answers kept for them. What
     * an earlier pass of the same step left is replaced.
     *
     * @param execution the execution of the delegate right before the step
     * @param step the step, as its variables are named
     * @param partyByRow what names the party of each row, by the row's id in order; null for a row that
     *        names none, which is a party of its own
     * @throws IllegalStateException when there are more rows than
     *         {@code DIRIGIBLE_BPM_FOR_EACH_MAX_ROWS} allows
     */
    public static void publish(DelegateExecution execution, String step, Map<? extends Number, String> partyByRow) {
        TaskRows.requireAllowed(execution, step, partyByRow.size());
        // An answer or a deletion that did not find the step waiting yet writes the instance as well, so
        // one of the two transactions fails and is repeated: neither is missed between here and the step.
        ProcessInstanceRows.hold(CommandContextUtil.getCommandContext(), execution.getProcessInstanceId());
        touch(((ExecutionEntity) execution).getProcessInstance());

        Map<String, Object> kept = namedValues(execution.getVariable(keptVariable(step)));
        List<List<String>> waiting = new ArrayList<>();
        List<List<String>> answered = new ArrayList<>();
        List<TaskRows.Answer> answers = new ArrayList<>();
        Map<String, Object> movedBy = Map.of();
        for (Map.Entry<String, List<String>> party : parties(partyByRow).entrySet()) {
            if (!kept.containsKey(party.getKey())) {
                waiting.add(party.getValue());
                continue;
            }
            answered.add(party.getValue());
            movedBy = namedValues(kept.get(party.getKey()));
            answers.add(answerOf(movedBy));
        }
        execution.removeVariable(keptVariable(step));
        execution.setVariable(askedVariable(step), Boolean.TRUE);

        int asked = waiting.size() + answered.size();
        boolean decided = !answers.isEmpty() && ruleOf(RowFlows.subProcessOf(execution, step)).isMet(answers, asked);
        List<Long> open = decided ? List.of()
                : waiting.stream()
                         .map(party -> Long.valueOf(party.get(0)))
                         .toList();
        RowFlows.publish(execution, step, open);
        // The parties still waiting come first: the engine numbers the executions by the open rows.
        List<List<String>> groups = new ArrayList<>(waiting);
        groups.addAll(answered);
        execution.setVariable(TaskRows.groupsVariable(step), joined(groups));
        execution.setVariable(TaskRows.answersVariable(step), TaskRows.toJson(answers));
        execution.setVariable(TaskRows.decidedVariable(step), decided);
        execution.setVariable(overVariable(step), decided);
        if (decided) {
            execution.setVariable(TaskRows.resultVariable(step), TaskRows.COMPLETE);
        }
        if (open.isEmpty()) {
            movedBy.forEach(execution::setVariable);
        }
    }

    /** The rows of each party, in the order of their first row. */
    private static Map<String, List<String>> parties(Map<? extends Number, String> partyByRow) {
        Map<String, List<String>> parties = new LinkedHashMap<>();
        partyByRow.forEach((row, party) -> parties.computeIfAbsent(party == null ? "row:" + row : partyKey(party), key -> new ArrayList<>())
                                                  .add(String.valueOf(row)));
        return parties;
    }

    private static String partyKey(String party) {
        return "party:" + party;
    }

    /**
     * Counts an answer: the party's wait ends, and the step with it when the rule is met or nobody is
     * left to wait for. A party that has answered, or a row the step does not ask, changes nothing.
     *
     * @param processInstanceId the process instance id
     * @param step the step, as its variables are named
     * @param party what names the party that answered, as published
     * @param rows the ids of its rows
     * @param movedBy who answered, as {@link BpmProviderFlowable#movedBy()} records them
     * @param commandContext the current command
     * @return true when the answer was counted; false also when it was kept for the step
     */
    static boolean deliver(String processInstanceId, String step, String party, List<String> rows, Map<String, Object> movedBy,
            CommandContext commandContext) {
        ExecutionEntity instance = heldInstance(processInstanceId, commandContext);
        if (instance.isSuspended()) {
            throw new FlowableException("Process instance [" + processInstanceId + "] is suspended");
        }
        List<ExecutionEntity> open = openRows(instance, step, commandContext);
        if (open.isEmpty()) {
            if (instance.getVariable(askedVariable(step)) == null) {
                touch(instance);
                Map<String, Object> kept = namedValues(instance.getVariable(keptVariable(step)));
                kept.put(partyKey(party), new HashMap<>(movedBy));
                instance.setVariable(keptVariable(step), kept);
            }
            return false;
        }
        VariableInstanceEntity variable = recordedAnswers(instance, step);
        List<List<String>> groups = groups(instance, step);
        Optional<ExecutionEntity> answering = rows.stream()
                                                  .map(row -> indexOf(groups, row))
                                                  .filter(index -> index >= 0)
                                                  .flatMap(index -> at(open, index).stream())
                                                  .findFirst();
        if (answering.isEmpty()) {
            return false;
        }
        List<TaskRows.Answer> answers = TaskRows.answers(variable.getValue());
        TaskRowsAnswers.record(instance, variable, step, answers, answerOf(movedBy));
        ExecutionEntity row = answering.get();
        boolean decided = ruleOf((SubProcess) row.getCurrentFlowElement()).isMet(answers, groups.size());
        if (decided) {
            instance.setVariable(TaskRows.resultVariable(step), TaskRows.COMPLETE);
            instance.setVariable(overVariable(step), Boolean.TRUE);
            endDeadline(instance, row.getCurrentFlowElement(), commandContext);
        }
        if (!decided) {
            row.setVariableLocal(overVariable(step), Boolean.FALSE);
        }
        if (decided || open.size() == 1) {
            movedBy.forEach(instance::setVariable);
        }
        ExecutionEntity wait = endReminders(row, "The party answered", commandContext);
        CommandContextUtil.getAgenda(commandContext)
                          .planTriggerExecutionOperation(wait);
        return true;
    }

    /**
     * Withdraws a deleted row. A party it was the only row of counts as not answered and is not waited
     * for any more; one with further rows is waited for through the next of them. An answer already
     * counted stays counted. The event of a deletion comes once, so a suspended instance takes it too
     * and the step goes on from it when the instance is resumed.
     *
     * @param processInstanceId the process instance id
     * @param step the step, as its variables are named
     * @param row the deleted row's id
     * @param commandContext the current command
     * @return true when the wait for a party ended
     */
    static boolean withdraw(String processInstanceId, String step, String row, CommandContext commandContext) {
        ExecutionEntity instance = heldInstance(processInstanceId, commandContext);
        List<ExecutionEntity> open = openRows(instance, step, commandContext);
        if (open.isEmpty()) {
            if (isAboutToWait(instance, step, commandContext)) {
                touch(instance);
            }
            return false;
        }
        VariableInstanceEntity variable = recordedAnswers(instance, step);
        List<List<String>> groups = groups(instance, step);
        int index = indexOf(groups, row);
        if (index < 0) {
            return false;
        }
        List<TaskRows.Answer> answers = TaskRows.answers(variable.getValue());
        List<String> party = groups.get(index);
        party.remove(row);
        instance.setVariable(TaskRows.groupsVariable(step), joined(groups));
        Optional<ExecutionEntity> waiting = at(open, index);
        if (waiting.isEmpty() || !party.isEmpty()) {
            variable.forceUpdate();
            waiting.filter(execution -> row.equals(String.valueOf(execution.getVariableLocal(step + RowFlows.ROW_SUFFIX))))
                   .ifPresent(execution -> {
                       endReminders(execution, "The row was deleted", commandContext);
                       execution.setVariableLocal(step + RowFlows.ROW_SUFFIX, party.get(0));
                   });
            return false;
        }
        TaskRowsAnswers.record(instance, variable, step, answers, new TaskRows.Answer(null, null, true));
        waiting.get()
               .setVariableLocal(overVariable(step), Boolean.FALSE);
        RowWithdrawalJobHandler.schedule(waiting.get(), commandContext);
        return true;
    }

    /**
     * Whether a variable of an instance marks a step that has asked and is not left yet. A person who
     * completes a task meanwhile - in a parallel branch, or as a reminder - does not make its answers
     * those of another round.
     *
     * @param execution an execution of the instance
     * @param variable the variable's name
     * @return true when the variable is the mark of a step under way
     */
    public static boolean isMarkOfStepUnderWay(DelegateExecution execution, String variable) {
        String prefix = EarlyMessages.variableName("");
        if (!variable.startsWith(prefix) || !variable.endsWith(ASKED_SUFFIX)) {
            return false;
        }
        String step = variable.substring(prefix.length(), variable.length() - ASKED_SUFFIX.length());
        return RowFlows.findSubProcess(ProcessDefinitionUtil.getProcess(execution.getProcessDefinitionId()), step)
                       .filter(subProcess -> CommandContextUtil.getExecutionEntityManager()
                                                               .findChildExecutionsByProcessInstanceId(execution.getProcessInstanceId())
                                                               .stream()
                                                               .anyMatch(running -> subProcess.equals(running.getCurrentFlowElement())))
                       .isPresent();
    }

    /**
     * Drops the deadline of a step that is decided: due before the job that leaves the step has run, it
     * would send the process the way of a step whose time was up.
     */
    private static void endDeadline(ExecutionEntity instance, FlowElement step, CommandContext commandContext) {
        ExecutionEntityManager executions = CommandContextUtil.getExecutionEntityManager(commandContext);
        executions(instance, commandContext).stream()
                                            .filter(execution -> execution.getCurrentFlowElement() instanceof BoundaryEvent boundary
                                                    && step.equals(boundary.getAttachedToRef()))
                                            .forEach(execution -> executions.deleteExecutionAndRelatedData(execution,
                                                    "Enough have answered", false));
    }

    /**
     * Drops what runs for the row beside its wait.
     *
     * @return the execution that waits
     */
    private static ExecutionEntity endReminders(ExecutionEntity row, String reason, CommandContext commandContext) {
        ExecutionEntityManager executions = CommandContextUtil.getExecutionEntityManager(commandContext);
        ExecutionEntity wait = executions.findChildExecutionsByParentExecutionId(row.getId())
                                         .stream()
                                         .filter(child -> child.getCurrentFlowElement() instanceof ReceiveTask)
                                         .findFirst()
                                         .orElseThrow(
                                                 () -> new IllegalStateException("Row execution [" + row.getId() + "] of process instance ["
                                                         + row.getProcessInstanceId() + "] does not wait for an answer"));
        List<String> kept = new ArrayList<>(executions.collectChildren(wait)
                                                      .stream()
                                                      .map(ExecutionEntity::getId)
                                                      .toList());
        kept.add(wait.getId());
        executions.deleteChildExecutions(row, kept, List.of(), reason, true, null);
        return wait;
    }

    /**
     * Whether the published parties, if any, are not visible yet: the publishing step is still running.
     */
    private static boolean isAboutToWait(ExecutionEntity instance, String step, CommandContext commandContext) {
        List<String> before = RowFlows.subProcessOf(instance, step)
                                      .getIncomingFlows()
                                      .stream()
                                      .map(SequenceFlow::getSourceRef)
                                      .toList();
        return executions(instance, commandContext).stream()
                                                   .anyMatch(execution -> before.contains(execution.getActivityId()));
    }

    /**
     * The execution of each party the step waits for; empty when the instance is not at the step, or
     * the step is decided and about to be left. The engine keeps the execution of a party that has
     * answered until the whole step ends, so it is the wait inside that tells them apart.
     */
    private static List<ExecutionEntity> openRows(ExecutionEntity instance, String step, CommandContext commandContext) {
        if (Boolean.TRUE.equals(instance.getVariable(overVariable(step)))) {
            return List.of();
        }
        SubProcess subProcess = RowFlows.subProcessOf(instance, step);
        List<ExecutionEntity> executions = executions(instance, commandContext);
        Set<String> waiting = executions.stream()
                                        .filter(execution -> execution.getCurrentFlowElement() instanceof ReceiveTask wait
                                                && subProcess.equals(wait.getSubProcess()))
                                        .map(ExecutionEntity::getParentId)
                                        .collect(Collectors.toSet());
        return executions.stream()
                         .filter(execution -> waiting.contains(execution.getId()))
                         .toList();
    }

    private static List<ExecutionEntity> executions(ExecutionEntity instance, CommandContext commandContext) {
        return CommandContextUtil.getExecutionEntityManager(commandContext)
                                 .findChildExecutionsByProcessInstanceId(instance.getId());
    }

    private static Optional<ExecutionEntity> at(List<ExecutionEntity> open, int index) {
        return open.stream()
                   .filter(execution -> Integer.valueOf(index)
                                               .equals(execution.getVariableLocal(TaskRows.LOOP_COUNTER)))
                   .findFirst();
    }

    /** The instance, read while its row is held, so nothing of it changes until the command ends. */
    private static ExecutionEntity heldInstance(String processInstanceId, CommandContext commandContext) {
        ProcessInstanceRows.hold(commandContext, processInstanceId);
        ExecutionEntity instance = CommandContextUtil.getExecutionEntityManager(commandContext)
                                                     .findById(processInstanceId);
        if (instance == null || instance.isEnded()) {
            throw new IllegalArgumentException("Process instance [" + processInstanceId + "] is not running");
        }
        return instance;
    }

    private static VariableInstanceEntity recordedAnswers(ExecutionEntity instance, String step) {
        if (instance.getVariableInstance(TaskRows.answersVariable(step)) instanceof VariableInstanceEntity recorded) {
            return recorded;
        }
        throw new FlowableException("The rows of step [" + step + "] of process instance [" + instance.getId() + "] were never published");
    }

    private static TaskRows.Rule ruleOf(SubProcess subProcess) {
        return TaskRows.Rule.parse(BpmProviderFlowable.property(subProcess, TaskRows.COMPLETE_WHEN_PROPERTY))
                            .orElseThrow(() -> new IllegalStateException(
                                    "Step [" + subProcess.getId() + "] waits per row, but says not when it is complete"));
    }

    private static List<List<String>> groups(ExecutionEntity instance, String step) {
        List<List<String>> groups = new ArrayList<>();
        if (instance.getVariable(TaskRows.groupsVariable(step)) instanceof List<?> published) {
            for (int i = 0; i < published.size(); i++) {
                groups.add(new ArrayList<>(TaskRows.groupAt(published, i)));
            }
        }
        return groups;
    }

    private static int indexOf(List<List<String>> groups, String row) {
        for (int i = 0; i < groups.size(); i++) {
            if (groups.get(i)
                      .contains(row)) {
                return i;
            }
        }
        return -1;
    }

    private static List<String> joined(List<List<String>> groups) {
        return groups.stream()
                     .map(group -> String.join(",", group))
                     .toList();
    }

    /** Moves the instance's revision, so a transaction that read it before fails and is repeated. */
    private static void touch(ExecutionEntity instance) {
        ((ExecutionEntityImpl) instance).forceUpdate();
    }

    /** Whether the step is decided, as the generated end event of a party reads it. */
    private static String overVariable(String step) {
        return "__over_" + step;
    }

    private static String keptVariable(String step) {
        return EarlyMessages.variableName(step + KEPT_SUFFIX);
    }

    /** Named as a kept message, so that a task a person completes after the step clears it as well. */
    private static String askedVariable(String step) {
        return EarlyMessages.variableName(step + ASKED_SUFFIX);
    }

    private static TaskRows.Answer answerOf(Map<String, Object> movedBy) {
        Object by = movedBy.get(BpmProviderFlowable.LAST_COMPLETED_BY);
        return new TaskRows.Answer(by == null ? null : by.toString(), null, false);
    }

    private static Map<String, Object> namedValues(Object variable) {
        Map<String, Object> values = new HashMap<>();
        if (variable instanceof Map<?, ?> stored) {
            stored.forEach((name, value) -> values.put(String.valueOf(name), value));
        }
        return values;
    }
}
