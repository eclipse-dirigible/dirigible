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

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.commons.io.IOUtils;
import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.components.base.context.LoginIdentity;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.BpmProvider;
import org.eclipse.dirigible.components.engine.bpm.flowable.TaskService;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.EarlyMessages;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.ReceiveTaskMessages;
import org.eclipse.dirigible.components.engine.bpm.flowable.delegate.StepSkip;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.ActivityStatusData;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.ProcessLabelKeys;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.flowable.bpmn.model.AdhocSubProcess;
import org.flowable.bpmn.model.CallActivity;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.Process;
import org.flowable.bpmn.model.SubProcess;
import org.flowable.bpmn.model.UserTask;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.common.engine.api.FlowableOptimisticLockingException;
import org.flowable.common.engine.impl.history.HistoryLevel;
import org.flowable.common.engine.impl.interceptor.Command;
import org.flowable.common.engine.impl.interceptor.CommandContext;
import org.flowable.engine.ManagementService;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.ProcessEngineConfiguration;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.history.HistoricProcessInstance;
import org.flowable.engine.history.HistoricProcessInstanceQuery;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.flowable.engine.repository.Deployment;
import org.flowable.engine.repository.ProcessDefinition;
import org.flowable.engine.repository.ProcessDefinitionQuery;
import org.flowable.engine.runtime.Execution;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.engine.runtime.ProcessInstanceQuery;
import org.flowable.image.ProcessDiagramGenerator;
import org.flowable.job.api.DeadLetterJobQuery;
import org.flowable.job.api.Job;
import org.flowable.task.api.Task;
import org.flowable.variable.api.history.HistoricVariableInstance;
import org.flowable.variable.api.persistence.entity.VariableInstance;
import org.flowable.variable.api.runtime.VariableInstanceQuery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The Class BpmProviderFlowable. NOTE! - all methods in the class should be tenant aware
 */
@Component
public class BpmProviderFlowable implements BpmProvider {

    /** The Constant EXTENSION_BPMN20_XML. */
    private static final String EXTENSION_BPMN20_XML = "bpmn20.xml";

    /** The extension element carrying a process' declarations, and the task-label-catalog one. */
    private static final String TASK_LABEL_CATALOG_ELEMENT = "property";
    private static final String TASK_LABEL_CATALOG_PROPERTY = "taskLabelCatalog";
    /**
     * The property of a generated step that only prepares the steps after it, which need it to have
     * run.
     */
    private static final String STEP_REQUIRED_PROPERTY = "stepRequired";
    /** The user-task property listing the actions its form completes the task with. */
    private static final String TASK_ACTIONS_PROPERTY = "taskActions";
    /**
     * How often a message is delivered again when keeping it lost to a transaction moving the instance
     * - one per asynchronous step the instance can run through before it parks.
     */
    private static final int MESSAGE_DELIVERY_ATTEMPTS = 5;
    /** The user-task property listing the variables a completion may write besides its action. */
    private static final String TASK_WRITES_PROPERTY = "taskWrites";
    /** The user-task property listing the tasks of the same instance whose completer it keeps out. */
    private static final String TASK_SEPARATE_FROM_PROPERTY = "taskSeparateFrom";
    /**
     * The user-task property carrying the English sentence a task generated before #8734 tells the user
     * it keeps out - read only when the task names no {@link #TASK_SEPARATION_DOCUMENT_TEXT_PROPERTY}.
     */
    private static final String TASK_SEPARATION_MESSAGE_PROPERTY = "taskSeparationMessage";
    /**
     * The user-task property naming the catalog key of the label of the document the task is about,
     * {@code <project>:<model>-model.t.<key>}, so a separation refusal names it in the user's language
     * - absent when another model owns the document.
     */
    private static final String TASK_SEPARATION_DOCUMENT_PROPERTY = "taskSeparationDocument";
    /** The user-task property carrying that label in the default language. */
    private static final String TASK_SEPARATION_DOCUMENT_TEXT_PROPERTY = "taskSeparationDocumentText";
    /**
     * The user-task property listing, in the order of its {@code taskActions}, the catalog keys of the
     * labels its form's buttons show for them.
     */
    private static final String TASK_ACTION_LABEL_KEYS_PROPERTY = "taskActionLabelKeys";
    /** The user-task property listing those labels in the default language, in the same order. */
    private static final String TASK_ACTION_LABELS_PROPERTY = "taskActionLabels";
    /**
     * The user-task property marking a task whose claim moves its record, so it completes only claimed.
     */
    private static final String TASK_CLAIM_REQUIRED_PROPERTY = "taskClaimRequired";

    /**
     * The process variable a completion through {@code BpmService} records its user in, followed by the
     * completed task's definition key - what {@link #getSeparation} reads (issue #8111).
     */
    public static final String COMPLETED_BY_PREFIX = "__completedBy_";

    /**
     * The process variable holding the latest user who moved the process: who completed a task through
     * {@code BpmService}, whichever task it was, or whose write resumed it with a message (issue
     * #9695). It is the user the steps that follow act for, on the job executor too (issue #8690).
     */
    public static final String LAST_COMPLETED_BY = "__lastCompletedBy";

    /**
     * The process variable holding the language of {@link #LAST_COMPLETED_BY}, recorded with it: the
     * language the steps that follow resolve their messages and read multilingual rows in (issue
     * #8776).
     */
    public static final String LAST_COMPLETED_LANGUAGE = "__lastCompletedLanguage";

    /**
     * The process variable a start records its user in: the user the steps before the first completed
     * task act for, on the job executor too (issue #9147).
     */
    public static final String STARTED_BY = "__startedBy";

    /**
     * The process variable a start records its user's language in, beside {@link #STARTED_BY}: the
     * language of the steps before the first completed task (issue #9147).
     */
    public static final String STARTED_LANGUAGE = "__startedLanguage";

    /**
     * The reserved {@code taskSeparateFrom} name for the record's owner, kept out of a task even when
     * no task before it was theirs (issue #8560).
     */
    private static final String SEPARATE_FROM_PERSONAL = "personal";

    /** The process variable a trigger seeds with the identity value of the record's owner. */
    private static final String PERSONAL_USER_VARIABLE = "__personalUser";

    /** The Constant LOGGER. */
    private static final Logger LOGGER = LoggerFactory.getLogger(BpmProviderFlowable.class);

    /**
     * The process variable a generated trigger seeds with the key of the record the process runs for.
     */
    static final String RECORD_ID_VARIABLE = "__entityId";

    /** The controller URL of the record a generated trigger starts an instance for. */
    static final String ENTITY_URL_VARIABLE = "__entityUrl";

    /**
     * How often a change of a process instance - its delete (issue #8108), its suspension (issue #9688)
     * - that lost to a concurrent transaction is attempted in all.
     */
    static final int CONCURRENT_TRANSACTION_ATTEMPTS = 10;

    /** The pause before the second attempt; every further attempt waits that much longer. */
    static final long CONCURRENT_TRANSACTION_PAUSE_MILLIS = 50;

    /** The SQL states of a transaction the database rolled back to break a deadlock. */
    private static final Set<String> DEADLOCK_SQL_STATES = Set.of("40001", "40P01");

    /** The repository. */
    private final IRepository repository;
    private final TenantContext tenantContext;
    private final FlowableArtefactsValidator flowableArtefactsValidator;
    /** The process engine. */
    private final ProcessEngine processEngine;

    public BpmProviderFlowable(IRepository repository, TenantContext tenantContext, FlowableArtefactsValidator flowableArtefactsValidator,
            ProcessEngine processEngine) {
        this.repository = repository;
        this.tenantContext = tenantContext;
        this.flowableArtefactsValidator = flowableArtefactsValidator;
        this.processEngine = processEngine;
    }

    /**
     * Deploy process.
     *
     * @param location the location
     * @return the string
     */
    public String deployProcess(String location) {
        LOGGER.debug("Deploying a BPMN process from location: [{}]", location);
        RepositoryService repositoryService = processEngine.getRepositoryService();
        Deployment deployment;
        if (!location.startsWith(IRepositoryStructure.SEPARATOR))
            location = IRepositoryStructure.SEPARATOR + location;
        String repositoryPath = IRepositoryStructure.PATH_REGISTRY_PUBLIC + location;
        if (getRepository().hasResource(repositoryPath)) {
            IResource resource = getRepository().getResource(repositoryPath);
            deployment = repositoryService.createDeployment()
                                          .tenantId(getTenantId())
                                          .addBytes(location + EXTENSION_BPMN20_XML, resource.getContent())
                                          .deploy();
        } else {
            try (InputStream in = BpmProviderFlowable.class.getResourceAsStream("/META-INF/dirigible" + location)) {
                if (in != null) {
                    try {
                        byte[] bytes = IOUtils.toByteArray(in);
                        deployment = repositoryService.createDeployment()
                                                      .addBytes(location + EXTENSION_BPMN20_XML, bytes)
                                                      .deploy();
                    } catch (IOException e) {
                        throw new IllegalArgumentException(e);
                    }
                } else {
                    throw new IllegalArgumentException("No BPMN resource found at location: " + location);
                }
            } catch (IOException e) {
                throw new IllegalArgumentException("Error closing the BPMN resource at location: " + location, e);
            }
        }
        LOGGER.info("Process deployed with deployment id: [{}] and process key: [{}]", deployment.getId(), deployment.getKey());
        LOGGER.debug("Done deploying a BPMN process from location: [{}]", location);
        return deployment.getId();
    }

    /**
     * Gets the repository.
     *
     * @return the repository
     */
    public IRepository getRepository() {
        return repository;
    }

    /**
     * Gets the process engine.
     *
     * @return the process engine
     */

    private String getTenantId() {
        Tenant currentTenant = tenantContext.getCurrentTenant();
        LOGGER.debug("Current tenant is [{}]", currentTenant);
        return currentTenant.getId();
    }

    /**
     * Undeploys a process explicitly - the SDK's {@code Deployer.undeployProcess}. The deployment is
     * removed only when none of its definitions has a running instance: a running instance is work in
     * flight (an approval someone is in the middle of), and an undeploy that destroyed it would do so
     * silently. The history of the finished instances is kept.
     *
     * @param deploymentId the deployment id
     * @throws IllegalStateException when a definition of the deployment still has running instances
     */
    public void undeployProcess(String deploymentId) {
        flowableArtefactsValidator.validateDeployment(deploymentId);

        List<ProcessInstance> running = runningInstancesOf(deploymentId);
        if (!running.isEmpty()) {
            throw new IllegalStateException("Deployment [" + deploymentId + "] still has " + running.size()
                    + " running process instance(s) " + idsOf(running) + " - complete or cancel them before undeploying");
        }
        deleteDeploymentKeepingHistory(deploymentId, "undeployed");
    }

