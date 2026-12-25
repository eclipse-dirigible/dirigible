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

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.api.security.ActAsFacade;
import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.ProcessInstanceData;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.ProcessLabelKeys;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.TaskActionData;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.TaskDTO;
import org.eclipse.dirigible.components.engine.bpm.flowable.dto.TaskSubject;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.PrincipalType;
import org.flowable.common.engine.api.FlowableObjectNotFoundException;
import org.flowable.identitylink.api.IdentityLinkInfo;
import org.flowable.task.api.Task;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.stream.Collectors;

import static org.eclipse.dirigible.components.engine.bpm.flowable.dto.TaskActionData.TaskAction.*;

/**
 * Front facing REST service serving the BPM Inbox related resources and operations.
 */
@CrossOrigin
@RestController
@RequestMapping(BaseEndpoint.PREFIX_ENDPOINT_INBOX)
public class BpmInboxEndpoint extends BaseEndpoint {

    private static final Logger logger = LoggerFactory.getLogger(BpmInboxEndpoint.class);

    private final BpmService bpmService;

    BpmInboxEndpoint(BpmService bpmService) {
        this.bpmService = bpmService;
    }

    @GetMapping(value = "/instance/{id}/tasks")
    public ResponseEntity<List<TaskDTO>> getProcessInstanceTasks(@PathVariable("id") String id,
            @RequestParam(value = "type", required = false) String type) {
        return ResponseEntity.ok(mapToDTOs(bpmService.findTasksWithProcessVariables(id, TaskListingType.callerScoped(type))));
    }

    /**
     * Maps a task list, resolving each process definition's task-label catalog once - a whole inbox is
     * typically a handful of definitions, and every task of one shares its catalog.
     * <p>
     * The tasks must come from a query that loaded their process variables
     * ({@code findTasksWithProcessVariables}): every row's subject is derived from them, so no task
     * costs a variable read of its own on a poll (issue #7141).
     * <p>
     * A row costs no statement of its own (issue #7977): the identity links ride the listing query
     * ({@code includeIdentityLinks}), and the process instances of the whole listing are read together
     * rather than once per instance (#7232) - an approval inbox is mostly ONE open task per instance,
     * so per instance was still per row. With the label catalogs resolved once per definition, a page
     * costs the task query, its variable read (issue #9346), the instance read and a catalog read per
     * process definition, whatever its size.
     *
     * @param tasks the tasks, with their process variables loaded
     * @return the DTOs, without the tasks completed while the list was being built
     */
    private List<TaskDTO> mapToDTOs(List<Task> tasks) {
        Map<String, Optional<ProcessLabelKeys>> labelKeys = new HashMap<>();
        // Every instance the listing names, in one read (issue #7977): an approval inbox is mostly one
        // open task per instance, so a per-instance read was still a statement per row. An instance
        // that ended since the listing query ran is absent here; mapToDTO falls back to the single read
        // for it, which is what lets the completed-task path below recognise the race.
        Map<String, ProcessInstanceData> instances = new HashMap<>(bpmService.getListedProcessInstances(tasks.stream()
                                                                                                             .map(Task::getProcessInstanceId)
                                                                                                             .filter(Objects::nonNull)
                                                                                                             .collect(
                                                                                                                     Collectors.toCollection(
                                                                                                                             LinkedHashSet::new))));
        List<TaskDTO> dtos = new ArrayList<>(tasks.size());
        for (Task task : tasks) {
            mapListedTask(task, labelKeys, instances).ifPresent(dtos::add);
        }
        return dtos;
    }

    /**
     * Maps one listed task, omitting it when it was completed after the listing query found it (issue
     * #7575). The row's per-task reads are statements of their own, so another session completing the
     * task in between makes them fail - its identity links are "not found", and when it was its
     * process's last task the process instance is gone too - and that one failure used to fail the
     * whole list with a 500, for every caller loading it at that moment.
     * <p>
     * Only a task confirmed gone is omitted: a read that failed while the task still exists is a real
     * failure and propagates as before.
     *
     * @param task the listed task
     * @param labelKeys the task-label catalogs resolved so far
     * @param instances the process instances resolved so far
     * @return the DTO, or empty when the task no longer exists
     */
    private Optional<TaskDTO> mapListedTask(Task task, Map<String, Optional<ProcessLabelKeys>> labelKeys,
            Map<String, ProcessInstanceData> instances) {
        try {
            return Optional.of(mapToDTO(task, labelKeys, instances));
        } catch (RuntimeException ex) {
            if (bpmService.isTaskActive(task.getId())) {
                throw ex;
            }
            logger.debug("Task [{}] was completed while the task list was being built - omitted from the list", task.getId(), ex);
            return Optional.empty();
        }
    }

