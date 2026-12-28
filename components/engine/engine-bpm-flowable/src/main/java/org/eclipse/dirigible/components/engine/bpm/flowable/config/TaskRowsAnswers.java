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

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.flowable.bpmn.model.UserTask;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.common.engine.api.delegate.event.FlowableEngineEventType;
import org.flowable.common.engine.api.delegate.event.FlowableEntityEvent;
import org.flowable.common.engine.api.delegate.event.FlowableEvent;
import org.flowable.common.engine.api.delegate.event.FlowableEventListener;
import org.flowable.common.engine.impl.AbstractEngineConfiguration;
import org.flowable.common.engine.impl.context.Context;
import org.flowable.common.engine.impl.db.DbSqlSession;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.flowable.engine.impl.util.ProcessDefinitionUtil;
import org.flowable.task.service.impl.persistence.entity.TaskEntity;
import org.flowable.variable.api.persistence.entity.VariableInstance;
import org.flowable.variable.service.impl.persistence.entity.VariableInstanceEntity;

/**
 * Counts the answers of a user task asked once per row ({@link TaskRows}) and decides its result
 * (issue #9891), on each task's {@code TASK_COMPLETED} event - after the task's own complete
 * listeners, so an answer whose rows turned out to be gone is not counted, and before the engine
 * evaluates the multi-instance completion condition over {@code <step>Decided}. A task of a flow
 * run per row ({@link RowFlows}) has nothing to decide, so it shares nothing with those of other
 * rows: who completed it is a variable of its own, known whatever becomes of the row afterwards.
 *
 * <p>
 * Two people answering at the same moment each read the answers without the other's. The engine
 * tells them apart only when it writes, after the steps that follow ran - so with one answer left
 * both would run them. The answers' row is therefore locked first, in the way
 * {@link TaskCompletionLock} locks the task's: the second one waits for the first to commit, finds
 * the row changed and fails before anything of its own ran; {@code BpmService} then repeats it
 * against the new state. This listener runs BEFORE that lock: the first one deletes the tasks that
 * remain when it decides the step, which would deadlock with a waiting one that already holds its
 * own task's row.
 */
final class TaskRowsAnswers implements FlowableEventListener {

    private static final String VARIABLE_TABLE = "ACT_RU_VARIABLE";

    /**
     * Registers the listener on an engine configuration, before the listeners already registered for a
     * completion.
     *
     * @param configuration the engine configuration, before the engine is built
     */
    static void register(AbstractEngineConfiguration configuration) {
        Map<String, List<FlowableEventListener>> typed =
                configuration.getTypedEventListeners() == null ? new HashMap<>() : new HashMap<>(configuration.getTypedEventListeners());
        List<FlowableEventListener> listeners = new ArrayList<>();
        listeners.add(new TaskRowsAnswers());
        listeners.addAll(typed.getOrDefault(FlowableEngineEventType.TASK_COMPLETED.name(), List.of()));
        typed.put(FlowableEngineEventType.TASK_COMPLETED.name(), listeners);
        configuration.setTypedEventListeners(typed);
    }