    /**
     * Takes a deployment out of service without destroying the work in flight (#7597). A deployment
     * none of whose definitions has a running instance is deleted, its history kept. One that still has
     * running instances stays - its definitions are suspended, so no NEW instance starts from it while
     * the running ones complete, and the next retire of the same key removes it once they have. Never a
     * cascade: a {@code .bpmn} that disappears for a synchronization cycle (a container replacement, a
     * module upgrade) must not take a month of approvals with it.
     *
     * @param deploymentId the deployment id
     * @return true when the deployment was deleted, false when it was kept suspended
     */
    public boolean retireDeployment(String deploymentId) {
        List<ProcessInstance> running = runningInstancesOf(deploymentId);
        if (running.isEmpty()) {
            deleteDeploymentKeepingHistory(deploymentId, "retired");
            return true;
        }
        RepositoryService repositoryService = processEngine.getRepositoryService();
        List<ProcessDefinition> definitions = repositoryService.createProcessDefinitionQuery()
                                                               .deploymentId(deploymentId)
                                                               .list();
        for (ProcessDefinition definition : definitions) {
            if (!definition.isSuspended()) {
                repositoryService.suspendProcessDefinitionById(definition.getId());
            }
            LOGGER.warn(
                    "Process definition [{}] version [{}] of deployment [{}] in tenant [{}] still has [{}] running instance(s) {} - kept and suspended instead of deleted; no new instance starts from it and it is removed once they complete",
                    definition.getKey(), definition.getVersion(), deploymentId, definition.getTenantId(), running.size(), idsOf(running));
        }
        return false;
    }

    /**
     * Whether a retire left this deployment behind suspended for its running instances - what the
     * synchronizer sweeps when the artefact comes back and once those instances have ended.
     *
     * @param deploymentId the deployment id
     * @return true when a definition of the deployment is suspended
     */
    public boolean isDeploymentRetired(String deploymentId) {
        return processEngine.getRepositoryService()
                            .createProcessDefinitionQuery()
                            .deploymentId(deploymentId)
                            .suspended()
                            .count() > 0;
    }

    private List<ProcessInstance> runningInstancesOf(String deploymentId) {
        return processEngine.getRuntimeService()
                            .createProcessInstanceQuery()
                            .deploymentId(deploymentId)
                            .list();
    }

    /** Non-cascading: the runtime has nothing left under it, and the history stays for the audit. */
    private void deleteDeploymentKeepingHistory(String deploymentId, String reason) {
        RepositoryService repositoryService = processEngine.getRepositoryService();
        List<ProcessDefinition> definitions = repositoryService.createProcessDefinitionQuery()
                                                               .deploymentId(deploymentId)
                                                               .list();
        repositoryService.deleteDeployment(deploymentId, false);
        for (ProcessDefinition definition : definitions) {
            LOGGER.info(
                    "Deleted process definition [{}] version [{}] of deployment [{}] in tenant [{}] ({}) - no running instances, history kept",
                    definition.getKey(), definition.getVersion(), deploymentId, definition.getTenantId(), reason);
        }
    }

    private static List<String> idsOf(List<ProcessInstance> instances) {
        return instances.stream()
                        .map(ProcessInstance::getId)
                        .toList();
    }

    /**
     * Start process.
     *
     * @param key the key
     * @param businessKey the business key
     * @param parameters the parameters
     * @return the process instance id
     */
    public String startProcess(String key, String businessKey, String parameters) {
        return startProcess(key, businessKey, ProcessVariables.fromJson(parameters));
    }

    public String startProcess(String key, String businessKey, Map<String, Object> variables) {
        LOGGER.info("Starting a BPMN process by key: [{}]", key);
        RuntimeService runtimeService = processEngine.getRuntimeService();
        try {
            ProcessInstance processInstance =
                    runtimeService.startProcessInstanceByKeyAndTenantId(key, businessKey, withStarter(variables), getTenantId());
            LOGGER.info("Started process instance with id [{}], key [{}] for tenant [{}]", processInstance.getId(), key,
                    processInstance.getTenantId());
            return processInstance.getId();
        } catch (Exception e) {
            LOGGER.error("Failed to start process with key [{}]", key, e);
            return null;
        }
    }

    /**
     * The start's variables with its user and their language ({@link #STARTED_BY},
     * {@link #STARTED_LANGUAGE}), when a user is known; a start by nobody (a timer, a seed) records
     * neither.
     */
    private static Map<String, Object> withStarter(Map<String, Object> variables) {
        Optional<String> user = UserFacade.findName();
        if (user.isEmpty()) {
            return variables;
        }
        Map<String, Object> started = variables == null ? new HashMap<>() : new HashMap<>(variables);
        started.put(STARTED_BY, user.get());
        started.put(STARTED_LANGUAGE, UserFacade.findLanguage()
                                                .orElse(null));
        return started;
    }

    /**
     * Sets the process instance name.
     *
     * @param processInstanceId the process instance id
     * @param name the name
     */
    public void setProcessInstanceName(String processInstanceId, String name) {
        flowableArtefactsValidator.validateExecutionId(processInstanceId);

        RuntimeService runtimeService = processEngine.getRuntimeService();
        runtimeService.setProcessInstanceName(processInstanceId, name);
    }

    /**
     * Updates the business key.
     *
     * @param processInstanceId the process instance id
     * @param businessKey the business key
     */
    public void updateBusinessKey(String processInstanceId, String businessKey) {
        flowableArtefactsValidator.validateExecutionId(processInstanceId);

        RuntimeService runtimeService = processEngine.getRuntimeService();
        runtimeService.updateBusinessKey(processInstanceId, businessKey);
    }

    /**
     * Updates the business status.
     *
     * @param processInstanceId the process instance id
     * @param businessStatus the business status
     */
    public void updateBusinessStatus(String processInstanceId, String businessStatus) {
        flowableArtefactsValidator.validateExecutionId(processInstanceId);

        RuntimeService runtimeService = processEngine.getRuntimeService();
        runtimeService.updateBusinessStatus(processInstanceId, businessStatus);
    }

    /**
     * Deletes (cancels) a running process instance.
     * <p>
     * A delete that loses to a transaction moving the instance on - a task being completed at the same
     * moment - is retried against the instance's new state until it is gone (issue #8108). Without
     * that, the one attempt failed, the completion committed, and the next task was handed out for a
     * record whose delete was supposed to have retired the flow. The loss surfaces as Flowable's lost
     * optimistic lock where the database serializes the two (H2), and as a deadlock the database broke
     * by rolling the delete back where it does not (PostgreSQL, issue #8463) - both are retried.
     *
     * @param processInstanceId the processInstanceId
     * @param reason the reason
     */
    public void deleteProcess(String processInstanceId, String reason) {
        flowableArtefactsValidator.validateProcessInstanceId(processInstanceId);

        ProcessInstance instance = getProcessInstance(processInstanceId);
        // Said before the delete, independent of the history level: with history off this line is
        // the only trace the instance ever leaves (#7598).
        LOGGER.info("Deleting process instance [{}] of definition [{}] in tenant [{}], reason [{}]", processInstanceId,
                instance == null ? null : instance.getProcessDefinitionKey(), instance == null ? null : instance.getTenantId(), reason);
        for (int attempt = 1;; attempt++) {
            try {
                processEngine.getRuntimeService()
                             .deleteProcessInstance(processInstanceId, reason);
                LOGGER.info("Deleted process instance [{}], reason [{}]", processInstanceId, reason);
                return;
            } catch (RuntimeException e) {
                if (!isLostToConcurrentTransaction(e)) {
                    LOGGER.error("Failed to delete process with processInstanceId [{}], reason [{}]", processInstanceId, reason, e);
                    return;
                }
                if (getProcessInstance(processInstanceId) == null) {
                    LOGGER.info("Process instance [{}] ended while it was being deleted, reason [{}]", processInstanceId, reason, e);
                    return;
                }
                if (attempt == CONCURRENT_TRANSACTION_ATTEMPTS || !pauseBeforeRetry(attempt)) {
                    LOGGER.error("Failed to delete process with processInstanceId [{}] in {} attempts, reason [{}]", processInstanceId,
                            attempt, reason, e);
                    return;
                }
                LOGGER.debug("Process instance [{}] was moved on by another transaction while it was being deleted - retrying",
                        processInstanceId, e);
            }
        }
    }

