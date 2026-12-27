/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.delegate;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.apache.commons.lang3.StringUtils;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.ReceiveTask;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.common.engine.impl.db.DbSqlSession;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.impl.cmd.TriggerCmd;
import org.flowable.engine.impl.jobexecutor.AsyncContinuationJobHandler;
import org.flowable.engine.impl.jobexecutor.AsyncLeaveJobHandler;
import org.flowable.engine.impl.jobexecutor.AsyncTriggerJobHandler;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.flowable.engine.impl.util.ProcessDefinitionUtil;
import org.flowable.job.service.JobServiceConfiguration;
import org.flowable.job.service.impl.persistence.entity.AbstractRuntimeJobEntity;

/**
 * Lets a receive task take the message it names (#9904).
 *
 * <p>
 * The engine does nothing with the {@code messageRef} of a receive task: it sets up no
 * subscription, so a message finds nobody waiting, and the task is continued only by a trigger on
 * its execution. Here the message finds the task by that attribute, which the model keeps, and
 * triggers it with the message's variables, as the message would continue a catch event.
 */
public final class ReceiveTaskMessages {

    private static final String MESSAGE_REF = "messageRef";

    private static final String EXECUTION_TABLE = "ACT_RU_EXECUTION";

    /** The jobs of an execution that has not reached the wait of its task yet, or has left it. */
    private static final Set<String> NOT_WAITING =
            Set.of(AsyncContinuationJobHandler.TYPE, AsyncTriggerJobHandler.TYPE, AsyncLeaveJobHandler.TYPE);

    private ReceiveTaskMessages() {}

    /**
     * Continues the receive task of an instance that waits for a message. Runs in an engine command. Of
     * several instances of a multi-instance task the oldest is continued: one message, one of them.
     *
     * @param commandContext the command
     * @param processInstanceId the process instance
     * @param messageName the message name
     * @param variables the variables that come with the message
     * @return whether a receive task was waiting for the message
     * @throws FlowableException if the instance is suspended, or several receive tasks of it wait for
     *         the message
     */
    public static boolean receive(CommandContext commandContext, String processInstanceId, String messageName,
            Map<String, Object> variables) {
        List<ExecutionEntity> waiting = CommandContextUtil.getExecutionEntityManager(commandContext)
                                                          .findChildExecutionsByProcessInstanceId(processInstanceId)
                                                          .stream()
                                                          .filter(execution -> isWaiting(commandContext, execution, messageName))
                                                          .sorted(Comparator.comparing(ExecutionEntity::getStartTime)
                                                                            .thenComparing(ExecutionEntity::getId))
                                                          .toList();
        if (waiting.isEmpty()) {
            return false;
        }
        List<String> tasks = waiting.stream()
                                    .map(ExecutionEntity::getActivityId)
                                    .distinct()
                                    .toList();
        if (tasks.size() > 1) {
            throw new FlowableException("Process instance with id [" + processInstanceId + "] waits for the message [" + messageName
                    + "] at several receive tasks " + tasks + " - it cannot be told which one the message is for");
        }
        continueWith(commandContext, waiting.get(0), messageName, variables);
        return true;
    }

    /**
     * Continues one execution, if it still waits for a message at a receive task.
     *
     * @param commandContext the command
     * @param executionId the execution
     * @param messageName the message name
     * @param variables the variables that come with the message
     * @return whether the execution was waiting for the message
     */
    static boolean receiveAt(CommandContext commandContext, String executionId, String messageName, Map<String, Object> variables) {
        ExecutionEntity execution = CommandContextUtil.getExecutionEntityManager(commandContext)
                                                      .findById(executionId);
        if (execution == null || !isWaiting(commandContext, execution, messageName)) {
            return false;
        }
        continueWith(commandContext, execution, messageName, variables);
        return true;
    }

