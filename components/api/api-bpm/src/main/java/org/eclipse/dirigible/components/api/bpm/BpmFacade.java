/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.api.bpm;

import java.util.Collection;
import java.util.Map;
import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.base.tenant.TenantConfigurationScope;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.BpmProviderFlowable;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.ProcessVariables;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService;
import org.flowable.common.engine.impl.cfg.TransactionContext;
import org.flowable.common.engine.impl.cfg.TransactionState;
import org.flowable.common.engine.impl.context.Context;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The Class BpmFacade.
 */
@Component
public class BpmFacade implements InitializingBean {

    /** The bpm facade. */
    private static BpmFacade INSTANCE;

    private final BpmProviderFlowable bpmProviderFlowable;

    private final BpmService bpmService;

    private final TenantContext tenantContext;

    private final ObjectProvider<TenantConfigurationScope> tenantConfigurationScope;

    @Autowired
    BpmFacade(BpmProviderFlowable bpmProviderFlowable, BpmService bpmService, TenantContext tenantContext,
            ObjectProvider<TenantConfigurationScope> tenantConfigurationScope) {
        this.bpmProviderFlowable = bpmProviderFlowable;
        this.bpmService = bpmService;
        this.tenantContext = tenantContext;
        this.tenantConfigurationScope = tenantConfigurationScope;
    }

    /**
     * After properties set.
     */
    @Override
    public void afterPropertiesSet() {
        INSTANCE = this;
    }

    /**
     * BPM Engine.
     *
     * @return the BPM engine object
     */
    public static BpmProviderFlowable getEngine() {
        return BpmFacade.get()
                        .getBpmProviderFlowable();
    }

    /**
     * Gets the instance.
     *
     * @return the database facade
     */
    public static BpmFacade get() {
        return INSTANCE;
    }

    public BpmProviderFlowable getBpmProviderFlowable() {
        return bpmProviderFlowable;
    }

    /**
     * Deploy a BPMN process available in the registry or in the class-path.
     *
     * @param location the BPMN resource location
     * @return the deployment id
     */
    public static String deployProcess(String location) {
        return BpmFacade.get()
                        .getBpmProviderFlowable()
                        .deployProcess(location);
    }

    /**
     * Undeploy a BPMN process and all its dependencies.
     *
     * @param deploymentId the BPMN process definition deployment id
     */
    public static void undeployProcess(String deploymentId) {
        BpmFacade.get()
                 .getBpmProviderFlowable()
                 .undeployProcess(deploymentId);
    }

    /**
     * Starts a BPMN process by its key and initial parameters.
     *
     * @param key the BPMN id of the process
     * @param businessKey the business key of the process
     * @param parameters the serialized in JSON process initial parameters
     * @return the process instance id
     */
    public static String startProcess(String key, String businessKey, String parameters) {
        return BpmFacade.get()
                        .getBpmProviderFlowable()
                        .startProcess(key, businessKey, parameters);
    }

    /**
     * Sets the process instance name.
     *
     * @param processInstanceId the process instance id
     * @param name the name
     */
    public static void setProcessInstanceName(String processInstanceId, String name) {
        BpmFacade.get()
                 .getBpmProviderFlowable()
                 .setProcessInstanceName(processInstanceId, name);
    }

    /**
     * Updates the business key.
     *
     * @param processInstanceId the process instance id
     * @param businessKey the business key
     */
    public static void updateBusinessKey(String processInstanceId, String businessKey) {
        BpmFacade.get()
                 .getBpmProviderFlowable()
                 .updateBusinessKey(processInstanceId, businessKey);
    }

    /**
     * Updates the business status.
     *
     * @param processInstanceId the process instance id
     * @param businessStatus the business status
     */
    public static void updateBusinessStatus(String processInstanceId, String businessStatus) {
        BpmFacade.get()
                 .getBpmProviderFlowable()
                 .updateBusinessStatus(processInstanceId, businessStatus);
    }

    /**
     * Delete a BPMN process by its id.
     *
     * @param id the id
     * @param reason the reason for deletion
     */
    public static void deleteProcess(String id, String reason) {
        BpmFacade.get()
                 .getBpmProviderFlowable()
                 .deleteProcess(id, reason);
    }

    /**
     * Whether a process instance is still running in the current tenant - it exists in the runtime (not
     * only in history) and has not ended. A blank, unknown or already-completed instance id is simply
     * not running: this is a question, never an error.
     *
     * @param processInstanceId the process instance id
     * @return true when the instance is live
     */
    public static boolean isProcessRunning(String processInstanceId) {
        if (processInstanceId == null || processInstanceId.isBlank()) {
            return false;
        }
        return BpmFacade.get()
                        .getBpmProviderFlowable()
                        .getProcessInstance(processInstanceId) != null;
    }

