/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.endpoint;

import static java.text.MessageFormat.format;
import static org.eclipse.dirigible.components.engine.bpm.flowable.dto.ActionData.Action.RETRY;
import static org.eclipse.dirigible.components.engine.bpm.flowable.dto.ActionData.Action.SKIP;
import static org.eclipse.dirigible.components.engine.bpm.flowable.dto.TaskActionData.TaskAction.CLAIM;
import static org.eclipse.dirigible.components.engine.bpm.flowable.dto.TaskActionData.TaskAction.COMPLETE;
import static org.eclipse.dirigible.components.engine.bpm.flowable.dto.TaskActionData.TaskAction.UNCLAIM;
import static org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService.DIRIGIBLE_BPM_INTERNAL_SKIP_STEP;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.BpmProviderFlowable;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.ActionData;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.ActivityStatusData;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.HistoricProcessInstanceData;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.ProcessDefinitionData;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.ProcessInstanceData;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.ProcessLabelKeys;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.StartProcessInstanceData;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.TaskActionData;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.TaskDTO;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.ValidationErrorDTO;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.VariableData;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService;
import org.eclipse.dirigible.repository.api.RepositoryNotFoundException;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.engine.history.HistoricProcessInstance;
import org.flowable.identitylink.api.IdentityLink;
import org.flowable.identitylink.api.IdentityLinkInfo;
import org.flowable.job.api.Job;
import org.flowable.task.api.Task;
import org.flowable.variable.api.history.HistoricVariableInstance;
import org.flowable.variable.api.persistence.entity.VariableInstance;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.Nullable;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import com.fasterxml.jackson.core.JsonProcessingException;
import jakarta.annotation.security.RolesAllowed;

/**
 * Front facing REST service serving the BPM related resources and operations.
 */
@CrossOrigin
@RestController
@RequestMapping(BaseEndpoint.PREFIX_ENDPOINT_BPM)
@RolesAllowed({"ADMINISTRATOR", "DEVELOPER", "OPERATOR"})
public class BpmFlowableEndpoint extends BaseEndpoint {

    /**
     * The Constant logger.
     */
    private static final Logger logger = LoggerFactory.getLogger(BpmFlowableEndpoint.class);

    /**
     * The bpm provider flowable.
     */
    private final BpmProviderFlowable bpmProviderFlowable;

    /**
     * The bpm service.
     */
    private final BpmService bpmService;

    /**
     * Instantiates a new bpm flowable endpoint.
     *
     * @param bpmProviderFlowable the bpm provider flowable
     * @param bpmService the bpm service
     */
    BpmFlowableEndpoint(BpmProviderFlowable bpmProviderFlowable, BpmService bpmService) {
        this.bpmProviderFlowable = bpmProviderFlowable;
        this.bpmService = bpmService;
    }

    /**
     * Gets the process definition xml.
     *
     * @param id the id
     * @return the process definition xml
     */
    @GetMapping(value = "/bpm-processes/definition/bpmn", produces = "text/xml")
    public ResponseEntity<String> getProcessDefinitionXml(@RequestParam("id") Optional<String> id) {
        return ResponseEntity.ok(bpmProviderFlowable.getProcessDefinitionXmlById(id.get()));
    }