    private TaskDTO mapToDTO(Task task, Map<String, Optional<ProcessLabelKeys>> labelKeys, Map<String, ProcessInstanceData> instances) {
        // Loaded by the listing query itself (includeIdentityLinks) - no statement of its own per row
        // (issue #7977).
        List<? extends IdentityLinkInfo> identityLinks = task.getIdentityLinks();

        TaskDTO dto = new TaskDTO();
        dto.setId(task.getId());
        dto.setName(task.getName());
        dto.setAssignee(task.getAssignee());
        dto.setFormKey(task.getFormKey());
        dto.setCreateTime(task.getCreateTime());
        dto.setProcessInstanceId(task.getProcessInstanceId());
        dto.setCandidateUsers(identityLinks.stream()
                                           .map(IdentityLinkInfo::getUserId)
                                           .filter(Objects::nonNull)
                                           .collect(Collectors.joining(",")));
        dto.setCandidateGroups(identityLinks.stream()
                                            .map(IdentityLinkInfo::getGroupId)
                                            .filter(Objects::nonNull)
                                            .collect(Collectors.joining(",")));
        // Once per INSTANCE, not once per task (issue #7232). Many tasks of a listing share one
        // process instance - an approval flow raises several - and this read is two statements of its
        // own, so it was the larger half of the per-row cost. A read that throws leaves no entry, so
        // the next task of that instance asks again and the completed-task path below still sees it.
        ProcessInstanceData processInstance = instances.computeIfAbsent(task.getProcessInstanceId(), bpmService::getProcessInstanceById);
        dto.setProcessInstanceBusinessKey(processInstance.getBusinessKey());
        dto.setProcessDefinitionId(processInstance.getProcessDefinitionId());
        dto.setProcessDefinitionName(processInstance.getProcessDefinitionName());
        // The names in the language of whoever is looking at them: the process declares the i18n
        // catalog its module's labels live in, and a BPMN id keys them within it. Cross-project shell
        // surfaces (the Inbox, the notification bell, the task-form dialog) have no idea which module
        // a task came from, so the keys have to travel with the task.
        labelKeys.computeIfAbsent(task.getProcessDefinitionId(), bpmService::getProcessLabelKeys)
                 .ifPresent(keys -> {
                     dto.setNameKey(keys.taskNameKey(task.getTaskDefinitionKey()));
                     dto.setProcessDefinitionNameKey(keys.processNameKey());
                 });
        dto.setSubject(subjectOf(task));

        return dto;
    }

    /**
     * What the task is ABOUT, for a row that lists it away from the record's own application. A row
     * used to read {@code Sales Invoice Approval - Approve - Ref 6} - the BPM business key, which
     * defaults to the primary key - so an approver had to open every task to learn which customer and
     * which amount they were approving (issue #7077). The generated trigger seeds the record's locators
     * and the properties that identify it into the process variables; only those travel, and the client
     * resolves their values live.
     * <p>
     * Read off the variables the listing query already fetched with the task - never re-queried per
     * task, which is what made an inbox of 100 tasks cost 100 variable reads on every 30 s poll (issue
     * #7141).
     * <p>
     * Best-effort: a task whose variables are not there is still listed, without a subject.
     *
     * @param task the task, from a query that loaded its process variables
     * @return the subject locators, or null when the process declares none
     */
    private TaskSubject subjectOf(Task task) {
        Map<String, Object> variables = task.getProcessVariables();
        if (variables == null || variables.isEmpty()) {
            return null;
        }
        return TaskSubject.from(variables);
    }

    /**
     * The tasks addressed to the caller, for a caller that sends no {@code limit}: the first
     * {@value #MAX_PAGE_SIZE}, newest first (issue #8799).
     *
     * @param type the principal type
     * @return the tasks
     */
    public ResponseEntity<List<TaskDTO>> getTasks(String type) {
        return getTasks(type, null, null);
    }

