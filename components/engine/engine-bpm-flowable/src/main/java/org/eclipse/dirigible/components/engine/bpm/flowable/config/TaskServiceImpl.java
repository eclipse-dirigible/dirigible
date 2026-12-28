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

import org.eclipse.dirigible.commons.api.helpers.GsonHelper;
import org.eclipse.dirigible.components.api.security.ActAsFacade;
import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.components.base.context.LoginIdentity;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.bpm.flowable.TaskService;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.TaskData;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.PrincipalType;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.runtime.DataObject;
import org.flowable.engine.task.Attachment;
import org.flowable.engine.task.Comment;
import org.flowable.engine.task.Event;
import org.flowable.form.api.FormInfo;
import org.flowable.identitylink.api.IdentityLink;
import org.flowable.task.api.Task;
import org.flowable.task.api.TaskBuilder;
import org.flowable.task.api.TaskInfoQuery;
import org.flowable.task.api.TaskQuery;
import org.flowable.task.service.impl.persistence.entity.TaskEntityImpl;
import org.flowable.variable.api.persistence.entity.VariableInstance;
import org.flowable.variable.service.impl.persistence.entity.VariableInstanceEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeanUtils;

import java.io.InputStream;
import java.util.*;

/**
 * The Class TaskServiceImpl. NOTE! - all methods in the class should be tenant aware
 */
class TaskServiceImpl implements TaskService {

    private static final Logger LOGGER = LoggerFactory.getLogger(TaskServiceImpl.class);

    private final org.flowable.engine.TaskService flowableTaskService;
    private final RuntimeService runtimeService;
    private final TenantContext tenantContext;
    private final FlowableArtefactsValidator flowableArtefactsValidator;

    TaskServiceImpl(org.flowable.engine.TaskService flowableTaskService, RuntimeService runtimeService, TenantContext tenantContext,
            FlowableArtefactsValidator flowableArtefactsValidator) {
        this.flowableTaskService = flowableTaskService;
        this.runtimeService = runtimeService;
        this.tenantContext = tenantContext;
        this.flowableArtefactsValidator = flowableArtefactsValidator;
    }

    @Override
    public long getTasksCount() {
        return flowableTaskService.createTaskQuery()
                                  .taskTenantId(getTenantId())
                                  .count();
    }

    @Override
    public void unclaimTask(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.unclaim(taskId);
    }

    @Override
    public String getTasks() {
        List<TaskData> tasksData = new ArrayList<>();
        List<Task> tasks = flowableTaskService.createTaskQuery()
                                              .taskTenantId(getTenantId())
                                              .list();
        for (Task task : tasks) {
            TaskData taskData = new TaskData();
            BeanUtils.copyProperties(task, taskData);
            tasksData.add(taskData);
        }
        return GsonHelper.toJson(tasksData);
    }

    private String getTenantId() {
        Tenant currentTenant = tenantContext.getCurrentTenant();
        LOGGER.debug("Current tenant is [{}]", currentTenant);
        return currentTenant.getId();
    }

    @Override
    public Task newTask() {
        Task task = flowableTaskService.newTask();
        task.setTenantId(getTenantId());
        return task;
    }

    @Override
    public Task newTask(String taskId) {
        Task task = flowableTaskService.newTask(taskId);
        task.setTenantId(getTenantId());
        return task;
    }

    @Override
    public TaskBuilder createTaskBuilder() {
        return flowableTaskService.createTaskBuilder();
    }

    @Override
    public void saveTask(Task task) {
        task.setTenantId(getTenantId());
        flowableTaskService.saveTask(task);
    }

    @Override
    public void bulkSaveTasks(Collection<Task> taskList) {
        taskList.forEach(t -> t.setTenantId(getTenantId()));
        flowableTaskService.bulkSaveTasks(taskList);
    }

    @Override
    public void deleteTask(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.deleteTask(taskId);
    }

    @Override
    public void deleteTasks(Collection<String> taskIds) {
        flowableArtefactsValidator.validateTasks(taskIds);

        flowableTaskService.deleteTasks(taskIds);
    }