    /**
     * Get a variable in the process execution context.
     *
     * @param processInstanceId the process instance id
     * @param variableName the variable name
     * @return the value
     */
    /**
     * Whether the engine knows the instance at all - running, or finished and in the history. A blank
     * id is unknown. With the history level at {@code none} a finished instance cannot be told from a
     * lost one, so an instance that is not running is assumed finished.
     *
     * @param processInstanceId the instance id
     * @return true when the instance is running or recorded in the history
     */
    public static boolean isProcessKnown(String processInstanceId) {
        if (processInstanceId == null || processInstanceId.isBlank()) {
            return false;
        }
        return BpmFacade.get()
                        .getBpmProviderFlowable()
                        .isProcessInstanceKnown(processInstanceId);
    }

    /**
     * Whether the instance ran to its end - finished by the flow, not cancelled. A blank id has not.
     * With the history level at {@code none} an instance that is not running is assumed completed.
     *
     * @param processInstanceId the instance id
     * @return true when the instance completed
     */
    public static boolean isProcessCompleted(String processInstanceId) {
        if (processInstanceId == null || processInstanceId.isBlank()) {
            return false;
        }
        return BpmFacade.get()
                        .getBpmProviderFlowable()
                        .isProcessInstanceCompleted(processInstanceId);
    }

    public static Object getVariable(String processInstanceId, String variableName) {
        return BpmFacade.get()
                        .getBpmProviderFlowable()
                        .getVariable(processInstanceId, variableName);
    }

    public static Map<String, Object> getVariables(String processInstanceId) {
        return BpmFacade.get()
                        .getBpmProviderFlowable()
                        .getVariables(processInstanceId);
    }

    /**
     * Set a variable in the process execution context.
     *
     * @param processInstanceId the process instance id
     * @param variableName the variable name
     * @param value the value object
     */
    public static void setVariable(String processInstanceId, String variableName, Object value) {
        BpmFacade.get()
                 .getBpmProviderFlowable()
                 .setVariable(processInstanceId, variableName, value);
    }

    /**
     * Remove a variable from the process execution context.
     *
     * @param processInstanceId the process instance id
     * @param variableName the variable name
     */
    public static void removeVariable(String processInstanceId, String variableName) {
        BpmFacade.get()
                 .getBpmProviderFlowable()
                 .removeVariable(processInstanceId, variableName);
    }

    /**
     * Run an action after the current Flowable command's transaction COMMITS - i.e. after the whole
     * synchronous BPMN execution chain the caller is part of (the current service task and every
     * service task that follows it up to the next wait state) has completed. The canonical use is
     * publishing an event about a workflow transition: an asynchronous consumer that re-loads the
     * entity on receive is then guaranteed to observe every write the chain performed, instead of
     * racing the steps that run milliseconds after the publisher. Outside a Flowable command (no
     * transaction context) the action runs immediately.
     *
     * <p>
     * The action runs in the tenant scope that was current when it was registered, with that tenant's
     * configuration overrides (#8550): a step on the async executor has closed its tenant scope by the
     * time its job's transaction commits, and an unscoped action published into the default tenant.
     * Registered with no tenant scope current, it runs as it is.
     *
     * <p>
     * It also acts for the user, in the language, of the moment it was registered (#9889): the step's
     * {@link OriginatingUser} binding closes with the step, so an event published on commit named
     * nobody and what its listeners wrote was attributed to {@code guest}. Registered with no user
     * known, it names none.
     *
     * @param action the action to run on commit
     */
    public static void executeAfterCommit(Runnable action) {
        TransactionContext transactionContext = Context.getTransactionContext();
        if (transactionContext != null) {
            Runnable attributedAction = asCurrentUser(action);
            Runnable scopedAction = INSTANCE == null ? attributedAction : INSTANCE.inCurrentTenantScope(attributedAction);
            transactionContext.addTransactionListener(TransactionState.COMMITTED, commandContext -> scopedAction.run());
        } else {
            action.run();
        }
    }

    /**
     * The action bound to the user the thread acts for now and to their language, to run later on
     * whatever thread commits.
     */
    private static Runnable asCurrentUser(Runnable action) {
        String user = UserFacade.findName()
                                .orElse(null);
        String language = UserFacade.findLanguage()
                                    .orElse(null);
        return () -> {
            try (OriginatingUser.Binding actingUser = OriginatingUser.bind(user, language)) {
                action.run();
            }
        };
    }

    /**
     * The action bound to the tenant scope current now, to run later on whatever thread commits.
     */
    Runnable inCurrentTenantScope(Runnable action) {
        if (tenantContext.isNotInitialized()) {
            return action;
        }
        String tenantId = tenantContext.getCurrentTenant()
                                       .getId();
        return () -> tenantContext.execute(tenantId, () -> {
            TenantConfigurationScope scope = tenantConfigurationScope.getIfAvailable();
            if (scope == null) {
                action.run();
            } else {
                scope.executeWithTenantOverrides(() -> {
                    action.run();
                    return null;
                });
            }
            return null;
        });
    }

