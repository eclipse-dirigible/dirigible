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

import java.util.function.Supplier;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService;
import org.flowable.common.engine.api.FlowableTaskAlreadyClaimedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Answers a task action that lost the race against another session acting on the same task with a
 * 409 instead of the engine's failure (issue #8104).
 *
 * <p>
 * Two COMPLETE calls on one task - the ordinary double click - both pass the permission check, and
 * the engine lets only one of them through: the other fails with Flowable's optimistic-lock text
 * ({@code ... was updated by another transaction concurrently}), or, when it reaches the engine a
 * moment later, with the task "not found". Either way the record is consistent and only the answer
 * was wrong - a 500. A claim or unclaim that meets a task completed meanwhile fails the same way.
 *
 * <p>
 * Only a task confirmed gone is answered with the conflict: the losing statement waits for the
 * winning transaction's row lock, so by the time it fails the winner has committed and the task is
 * no longer active. A failure on a task that still exists is a real failure and propagates as
 * before - except a claim that lost to another candidate's, which is refused the same way.
 */
final class TaskActionConflict {

    private static final Logger LOGGER = LoggerFactory.getLogger(TaskActionConflict.class);

    private TaskActionConflict() {}

    /**
     * Performs a task action, refusing it with a 409 when it failed because the task is gone or was
     * claimed by another candidate meanwhile.
     *
     * @param <T> the action's answer
     * @param taskId the task acted on
     * @param bpmService the service telling whether the task still exists
     * @param action the action
     * @return the action's answer
     * @throws Refusal {@link TaskRefusals#completed()} when the task no longer exists after the action
     *         failed, {@link TaskRefusals#claimedByAnother()} when another candidate claimed it first
     */
    static <T> T unlessTaskGone(String taskId, BpmService bpmService, Supplier<T> action) {
        try {
            return action.get();
        } catch (Refusal refusal) {
            throw refusal;
        } catch (FlowableTaskAlreadyClaimedException ex) {
            throw TaskRefusals.claimedByAnother()
                              .causedBy(ex);
        } catch (RuntimeException ex) {
            if (bpmService.isTaskActive(taskId)) {
                throw ex;
            }
            LOGGER.debug("Task [{}] was completed by another request while this one acted on it - answering 409",
                    LogSanitizer.sanitize(taskId), ex);
            throw TaskRefusals.completed()
                              .causedBy(ex);
        }
    }
}
