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

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.PrincipalType;
import org.flowable.task.api.Task;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * The refusals of an action on a task that the Inbox and the task forms show to the person who
 * acted (dirigible #8856), and the check that the task is the caller's to act on.
 */
final class TaskRefusals {


    /** The name of the completion variable that carries the action the task is completed with. */
    private static final String ACTION_FIELD = "action";

    private static final Logger LOGGER = LoggerFactory.getLogger(TaskRefusals.class);

    private TaskRefusals() {}

    /**
     * A task completed (or ended with its process) before the action reached it.
     *
     * @return the 409
     */
    static Refusal completed() {
        return Refusal.conflict("application-core:refusals.bpm.taskCompleted", "This task has already been completed.");
    }

    /**
     * A task another candidate claimed first.
     *
     * @return the 409
     */
    static Refusal claimedByAnother() {
        return Refusal.conflict("application-core:refusals.bpm.taskClaimed", "Someone else has already claimed this task.");
    }

    /**
     * A completion of a task whose record has been deleted (issue #8108).
     *
     * @return the 409
     */
    static Refusal recordGone() {
        return Refusal.conflict("application-core:refusals.bpm.recordGone", "The record this task is about no longer exists.");
    }

    /**
     * A completion without the action the task's form offers (issue #7551).
     *
     * @param offered the actions the task offers
     * @return the 400, about the action
     */
    static Refusal actionRequired(List<String> offered) {
        return Refusal.badRequest("application-core:refusals.bpm.actionRequired",
                "This task is completed with an action - one of: {actions}.", "actions", String.join(", ", offered))
                      .about(ACTION_FIELD);
    }

    /**
     * A completion with an action the task's form does not offer (issue #7551). It names what the task
     * offers, never the value it was sent: echoing request input into a response body is a reflected
     * XSS vector.
     *
     * @param offered the actions the task offers
     * @return the 400, about the action
     */
    static Refusal actionNotOffered(List<String> offered) {
        return Refusal.badRequest("application-core:refusals.bpm.actionNotOffered",
                "The action is not one this task offers - use one of: {actions}.", "actions", String.join(", ", offered))
                      .about(ACTION_FIELD);
    }

    /**
     * A request naming no action a task takes.
     *
     * @return the 400, about the action
     */
    static Refusal unknownAction() {
        return Refusal.badRequest("application-core:refusals.bpm.unknownTaskAction", "A task can only be claimed, unclaimed or completed.")
                      .about(ACTION_FIELD);
    }

    /**
     * Refuses an action on a task that is not the caller's to act on. A task offered to the caller that
     * another candidate claimed, or one completed meanwhile, is a {@code 409} the person reads; a task
     * the current tenant does not know is a {@code 404}; a task that is addressed to others only is a
     * {@code 403} - the caller lacks the role the task is offered to. Neither of the last two carries a
     * sentence.
     *
     * @param taskId the task acted on
     * @param bpmService the service the tasks are read through
     * @throws Refusal when another candidate claimed the task or it has been completed
     * @throws ResponseStatusException 404 or 403, without a reason
     */
    static void verifyAddressedToCaller(String taskId, BpmService bpmService) {
        if (callerTaskIds(bpmService).contains(taskId)) {
            return;
        }
        if (bpmService.isTaskClaimedByAnotherCandidate(taskId)) {
            throw claimedByAnother();
        }
        if (!bpmService.isTaskActive(taskId)) {
            if (bpmService.isTaskCompleted(taskId)) {
                throw completed();
            }
            LOGGER.debug("Task [{}] is not known in the current tenant", LogSanitizer.sanitize(taskId));
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        LOGGER.debug("Task [{}] is not addressed to the current user", LogSanitizer.sanitize(taskId));
        throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    private static Set<String> callerTaskIds(BpmService bpmService) {
        return Stream.concat(bpmService.findTasks(PrincipalType.CANDIDATE_GROUPS)
                                       .stream(),
                bpmService.findTasks(PrincipalType.ASSIGNEE)
                          .stream())
                     .map(Task::getId)
                     .collect(Collectors.toUnmodifiableSet());
    }
}