    /**
     * Whether a change of an instance failed because a concurrent transaction on the same instance won:
     * Flowable's lost optimistic lock, or the database rolling the change back to break a deadlock -
     * SQLSTATE {@code 40001} (H2, and the standard's serialization failure, which MySQL and SQL Server
     * report a deadlock as) or PostgreSQL's {@code 40P01}. A lock-wait timeout is not one: repeating it
     * would only double the wait.
     *
     * @param failure the failure of the change
     * @return true when the change is worth repeating against the instance's new state
     */
    static boolean isLostToConcurrentTransaction(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (cause instanceof FlowableOptimisticLockingException
                    || (cause instanceof SQLException sql && DEADLOCK_SQL_STATES.contains(sql.getSQLState()))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Waits a little longer on every attempt, so the transaction that won the lock can commit.
     *
     * @param attempt the attempt that just failed
     * @return false when the thread was interrupted - no further attempt is made
     */
    static boolean pauseBeforeRetry(int attempt) {
        try {
            Thread.sleep(CONCURRENT_TRANSACTION_PAUSE_MILLIS * attempt);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread()
                  .interrupt();
            return false;
        }
    }

    public TaskService getTaskService() {
        FlowableArtefactsValidator validator = new FlowableArtefactsValidator(processEngine, tenantContext);

        return new TaskServiceImpl(processEngine.getTaskService(), processEngine.getRuntimeService(), tenantContext, validator);
    }

    /**
     * Gets the variable.
     *
     * @param executionId the execution id
     * @param variableName the variable name
     * @return the variable
     */
    public Object getVariable(String executionId, String variableName) {
        flowableArtefactsValidator.validateExecutionId(executionId);

        RuntimeService runtimeService = processEngine.getRuntimeService();
        return runtimeService.getVariable(executionId, variableName);
    }

    public Map<String, Object> getVariables(String executionId) {
        flowableArtefactsValidator.validateExecutionId(executionId);

        RuntimeService runtimeService = processEngine.getRuntimeService();
        return runtimeService.getVariables(executionId);
    }

    /**
     * Sets the variable.
     *
     * @param executionId the execution id
     * @param variableName the variable name
     * @param value the value
     */
    public void setVariable(String executionId, String variableName, Object value) {
        flowableArtefactsValidator.validateExecutionId(executionId);

        RuntimeService runtimeService = processEngine.getRuntimeService();
        runtimeService.setVariable(executionId, variableName, value);
    }

    /**
     * Removes the variable.
     *
     * @param executionId the execution id
     * @param variableName the variable name
     */
    public void removeVariable(String executionId, String variableName) {
        flowableArtefactsValidator.validateExecutionId(executionId);

        RuntimeService runtimeService = processEngine.getRuntimeService();
        runtimeService.removeVariable(executionId, variableName);
    }

    /**
     * Correlates a message event to the process instance.
     *
     * An instance that is not subscribed to the message is the expected miss for the fail-soft glue
     * that drives waits and aborts - it is reported by its own type, like an instance that has already
     * ended, so a caller can tell it apart from a real fault (a database or Flowable failure, the wrong
     * tenant scope, a mis-generated message name) instead of meeting a NullPointerException.
     *
     * <p>
     * A receive task that names the message ({@code messageRef}) takes it as a catch event does
     * (#9904): see {@link ReceiveTaskMessages}. A subscription is asked first.
     *
     * <p>
     * The message records who resumed the process ({@link #movedBy()}, issue #9695), so the steps that
     * follow - an asynchronous one, a timer, a retry - act for that user, in their language, and not
     * for whoever completed the last task before the wait. It records no {@link #COMPLETED_BY_PREFIX}
     * completer: a write that wakes a wait or ends a task completes no task, and a separation check
     * must not count it as one.
     *
     * @param processInstanceId the process instance id
     * @param messageName the name of the event
     * @param variables the variables to be passed with the event
     * @throws IllegalArgumentException if the instance does not exist in the current tenant, or is not
     *         waiting on a message with this name
     */
    public void correlateMessageEvent(String processInstanceId, String messageName, Map<String, Object> variables) {
        flowableArtefactsValidator.validateProcessInstanceId(processInstanceId);

        RuntimeService runtimeService = processEngine.getRuntimeService();

        Execution execution = runtimeService.createExecutionQuery()
                                            .messageEventSubscriptionName(messageName)
                                            .processInstanceId(processInstanceId)
                                            .executionTenantId(getTenantId())
                                            .singleResult();

        Map<String, Object> received = new HashMap<>();
        if (variables != null) {
            received.putAll(variables);
        }
        received.putAll(movedBy());
        if (execution == null) {
            // A receive task has no subscription: it is found by the message it names (#9904).
            boolean taken = processEngine.getManagementService()
                                         .executeCommand(
                                                 command -> ReceiveTaskMessages.receive(command, processInstanceId, messageName, received));
            if (!taken) {
                throw new IllegalArgumentException("Process instance with id [" + processInstanceId
                        + "] is not waiting on a message event with name [" + messageName + "]");
            }
            return;
        }
        runtimeService.messageEventReceived(messageName, execution.getId(), received);
    }

    /**
     * The user on the thread and their language, as the variables a message that moves the process
     * records ({@link #LAST_COMPLETED_BY}, {@link #LAST_COMPLETED_LANGUAGE}) - the same pair, from the
     * same source, a completion records. Empty without a user (a job, the platform): the previous actor
     * stays.
     *
     * @return the variables, empty without a user
     */
    public static Map<String, Object> movedBy() {
        Optional<String> user = UserFacade.findName();
        if (user.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> movedBy = new HashMap<>();
        movedBy.put(LAST_COMPLETED_BY, user.get());
        movedBy.put(LAST_COMPLETED_LANGUAGE, UserFacade.findLanguage()
                                                       .orElse(null));
        return movedBy;
    }

    /**
     * Delivers a message to the instance's catch event, or keeps it for that catch event when the
     * instance is running but has not reached it yet (dirigible #8106).
     *
     * A catch event subscribes only when the process reaches it, so a message arriving while the
     * process still runs the steps before it used to be lost, and the instance then parked on a wait
     * whose event had already happened. Kept, it is delivered once the catch event is armed - provided
     * that catch event carries the {@link EarlyMessages} listeners, and no user task completes first
     * (what arrived before a person acted is not an answer to what the process asks after it).
     *
     * @param processInstanceId the process instance id
     * @param messageName the message name the catch event subscribes to
     * @throws IllegalArgumentException if the instance is not running in the current tenant
     */
    public void deliverMessageEvent(String processInstanceId, String messageName) {
        for (int attempt = 1;; attempt++) {
            try {
                correlateMessageEvent(processInstanceId, messageName, Map.of());
                return;
            } catch (IllegalArgumentException notParked) {
                if (getProcessInstance(processInstanceId) == null) {
                    throw notParked;
                }
            }
            try {
                keepMessageEvent(processInstanceId, messageName);
                break;
            } catch (FlowableOptimisticLockingException moved) {
                // Keeping the message writes the instance, so it waited for the transaction moving the
                // instance at that moment - an asynchronous step holds it until it commits - and lost
                // to it. That transaction may well have parked the instance on the catch event: look
                // again.
                if (attempt == MESSAGE_DELIVERY_ATTEMPTS) {
                    throw moved;
                }
                LOGGER.debug("Process instance [{}] moved while message [{}] was being kept for it - delivering again", processInstanceId,
                        messageName, moved);
            }
        }
        // The catch event may have been armed between the miss above and the keep, and the check it
        // schedules may have read the instance before the keep committed - so try once more.
        try {
            correlateMessageEvent(processInstanceId, messageName, Map.of());
        } catch (IllegalArgumentException stillNotParked) {
            LOGGER.debug("Process instance [{}] is still not parked on message [{}] - its catch event delivers it when armed",
                    processInstanceId, messageName, stillNotParked);
        }
    }

    private void keepMessageEvent(String processInstanceId, String messageName) {
        try {
            // The marker carries who sent the message, so its later delivery records them (issue #9695).
            Map<String, Object> movedBy = movedBy();
            processEngine.getRuntimeService()
                         .setVariable(processInstanceId, EarlyMessages.variableName(messageName),
                                 movedBy.isEmpty() ? Boolean.TRUE : new HashMap<>(movedBy));
        } catch (FlowableObjectNotFoundException ended) {
            throw new IllegalArgumentException(
                    "Process instance with id [" + processInstanceId + "] ended before message [" + messageName + "] could be kept for it",
                    ended);
        }
        LOGGER.debug("Process instance [{}] is not parked on message [{}] yet - kept it for its catch event", processInstanceId,
                messageName);
    }

    public List<ProcessDefinition> getProcessDefinitions(Optional<String> key) {
        ProcessDefinitionQuery processDefinitionsQuery = processEngine.getRepositoryService()
                                                                      .createProcessDefinitionQuery();
        processDefinitionsQuery.processDefinitionTenantId(getTenantId());
        if (key.isPresent() && !key.get()
                                   .isEmpty()) {
            processDefinitionsQuery.processDefinitionKey(key.get());
        }
        processDefinitionsQuery.processDefinitionTenantId(getTenantId());

        return processDefinitionsQuery.list();
    }

    /**
     * Where a process declares its display names are translated - the {@code taskLabelCatalog}
     * extension property on the {@code <process>} element:
     *
     * <pre>
     * &lt;process id="Approval" ...&gt;
     *   &lt;extensionElements&gt;
     *     &lt;flowable:property name="taskLabelCatalog" value="sales:sales-model.processes"/&gt;
     *   &lt;/extensionElements&gt;
     * </pre>
     *
     * Names are keyed within it by BPMN id, so the whole mapping is declared at generation time and
     * nothing is derived at runtime. Read off the deployment-cached BPMN model, so it costs no query
     * once the definition has been touched.
     * <p>
     * A definition whose deployment is gone declares nothing: the history outlives a retired deployment
     * (#7597), and its finished instances still name their definition - one such row must not fail a
     * whole history listing (#8788).
     *
     * @param processDefinitionId the process definition id
     * @return the declared keys, empty for a process (e.g. a hand-authored one) that declares none or
     *         whose definition is no longer deployed
     */
    public Optional<ProcessLabelKeys> getProcessLabelKeys(String processDefinitionId) {
        BpmnModel bpmnModel;
        try {
            bpmnModel = processEngine.getRepositoryService()
                                     .getBpmnModel(processDefinitionId);
        } catch (FlowableObjectNotFoundException ex) {
            LOGGER.debug("Process definition [{}] is no longer deployed - it declares no label keys", processDefinitionId, ex);
            return Optional.empty();
        }
        Process process = bpmnModel == null ? null : bpmnModel.getMainProcess();
        if (process == null) {
            return Optional.empty();
        }
        return process.getExtensionElements()
                      .getOrDefault(TASK_LABEL_CATALOG_ELEMENT, List.of())
                      .stream()
                      .filter(element -> TASK_LABEL_CATALOG_PROPERTY.equals(element.getAttributeValue(null, "name")))
                      .map(element -> element.getAttributeValue(null, "value"))
                      .filter(value -> value != null && !value.isBlank())
                      .findFirst()
                      .map(catalog -> new ProcessLabelKeys(catalog, catalog + "." + process.getId()));
    }

    /**
     * The record a task's process runs for, as the process carries it (issue #8108): the instance, its
     * definition key and the record key a generated trigger seeds into {@value #RECORD_ID_VARIABLE}.
     *
     * @param taskId the task id
     * @return the record, or empty when the task does not exist (any more) or its process carries no
     *         record key
     */
    public Optional<TaskRecord> getTaskRecord(String taskId) {
        Task task = processEngine.getTaskService()
                                 .createTaskQuery()
                                 .taskTenantId(getTenantId())
                                 .taskId(taskId)
                                 .singleResult();
        if (task == null || task.getProcessInstanceId() == null) {
            return Optional.empty();
        }
        Object recordId;
        try {
            recordId = processEngine.getRuntimeService()
                                    .getVariable(task.getProcessInstanceId(), RECORD_ID_VARIABLE);
        } catch (FlowableObjectNotFoundException ex) {
            LOGGER.debug("The process instance of task [{}] ended before its record was read", LogSanitizer.sanitize(taskId), ex);
            return Optional.empty();
        }
        if (recordId == null) {
            return Optional.empty();
        }
        String processDefinitionKey = processEngine.getRepositoryService()
                                                   .getProcessDefinition(task.getProcessDefinitionId())
                                                   .getKey();
        return Optional.of(new TaskRecord(task.getProcessInstanceId(), processDefinitionKey, String.valueOf(recordId)));
    }

    /**
     * The record a task's process runs for.
     *
     * @param processInstanceId the task's process instance
     * @param processDefinitionKey the key of that instance's process definition
     * @param recordId the record's key, as text
     */
    public record TaskRecord(String processInstanceId, String processDefinitionKey, String recordId) {
    }

    /**
     * Whether the task is still active in the current tenant - i.e. neither completed nor deleted.
     *
     * @param taskId the task id
     * @return true while the task exists
     */
    public boolean isTaskActive(String taskId) {
        return processEngine.getTaskService()
                            .createTaskQuery()
                            .taskTenantId(getTenantId())
                            .taskId(taskId)
                            .count() > 0;
    }

    /**
     * Whether an active task of the current tenant is offered to the user - as a candidate user or
     * through one of the groups - and has been claimed by someone, which is how a task the user could
     * have taken looks once another candidate took it first (dirigible #8856).
     *
     * @param taskId the task id
     * @param user the user
     * @param groups the user's groups (roles)
     * @return true when the task is claimed and offered to the user
     */
    public boolean isTaskClaimedAmongCandidates(String taskId, String user, Collection<String> groups) {
        if (groups.isEmpty()) {
            return false;
        }
        return processEngine.getTaskService()
                            .createTaskQuery()
                            .taskTenantId(getTenantId())
                            .taskId(taskId)
                            .taskAssigned()
                            .taskCandidateGroupIn(groups)
                            .taskCandidateUser(user)
                            .ignoreAssigneeValue()
                            .count() > 0;
    }

    /**
     * Whether the task of the current tenant has been completed (dirigible #8856). Read from the
     * history, so with the history level {@code none} no task reads as completed.
     *
     * @param taskId the task id
     * @return true when the history records the task as finished
     */
    public boolean isTaskCompleted(String taskId) {
        return processEngine.getHistoryService()
                            .createHistoricTaskInstanceQuery()
                            .taskTenantId(getTenantId())
                            .taskId(taskId)
                            .finished()
                            .count() > 0;
    }

    /**
     * The actions a task's form completes it with, as its user task declares them:
     *
     * <pre>
     *   &lt;userTask id="triage" ...&gt;
     *     &lt;extensionElements&gt;
     *       &lt;flowable:property name="taskActions" value="confirm,reject"&gt;&lt;/flowable:property&gt;
     *     &lt;/extensionElements&gt;
     *   &lt;/userTask&gt;
     * </pre>
     *
     * A decision downstream branches on the {@code action} the completion carries, so a value the form
     * does not offer takes whatever branch is left over, and a missing one fails the gateway's
     * expression (issue #7551). Read off the deployment-cached BPMN model, like the task-label catalog.
     *
     * @param taskId the task id
     * @return the declared actions, empty for a task (e.g. a hand-authored one) that declares none
     */
    public List<String> getTaskActions(String taskId) {
        return getTaskProperty(taskId, TASK_ACTIONS_PROPERTY).orElse(List.of());
    }

    /**
     * The variables a completion of the task may write besides its {@code action}, as its user task
     * declares them ({@code <flowable:property name="taskWrites" value="Solution"/>}): an
     * intent-generated task declares its form's editable fields, possibly none, and never the key its
     * delegates find the record by (issue #8094).
     *
     * @param taskId the task id
     * @return the declared variables, empty for a task (e.g. a hand-authored one) that declares none
     */
    public Optional<List<String>> getTaskWrites(String taskId) {
        return getTaskProperty(taskId, TASK_WRITES_PROPERTY);
    }

    /**
     * What a separation refusal can name: the document the task is about and the labels of the actions
     * it completes with, each as its catalog label (#8734), or - for a task generated before that - the
     * English sentence it was generated with. All empty for a hand-authored task that names none.
     *
     * @param authoredMessage the sentence a task generated before #8734 carries
     * @param document the label of the document the task is about
     * @param actions the labels of the actions the task completes with, by action
     */
    public record Separation(Optional<String> authoredMessage, Optional<Refusal.Label> document, Map<String, Refusal.Label> actions) {
    }

    /**
     * Whether the user may not claim or complete the task: its user task declares
     * {@code taskSeparateFrom} - the tasks of the same instance whose completer it keeps out, so a
     * document's submitter never approves it - and the user completed one of them (issue #8111), or the
     * list names {@code personal} and the user is the record's owner, as its trigger seeded them into
     * {@code __personalUser} (issue #8560). Both are compared with the user in the
     * {@link LoginIdentity} canonical form.
     *
     * @param taskId the task id
     * @param user the user about to act on it
     * @return what the refusal can name, or empty when the user may act on the task
     */
    public Optional<Separation> getSeparation(String taskId, String user) {
        Task task = findTask(taskId);
        UserTask userTask = userTaskOf(task);
        List<String> separateFrom = property(userTask, TASK_SEPARATE_FROM_PROPERTY).map(BpmProviderFlowable::items)
                                                                                   .orElse(List.of());
        if (user == null || separateFrom.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> completers = processEngine.getRuntimeService()
                                                      .getVariables(task.getExecutionId(), separateFrom.stream()
                                                                                                       .map(BpmProviderFlowable::separatedUserVariable)
                                                                                                       .toList());
        // The owner is the stored identity value and a completer the login the platform recorded: both
        // are compared with the user in their canonical form, exactly.
        String login = LoginIdentity.canonical(user);
        if (completers.values()
                      .stream()
                      .noneMatch(completer -> completer instanceof String name && LoginIdentity.canonical(name)
                                                                                               .equals(login))
                && !answeredOneOf(task, userTask, separateFrom, user)) {
            return Optional.empty();
        }
        // A document another model owns has no key in this module's catalog, so it is named by its text.
        Optional<Refusal.Label> document = property(userTask, TASK_SEPARATION_DOCUMENT_TEXT_PROPERTY).map(
                text -> Refusal.label(property(userTask, TASK_SEPARATION_DOCUMENT_PROPERTY).orElse(null), text));
        return Optional.of(new Separation(document.isPresent() ? Optional.empty() : property(userTask, TASK_SEPARATION_MESSAGE_PROPERTY),
                document, actionLabels(userTask)));
    }

    /**
     * Whether the user gave one of the answers of the named tasks: a task asked once per row (#9891) is
     * completed by several people, of whom {@link #COMPLETED_BY_PREFIX} holds only the last, and a task
     * of a flow run per row keeps its completer with the row.
     */
    private boolean answeredOneOf(Task task, UserTask asked, List<String> steps, String user) {
        BpmnModel bpmnModel = processEngine.getRepositoryService()
                                           .getBpmnModel(task.getProcessDefinitionId());
        return steps.stream()
                    .map(bpmnModel::getFlowElement)
                    .filter(UserTask.class::isInstance)
                    .map(UserTask.class::cast)
                    .anyMatch(userTask -> answered(task, userTask, user) || completedForAnotherRow(task, asked, userTask, user));
    }

    /**
     * Whether the user completed the task of a flow run per row (#9891), for any of the rows - asked by
     * a task outside that flow. Inside it, a row's tasks are separated from those of the same row,
     * which their own scope answers.
     */
    private boolean completedForAnotherRow(Task task, UserTask asked, UserTask completed, String user) {
        SubProcess flow = completed.getSubProcess();
        if (flow == null || (asked.getSubProcess() != null && flow.getId()
                                                                  .equals(asked.getSubProcess()
                                                                               .getId()))) {
            return false;
        }
        String completers = RowFlows.completerVariable(completed.getId(), "");
        // In a LIKE the underscores of the name match any character, so the names are compared again.
        return processEngine.getRuntimeService()
                            .createVariableInstanceQuery()
                            .processInstanceId(task.getProcessInstanceId())
                            .variableNameLike(completers + "%")
                            .list()
                            .stream()
                            .anyMatch(completer -> completer.getName()
                                                            .startsWith(completers)
                                    && LoginIdentity.canonical(user)
                                                    .equals(LoginIdentity.canonical((String) completer.getValue())));
    }

    private boolean answered(Task task, UserTask userTask, String user) {
        return property(userTask, TaskRows.ROWS_PROPERTY).map(step -> processEngine.getRuntimeService()
                                                                                   .getVariable(task.getProcessInstanceId(),
                                                                                           TaskRows.answersVariable(step)))
                                                         .map(answers -> TaskRows.answeredBy(answers, user))
                                                         .orElse(false);
    }

    /**
     * Whether the task is one of those a step asks once per row of a related entity (#9891).
     *
     * @param taskId the task id
     * @return true when its answers are counted together
     */
    public boolean isAskedPerRow(String taskId) {
        return property(userTaskOf(findTask(taskId)), TaskRows.ROWS_PROPERTY).isPresent();
    }

    /**
     * Whether the user already gave one of the answers the task's step counts (#9891). A row that names
     * nobody is offered to a candidate group, so without this one person could answer for two.
     *
     * @param taskId the task id
     * @param user the user about to act on it
     * @return true when another person has to answer the task
     */
    public boolean hasAnsweredStepOf(String taskId, String user) {
        Task task = findTask(taskId);
        UserTask userTask = userTaskOf(task);
        return user != null && userTask != null && answered(task, userTask, user);
    }

    /**
     * Whether a completion that failed lost to a concurrent transaction and its task still waits, so it
     * is worth repeating - after a pause, for the other one to commit.
     *
     * @param taskId the task id
     * @param failure the failure of the completion
     * @param attempt the attempt that just failed, from 1
     * @return true when the completion is to be repeated
     */
    public boolean isWorthRepeating(String taskId, RuntimeException failure, int attempt) {
        return attempt < CONCURRENT_TRANSACTION_ATTEMPTS && isLostToConcurrentTransaction(failure) && pauseBeforeRetry(attempt)
                && findTask(taskId) != null;
    }

    /**
     * Withdraws a deleted row from a step that asks a task per row (#9891). The person's task ends when
     * it was about that row alone, and counts as not answered; a person named by further rows keeps it
     * for those. A row the step does not ask about - it was added later, the step was not reached or is
     * over - leaves everything as it is.
     *
     * @param processInstanceId the process instance id
     * @param taskDefinitionKey the user task's id in the process
     * @param rowId the deleted row's id
     * @return true when a task ended
     * @throws IllegalArgumentException if the instance is not running in the current tenant
     */
    public boolean withdrawTaskRow(String processInstanceId, String taskDefinitionKey, Object rowId) {
        flowableArtefactsValidator.validateProcessInstanceId(processInstanceId);
        return moveRow(processInstanceId, commandContext -> withdraw(processInstanceId, taskDefinitionKey, String.valueOf(rowId)));
    }

    /**
     * Runs a command that ends what a step asks for a row, repeated while it loses to concurrent
     * transactions; false when the instance ended meanwhile. The event behind it comes once. So when
     * the database gives up waiting for a step that holds the instance, that is no attempt: the command
     * waits for as long as the step takes, as it does on a database without such a limit.
     */
    private boolean moveRow(String processInstanceId, Command<Boolean> command) {
        for (int attempt = 1;;) {
            try {
                return processEngine.getManagementService()
                                    .executeCommand(command);
            } catch (RuntimeException e) {
                boolean held = e instanceof ProcessInstanceRows.HeldException;
                if (!(held || isLostToConcurrentTransaction(e)) || attempt == CONCURRENT_TRANSACTION_ATTEMPTS
                        || !pauseBeforeRetry(attempt)) {
                    throw e;
                }
                LOGGER.debug("Process instance [{}] was moved on by another transaction while a row of it was being moved - retrying",
                        processInstanceId, e);
                if (getProcessInstance(processInstanceId) == null) {
                    return false;
                }
                attempt += held ? 0 : 1;
            }
        }
    }

    /**
     * Ends the flow a step runs for a deleted row (#9891), wherever it stands; the row counts as not
     * answered and the other rows go on. It ends in a job of the instance, right after this call, or
     * once the instance is resumed when it is suspended. A step of the instance that runs is waited
     * for, unless it is the one that calls this. A row the step runs no flow for - it was added later,
     * the step was not reached or is over - leaves everything as it is, and nothing is waited for.
     *
     * @param processInstanceId the process instance id
     * @param step the step, as its variables are named
     * @param rowId the deleted row's id
     * @return true when the row has a flow to end
     * @throws IllegalArgumentException if the instance is not running in the current tenant
     */
    public boolean withdrawRowFlow(String processInstanceId, String step, Object rowId) {
        flowableArtefactsValidator.validateProcessInstanceId(processInstanceId);
        // Asked without the lock, so not behind a step that runs. A flow that is not committed yet has its
        // first step ahead, and that one passes a deleted row.
        if (flowOf(processInstanceId, step, String.valueOf(rowId)).isEmpty()) {
            return false;
        }
        return moveRow(processInstanceId, commandContext -> endRowFlow(processInstanceId, step, String.valueOf(rowId), commandContext));
    }

    private boolean endRowFlow(String processInstanceId, String step, String rowId, CommandContext commandContext) {
        // Before anything of the instance is read, so its suspension is seen or waits. It is the one row of
        // it this transaction locks, so there is nothing it could wait for in a circle.
        ProcessInstanceRows.hold(commandContext, processInstanceId);
        Optional<ExecutionEntity> row =
                flowOf(processInstanceId, step, rowId).map(executionId -> CommandContextUtil.getExecutionEntityManager(commandContext)
                                                                                            .findById(executionId));
        row.ifPresent(execution -> RowWithdrawalJobHandler.schedule(execution, commandContext));
        return row.isPresent();
    }

    /** The id of the execution that runs the row's flow. */
    private Optional<String> flowOf(String processInstanceId, String step, String rowId) {
        return processEngine.getRuntimeService()
                            .createVariableInstanceQuery()
                            .processInstanceId(processInstanceId)
                            .variableName(step + RowFlows.ROW_SUFFIX)
                            .list()
                            .stream()
                            .filter(variable -> rowId.equals(String.valueOf(variable.getValue())))
                            .map(VariableInstance::getExecutionId)
                            .findFirst();
    }

    private boolean withdraw(String processInstanceId, String taskDefinitionKey, String rowId) {
        List<Task> tasks = processEngine.getTaskService()
                                        .createTaskQuery()
                                        .processInstanceId(processInstanceId)
                                        .taskDefinitionKey(taskDefinitionKey)
                                        .list();
        Optional<String> step = tasks.isEmpty() ? Optional.empty() : property(userTaskOf(tasks.get(0)), TaskRows.ROWS_PROPERTY);
        if (step.isEmpty()) {
            return false;
        }
        RuntimeService runtimeService = processEngine.getRuntimeService();
        String variable = TaskRows.groupsVariable(step.get());
        if (!(runtimeService.getVariable(processInstanceId, variable) instanceof List<?> published)) {
            return false;
        }
        List<String> groups = new ArrayList<>();
        int withdrawn = -1;
        for (int i = 0; i < published.size(); i++) {
            List<String> group = new ArrayList<>(TaskRows.groupAt(published, i));
            if (group.remove(rowId)) {
                withdrawn = i;
            }
            groups.add(String.join(",", group));
        }
        if (withdrawn < 0) {
            return false;
        }
        runtimeService.setVariable(processInstanceId, variable, groups);
        if (!groups.get(withdrawn)
                   .isEmpty()) {
            return false;
        }
        for (Task task : tasks) {
            if (Integer.valueOf(withdrawn)
                       .equals(runtimeService.getVariable(task.getExecutionId(), TaskRows.LOOP_COUNTER))) {
                processEngine.getTaskService()
                             .complete(task.getId(), Map.of(TaskRows.WITHDRAWN, Boolean.TRUE), true);
                return true;
            }
        }
        return false;
    }

    /**
     * The labels of the task's actions, by action - its {@code taskActions},
     * {@code taskActionLabelKeys} and {@code taskActionLabels} are parallel lists. An action without a
     * label is left out.
     */
    private static Map<String, Refusal.Label> actionLabels(UserTask userTask) {
        List<String> actions = property(userTask, TASK_ACTIONS_PROPERTY).map(BpmProviderFlowable::items)
                                                                        .orElse(List.of());
        List<String> keys = property(userTask, TASK_ACTION_LABEL_KEYS_PROPERTY).map(BpmProviderFlowable::items)
                                                                               .orElse(List.of());
        List<String> texts = property(userTask, TASK_ACTION_LABELS_PROPERTY).map(BpmProviderFlowable::items)
                                                                            .orElse(List.of());
        Map<String, Refusal.Label> labels = new HashMap<>();
        for (int i = 0; i < actions.size() && i < keys.size() && i < texts.size(); i++) {
            labels.put(actions.get(i), Refusal.label(keys.get(i), texts.get(i)));
        }
        return labels;
    }

    /** The process variable holding the user a {@code taskSeparateFrom} entry keeps out. */
    private static String separatedUserVariable(String separateFrom) {
        return SEPARATE_FROM_PERSONAL.equals(separateFrom) ? PERSONAL_USER_VARIABLE : COMPLETED_BY_PREFIX + separateFrom;
    }

    /**
     * Whether the task may not be completed yet: its user task declares {@code taskClaimRequired} - an
     * intent {@code onClaim} moves the record while the task is claimed, which is what freezes it for
     * the decision - and nobody has claimed it (issue #8461). A completion of an unclaimed task would
     * decide over a record that was never held.
     *
     * @param taskId the task id
     * @return true when the task must be claimed before it is completed
     */
    public boolean isUnclaimedButClaimRequired(String taskId) {
        Task task = findTask(taskId);
        return task != null && task.getAssignee() == null
                && property(userTaskOf(task), TASK_CLAIM_REQUIRED_PROPERTY).map(Boolean::parseBoolean)
                                                                           .orElse(false);
    }

    /**
     * The task's definition key - its user task's id in the process.
     *
     * @param taskId the task id
     * @return the key, or null when the current tenant has no such task
     */
    public String getTaskDefinitionKey(String taskId) {
        Task task = findTask(taskId);
        return task == null ? null : task.getTaskDefinitionKey();
    }

    /** The comma-separated list a user task's named property declares, empty when it has none. */
    private Optional<List<String>> getTaskProperty(String taskId, String name) {
        return property(userTaskOf(findTask(taskId)), name).map(BpmProviderFlowable::items);
    }

    private Task findTask(String taskId) {
        return processEngine.getTaskService()
                            .createTaskQuery()
                            .taskTenantId(getTenantId())
                            .taskId(taskId)
                            .singleResult();
    }

    /** The task's user task in its deployment-cached BPMN model, or null. */
    private UserTask userTaskOf(Task task) {
        BpmnModel bpmnModel = task == null ? null
                : processEngine.getRepositoryService()
                               .getBpmnModel(task.getProcessDefinitionId());
        return bpmnModel != null && bpmnModel.getFlowElement(task.getTaskDefinitionKey()) instanceof UserTask userTask ? userTask : null;
    }

    static Optional<String> property(FlowElement element, String name) {
        if (element == null) {
            return Optional.empty();
        }
        return element.getExtensionElements()
                      .getOrDefault(TASK_LABEL_CATALOG_ELEMENT, List.of())
                      .stream()
                      .filter(property -> name.equals(property.getAttributeValue(null, "name")))
                      .map(property -> property.getAttributeValue(null, "value"))
                      .filter(Objects::nonNull)
                      .findFirst();
    }

    /** The variables a completion of the user task may write besides its action. */
    static List<String> writesOf(UserTask userTask) {
        return property(userTask, TASK_WRITES_PROPERTY).map(BpmProviderFlowable::items)
                                                       .orElse(List.of());
    }

    private static List<String> items(String value) {
        return Arrays.stream(value.split(","))
                     .map(String::trim)
                     .filter(item -> !item.isEmpty())
                     .toList();
    }

    public ProcessDefinition getProcessDefinitionByKey(String processDefinitionKey) {
        return processEngine.getRepositoryService()
                            .createProcessDefinitionQuery()
                            .processDefinitionTenantId(getTenantId())
                            .processDefinitionKey(processDefinitionKey)
                            .singleResult();

    }

    public List<HistoricVariableInstance> getProcessHistoricInstanceVariables(String processInstanceId) {
        flowableArtefactsValidator.validateHistoricProcessInstanceByProcessInstanceId(processInstanceId);

        return processEngine.getHistoryService()
                            .createHistoricVariableInstanceQuery()
                            .processInstanceId(processInstanceId)
                            .list();
    }

    public List<VariableInstance> getProcessInstanceVariables(String processInstanceId, Optional<String> variableName) {
        return getProcessInstanceVariables(processInstanceId, variableName, null);
    }

    /**
     * A process instance's variables, by name and at most {@code limit} of them when a limit is given
     * (dirigible #7982).
     *
     * @param processInstanceId the process instance
     * @param variableName a variable name fragment, if any
     * @param limit the most variables to return; null or non-positive = all
     * @return the variables
     */
    public List<VariableInstance> getProcessInstanceVariables(String processInstanceId, Optional<String> variableName, Integer limit) {
        flowableArtefactsValidator.validateProcessInstanceId(processInstanceId);

        VariableInstanceQuery processInstanceQuery = processEngine.getRuntimeService()
                                                                  .createVariableInstanceQuery();
        if (variableName.isPresent() && !variableName.get()
                                                     .isEmpty()) {
            processInstanceQuery.variableNameLike("%" + variableName.get() + "%");
        }
        processInstanceQuery.processInstanceId(processInstanceId);
        if (isLimited(limit)) {
            processInstanceQuery.orderByVariableName()
                                .asc();
        }
        return list(processInstanceQuery, limit);
    }

    public List<Job> getDeadLetterJobs(String processInstanceId) {
        return getDeadLetterJobs(processInstanceId, null);
    }

    /**
     * A process instance's dead-letter jobs, at most {@code limit} of them when a limit is given
     * (dirigible #7982).
     *
     * @param processInstanceId the process instance
     * @param limit the most jobs to return; null or non-positive = all
     * @return the jobs
     */
    public List<Job> getDeadLetterJobs(String processInstanceId, Integer limit) {
        DeadLetterJobQuery query = processEngine.getManagementService()
                                                .createDeadLetterJobQuery()
                                                .processInstanceId(processInstanceId)
                                                .jobTenantId(getTenantId());
        if (isLimited(limit)) {
            query.orderByJobCreateTime()
                 .desc();
        }
        return list(query, limit);
    }

    public Optional<byte[]> getProcessDefinitionImage(String processDefinitionKey) throws IOException {
        RepositoryService repositoryService = processEngine.getRepositoryService();

        ProcessDefinition process = repositoryService.createProcessDefinitionQuery()
                                                     .processDefinitionKey(processDefinitionKey)
                                                     .processDefinitionTenantId(getTenantId())
                                                     .latestVersion()
                                                     .singleResult();

        if (process == null) {
            return Optional.empty();
        }
        String deploymentId = process.getDeploymentId();
        String diagramResourceName = process.getDiagramResourceName();

        return Optional.of(repositoryService.getResourceAsStream(deploymentId, diagramResourceName)
                                            .readAllBytes());
    }

    public Optional<byte[]> getProcessInstanceImage(String processInstanceId) {
        RepositoryService repositoryService = processEngine.getRepositoryService();

        ProcessEngineConfiguration processEngineConfiguration = processEngine.getProcessEngineConfiguration();

        ProcessInstance processInstance = getProcessInstance(processInstanceId);

        if (processInstance == null) {
            return Optional.empty();
        }
        ProcessDefinition processDefinition = repositoryService.getProcessDefinition(processInstance.getProcessDefinitionId());

        if (processDefinition != null && processDefinition.hasGraphicalNotation()) {
            BpmnModel bpmnModel = repositoryService.getBpmnModel(processDefinition.getId());
            ProcessDiagramGenerator diagramGenerator = processEngineConfiguration.getProcessDiagramGenerator();
            InputStream resource = diagramGenerator.generateDiagram(bpmnModel, "png", getProcessInstanceActivityIds(processInstance),
                    Collections.emptyList(), processEngineConfiguration.getActivityFontName(),
                    processEngineConfiguration.getLabelFontName(), processEngineConfiguration.getAnnotationFontName(),
                    processEngineConfiguration.getClassLoader(), 1.0, processEngineConfiguration.isDrawSequenceFlowNameWithNoLabelDI());

            try {
                byte[] byteArray = IOUtils.toByteArray(resource);
                return Optional.of(byteArray);
            } catch (Exception e) {
                throw new IllegalArgumentException("Error exporting diagram", e);
            }

        } else {
            throw new IllegalArgumentException("Process instance with id '" + processInstanceId + "' has no graphical notation defined.");
        }
    }

    public ProcessInstance getProcessInstance(String processInstanceId) {
        return processEngine.getRuntimeService()
                            .createProcessInstanceQuery()
                            .processInstanceId(processInstanceId)
                            .processInstanceTenantId(getTenantId())
                            .singleResult();
    }

    /**
     * The tenant's running process instances with the given ids, read in a few statements rather than
     * one per id (issue #7977): an Inbox page names one instance per task, and each used to be read on
     * its own. The ids are queried in chunks, so no database meets an IN list longer than it allows.
     *
     * @param processInstanceIds the ids
     * @return the instances that still exist; an id whose instance has ended is simply absent
     */
    public List<ProcessInstance> getProcessInstances(Collection<String> processInstanceIds) {
        List<String> ids = new ArrayList<>(new LinkedHashSet<>(processInstanceIds));
        List<ProcessInstance> found = new ArrayList<>(ids.size());
        for (int from = 0; from < ids.size(); from += PROCESS_INSTANCE_ID_CHUNK) {
            Set<String> chunk = new HashSet<>(ids.subList(from, Math.min(ids.size(), from + PROCESS_INSTANCE_ID_CHUNK)));
            found.addAll(processEngine.getRuntimeService()
                                      .createProcessInstanceQuery()
                                      .processInstanceIds(chunk)
                                      .processInstanceTenantId(getTenantId())
                                      .list());
        }
        return found;
    }

    /**
     * The tenant's running instances of a process that a record event started, each with the
     * {@value #ENTITY_URL_VARIABLE} and {@value #RECORD_ID_VARIABLE} locators the generated trigger
     * starts it with - never read from a stamp on the record (#9909). An instance without both locators
     * is not listed. The instances are read a page at a time, all of them before the caller acts on
     * any, so a cancel cannot shift a later page.
     *
     * @param processDefinitionKey the process definition key
     * @return the instances, the oldest first
     */
    public List<RecordInstance> getRecordInstances(String processDefinitionKey) {
        List<RecordInstance> recordInstances = new ArrayList<>();
        for (int first = 0;; first += RECORD_INSTANCES_PAGE) {
            List<ProcessInstance> page = processEngine.getRuntimeService()
                                                      .createProcessInstanceQuery()
                                                      .processDefinitionKey(processDefinitionKey)
                                                      .processInstanceTenantId(getTenantId())
                                                      .variableExists(RECORD_ID_VARIABLE)
                                                      .variableExists(ENTITY_URL_VARIABLE)
                                                      .includeProcessVariables(List.of(RECORD_ID_VARIABLE, ENTITY_URL_VARIABLE))
                                                      .orderByStartTime()
                                                      .asc()
                                                      .orderByProcessInstanceId()
                                                      .asc()
                                                      .listPage(first, RECORD_INSTANCES_PAGE);
            for (ProcessInstance instance : page) {
                Map<String, Object> locators = instance.getProcessVariables();
                Object entityUrl = locators.get(ENTITY_URL_VARIABLE);
                Object recordId = locators.get(RECORD_ID_VARIABLE);
                if (entityUrl != null && recordId != null) {
                    recordInstances.add(new RecordInstance(instance.getId(), String.valueOf(entityUrl), recordKey(recordId)));
                }
            }
            if (page.size() < RECORD_INSTANCES_PAGE) {
                return recordInstances;
            }
        }
    }

    /**
     * A record key as text. An instance started before the JSON reader kept whole numbers whole carries
     * its key as a double ({@code 42.0}), which no key parses: it is written without the fraction.
     *
     * @param recordId the {@value #RECORD_ID_VARIABLE} variable
     * @return the key as text
     */
    static String recordKey(Object recordId) {
        if (recordId instanceof Double || recordId instanceof Float || recordId instanceof BigDecimal) {
            BigDecimal number = new BigDecimal(recordId.toString());
            if (number.signum() == 0 || number.stripTrailingZeros()
                                              .scale() <= 0) {
                return number.toBigIntegerExact()
                             .toString();
            }
        }
        return String.valueOf(recordId);
    }

    /**
     * A running instance a record event started, with the locators it was started with.
     *
     * @param processInstanceId the instance
     * @param entityUrl the controller URL of its record ({@code __entityUrl})
     * @param recordId the key of its record, as text ({@code __entityId})
     */
    public record RecordInstance(String processInstanceId, String entityUrl, String recordId) {
    }

    /** How many instances one read of {@link #getRecordInstances} lists. */
    private static final int RECORD_INSTANCES_PAGE = 1000;

    /**
     * The most ids one batched instance read puts into its IN list - below every supported database's
     * cap.
     */
    private static final int PROCESS_INSTANCE_ID_CHUNK = 500;

    /**
     * Repeats a failed step: it runs again, whatever an earlier skip of it left behind.
     *
     * @param job the step's dead-letter job
     */
    public void retryDeadLetterJob(Job job) {
        repeat(job, StepSkip::clear);
    }

    /**
     * Passes over a failed step: its job is repeated, and the step leaves without running.
     *
     * @param job the step's dead-letter job
     */
    public void skipDeadLetterJob(Job job) {
        repeat(job, StepSkip::mark);
    }

    private void repeat(Job job, Consumer<DelegateExecution> prepare) {
        flowableArtefactsValidator.validateDeadLetterJob(job.getId());
        ManagementService managementService = processEngine.getManagementService();
        managementService.executeCommand(commandContext -> {
            prepare.accept(CommandContextUtil.getExecutionEntityManager(commandContext)
                                             .findById(job.getExecutionId()));
            return managementService.moveDeadLetterJobToExecutableJob(job.getId(), 1);
        });
    }

    /**
     * Whether a failed step can be passed over. One that only prepares what follows it cannot: the
     * steps after it would run on a record nobody chose for them.
     *
     * @param job the step's dead-letter job
     * @return false when it can only be retried
     */
    public boolean isSkippable(Job job) {
        FlowElement element = processEngine.getRepositoryService()
                                           .getBpmnModel(job.getProcessDefinitionId())
                                           .getFlowElement(job.getElementId());
        return StepSkip.isSupported(element, job) && property(element, STEP_REQUIRED_PROPERTY).isEmpty();
    }

    public void addProcessInstanceVariable(String processInstanceId, String key, String value) {
        flowableArtefactsValidator.validateProcessInstanceId(processInstanceId);
        processEngine.getRuntimeService()
                     .setVariable(processInstanceId, key, value);
    }

    public List<ProcessInstance> getProcessInstances(Optional<String> key, Optional<String> businessKey) {
        return getProcessInstances(key, businessKey, null);
    }

    /**
     * The running instances, newest first and at most {@code limit} of them when a limit is given -
     * bounded in the database (dirigible #7982): the Processes perspective asks for 100, and an
     * approval-heavy instance runs thousands.
     *
     * @param key the process definition key, if any
     * @param businessKey a business key fragment, if any
     * @param limit the most instances to return; null or non-positive = all
     * @return the instances
     */
    public List<ProcessInstance> getProcessInstances(Optional<String> key, Optional<String> businessKey, Integer limit) {
        ProcessInstanceQuery processInstanceQuery = processEngine.getRuntimeService()
                                                                 .createProcessInstanceQuery();

        if (key.isPresent() && !key.get()
                                   .isEmpty()) {
            processInstanceQuery.processDefinitionKey(key.get());
        }

        if (businessKey.isPresent() && !businessKey.get()
                                                   .isEmpty()) {
            processInstanceQuery.processInstanceBusinessKeyLike("%" + businessKey.get() + "%");
        }
        processInstanceQuery.processInstanceTenantId(getTenantId());
        if (isLimited(limit)) {
            processInstanceQuery.orderByStartTime()
                                .desc()
                                .orderByProcessInstanceId()
                                .desc();
        }
        return list(processInstanceQuery, limit);
    }

    /**
     * Whether a listing was asked for a bounded page.
     *
     * @param limit the requested limit
     * @return true for a positive limit
     */
    private static boolean isLimited(Integer limit) {
        return limit != null && limit > 0;
    }

    /**
     * Runs a query whole, or bounded to {@code limit} rows in the database when one is given (dirigible
     * #7982).
     *
     * @param <U> the result type
     * @param query the query
     * @param limit the most rows to return; null or non-positive = all
     * @return the rows
     */
    private static <U> List<U> list(org.flowable.common.engine.api.query.Query<?, U> query, Integer limit) {
        return isLimited(limit) ? query.listPage(0, limit) : query.list();
    }

    public List<HistoricProcessInstance> getCompletedProcessInstances(Optional<String> definitionKey, Optional<String> businessKey) {
        return getCompletedProcessInstances(definitionKey, businessKey, null);
    }

    /**
     * The finished instances, most recently ended first and at most {@code limit} of them when a limit
     * is given (dirigible #7982) - history grows without bound, so an unpaged listing only gets slower.
     *
     * @param definitionKey the process definition key, if any
     * @param businessKey a business key fragment, if any
     * @param limit the most instances to return; null or non-positive = all
     * @return the instances
     */
    public List<HistoricProcessInstance> getCompletedProcessInstances(Optional<String> definitionKey, Optional<String> businessKey,
            Integer limit) {
        HistoricProcessInstanceQuery historicProcessInstanceQuery = processEngine.getHistoryService()
                                                                                 .createHistoricProcessInstanceQuery();

        if (definitionKey.isPresent() && !definitionKey.get()
                                                       .isEmpty()) {
            historicProcessInstanceQuery.processDefinitionKey(definitionKey.get());
        }

        if (businessKey.isPresent() && !businessKey.get()
                                                   .isEmpty()) {
            historicProcessInstanceQuery.processInstanceBusinessKeyLike("%" + businessKey.get() + "%");
        }
        historicProcessInstanceQuery.processInstanceTenantId(getTenantId());

        historicProcessInstanceQuery.finished();
        if (isLimited(limit)) {
            historicProcessInstanceQuery.orderByProcessInstanceEndTime()
                                        .desc()
                                        .orderByProcessInstanceId()
                                        .desc();
        }
        return list(historicProcessInstanceQuery, limit);
    }

    public Deployment deployProcess(String deploymentKey, String resourceName, String content) {
        return processEngine.getRepositoryService()
                            .createDeployment()
                            .key(deploymentKey)
                            .tenantId(getTenantId())
                            .addString(resourceName, content)
                            .deploy();
    }

    public ProcessDefinition getProcessDefinitionByDeploymentId(String deploymentId) {
        return processEngine.getRepositoryService()
                            .createProcessDefinitionQuery()
                            .deploymentId(deploymentId)
                            .processDefinitionTenantId(getTenantId())
                            .singleResult();
    }

    public List<Deployment> getDeploymentsByKey(String deploymentKey) {
        return processEngine.getRepositoryService()
                            .createDeploymentQuery()
                            .deploymentKey(deploymentKey)
                            .deploymentTenantId(getTenantId())
                            .list();
    }

    /**
     * Whether the engine knows the instance at all - running, or finished and still in the history. The
     * read behind a stamp guard: a record stamped with an instance the engine does not have is stuck
     * until the stamp is distrusted (#7599). With the history level at {@code none} a finished instance
     * cannot be told from a lost one, so the stamp is trusted, as it always was.
     *
     * @param processInstanceId the instance id
     * @return true when the instance is running or recorded in the history
     */
    public boolean isProcessInstanceKnown(String processInstanceId) {
        if (getProcessInstance(processInstanceId) != null) {
            return true;
        }
        if (getHistoryLevel() == HistoryLevel.NONE) {
            return true;
        }
        return processEngine.getHistoryService()
                            .createHistoricProcessInstanceQuery()
                            .processInstanceId(processInstanceId)
                            .processInstanceTenantId(getTenantId())
                            .count() > 0;
    }

    /**
     * Whether the instance ran to its end - finished by the flow itself (an end event, a terminate end
     * event), not cancelled. The read behind a restart refusal: a fresh instance for a record whose
     * flow already completed re-runs every step over a record in its final status (#8189), while a
     * cancelled instance - a stuck or dead-lettered one an operator cleared - is the restart's purpose.
     * An instance that ended before Flowable recorded the state has none, and then only a cancel left a
     * delete reason behind. With the history level at {@code none} an instance that is not running is
     * assumed completed, as {@link #isProcessInstanceKnown(String)} trusts the stamp.
     *
     * @param processInstanceId the instance id
     * @return true when the instance completed
     */
    public boolean isProcessInstanceCompleted(String processInstanceId) {
        if (getProcessInstance(processInstanceId) != null) {
            return false;
        }
        if (getHistoryLevel() == HistoryLevel.NONE) {
            return true;
        }
        HistoricProcessInstance ended = processEngine.getHistoryService()
                                                     .createHistoricProcessInstanceQuery()
                                                     .processInstanceId(processInstanceId)
                                                     .processInstanceTenantId(getTenantId())
                                                     .finished()
                                                     .singleResult();
        if (ended == null) {
            return false;
        }
        return ended.getState() != null ? "completed".equals(ended.getState()) : ended.getDeleteReason() == null;
    }

    /**
     * The history level the engine runs with.
     *
     * @return the level
     */
    public HistoryLevel getHistoryLevel() {
        return processEngine.getProcessEngineConfiguration()
                            .getHistoryLevel();
    }

    public long processDefinitionsCount() {
        return processEngine.getRepositoryService()
                            .createProcessDefinitionQuery()
                            .count();
    }

    public long getProcessInstancesCount() {
        return processEngine.getRuntimeService()
                            .createProcessInstanceQuery()
                            .count();
    }

    public long getFinishedHistoricProcessInstancesCount() {
        return processEngine.getHistoryService()
                            .createHistoricProcessInstanceQuery()
                            .finished()
                            .count();
    }

    public long getTotalCompletedTasksCount() {
        return processEngine.getHistoryService()
                            .createHistoricTaskInstanceQuery()
                            .finished()
                            .count();
    }

    public long getCompletedTasksForToday() {
        return processEngine.getHistoryService()
                            .createHistoricTaskInstanceQuery()
                            .finished()
                            .taskCompletedAfter(new Date(System.currentTimeMillis() - secondsForDays(1)))
                            .count();
    }

    private long secondsForDays(int days) {
        int hour = 60 * 60 * 1000;
        int day = 24 * hour;
        return (long) days * day;
    }

    public long getCompletedActivities() {
        return processEngine.getHistoryService()
                            .createHistoricActivityInstanceQuery()
                            .finished()
                            .count();
    }

    public String getProcessDefinitionXmlById(String processDefinitionId) {
        flowableArtefactsValidator.validateProcessDefinitionId(processDefinitionId);

        try {

            InputStream processModel = processEngine.getRepositoryService()
                                                    .getProcessModel(processDefinitionId);
            return IOUtils.toString(processModel, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Error reading BPMN file for: " + processDefinitionId, ex);
        }
    }

    /**
     * Reports where a running process instance currently sits, per activity.
     *
     * <p>
     * An active execution is only half the evidence. Flowable deactivates an execution as soon as an
     * asynchronous attempt fails - its {@code JobRetryCmd} moves the job to the timer-job table and
     * clears the active flag - and {@code RuntimeService#getActiveActivityIds} reports active
     * executions only, so a step waiting between retry attempts is invisible there and only its own
     * pending job still names it. Executable and timer jobs therefore count towards {@code positive}
     * alongside the active executions, by the higher of the two counts rather than by their sum: a
     * token that has not failed yet is active <em>and</em> job-bearing, so adding the two would report
     * every pending asynchronous step twice. Dead-lettered jobs stay {@code negative}.
     *
     * <p>
     * A retrying step is deliberately counted as {@code positive} - it is the step the instance is on,
     * and its failure is already visible as the job's exception message and as {@code negative} once
     * the retries are exhausted.
     *
     * @param processInstanceId the process instance id
     * @return the counters per activity id, empty when no such instance runs in the current tenant
     */
    public Map<String, ActivityStatusData> getProcessInstanceActiveActivityIds(String processInstanceId) {
        ProcessInstance processInstance = getProcessInstance(processInstanceId);
        if (null == processInstance) {
            return Collections.emptyMap();
        }

        Map<String, Integer> activeExecutions = countByValue(processEngine.getRuntimeService()
                                                                          .getActiveActivityIds(processInstance.getId()));
        // Merged by the higher count, never added, because the two sources overlap on every token that
        // has not failed yet. That undercounts only an element hosting both a waiting token and a
        // retrying one - an asynchronous task behind a loop or a fan-in - which would take a further
        // per-activity execution query to tell apart.
        Map<String, Integer> pendingJobs = countByElementId(getPendingJobs(processInstanceId));
        List<Job> deadLetterJobs = processEngine.getManagementService()
                                                .createDeadLetterJobQuery()
                                                .processInstanceId(processInstanceId)
                                                .list();
        // An item of a multi-instance step stays active when its job is dead-lettered (#9900): it is
        // counted as failed only.
        failedYetActive(processInstanceId, deadLetterJobs).forEach(
                activityId -> activeExecutions.computeIfPresent(activityId, (id, tokens) -> tokens > 1 ? tokens - 1 : null));

        Map<String, ActivityStatusData> statuses = new HashMap<>();
        activeExecutions.forEach((activityId, tokens) -> statusOf(statuses, activityId).positive = tokens);
        pendingJobs.forEach((activityId, jobs) -> {
            ActivityStatusData status = statusOf(statuses, activityId);
            status.positive = Math.max(status.positive, jobs);
        });
        countByElementId(deadLetterJobs).forEach((activityId, jobs) -> statusOf(statuses, activityId).negative = jobs);
        activeExecutions.keySet()
                        .forEach(activityId -> countAnswers(processInstance, activityId, statusOf(statuses, activityId)));

        return statuses;
    }

    private List<String> failedYetActive(String processInstanceId, List<Job> deadLetterJobs) {
        if (deadLetterJobs.isEmpty()) {
            return List.of();
        }
        Set<String> failedExecutionIds = deadLetterJobs.stream()
                                                       .map(Job::getExecutionId)
                                                       .collect(Collectors.toSet());
        return activeExecutions(Set.of(processInstanceId)).stream()
                                                          .filter(execution -> failedExecutionIds.contains(execution.getId()))
                                                          .map(Execution::getActivityId)
                                                          .toList();
    }

    /**
     * How many of the people a step asks per row (#9891) have answered - read off the recorded answers,
     * so a task that ended because its row was deleted is not taken for one.
     */
    private void countAnswers(ProcessInstance processInstance, String activityId, ActivityStatusData status) {
        BpmnModel bpmnModel = processEngine.getRepositoryService()
                                           .getBpmnModel(processInstance.getProcessDefinitionId());
        Optional<String> step =
                bpmnModel.getFlowElement(activityId) instanceof UserTask userTask ? property(userTask, TaskRows.ROWS_PROPERTY)
                        : Optional.empty();
        if (step.isEmpty()) {
            return;
        }
        Map<String, Object> variables = processEngine.getRuntimeService()
                                                     .getVariables(processInstance.getId(), List.of(TaskRows.rowsVariable(step.get()),
                                                             TaskRows.answersVariable(step.get())));
        status.answered = (int) TaskRows.answers(variables.get(TaskRows.answersVariable(step.get())))
                                        .stream()
                                        .filter(answer -> !answer.withdrawn())
                                        .count();
        status.asked = variables.get(TaskRows.rowsVariable(step.get())) instanceof List<?> rows ? rows.size() : 0;
    }

    /**
     * The activity ids a running process instance occupies: its active executions plus the elements of
     * its pending jobs, which are the only evidence left for a step parked between retry attempts.
     *
     * @param processInstance the already resolved process instance
     * @return the occupied activity ids without duplicates, active executions first
     */
    public List<String> getProcessInstanceActivityIds(ProcessInstance processInstance) {
        Set<String> activityIds = new LinkedHashSet<>(processEngine.getRuntimeService()
                                                                   .getActiveActivityIds(processInstance.getId()));
        activityIds.addAll(elementIds(getPendingJobs(processInstance.getId())));

        return List.copyOf(activityIds);
    }

    /**
     * Where each of the given process instances sits, in a fixed number of statements rather than three
     * per instance.
     *
     * <p>
     * The evidence is the same as for a single instance - active executions plus the elements of the
     * pending jobs - gathered in three queries and grouped in memory: one execution query over all the
     * given ids, and the two job queries over the current tenant, whose rows are only the jobs waiting
     * to run and are then matched against the ids asked for. Flowable's job queries take a single
     * process-instance id, so the tenant is the narrowest batch filter available; a listing of a few
     * hundred instances is what this is for, and it is what the Monitoring shell polls every 30 s
     * (<a href="https://github.com/eclipse-dirigible/dirigible/issues/7250">#7250</a>).
     *
     * <p>
     * An execution counts only while it is active, matching {@code RuntimeService#getActiveActivityIds}
     * - the query itself cannot filter on the flag, so an inactive scope execution, the parent of a
     * subprocess or of a multi-instance body, is dropped here instead of being reported as a second
     * activity of the instance.
     *
     * @param processInstances the already resolved process instances
     * @return the occupied activity ids per process instance id, active executions first; an instance
     *         occupying none is absent
     */
    public Map<String, List<String>> getProcessInstanceActivityIds(List<ProcessInstance> processInstances) {
        Set<String> processInstanceIds = processInstances.stream()
                                                         .map(ProcessInstance::getId)
                                                         .collect(Collectors.toCollection(LinkedHashSet::new));
        if (processInstanceIds.isEmpty()) {
            return Collections.emptyMap();
        }

        Map<String, Set<String>> activityIds = new HashMap<>();
        activeExecutions(processInstanceIds).forEach(
                execution -> record(activityIds, processInstanceIds, execution.getProcessInstanceId(), execution.getActivityId()));
        pendingJobs().forEach(job -> record(activityIds, processInstanceIds, job.getProcessInstanceId(), job.getElementId()));

        return activityIds.entrySet()
                          .stream()
                          .collect(Collectors.toMap(Map.Entry::getKey, entry -> List.copyOf(entry.getValue())));
    }

    /**
     * The process instances that stay open although nothing is left in them to wait for: two paths
     * ended in the same moment, each saw the other one as still running, and neither ended the instance
     * (<a href="https://github.com/eclipse-dirigible/dirigible/issues/9899">#9899</a>).
     *
     * <p>
     * An operator may delete an instance because of this, so only what is certain is reported: an
     * instance without any execution under it, or with a subprocess that has none. The engine writes
     * the executions of a path in the transaction that ends the previous step, and all of them are read
     * here by one statement, so an instance at work does not show without them. What legitimately has
     * none is left out, although some of it may be stuck as well: a subprocess that is an item of a
     * multi-instance (a finished item keeps its execution until the last one is done), one that starts
     * or ends in a job, an ad-hoc one, and a called process whose end the caller learns of in a job.
     * What the engine only keeps for a later compensation does not count as a path.
     *
     * @param processInstances the already resolved process instances
     * @return the ids of those with nothing left to wait for
     */
    public Set<String> getProcessInstancesWithNothingToWaitFor(List<ProcessInstance> processInstances) {
        if (processInstances.isEmpty()) {
            return Set.of();
        }
        Set<String> processInstanceIds = processInstances.stream()
                                                         .map(ProcessInstance::getId)
                                                         .collect(Collectors.toSet());
        Map<String, ExecutionEntity> executions = processEngine.getRuntimeService()
                                                               .createExecutionQuery()
                                                               .processInstanceIds(processInstanceIds)
                                                               .executionTenantId(getTenantId())
                                                               .list()
                                                               .stream()
                                                               .map(ExecutionEntity.class::cast)
                                                               .filter(execution -> !execution.isEventScope())
                                                               .collect(Collectors.toMap(ExecutionEntity::getId, Function.identity()));
        Set<String> parentIds = executions.values()
                                          .stream()
                                          .map(ExecutionEntity::getParentId)
                                          .collect(Collectors.toSet());
        return executions.values()
                         .stream()
                         .filter(execution -> !parentIds.contains(execution.getId()))
                         .filter(execution -> execution.isProcessInstanceType() ? !isEndReportedInAJob(execution)
                                 : isSubProcessWithPaths(execution, executions.get(execution.getParentId())))
                         .map(ExecutionEntity::getProcessInstanceId)
                         .collect(Collectors.toSet());
    }

    private boolean isSubProcessWithPaths(ExecutionEntity execution, ExecutionEntity parent) {
        if (execution.isMultiInstanceRoot() || parent == null || parent.isMultiInstanceRoot()) {
            return false;
        }
        return findElement(execution) instanceof SubProcess subProcess && !(subProcess instanceof AdhocSubProcess)
                && !subProcess.isAsynchronous() && !subProcess.isAsynchronousLeave();
    }

    /** The job is the caller's, and may wait for a retry, or be a dead letter or suspended. */
    private boolean isEndReportedInAJob(ExecutionEntity processInstance) {
        if (processInstance.getSuperExecutionId() == null) {
            return false;
        }
        Execution caller = processEngine.getRuntimeService()
                                        .createExecutionQuery()
                                        .executionId(processInstance.getSuperExecutionId())
                                        .singleResult();
        return caller instanceof ExecutionEntity call && findElement(call) instanceof CallActivity callActivity
                && callActivity.isCompleteAsync();
    }

    private FlowElement findElement(ExecutionEntity execution) {
        return execution.getActivityId() == null ? null
                : processEngine.getRepositoryService()
                               .getBpmnModel(execution.getProcessDefinitionId())
                               .getFlowElement(execution.getActivityId());
    }

    private static void record(Map<String, Set<String>> activityIds, Set<String> processInstanceIds, String processInstanceId,
            String activityId) {
        if (null == activityId || !processInstanceIds.contains(processInstanceId)) {
            return;
        }
        activityIds.computeIfAbsent(processInstanceId, id -> new LinkedHashSet<>())
                   .add(activityId);
    }

    /**
     * The active child executions of the given process instances. The active flag is not a query
     * criterion in Flowable, so it is read off the returned rows, which are execution entities; an
     * implementation that does not expose the flag is taken at face value rather than dropped.
     *
     * @param processInstanceIds the process instance ids
     * @return the active child executions
     */
    private List<Execution> activeExecutions(Set<String> processInstanceIds) {
        List<Execution> executions = processEngine.getRuntimeService()
                                                  .createExecutionQuery()
                                                  .processInstanceIds(processInstanceIds)
                                                  .onlyChildExecutions()
                                                  .executionTenantId(getTenantId())
                                                  .list();

        return executions.stream()
                         .filter(execution -> !(execution instanceof DelegateExecution delegate) || delegate.isActive())
                         .toList();
    }

    /**
     * The jobs the current tenant is waiting on, executable and timer alike - the batch counterpart of
     * {@link #getPendingJobs(String)}.
     *
     * @return the pending jobs
     */
    private List<Job> pendingJobs() {
        ManagementService managementService = processEngine.getManagementService();

        List<Job> pendingJobs = new ArrayList<>(managementService.createJobQuery()
                                                                 .jobTenantId(getTenantId())
                                                                 .list());
        pendingJobs.addAll(managementService.createTimerJobQuery()
                                            .jobTenantId(getTenantId())
                                            .list());

        return pendingJobs;
    }

    /**
     * The jobs a process instance is waiting on: the executable ones, including a job an executor
     * currently holds, and the timer ones, where a failed job with retries left is parked between
     * attempts.
     *
     * @param processInstanceId the process instance id
     * @return the pending jobs
     */
    private List<Job> getPendingJobs(String processInstanceId) {
        ManagementService managementService = processEngine.getManagementService();

        List<Job> pendingJobs = new ArrayList<>(managementService.createJobQuery()
                                                                 .processInstanceId(processInstanceId)
                                                                 .list());
        pendingJobs.addAll(managementService.createTimerJobQuery()
                                            .processInstanceId(processInstanceId)
                                            .list());

        return pendingJobs;
    }

    private static ActivityStatusData statusOf(Map<String, ActivityStatusData> statuses, String activityId) {
        return statuses.computeIfAbsent(activityId, id -> new ActivityStatusData());
    }

    private static Map<String, Integer> countByElementId(List<? extends Job> jobs) {
        return countByValue(elementIds(jobs));
    }

    /**
     * The flow elements the given jobs belong to. A job bound to no element - an asynchronous variable
     * write, a process-instance migration - contributes nothing.
     *
     * @param jobs the jobs
     * @return the element ids, duplicates kept
     */
    private static List<String> elementIds(List<? extends Job> jobs) {
        return jobs.stream()
                   .map(Job::getElementId)
                   .filter(Objects::nonNull)
                   .toList();
    }

    private static Map<String, Integer> countByValue(List<String> values) {
        Map<String, Integer> counts = new HashMap<>();
        values.forEach(value -> counts.merge(value, 1, Integer::sum));

        return counts;
    }

    public Map<String, ActivityStatusData> getProcessDefinitionActiveActivityIds(String processDefinitionId) {
        ProcessDefinition processDefinition = getProcessDefinitionById(processDefinitionId);
        if (null == processDefinition) {
            return Collections.emptyMap();
        }

        processEngine.getTaskService()
                     .createTaskQuery()
                     .processDefinitionId(processDefinitionId)
                     .suspended()
                     .list();

        RuntimeService runtimeService = processEngine.getRuntimeService();
        List<Execution> executions = runtimeService.createExecutionQuery()
                                                   .onlyChildExecutions()
                                                   .processDefinitionId(processDefinitionId)
                                                   .list();
        List<String> allActiveActivityIds = executions.stream()
                                                      .map(Execution::getActivityId)
                                                      .collect(Collectors.toList());

        List<Job> jobs = processEngine.getManagementService()
                                      .createDeadLetterJobQuery()
                                      .processDefinitionId(processDefinitionId)
                                      .list();

        List<String> negativeActiveActivityIds = jobs.stream()
                                                     .map(Job::getElementId)
                                                     .collect(Collectors.toList());

        Map<String, ActivityStatusData> statuses = new HashMap<>();
        for (String each : allActiveActivityIds) {
            ActivityStatusData data = statuses.get(each);
            if (data == null) {
                data = new ActivityStatusData();
                data.positive = 1;
                statuses.put(each, data);
                continue;
            }
            data.positive += 1;
        }
        for (String negative : negativeActiveActivityIds) {
            ActivityStatusData data = statuses.get(negative);
            if (data == null) {
                data = new ActivityStatusData();
                data.negative = 1;
                statuses.put(negative, data);
                continue;
            }
            data.negative += 1;
            data.positive -= 1;
        }

        return statuses;
    }

    public ProcessDefinition getProcessDefinitionById(String processDefinitionId) {
        return processEngine.getRepositoryService()
                            .createProcessDefinitionQuery()
                            .processDefinitionTenantId(getTenantId())
                            .processDefinitionId(processDefinitionId)
                            .singleResult();
    }
}