    /**
     * The tasks addressed to the caller. With {@code limit} it is one page, newest first, and the
     * {@value #TOTAL_COUNT_HEADER} header carries the size of the whole inbox (issue #7977): both shell
     * clients have always asked for {@code limit=100}, and the endpoint ignored it - at a few thousand
     * open tasks the full listing outlived the load balancer's timeout and the Inbox showed nothing.
     * <p>
     * Without {@code limit} it is the largest page, {@value #MAX_PAGE_SIZE} tasks, with the same header
     * (issue #8799). An absent limit used to mean every task, each with all its process variables and
     * identity links in one query: at ~19 000 open tasks and ~600 000 variables that one request
     * exhausted the heap and took the whole JVM down with it. A caller that needs more pages on with
     * {@code offset}, using the total from the header.
     *
     * @param type the principal type ({@code assignee} or {@code groups})
     * @param limit the page size, capped at {@value #MAX_PAGE_SIZE}; absent = {@value #MAX_PAGE_SIZE}
     * @param offset the number of tasks to skip, newest first
     * @return the tasks
     */
    @GetMapping(value = "/tasks")
    public ResponseEntity<List<TaskDTO>> getTasks(@RequestParam(value = "type", required = false) String type,
            @RequestParam(value = "limit", required = false) Integer limit,
            @RequestParam(value = "offset", required = false) Integer offset) {
        PrincipalType principalType = TaskListingType.callerScoped(type);
        int pageSize = limit == null ? MAX_PAGE_SIZE : Math.max(1, Math.min(MAX_PAGE_SIZE, limit));
        int skip = offset == null ? 0 : Math.max(0, offset);
        List<TaskDTO> page = mapToDTOs(bpmService.findTasksWithProcessVariables(principalType, skip, pageSize));
        return ResponseEntity.ok()
                             .header(TOTAL_COUNT_HEADER, String.valueOf(bpmService.countTasks(principalType)))
                             .header("Access-Control-Expose-Headers", TOTAL_COUNT_HEADER)
                             .body(page);
    }

    /** The response header carrying the number of tasks the whole inbox holds. */
    public static final String TOTAL_COUNT_HEADER = "X-Total-Count";

    /**
     * The largest page a listing serves, whatever limit is asked for, and the page served without one.
     */
    static final int MAX_PAGE_SIZE = 1000;

    @GetMapping(value = "/tasks/{taskId}/variables")
    public ResponseEntity<?> getTaskVariables(@PathVariable("taskId") String taskId) {
        // A task's variables carry its business payload (the record id and the locators a task form
        // resolves), so reading them is gated exactly like acting on the task - the inbox is scoped
        // to the tasks the caller is assigned to or a candidate for, never addressable by bare id.
        TaskRefusals.verifyAddressedToCaller(taskId, bpmService);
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

    @PostMapping(value = "/tasks/{id}")
    public ResponseEntity<?> executeTaskAction(@PathVariable("id") String taskId, @RequestBody TaskActionData actionData) {
        TaskRefusals.verifyAddressedToCaller(taskId, bpmService);
        // A second request acting on the task at the same moment (a double click) loses the race inside
        // the engine: answered 409, not the engine's optimistic-lock failure (issue #8104).
        return TaskActionConflict.unlessTaskGone(taskId, bpmService, () -> performTaskAction(taskId, actionData));
    }

    private ResponseEntity<?> performTaskAction(String taskId, TaskActionData actionData) {
        if (CLAIM.getActionName()
                 .equals(actionData.getAction())) {
            return rejectedOrOk(taskId, () -> bpmService.claimTask(taskId, claimantFor(taskId)));
        } else if (UNCLAIM.getActionName()
                          .equals(actionData.getAction())) {
            return rejectedOrOk(taskId, () -> bpmService.unclaimTask(taskId));
        } else if (COMPLETE.getActionName()
                           .equals(actionData.getAction())) {
            if (bpmService.retireIfRecordGone(taskId)) {
                // The record this task is about was deleted: its steps would run over a row that no
                // longer exists, so the task is refused and its process retired (issue #8108).
                throw TaskRefusals.recordGone();
            }
            refuseUnofferedAction(taskId, actionData.getData());
            try {
                bpmService.completeTask(taskId, actionData.getData());
            } catch (RuntimeException ex) {
                ClientValidationFailure rejection = ClientValidationFailure.of(ex)
                                                                           .orElseThrow(() -> ex);
                // A declarative gate refused the transition the completion drives (an intent
                // `checks:` rule - a document with no line items, an unbalanced entry). The
                // completion has rolled back with it, so the task is still in the inbox: answer the
                // person who acted with the authored message instead of a 500 (issue #7014), in the
                // refusal body (dirigible #8856).
                logger.debug("Completion of task [{}] was rejected: {}", LogSanitizer.sanitize(taskId),
                        LogSanitizer.sanitize(rejection.message()), ex);
                return rejection.answer();
            }
        } else {
            throw TaskRefusals.unknownAction();
        }
        return ResponseEntity.ok()
                             .build();
    }

    /**
     * Runs a claim or an unclaim, answering a declarative refusal with its message. A user task's
     * {@code onClaim} / {@code onUnclaim} moves its record inside the claim (issue #8461), so the
     * record's lifecycle may refuse it: the claim rolls back and the person who acted is told why, as a
     * refused completion is.
     */
    private ResponseEntity<?> rejectedOrOk(String taskId, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            ClientValidationFailure rejection = ClientValidationFailure.of(ex)
                                                                       .orElseThrow(() -> ex);
            logger.debug("Claim change of task [{}] was rejected: {}", LogSanitizer.sanitize(taskId),
                    LogSanitizer.sanitize(rejection.message()), ex);
            return rejection.answer();
        }
        return ResponseEntity.ok()
                             .build();
    }