    /**
     * Get all the tasks.
     *
     * @return the list of tasks
     */
    public static String getTasks() {
        return BpmFacade.get()
                        .getBpmProviderFlowable()
                        .getTaskService()
                        .getTasks();
    }

    /**
     * Get task's variable.
     *
     * @param taskId the task id
     * @param variableName the variable name
     * @return the task's variables
     */
    public static Object getTaskVariable(String taskId, String variableName) {
        return BpmFacade.get()
                        .getBpmProviderFlowable()
                        .getTaskService()
                        .getTaskVariable(taskId, variableName);
    }

    /**
     * Get all the task's variables.
     *
     * @param taskId the task id
     * @return the task's variables
     */
    public static Map<String, Object> getTaskVariables(String taskId) {
        return BpmFacade.get()
                        .getBpmProviderFlowable()
                        .getTaskService()
                        .getTaskVariables(taskId);
    }

    /**
     * Set task's variable.
     *
     * @param taskId the task id
     * @param variableName the variable name
     * @param variable the variable
     */
    public static void setTaskVariable(String taskId, String variableName, Object variable) {
        BpmFacade.get()
                 .getBpmProviderFlowable()
                 .getTaskService()
                 .setTaskVariable(taskId, variableName, variable);
    }

    /**
     * Set the task's variables.
     *
     * @param taskId the task id
     * @param variables the variables
     */
    public static void setTaskVariables(String taskId, Map<String, Object> variables) {
        BpmFacade.get()
                 .getBpmProviderFlowable()
                 .getTaskService()
                 .setTaskVariables(taskId, variables);
    }

    /**
     * Complete the task with variables, under the rules and with the records of a completion in the
     * Inbox (issue #9691): a separated or unclaimed claim-required task is refused, a variable the task
     * may not write is dropped, and the completer is recorded.
     *
     * @param taskId the task id
     * @param variables serialized as JSON string
     */
    public static void completeTask(String taskId, String variables) {
        BpmFacade.get().bpmService.completeTask(taskId, ProcessVariables.fromJson(variables));
    }

    /**
     * Correlates a message to the process instance: continues the message event, or the receive task,
     * that waits for it.
     *
     * @param processInstanceId the process instance id
     * @param messageName the name of the message
     * @param variables the variables to be passed with the message vent
     */
    public static void correlateMessageEvent(String processInstanceId, String messageName, Map<String, Object> variables) {
        BpmFacade.get()
                 .getBpmProviderFlowable()
                 .correlateMessageEvent(processInstanceId, messageName, variables);
    }

    /**
     * Delivers a message to the instance's catch event, or keeps it for that catch event when the
     * instance is running but has not reached it yet.
     *
     * @param processInstanceId the process instance id
     * @param messageName the message name
     * @throws IllegalArgumentException if the instance is not running in the current tenant
     */
    public static void deliverMessageEvent(String processInstanceId, String messageName) {
        BpmFacade.get()
                 .getBpmProviderFlowable()
                 .deliverMessageEvent(processInstanceId, messageName);
    }

    /**
     * Withdraws a deleted row from a user task the instance asks once per row.
     *
     * @param processInstanceId the process instance id
     * @param step the user task's id in the process
     * @param rowId the deleted row's id
     * @return true when the task of that row ended
     * @throws IllegalArgumentException if the instance is not running in the current tenant
     */
    public static boolean withdrawTaskRow(String processInstanceId, String step, Object rowId) {
        return BpmFacade.get()
                        .getBpmProviderFlowable()
                        .withdrawTaskRow(processInstanceId, step, rowId);
    }

    /**
     * Ends the flow the instance runs for a deleted row.
     *
     * @param processInstanceId the process instance id
     * @param step the step running a flow per row, as its variables are named
     * @param rowId the deleted row's id
     * @return true when the row has a flow to end
     * @throws IllegalArgumentException if the instance is not running in the current tenant
     */
    public static boolean withdrawRowFlow(String processInstanceId, String step, Object rowId) {
        return BpmFacade.get()
                        .getBpmProviderFlowable()
                        .withdrawRowFlow(processInstanceId, step, rowId);
    }

    /**
     * Counts an answer to a step the instance waits at once per row, or keeps it for that step when the
     * instance is running but has not reached it.
     *
     * @param processInstanceId the process instance id
     * @param step the step waiting per row, as its variables are named
     * @param party what names the party that answered, as the rows were published
     * @param rowIds the ids of the rows naming it
     * @return true when the answer was counted
     * @throws IllegalArgumentException if the instance is not running in the current tenant
     */
    public static boolean deliverRowAnswer(String processInstanceId, String step, String party, Collection<?> rowIds) {
        return BpmFacade.get()
                        .getBpmProviderFlowable()
                        .deliverRowAnswer(processInstanceId, step, party, rowIds);
    }
}