    /**
     * The name of the message a receive task waits for, resolved as the engine resolves that of a catch
     * event: the name of the message element the reference is the id of, or the reference itself.
     *
     * @param task the receive task
     * @param model the model the task is in
     * @return the name, empty for a task that names no message
     */
    static Optional<String> messageNameOf(ReceiveTask task, BpmnModel model) {
        String reference = task.getAttributeValue(null, MESSAGE_REF);
        if (StringUtils.isEmpty(reference)) {
            return Optional.empty();
        }
        String namespace = reference.contains(":") ? model.getNamespace(StringUtils.substringBefore(reference, ":")) : null;
        if (namespace != null) {
            String local = StringUtils.substringAfter(reference, ":");
            reference = namespace.equalsIgnoreCase(model.getTargetNamespace()) ? local : namespace + ":" + local;
        }
        return Optional.ofNullable(model.containsMessageId(reference) ? model.getMessage(reference)
                                                                             .getName()
                : reference);
    }

    private static boolean isWaiting(CommandContext commandContext, ExecutionEntity execution, String messageName) {
        return !execution.isEnded() && !execution.isMultiInstanceRoot() && execution.getCurrentFlowElement() instanceof ReceiveTask task
                && messageNameOf(task, ProcessDefinitionUtil.getBpmnModel(execution.getProcessDefinitionId())).filter(messageName::equals)
                                                                                                              .isPresent()
                && jobsOf(commandContext, execution).noneMatch(job -> NOT_WAITING.contains(job.getJobHandlerType()))
                && hasReached(commandContext, execution);
    }

    /**
     * Whether the execution has entered its task. The engine notes that for every activity, in the
     * transaction that enters it. The active flag of the execution does not tell: the engine clears it
     * when any job of the execution fails, such as the delivery of an early message, and the task waits
     * nevertheless.
     */
    private static boolean hasReached(CommandContext commandContext, ExecutionEntity execution) {
        return CommandContextUtil.getActivityInstanceEntityManager(commandContext)
                                 .findUnfinishedActivityInstance(execution) != null;
    }

    private static Stream<? extends AbstractRuntimeJobEntity> jobsOf(CommandContext commandContext, ExecutionEntity execution) {
        JobServiceConfiguration jobs = CommandContextUtil.getProcessEngineConfiguration(commandContext)
                                                         .getJobServiceConfiguration();
        return Stream.of(jobs.getJobEntityManager()
                             .findJobsByExecutionId(execution.getId()),
                jobs.getTimerJobEntityManager()
                    .findJobsByExecutionId(execution.getId()),
                jobs.getSuspendedJobEntityManager()
                    .findJobsByExecutionId(execution.getId()),
                jobs.getDeadLetterJobEntityManager()
                    .findJobsByExecutionId(execution.getId()))
                     .flatMap(Collection::stream);
    }

    private static void continueWith(CommandContext commandContext, ExecutionEntity execution, String messageName,
            Map<String, Object> variables) {
        if (execution.isSuspended()) {
            throw new FlowableException("Cannot receive message [" + messageName + "] for a suspended " + execution);
        }
        lock(commandContext, execution);
        new TriggerCmd(execution.getId(), variables).execute(commandContext);
    }

    /**
     * Takes the row lock of the execution before the process moves on. The engine writes nothing until
     * its command ends, so of two messages at once both would run the steps after the task and only
     * then one of them would fail; with the lock the second waits, and fails before it runs any (as
     * {@code TaskCompletionLock} does for a user task).
     */
    private static void lock(CommandContext commandContext, ExecutionEntity execution) {
        if (execution.isInserted()) {
            return;
        }
        DbSqlSession session = commandContext.getSession(DbSqlSession.class);
        String table = session.getDbSqlSessionFactory()
                              .getDatabaseTablePrefix()
                + EXECUTION_TABLE;
        Connection connection = session.getSqlSession()
                                       .getConnection();
        int locked;
        try (PreparedStatement statement = connection.prepareStatement("UPDATE " + table + " SET REV_ = REV_ WHERE ID_ = ? AND REV_ = ?")) {
            statement.setString(1, execution.getId());
            statement.setInt(2, execution.getRevision());
            locked = statement.executeUpdate();
        } catch (SQLException e) {
            throw new FlowableException("Could not lock " + execution + " for its message", e);
        }
        if (locked == 0) {
            throw new FlowableOptimisticLockingException(
                    execution + " was continued or changed by another transaction concurrently - this message runs none of its steps");
        }
    }
}