    /**
     * Refuses a completion whose {@code action} is not one the task's form offers; a task that declares
     * no actions takes any (a hand-authored process decides for itself). A decision after the task
     * branches on that value, so an action the form does not list took whatever branch was left over -
     * an unknown "approve" on a confirm/reject triage cancelled the ticket - and a missing one failed
     * the gateway's expression with a 500 (issue #7551). Refused before anything is completed, so the
     * task stays in the inbox.
     *
     * @param taskId the task being completed
     * @param data the completion's variables
     * @throws org.eclipse.dirigible.components.base.refusal.Refusal 400 naming the offered actions
     */
    private void refuseUnofferedAction(String taskId, Map<String, Object> data) {
        List<String> offered = bpmService.getTaskActions(taskId);
        if (offered.isEmpty()) {
            return;
        }
        Object action = data == null ? null : data.get("action");
        if (action == null || String.valueOf(action)
                                    .isBlank()) {
            throw TaskRefusals.actionRequired(offered);
        }
        if (!offered.contains(String.valueOf(action))) {
            throw TaskRefusals.actionNotOffered(offered);
        }
    }

    /**
     * Who a claim assigns the task to. Under act-as (delegated entry) that is the ACTING identity, but
     * ONLY for a task addressed to that person - one where they are a candidate user, i.e. their own
     * work the delegate is entering on their behalf. A task the caller reached through their OWN roles
     * (a back-office group task: approve, issue, send) is claimed by the REAL user, whatever is armed:
     * stamping the acted-as person there attributes a decision to someone who never made it, and
     * strands the task on an identity whose group-candidate visibility the claim just removed it from.
     *
     * @param taskId the task about to be claimed
     * @return the username to claim for
     */
    private String claimantFor(String taskId) {
        String realUser = UserFacade.getName();
        String acting = ActAsFacade.actingAs();
        if (acting == null) {
            return realUser;
        }
        boolean addressedToActingIdentity = bpmService.getTaskIdentityLinks(taskId)
                                                      .stream()
                                                      .map(IdentityLinkInfo::getUserId)
                                                      .anyMatch(acting::equals);
        if (addressedToActingIdentity) {
            return acting;
        }
        logger.info("Act-as: task [{}] is not addressed to [{}] - claiming it for the real user [{}]", LogSanitizer.sanitize(taskId),
                LogSanitizer.sanitize(acting), LogSanitizer.sanitize(realUser));
        return realUser;
    }

    /**
     * What act-as is currently doing to this Inbox: who is armed, and how many of the REAL user's own
     * assigned tasks the armed state is hiding. An armed session's assignee query serves the acting
     * identity's world, so the real user's tasks silently vanish from their own Inbox - this is what
     * lets the Inbox say so instead of rendering an indistinguishable empty state.
     *
     * @return the acting identity (null when none) and the hidden-task count
     */
    @GetMapping(value = "/act-as")
    public ResponseEntity<ActAsInboxState> getActAsState() {
        String acting = ActAsFacade.actingAs();
        long hidden = acting == null ? 0 : bpmService.countTasksByAssignee(UserFacade.getName());
        return ResponseEntity.ok(new ActAsInboxState(acting, hidden));
    }

    /** The Inbox's act-as state: the armed acting identity and the real user's tasks it hides. */
    public record ActAsInboxState(String actingAs, long hiddenTasks) {
    }

}