    @Override
    public void deleteTask(String taskId, boolean cascade) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.deleteTask(taskId, cascade);
    }

    @Override
    public void deleteTasks(Collection<String> taskIds, boolean cascade) {
        flowableArtefactsValidator.validateTasks(taskIds);

        flowableTaskService.deleteTasks(taskIds, cascade);
    }

    @Override
    public void deleteTask(String taskId, String deleteReason) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.deleteTask(taskId, deleteReason);
    }

    @Override
    public void deleteTasks(Collection<String> taskIds, String deleteReason) {
        flowableArtefactsValidator.validateTasks(taskIds);

        flowableTaskService.deleteTasks(taskIds, deleteReason);
    }

    @Override
    public void claim(String taskId, String userId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.claim(taskId, userId);
    }

    @Override
    public Map<String, Object> getTaskVariables(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariables(taskId);
    }

    @Override
    public void setTaskVariable(String taskId, String variableName, Object variable) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.setVariable(taskId, variableName, variable);
    }

    @Override
    public void completeTask(String taskId, String variables) {
        completeTask(taskId, ProcessVariables.fromJson(variables));
    }

    @Override
    public void completeTask(String taskId, Map<String, Object> variables) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.complete(taskId, variables);
    }

    @Override
    public List<Task> findTasks(String processInstanceId, PrincipalType type) {
        return findTasks(processInstanceId, type, false);
    }

    @Override
    public List<Task> findTasksWithProcessVariables(String processInstanceId, PrincipalType type) {
        return findTasks(processInstanceId, type, true);
    }

    private List<Task> findTasks(String processInstanceId, PrincipalType type, boolean withProcessVariables) {
        if (UserFacade.getUserRoles()
                      .isEmpty()) {
            return Collections.emptyList();
        }
        TaskInfoQuery<TaskQuery, Task> taskQuery = prepareQuery(type);
        taskQuery.processInstanceId(processInstanceId);
        if (withProcessVariables) {
            includeListingData(taskQuery);
        }
        List<Task> tasks = taskQuery.list();
        if (withProcessVariables) {
            attachRowVariables(tasks);
        }
        return tasks;
    }

    private TaskInfoQuery<TaskQuery, Task> prepareQuery(PrincipalType type) {
        TaskQuery taskQuery = flowableTaskService.createTaskQuery()
                                                 .taskTenantId(getTenantId());
        if (PrincipalType.CANDIDATE_GROUPS.equals(type)) {
            // The "available" bucket: a task is reachable by its candidate GROUPS (the user's roles) or by
            // its candidate USERS (the user named directly). Flowable ORs the two conditions and still
            // restricts to unassigned tasks. Neither identity is impersonated - candidate visibility stays
            // the REAL user's, beside the groups it sits with; act-as moves only the assignee bucket.
            return taskQuery.taskCandidateGroupIn(UserFacade.getUserRoles())
                            .taskCandidateUser(UserFacade.getName());
        } else if (PrincipalType.ASSIGNEE.equals(type)) {
            // assignee = the effective identity: under act-as (delegated entry) the Inbox serves
            // the acting identity's own tasks, e.g. a personal-assigned submit task
            // a claim records the login as signed in, an assignment to a record's owner the stored
            // (canonical) identity value - both are this user's tasks, matched exactly
            return taskQuery.taskAssigneeIds(LoginIdentity.assigneesOf(ActAsFacade.effectiveUser()));
        } else if (PrincipalType.ALL.equals(type)) {
            // every task of the instance, whoever it is addressed to - the operator's view, behind the
            // operator role gate on the /bpm-processes endpoints; the tenant filter above still applies
            return taskQuery;
        } else {
            throw new IllegalArgumentException("Unrecognised principal type: " + type);
        }
    }

    @Override
    public List<Task> findTasks(PrincipalType type) {
        return findTasks(type, false);
    }

    @Override
    public boolean isTaskAddressedToCaller(String taskId) {
        if (taskId == null || UserFacade.getUserRoles()
                                        .isEmpty()) {
            // findTasks lists nothing for a caller without roles - the same answer here
            return false;
        }
        return isAddressed(PrincipalType.CANDIDATE_GROUPS, taskId) || isAddressed(PrincipalType.ASSIGNEE, taskId);
    }

    /**
     * The listing's own query for {@code type}, restricted to the one task and counted (issue #9241).
     */
    private boolean isAddressed(PrincipalType type, String taskId) {
        TaskInfoQuery<TaskQuery, Task> taskQuery = prepareQuery(type);
        taskQuery.taskId(taskId);
        return taskQuery.count() > 0;
    }

    @Override
    public List<Task> findTasksWithProcessVariables(PrincipalType type) {
        return findTasks(type, true);
    }

    /**
     * The tasks addressed to the given principal, optionally with their process variables joined in.
     * {@code includeProcessVariables} makes Flowable fetch the variables WITH the tasks - one statement
     * for the whole listing, instead of the variable query per task a caller reading
     * {@code getVariables(taskId)} in a loop would issue (issue #7141).
     *
     * @param type the principal the tasks are addressed to
     * @param withProcessVariables whether to load each task's process variables
     * @return the tasks
     */
    private List<Task> findTasks(PrincipalType type, boolean withProcessVariables) {
        if (UserFacade.getUserRoles()
                      .isEmpty()) {
            return Collections.emptyList();
        }
        TaskInfoQuery<TaskQuery, Task> taskQuery = prepareQuery(type);
        if (withProcessVariables) {
            includeListingData(taskQuery);
        }
        List<Task> tasks = taskQuery.list();
        if (withProcessVariables) {
            attachRowVariables(tasks);
        }
        return tasks;
    }

    @Override
    public List<Task> findTasksWithProcessVariables(PrincipalType type, int offset, int limit) {
        if (UserFacade.getUserRoles()
                      .isEmpty()) {
            return Collections.emptyList();
        }
        TaskInfoQuery<TaskQuery, Task> taskQuery = prepareQuery(type);
        // the identity links ride the page query; the process variables are read for the page apart
        // (issue #9346) - see attachProcessVariables
        taskQuery.includeIdentityLinks();
        // newest first: a page of an inbox is the work that just arrived, and a stable order is what
        // makes offset paging mean anything (the id breaks ties between tasks created in one instant)
        taskQuery.orderByTaskCreateTime()
                 .desc()
                 .orderByTaskId()
                 .desc();
        List<Task> page = taskQuery.listPage(Math.max(0, offset), Math.max(1, limit));
        attachProcessVariables(page);
        return page;
    }

    /**
     * Loads the process variables of a page's tasks in one read by process instance and hands each task
     * its own, so {@link Task#getProcessVariables()} answers as with {@code includeProcessVariables}
     * (issue #9346). Joined into the page query, the variables multiplied with the identity links: a
     * task came back once per variable TIMES once per link, ~62 000 rows for a page of 1 000 tasks with
     * 31 variables and two candidate groups, and that product - not the number of open tasks - was what
     * the page cost. Read apart, it is a row per link plus a row per variable.
     *
     * @param page the tasks of the page
     */
    private void attachProcessVariables(List<Task> page) {
        List<String> instanceIds = page.stream()
                                       .map(Task::getProcessInstanceId)
                                       .filter(Objects::nonNull)
                                       .distinct()
                                       .toList();
        Map<String, List<VariableInstanceEntity>> variables = variablesOf(instanceIds);
        for (Task task : page) {
            if (task instanceof TaskEntityImpl entity) {
                entity.setQueryVariables(new ArrayList<>(variables.getOrDefault(task.getProcessInstanceId(), List.of())));
            }
        }
        attachRowVariables(page);
    }

    /**
     * Gives each task of a flow run per row (issue #9891) the variables naming its row, over the
     * document's of the same name: the flow's execution carries them, so the instance's alone would
     * list every row's task as the document. Read only for the instances that run such a flow, which
     * their {@code <step>Rows} variable tells - every other listing costs what it did.
     *
     * @param tasks the listed tasks, with the variables of their instances
     */
    private void attachRowVariables(List<Task> tasks) {
        Map<String, TaskEntityImpl> byExecution = new HashMap<>();
        Set<String> instances = new HashSet<>();
        for (Task task : tasks) {
            if (task instanceof TaskEntityImpl entity && entity.getProcessVariables()
                                                               .keySet()
                                                               .stream()
                                                               .anyMatch(RowFlows::isRowsVariable)) {
                byExecution.put(entity.getExecutionId(), entity);
                instances.add(entity.getProcessInstanceId());
            }
        }
        Map<String, List<TaskEntityImpl>> byRow = new HashMap<>();
        List<String> instanceIds = List.copyOf(instances);
        for (int from = 0; from < instanceIds.size(); from += PROCESS_INSTANCE_ID_CHUNK) {
            runtimeService.createExecutionQuery()
                          .processInstanceIds(chunk(instanceIds, from))
                          .list()
                          .stream()
                          .filter(execution -> byExecution.containsKey(execution.getId()) && !execution.getProcessInstanceId()
                                                                                                       .equals(execution.getParentId()))
                          .forEach(execution -> byRow.computeIfAbsent(execution.getParentId(), id -> new ArrayList<>())
                                                     .add(byExecution.get(execution.getId())));
        }
        // Of two variables of one name the later one is answered.
        variablesOf(List.copyOf(byRow.keySet())).forEach((row, own) -> byRow.get(row)
                                                                            .forEach(task -> task.getQueryVariables()
                                                                                                 .addAll(own)));
    }

    /**
     * The variables each execution carries itself, in one read per {@link #PROCESS_INSTANCE_ID_CHUNK}.
     */
    private Map<String, List<VariableInstanceEntity>> variablesOf(List<String> executionIds) {
        Map<String, List<VariableInstanceEntity>> variables = new HashMap<>();
        for (int from = 0; from < executionIds.size(); from += PROCESS_INSTANCE_ID_CHUNK) {
            runtimeService.createVariableInstanceQuery()
                          .executionIds(chunk(executionIds, from))
                          .excludeTaskVariables()
                          .list()
                          .forEach(variable -> variables.computeIfAbsent(variable.getExecutionId(), id -> new ArrayList<>())
                                                        .add((VariableInstanceEntity) variable));
        }
        return variables;
    }

    private static Set<String> chunk(List<String> ids, int from) {
        return new HashSet<>(ids.subList(from, Math.min(ids.size(), from + PROCESS_INSTANCE_ID_CHUNK)));
    }

    /** The most ids one variable read puts into its IN list - below every supported database's cap. */
    private static final int PROCESS_INSTANCE_ID_CHUNK = 500;

    @Override
    public long countTasks(PrincipalType type) {
        if (UserFacade.getUserRoles()
                      .isEmpty()) {
            return 0;
        }
        return prepareQuery(type).count();
    }

    /**
     * What a listing row needs, joined into the task query itself: the process variables the row's
     * subject is derived from (issue #7141) and the identity links its candidate users and groups are
     * read from - which used to be one statement per row (issue #7977).
     *
     * @param taskQuery the listing query
     */
    private static void includeListingData(TaskInfoQuery<TaskQuery, Task> taskQuery) {
        taskQuery.includeProcessVariables()
                 .includeIdentityLinks();
    }

    @Override
    public long countTasksByAssignee(String assignee) {
        return flowableTaskService.createTaskQuery()
                                  .taskTenantId(getTenantId())
                                  .taskAssigneeIds(LoginIdentity.assigneesOf(assignee))
                                  .count();
    }

    @Override
    public List<IdentityLink> getTaskIdentityLinks(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getIdentityLinksForTask(taskId);
    }

    @Override
    public List<IdentityLink> getListedTaskIdentityLinks(String taskId) {
        return flowableTaskService.getIdentityLinksForTask(taskId);
    }

    @Override
    public void setTaskVariables(String taskId, Map<String, Object> variables) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.setVariables(taskId, variables);
    }

    @Override
    public Object getTaskVariable(String taskId, String variableName) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariable(taskId, variableName);
    }

    @Override
    public void claimTask(String taskId, String userId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.claim(taskId, userId);
    }

    @Override
    public void unclaim(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.unclaim(taskId);
    }

    @Override
    public void startProgress(String taskId, String userId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.startProgress(taskId, userId);
    }

    @Override
    public void suspendTask(String taskId, String userId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.suspendTask(taskId, userId);
    }

    @Override
    public void activateTask(String taskId, String userId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.activateTask(taskId, userId);
    }

    @Override
    public void delegateTask(String taskId, String userId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.delegateTask(taskId, userId);
    }

    @Override
    public void resolveTask(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.resolveTask(taskId);
    }

    @Override
    public void resolveTask(String taskId, Map<String, Object> variables) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.resolveTask(taskId, variables);
    }

    @Override
    public void resolveTask(String taskId, Map<String, Object> variables, Map<String, Object> transientVariables) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.resolveTask(taskId, variables, transientVariables);
    }

    @Override
    public void complete(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.complete(taskId);
    }

    @Override
    public void complete(String taskId, String userId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.complete(taskId, userId);
    }

    @Override
    public void complete(String taskId, Map<String, Object> variables) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.complete(taskId, variables);
    }

    @Override
    public void complete(String taskId, String userId, Map<String, Object> variables) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.complete(taskId, userId, variables);
    }

    @Override
    public void complete(String taskId, Map<String, Object> variables, Map<String, Object> transientVariables) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.complete(taskId, variables, transientVariables);
    }

    @Override
    public void complete(String taskId, String userId, Map<String, Object> variables, Map<String, Object> transientVariables) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.complete(taskId, userId, variables, transientVariables);
    }

    @Override
    public void complete(String taskId, Map<String, Object> variables, boolean localScope) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.complete(taskId, variables, localScope);
    }

    @Override
    public void complete(String taskId, String userId, Map<String, Object> variables, boolean localScope) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.complete(taskId, userId, variables, localScope);
    }

    @Override
    public void completeTaskWithForm(String taskId, String formDefinitionId, String outcome, Map<String, Object> variables) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.completeTaskWithForm(taskId, formDefinitionId, outcome, variables);
    }

    @Override
    public void completeTaskWithForm(String taskId, String formDefinitionId, String outcome, String userId, Map<String, Object> variables) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.completeTaskWithForm(taskId, formDefinitionId, outcome, userId, variables);
    }

    @Override
    public void completeTaskWithForm(String taskId, String formDefinitionId, String outcome, Map<String, Object> variables,
            Map<String, Object> transientVariables) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.completeTaskWithForm(taskId, formDefinitionId, outcome, variables, transientVariables);
    }

    @Override
    public void completeTaskWithForm(String taskId, String formDefinitionId, String outcome, String userId, Map<String, Object> variables,
            Map<String, Object> transientVariables) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.completeTaskWithForm(taskId, formDefinitionId, outcome, userId, variables, transientVariables);
    }

    @Override
    public void completeTaskWithForm(String taskId, String formDefinitionId, String outcome, Map<String, Object> variables,
            boolean localScope) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.completeTaskWithForm(taskId, formDefinitionId, outcome, variables, localScope);
    }

    @Override
    public void completeTaskWithForm(String taskId, String formDefinitionId, String outcome, String userId, Map<String, Object> variables,
            boolean localScope) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.completeTaskWithForm(taskId, formDefinitionId, outcome, userId, variables, localScope);
    }

    @Override
    public FormInfo getTaskFormModel(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getTaskFormModel(taskId);
    }

    @Override
    public FormInfo getTaskFormModel(String taskId, boolean ignoreVariables) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getTaskFormModel(taskId, ignoreVariables);
    }

    @Override
    public void setAssignee(String taskId, String userId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.setAssignee(taskId, userId);
    }

    @Override
    public void setOwner(String taskId, String userId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.setOwner(taskId, userId);
    }

    @Override
    public List<IdentityLink> getIdentityLinksForTask(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getIdentityLinksForTask(taskId);
    }

    @Override
    public void addCandidateUser(String taskId, String userId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.addCandidateUser(taskId, userId);
    }

    @Override
    public void addCandidateGroup(String taskId, String groupId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.addCandidateGroup(taskId, groupId);
    }

    @Override
    public void addUserIdentityLink(String taskId, String userId, String identityLinkType) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.addUserIdentityLink(taskId, userId, identityLinkType);
    }

    @Override
    public void addGroupIdentityLink(String taskId, String groupId, String identityLinkType) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.addGroupIdentityLink(taskId, groupId, identityLinkType);
    }

    @Override
    public void deleteCandidateUser(String taskId, String userId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.deleteCandidateUser(taskId, userId);
    }

    @Override
    public void deleteCandidateGroup(String taskId, String groupId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.deleteCandidateGroup(taskId, groupId);
    }

    @Override
    public void deleteUserIdentityLink(String taskId, String userId, String identityLinkType) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.deleteUserIdentityLink(taskId, userId, identityLinkType);
    }

    @Override
    public void deleteGroupIdentityLink(String taskId, String groupId, String identityLinkType) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.deleteGroupIdentityLink(taskId, groupId, identityLinkType);
    }

    @Override
    public void setPriority(String taskId, int priority) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.setPriority(taskId, priority);
    }

    @Override
    public void setDueDate(String taskId, Date dueDate) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.setDueDate(taskId, dueDate);
    }

    @Override
    public void setVariable(String taskId, String variableName, Object value) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.setVariable(taskId, variableName, value);
    }

    @Override
    public void setVariables(String taskId, Map<String, ?> variables) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.setVariables(taskId, variables);
    }

    @Override
    public void setVariableLocal(String taskId, String variableName, Object value) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.setVariableLocal(taskId, variableName, value);
    }

    @Override
    public void setVariablesLocal(String taskId, Map<String, ?> variables) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.setVariablesLocal(taskId, variables);
    }

    @Override
    public Object getVariable(String taskId, String variableName) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariable(taskId, variableName);
    }

    @Override
    public <T> T getVariable(String taskId, String variableName, Class<T> variableClass) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariable(taskId, variableName, variableClass);
    }

    @Override
    public VariableInstance getVariableInstance(String taskId, String variableName) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariableInstance(taskId, variableName);
    }

    @Override
    public boolean hasVariable(String taskId, String variableName) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.hasVariable(taskId, variableName);
    }

    @Override
    public Object getVariableLocal(String taskId, String variableName) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariableLocal(taskId, variableName);
    }

    @Override
    public <T> T getVariableLocal(String taskId, String variableName, Class<T> variableClass) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariableLocal(taskId, variableName, variableClass);
    }

    @Override
    public VariableInstance getVariableInstanceLocal(String taskId, String variableName) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariableInstanceLocal(taskId, variableName);
    }

    @Override
    public boolean hasVariableLocal(String taskId, String variableName) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.hasVariableLocal(taskId, variableName);
    }

    @Override
    public Map<String, Object> getVariables(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariables(taskId);
    }

    @Override
    public Map<String, VariableInstance> getVariableInstances(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariableInstances(taskId);
    }

    @Override
    public Map<String, VariableInstance> getVariableInstances(String taskId, Collection<String> variableNames) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariableInstances(taskId, variableNames);
    }

    @Override
    public Map<String, Object> getVariablesLocal(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariablesLocal(taskId);
    }

    @Override
    public Map<String, Object> getVariables(String taskId, Collection<String> variableNames) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariables(taskId, variableNames);
    }

    @Override
    public Map<String, Object> getVariablesLocal(String taskId, Collection<String> variableNames) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariablesLocal(taskId, variableNames);
    }

    @Override
    public List<VariableInstance> getVariableInstancesLocalByTaskIds(Set<String> taskIds) {
        flowableArtefactsValidator.validateTasks(taskIds);

        return flowableTaskService.getVariableInstancesLocalByTaskIds(taskIds);
    }

    @Override
    public Map<String, VariableInstance> getVariableInstancesLocal(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariableInstancesLocal(taskId);
    }

    @Override
    public Map<String, VariableInstance> getVariableInstancesLocal(String taskId, Collection<String> variableNames) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getVariableInstancesLocal(taskId, variableNames);
    }

    @Override
    public void removeVariable(String taskId, String variableName) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.removeVariable(taskId, variableName);
    }

    @Override
    public void removeVariableLocal(String taskId, String variableName) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.removeVariableLocal(taskId, variableName);
    }

    @Override
    public void removeVariables(String taskId, Collection<String> variableNames) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.removeVariables(taskId, variableNames);
    }

    @Override
    public void removeVariablesLocal(String taskId, Collection<String> variableNames) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.removeVariablesLocal(taskId, variableNames);
    }

    @Override
    public Map<String, DataObject> getDataObjects(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getDataObjects(taskId);
    }

    @Override
    public Map<String, DataObject> getDataObjects(String taskId, String locale, boolean withLocalizationFallback) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getDataObjects(taskId, locale, withLocalizationFallback);
    }

    @Override
    public Map<String, DataObject> getDataObjects(String taskId, Collection<String> dataObjectNames) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getDataObjects(taskId, dataObjectNames);
    }

    @Override
    public Map<String, DataObject> getDataObjects(String taskId, Collection<String> dataObjectNames, String locale,
            boolean withLocalizationFallback) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getDataObjects(taskId, dataObjectNames, locale, withLocalizationFallback);
    }

    @Override
    public DataObject getDataObject(String taskId, String dataObject) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getDataObject(taskId, dataObject);
    }

    @Override
    public DataObject getDataObject(String taskId, String dataObjectName, String locale, boolean withLocalizationFallback) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getDataObject(taskId, dataObjectName, locale, withLocalizationFallback);
    }

    @Override
    public Comment addComment(String taskId, String processInstanceId, String message) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.addComment(taskId, processInstanceId, message);
    }

    @Override
    public Comment addComment(String taskId, String processInstanceId, String type, String message) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.addComment(taskId, processInstanceId, type, message);
    }

    @Override
    public void saveComment(Comment comment) {
        flowableArtefactsValidator.validateTask(comment.getTaskId());

        flowableTaskService.saveComment(comment);
    }

    @Override
    public void deleteComments(String taskId, String processInstanceId) {
        flowableArtefactsValidator.validateTask(taskId);

        flowableTaskService.deleteComments(taskId, processInstanceId);
    }

    @Override
    public void deleteComment(String commentId) {
        getComment(commentId);// validates the tenant

        flowableTaskService.deleteComment(commentId);
    }

    @Override
    public Comment getComment(String commentId) {
        Comment comment = flowableTaskService.getComment(commentId);
        flowableArtefactsValidator.validateComment(comment);

        return comment;
    }

    @Override
    public List<Comment> getTaskComments(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getTaskComments(taskId);
    }

    @Override
    public List<Comment> getTaskComments(String taskId, String type) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getTaskComments(taskId, type);
    }

    @Override
    public List<Comment> getCommentsByType(String type) {
        List<Comment> comments = flowableTaskService.getCommentsByType(type);
        flowableArtefactsValidator.validateComments(comments);

        return comments;
    }

    @Override
    public List<Event> getTaskEvents(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getTaskEvents(taskId);
    }

    @Override
    public Event getEvent(String eventId) {
        Event event = flowableTaskService.getEvent(eventId);
        flowableArtefactsValidator.validateEvent(event);

        return event;
    }

    @Override
    public List<Comment> getProcessInstanceComments(String processInstanceId) {
        flowableArtefactsValidator.validateProcessInstanceId(processInstanceId);

        return flowableTaskService.getProcessInstanceComments(processInstanceId);
    }

    @Override
    public List<Comment> getProcessInstanceComments(String processInstanceId, String type) {
        flowableArtefactsValidator.validateProcessInstanceId(processInstanceId);

        return flowableTaskService.getProcessInstanceComments(processInstanceId, type);
    }

    @Override
    public Attachment createAttachment(String attachmentType, String taskId, String processInstanceId, String attachmentName,
            String attachmentDescription, InputStream content) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.createAttachment(attachmentType, taskId, processInstanceId, attachmentName, attachmentDescription,
                content);
    }

    @Override
    public Attachment createAttachment(String attachmentType, String taskId, String processInstanceId, String attachmentName,
            String attachmentDescription, String url) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.createAttachment(attachmentType, taskId, processInstanceId, attachmentName, attachmentDescription, url);
    }

    @Override
    public void saveAttachment(Attachment attachment) {
        flowableArtefactsValidator.validateTask(attachment.getTaskId());

        flowableTaskService.saveAttachment(attachment);
    }

    @Override
    public InputStream getAttachmentContent(String attachmentId) {
        flowableArtefactsValidator.validateAttachment(attachmentId);

        return flowableTaskService.getAttachmentContent(attachmentId);
    }

    @Override
    public Attachment getAttachment(String attachmentId) {
        flowableArtefactsValidator.validateAttachment(attachmentId);

        return flowableTaskService.getAttachment(attachmentId);
    }

    @Override
    public List<Attachment> getTaskAttachments(String taskId) {
        flowableArtefactsValidator.validateTask(taskId);

        return flowableTaskService.getTaskAttachments(taskId);
    }

    @Override
    public List<Attachment> getProcessInstanceAttachments(String processInstanceId) {
        flowableArtefactsValidator.validateProcessInstanceId(processInstanceId);

        return flowableTaskService.getProcessInstanceAttachments(processInstanceId);
    }

    @Override
    public void deleteAttachment(String attachmentId) {
        flowableArtefactsValidator.validateAttachment(attachmentId);

        flowableTaskService.deleteAttachment(attachmentId);
    }

    @Override
    public List<Task> getSubTasks(String parentTaskId) {
        flowableArtefactsValidator.validateTask(parentTaskId);

        return flowableTaskService.getSubTasks(parentTaskId);
    }
}