    /**
     * Get the BPM model source.
     *
     * @param workspace the workspace
     * @param project the project
     * @param path the path
     * @return the response
     * @throws JsonProcessingException exception
     */
    @GetMapping(value = "/models/{workspace}/{project}/{*path}", produces = "application/json")
    public ResponseEntity<String> getModel(@PathVariable("workspace") String workspace, @PathVariable("project") String project,
            @PathVariable("path") String path) throws JsonProcessingException {

        path = sanitizePath(path);

        String model = bpmService.getModel(workspace, project, path);

        if (model == null) {
            String error = format("Model in workspace: {0} and project {1} with path {2} does not exist.", workspace, project, path);
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, error);
        }
        return ResponseEntity.ok(model);
    }

    /**
     * Sanitize path.
     *
     * @param path the path
     * @return the string
     */
    private String sanitizePath(String path) {
        if (path.indexOf("?") > 0) {
            path = path.substring(0, path.indexOf("?"));
        } else if (path.indexOf("&") > 0) {
            path = path.substring(0, path.indexOf("&"));
        } else if (path.indexOf("/") == 0) {
            path = path.substring(1);
        }
        return path;
    }

    /**
     * Save the BPM model source.
     *
     * @param workspace the workspace
     * @param project the project
     * @param path the path
     * @param payload the payload
     * @return the response
     * @throws URISyntaxException in case of an error
     * @throws IOException exception
     */
    @PostMapping(value = "/models/{workspace}/{project}/{*path}", produces = "application/json")
    public ResponseEntity<URI> saveModel(@PathVariable("workspace") String workspace, @PathVariable("project") String project,
            @PathVariable("path") String path, @RequestBody String payload) throws URISyntaxException, IOException {

        path = sanitizePath(path);

        return ResponseEntity.ok(bpmService.saveModel(workspace, project, path, payload));
    }

    /**
     * Validate a BPMN model posted in the modeler's JSON form, returning the problems the Flowable
     * process validator found - what the editor's Validate button reports before publish. The literal
     * {@code /models/validate} path cannot match {@code /models/{workspace}/{project}/{*path}}, which
     * needs both a workspace and a project segment.
     *
     * @param payload the modeler's JSON model
     * @return the validation problems, an empty list when the model is valid
     * @throws IOException when the payload is not readable JSON
     */
    @PostMapping(value = "/models/validate", produces = "application/json")
    public ResponseEntity<List<ValidationErrorDTO>> validateModel(@RequestBody String payload) throws IOException {
        return ResponseEntity.ok(bpmService.validateModel(payload));
    }

    /**
     * Get the Stencil-Set.
     *
     * @return the response
     * @throws IOException Signals that an I/O exception has occurred.
     */
    @GetMapping(value = "/stencil-sets", produces = "application/json")
    public ResponseEntity<String> getStencilSet() throws IOException {

        String stencilSets = bpmService.getStencilSet();

        if (stencilSets == null) {
            String error = "Stencil Sets definition does not exist.";
            throw new RepositoryNotFoundException(error);
        }
        return ResponseEntity.ok(stencilSets);
    }

    /**
     * Gets the process definitions.
     *
     * @return the process definitions
     */
    @GetMapping(value = "/bpm-processes/definitions")
    public ResponseEntity<List<ProcessDefinitionData>> getProcessDefinitions(@Nullable @RequestParam("key") Optional<String> key) {
        return ResponseEntity.ok(bpmService.getProcessDefinitions(key));
    }

    /**
     * Gets the process definitions.
     *
     * @param id the id
     * @param key the key
     * @return the process definitions
     */
    @GetMapping(value = "/bpm-processes/definition")
    public ResponseEntity<ProcessDefinitionData> getProcessDefinition(@Nullable @RequestParam("id") Optional<String> id,
            @Nullable @RequestParam("key") Optional<String> key) {
        if (key.isPresent()) {
            return ResponseEntity.ok(bpmService.getProcessDefinitionByKey(key.get()));
        } else if (id.isPresent()) {
            return ResponseEntity.ok(bpmService.getProcessDefinitionById(id.get()));
        }
        return null;
    }

    /**
     * Gets the processes keys.
     *
     * @param businessKey the business key
     * @param key the key
     * @return the processes keys
     */
    @GetMapping(value = "/bpm-processes/instances")
    public ResponseEntity<List<ProcessInstanceData>> getProcessesInstances(
            @Nullable @RequestParam("businessKey") Optional<String> businessKey, @Nullable @RequestParam("key") Optional<String> key,
            @RequestParam(value = "limit", required = false) Integer limit) {
        // the Processes perspective asks for 100 - honoured in the database (dirigible #7982)
        List<ProcessInstanceData> instances = bpmService.getProcessInstances(key, businessKey, limit);
        Map<String, Optional<String>> nameKeys = new HashMap<>();
        instances.forEach(instance -> instance.setProcessDefinitionNameKey(
                nameKeys.computeIfAbsent(instance.getProcessDefinitionId(), this::processNameKey)
                        .orElse(null)));
        return ResponseEntity.ok(instances);
    }

    /**
     * The i18n key of a process' name (issue #8788). The Monitoring shell lists the processes of every
     * deployed module and has no idea which module's catalog names which process, so the key travels
     * with the instance - as it does with a task in the Inbox. A listing resolves it once per process
     * definition: a listing is typically a handful of definitions and every instance of one shares its
     * catalog, so the BPMN is read once per definition, never once per row.
     *
     * @param processDefinitionId the instance's process definition id
     * @return the translation key, empty when the process declares no catalog
     */
    private Optional<String> processNameKey(String processDefinitionId) {
        return bpmService.getProcessLabelKeys(processDefinitionId)
                         .map(ProcessLabelKeys::processNameKey);
    }

    /**
     * Gets the completed historic process instances.
     *
     * @return the process instances
     */
    /**
     * What the engine records about finished and deleted instances - surfaced so that "history: off" is
     * visible rather than silent (#7598).
     *
     * @return the history level key
     */
    @GetMapping(value = "/bpm-processes/engine")
    public ResponseEntity<Map<String, String>> getEngine() {
        return ResponseEntity.ok(Map.of("historyLevel", bpmService.getHistoryLevel()
                                                                  .getKey()));
    }

    @GetMapping(value = "/bpm-processes/historic-instances")
    public ResponseEntity<List<HistoricProcessInstanceData>> getHistoricProcessesInstances(
            @Nullable @RequestParam("definitionKey") Optional<String> definitionKey,
            @Nullable @RequestParam("businessKey") Optional<String> businessKey,
            @RequestParam(value = "limit", required = false) Integer limit) {
        // history grows without bound: the page the client asks for, in the database (dirigible #7982)
        List<HistoricProcessInstance> instances = bpmService.getCompletedProcessInstances(definitionKey, businessKey, limit);
        Map<String, Optional<String>> nameKeys = new HashMap<>();
        return ResponseEntity.ok(instances.stream()
                                          .map(instance -> new HistoricProcessInstanceData(instance,
                                                  nameKeys.computeIfAbsent(instance.getProcessDefinitionId(), this::processNameKey)
                                                          .orElse(null)))
                                          .toList());
    }

    /**
     * List historic process instance variables.
     *
     * @param processInstanceId the process instance id
     * @return process variables list
     */
    @GetMapping(value = "/bpm-processes/historic-instances/{id}/variables")
    public ResponseEntity<List<HistoricVariableInstance>> getProcessHistoricInstanceVariables(
            @PathVariable("id") String processInstanceId) {
        List<HistoricVariableInstance> variables = bpmService.getProcessHistoricInstanceVariables(processInstanceId);
        return ResponseEntity.ok(variables);
    }

    @GetMapping(value = "/bpm-processes/instance/{id}")
    public ResponseEntity<ProcessInstanceData> getProcessInstance(@PathVariable("id") String id) {
        ProcessInstanceData instance = bpmService.getProcessInstanceById(id);
        instance.setProcessDefinitionNameKey(processNameKey(instance.getProcessDefinitionId()).orElse(null));
        return ResponseEntity.ok(instance);
    }

    @PostMapping(value = "/bpm-processes/instance")
    public ResponseEntity<String> startProcess(@RequestBody StartProcessInstanceData processInstanceData) {
        return ResponseEntity.ok(bpmService.startProcess(processInstanceData.getProcessDefinitionKey(),
                processInstanceData.getBusinessKey(), processInstanceData.getParameters()));
    }

    /**
     * List active process instance variables.
     *
     * @param processInstanceId the process instance id
     * @param variableName the variable name
     * @return process variables list
     */
    @GetMapping(value = "/bpm-processes/instance/{id}/variables")
    public ResponseEntity<List<VariableInstance>> getProcessInstanceVariables(@PathVariable("id") String processInstanceId,
            @Nullable @RequestParam("variableName") Optional<String> variableName,
            @RequestParam(value = "limit", required = false) Integer limit) {
        List<VariableInstance> variables = bpmService.getProcessInstanceVariables(processInstanceId, variableName, limit);

        return ResponseEntity.ok(variables);
    }

    @GetMapping(value = "/bpm-processes/instance/{id}/tasks")
    public ResponseEntity<List<TaskDTO>> getProcessInstanceTasks(@PathVariable("id") String id,
            @RequestParam(value = "type", required = false) String type, @RequestParam(value = "limit", required = false) Integer limit) {
        // One instance's open tasks are a handful; the limit is still honoured, before the per-task
        // mapping (dirigible #7982).
        List<Task> tasks = bpmService.findTasks(id, TaskListingType.operator(type))
                                     .stream()
                                     .limit(limit != null && limit > 0 ? limit : Long.MAX_VALUE)
                                     .collect(Collectors.toList());
        return ResponseEntity.ok(mapToDTOs(tasks));
    }

    /**
     * Maps a listing's tasks, naming each one's process and business key. The keys come from ONE query
     * over the listing's instances and a definition's name is read once per definition. A task without
     * an instance (standalone), or whose instance ended after the listing was read, keeps those columns
     * empty rather than failing the listing.
     */
    private List<TaskDTO> mapToDTOs(List<Task> tasks) {
        Set<String> instanceIds = tasks.stream()
                                       .map(Task::getProcessInstanceId)
                                       .filter(Objects::nonNull)
                                       .collect(Collectors.toSet());
        Map<String, String> businessKeys = instanceIds.isEmpty() ? Map.of() : bpmService.getBusinessKeys(instanceIds);
        Map<String, String> definitionNames = new HashMap<>();
        return tasks.stream()
                    .map(task -> mapToDTO(task, businessKeys, definitionNames))
                    .collect(Collectors.toList());
    }

    private TaskDTO mapToDTO(Task task, Map<String, String> businessKeys, Map<String, String> definitionNames) {
        List<IdentityLink> identityLinks = bpmService.getTaskIdentityLinks(task.getId());

        TaskDTO dto = new TaskDTO();
        dto.setId(task.getId());
        dto.setName(task.getName());
        dto.setAssignee(task.getAssignee());
        dto.setFormKey(task.getFormKey());
        dto.setCreateTime(task.getCreateTime());
        dto.setDueDate(task.getDueDate());
        dto.setProcessInstanceId(task.getProcessInstanceId());
        dto.setProcessInstanceBusinessKey(task.getProcessInstanceId() == null ? null : businessKeys.get(task.getProcessInstanceId()));
        String definitionId = task.getProcessDefinitionId();
        dto.setProcessDefinitionId(definitionId);
        if (definitionId != null) {
            if (!definitionNames.containsKey(definitionId)) {
                definitionNames.put(definitionId, bpmService.getProcessDefinitionName(definitionId));
            }
            dto.setProcessDefinitionName(definitionNames.get(definitionId));
        }
        dto.setCandidateUsers(identityLinks.stream()
                                           .map(IdentityLinkInfo::getUserId)
                                           .filter(Objects::nonNull)
                                           .collect(Collectors.joining(",")));
        dto.setCandidateGroups(identityLinks.stream()
                                            .map(IdentityLinkInfo::getGroupId)
                                            .filter(Objects::nonNull)
                                            .collect(Collectors.joining(",")));
        return dto;
    }

    @GetMapping(value = "/bpm-processes/tasks")
    public ResponseEntity<List<TaskDTO>> getTasks(@RequestParam(value = "type", required = false) String type) {
        return ResponseEntity.ok(mapToDTOs(bpmService.findTasks(TaskListingType.operator(type))));
    }

    @GetMapping(value = "/bpm-processes/tasks/{taskId}/variables")
    public ResponseEntity<?> getTaskVariables(@PathVariable("taskId") String taskId) {
        try {
            Map<String, Object> variables = bpmService.getTaskVariables(taskId);
            TaskVariablesDTO taskVariables = new TaskVariablesDTO(variables);

            return ResponseEntity.ok(taskVariables);
        } catch (FlowableObjectNotFoundException ex) {
            logger.debug("Missing task with id [{}]", taskId, ex);
            return ResponseEntity.notFound()
                                 .build();
        }
    }

    @PostMapping(value = "/bpm-processes/tasks/{id}")
    public ResponseEntity<Void> executeTaskAction(@PathVariable("id") String id, @RequestBody TaskActionData actionData) {
        TaskRefusals.verifyAddressedToCaller(id, bpmService);
        // The same race as the Inbox's (issue #8104): a request losing it to another one acting on the
        // task is answered 409.
        return TaskActionConflict.unlessTaskGone(id, bpmService, () -> performTaskAction(id, actionData));
    }

    private ResponseEntity<Void> performTaskAction(String id, TaskActionData actionData) {
        if (CLAIM.getActionName()
                 .equals(actionData.getAction())) {
            bpmService.claimTask(id, UserFacade.getName());
        } else if (UNCLAIM.getActionName()
                          .equals(actionData.getAction())) {
            bpmService.unclaimTask(id);
        } else if (COMPLETE.getActionName()
                           .equals(actionData.getAction())) {
            if (bpmService.retireIfRecordGone(id)) {
                // The same refusal as the Inbox's (issue #8108).
                throw TaskRefusals.recordGone();
            }
            bpmService.completeTask(id, actionData.getData());
        } else {
            throw TaskRefusals.unknownAction();
        }
        return ResponseEntity.ok()
                             .build();
    }

    /**
     * Add or update active process instance variable.
     *
     * @param id the process instance id
     * @param variableData the variable data
     * @return the response entity
     */
    @PostMapping(value = "/bpm-processes/instance/{id}/variables")
    public ResponseEntity<Void> addProcessInstanceVariables(@PathVariable("id") String id, @RequestBody VariableData variableData) {
        setProcessInstanceVariable(id, variableData.getName(), variableData.getValue());
        return ResponseEntity.ok()
                             .build();
    }

    /**
     * Sets a variable on a process instance, answering {@code 404} when the instance does not belong to
     * the current tenant. The write must not reach another tenant's instance (dirigible #8078), so the
     * tenant check in the provider is surfaced as a not-found rather than as a server error, without
     * disclosing whether the instance exists for another tenant - and without a sentence (dirigible
     * #8856).
     *
     * @param id the process instance id
     * @param name the variable name
     * @param value the variable value
     */
    private void setProcessInstanceVariable(String id, String name, String value) {
        try {
            bpmService.addProcessInstanceVariable(id, name, value);
        } catch (IllegalArgumentException ex) {
            logger.debug("Process instance [{}] not found in the current tenant", LogSanitizer.sanitize(id), ex);
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, null, ex);
        }
    }

    /**
     * Remove variable from the execution context.
     *
     * @param id the execution id
     * @param name the variable name
     * @return the response entity
     */
    @DeleteMapping(value = "/bpm-processes/execution/{id}/variables/{name}")
    public ResponseEntity<Void> removeProcessExecutionVariables(@PathVariable("id") String id, @PathVariable("name") String name) {
        bpmService.removeVariable(id, name);
        return ResponseEntity.noContent()
                             .build();
    }

    /**
     * Execute action on active process instance variable.
     *
     * @param id the process instance id
     * @param actionData the action to be executed, possible values: RETRY
     * @return the response entity
     */
    @PostMapping(value = "/bpm-processes/instance/{id}")
    public ResponseEntity<Void> executeProcessInstanceAction(@PathVariable("id") String id, @RequestBody ActionData actionData) {

        if (RETRY.getActionName()
                 .equals(actionData.getAction())) {
            return retryJob(id, false);
        } else if (SKIP.getActionName()
                       .equals(actionData.getAction())) {
            return retryJob(id, true);
        } else {
            throw Refusal.badRequest("application-core:refusals.bpm.unknownInstanceAction",
                    "A process instance can only be retried or have its failed step skipped.")
                         .about("action");
        }
    }

    /**
     * Retries the instance's failed steps - several when parallel branches, or the flows of several
     * rows (#9891), failed - or passes one of them over when it is to be skipped. The skip mark is
     * written only once there is a dead-letter job to retry, so a refused action changes nothing - a
     * refused skip used to leave the mark behind and the next step of the instance was silently passed
     * over (dirigible #8963). A plain retry clears the mark, so the step it retries runs even on an
     * instance such a refused skip marked.
     *
     * @param processInstanceId the process instance id
     * @param skipStep whether the retried step is passed over
     * @return the response entity
     */
    private ResponseEntity<Void> retryJob(String processInstanceId, boolean skipStep) {
        List<Job> jobs = bpmService.getDeadLetterJobs(processInstanceId);

        if (jobs.isEmpty()) {
            throw Refusal.conflict("application-core:refusals.bpm.nothingToRetry", "This process instance has no failed step to retry.");
        }
        if (skipStep) {
            // On the failed step's own execution: on the instance, another step running beside it - of a
            // parallel branch, or of another row's flow (#9891) - would take the mark and be passed over.
            Job job = jobs.get(0);
            bpmService.setVariableLocal(job.getExecutionId(), DIRIGIBLE_BPM_INTERNAL_SKIP_STEP, SKIP.getActionName());
            bpmService.retryDeadLetterJob(job, 1);
        } else {
            bpmService.removeVariable(processInstanceId, DIRIGIBLE_BPM_INTERNAL_SKIP_STEP);
            jobs.forEach(job -> bpmService.retryDeadLetterJob(job, 1));
        }
        return ResponseEntity.ok()
                             .build();
    }

    /**
     * List dead-letter jobs for an active process instance variables.
     *
     * @param processInstanceId the process instance id
     * @return list of dead-letter jobs
     */
    @GetMapping(value = "/bpm-processes/instance/{id}/jobs")
    public ResponseEntity<List<Job>> getDeadLetterJobs(@PathVariable("id") String processInstanceId,
            @RequestParam(value = "limit", required = false) Integer limit) {

        List<Job> jobs = bpmService.getDeadLetterJobs(processInstanceId, limit);

        return ResponseEntity.ok(jobs);
    }

    /**
     * Gets the process image.
     *
     * @param processDefinitionKey the process definition key
     * @return the process image
     * @throws IOException Signals that an I/O exception has occurred.
     */
    @GetMapping(value = "/bpm-processes/diagram/definition/{processDefinitionKey}", produces = "image/png")
    public ResponseEntity<byte[]> getProcessDefinitionImage(@PathVariable("processDefinitionKey") String processDefinitionKey)
            throws IOException {
        Optional<byte[]> imageBytes = bpmService.getProcessDefinitionImage(processDefinitionKey);
        byte[] image = imageBytes.orElse(new byte[] {});
        return ResponseEntity.ok(image);
    }

    /**
     * Gets the process image.
     *
     * @param processInstanceId the process instance id
     * @return the process image
     * @throws IOException Signals that an I/O exception has occurred.
     */
    @GetMapping(value = "/bpm-processes/diagram/instance/{processInstanceId}", produces = "image/png")
    public ResponseEntity<byte[]> getProcessInstanceImage(@PathVariable("processInstanceId") String processInstanceId) throws IOException {
        Optional<byte[]> image = bpmService.getProcessInstanceImage(processInstanceId);
        if (image.isEmpty()) {
            logger.debug("Missing image for process with instance id [{}]", processInstanceId);
            return ResponseEntity.ok(new byte[] {});
        }

        HttpHeaders responseHeaders = new HttpHeaders();
        responseHeaders.set("Content-Type", "image/png");
        return new ResponseEntity<>(image.get(), responseHeaders, HttpStatus.OK);
    }

    @GetMapping(value = "/bpm-processes/instance/{id}/active")
    public ResponseEntity<Map<String, ActivityStatusData>> getProcessInstanceActiveActivityIds(@PathVariable("id") String id) {
        return ResponseEntity.ok(bpmService.getProcessInstanceActiveActivityIds(id));
    }

    @GetMapping(value = "/bpm-processes/definition/{id}/active")
    public ResponseEntity<Map<String, ActivityStatusData>> getProcessDefinitionActiveActivityIds(@PathVariable("id") String id) {
        return ResponseEntity.ok(bpmService.getProcessDefinitionActiveActivityIds(id));
    }
}