    @Override
    public void onEvent(FlowableEvent event) {
        if (!(event instanceof FlowableEntityEvent entityEvent)
                || !(entityEvent.getEntity() instanceof TaskEntity task) || task.getProcessDefinitionId() == null
                || !(ProcessDefinitionUtil.getProcess(task.getProcessDefinitionId())
                                          .getFlowElement(task.getTaskDefinitionKey(), true) instanceof UserTask userTask)) {
            return;
        }
        Optional<String> declared = BpmProviderFlowable.property(userTask, TaskRows.ROWS_PROPERTY);
        ExecutionEntity instance = CommandContextUtil.getExecutionEntityManager()
                                                     .findById(task.getProcessInstanceId());
        if (declared.isEmpty()) {
            String completer = RowFlows.isInFlow(userTask) ? answeredBy(task) : null;
            if (completer != null) {
                instance.setVariable(RowFlows.completerVariable(userTask.getId(), task.getId()), completer);
            }
            return;
        }
        String step = declared.get();
        VariableInstance recorded = instance.getVariableInstance(TaskRows.answersVariable(step));
        if (!(recorded instanceof VariableInstanceEntity variable)) {
            throw new FlowableException("Task [" + task.getId() + "] is asked per row, but its rows were never published");
        }
        lock(task, variable);
        List<TaskRows.Answer> answers = TaskRows.answers(variable.getValue());
        boolean withdrawn = TaskRows.isWithdrawn(task) || TaskRows.group(task, step)
                                                                  .isEmpty();
        Object action = withdrawn ? null : task.getVariable("action");
        record(instance, variable, step, answers,
                new TaskRows.Answer(withdrawn ? null : answeredBy(task), action == null ? null : action.toString(), withdrawn));

        int asked = instance.getVariable(TaskRows.rowsVariable(step)) instanceof List<?> rows ? rows.size() : 0;
        String result = null;
        if (isMet(userTask, TaskRows.FAIL_WHEN_PROPERTY, answers, asked)) {
            result = TaskRows.FAILED;
        } else if (isMet(userTask, TaskRows.COMPLETE_WHEN_PROPERTY, answers, asked)) {
            result = TaskRows.COMPLETE;
        }
        if (result != null) {
            instance.setVariable(TaskRows.resultVariable(step), result);
            instance.setVariable(TaskRows.decidedVariable(step), Boolean.TRUE);
        }
    }

    /**
     * Records one more answer.
     *
     * @param instance the process instance
     * @param variable the recorded answers; of two transactions that write them one fails
     * @param step the step, as its variables are named
     * @param answers the answers read from the variable, which the new one is added to
     * @param answer the new answer
     */
    static void record(ExecutionEntity instance, VariableInstanceEntity variable, String step, List<TaskRows.Answer> answers,
            TaskRows.Answer answer) {
        answers.add(answer);
        instance.setVariable(TaskRows.answersVariable(step), TaskRows.toJson(answers));
        // The revision moves with every answer, whatever the engine finds changed in the value.
        variable.forceUpdate();
    }

    private static boolean isMet(UserTask userTask, String property, List<TaskRows.Answer> answers, int asked) {
        return TaskRows.Rule.parse(BpmProviderFlowable.property(userTask, property))
                            .map(rule -> rule.isMet(answers, asked))
                            .orElse(false);
    }

    /** The user the platform recorded for the completion, else the task's assignee. */
    private static String answeredBy(TaskEntity task) {
        Object recorded = task.getVariable(BpmProviderFlowable.COMPLETED_BY_PREFIX + task.getTaskDefinitionKey());
        return recorded instanceof String user && !user.isBlank() ? user : task.getAssignee();
    }

    private static void lock(TaskEntity task, VariableInstanceEntity variable) {
        CommandContext commandContext = Context.getCommandContext();
        if (commandContext == null || variable.isInserted()) {
            return;
        }
        DbSqlSession session = commandContext.getSession(DbSqlSession.class);
        String table = session.getDbSqlSessionFactory()
                              .getDatabaseTablePrefix()
                + VARIABLE_TABLE;
        Connection connection = session.getSqlSession()
                                       .getConnection();
        int locked;
        try (PreparedStatement statement = connection.prepareStatement("UPDATE " + table + " SET REV_ = REV_ WHERE ID_ = ? AND REV_ = ?")) {
            statement.setString(1, variable.getId());
            statement.setInt(2, variable.getRevision());
            locked = statement.executeUpdate();
        } catch (SQLException e) {
            throw new FlowableException("Could not lock the answers of task [" + task.getId() + "] for its completion", e);
        }
        if (locked == 0) {
            throw new FlowableOptimisticLockingException(
                    "Task [" + task.getId() + "] was answered while another answer of the same step was being recorded");
        }
    }

    /** The failure must reach the command, so that it rolls back before the next step runs. */
    @Override
    public boolean isFailOnException() {
        return true;
    }

    @Override
    public boolean isFireOnTransactionLifecycleEvent() {
        return false;
    }

    @Override
    public String getOnTransaction() {
        return null;
    }
}
