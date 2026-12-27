/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.bpm;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.api.bpm.BpmFacade;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.task.service.delegate.DelegateTask;

/**
 * The rows of a user task asked once per row of a related entity - an intent's {@code forEach} on a
 * {@code userTask}: one task per person the rows name, whose answers are counted together until a
 * rule is met. The code generated for such a step calls these methods; the step's outcome is read
 * from its {@code <step>Result} variable ({@code complete}, {@code failed} or {@code exhausted}).
 */
public final class TaskRows {

    private TaskRows() {}

    /**
     * Publishes the rows the step asks, right before its task is entered. A person named by several
     * rows is asked once; a row naming nobody is asked through the task's candidate group.
     *
     * @param execution the execution of the delegate before the task
     * @param step the step, as its variables are named
     * @param loginByRow the login each row names, by the row's id in the order to ask them, null for
     *        nobody
     * @throws IllegalStateException when there are more rows than the configured
     *         {@code DIRIGIBLE_BPM_FOR_EACH_MAX_ROWS}
     */
    public static void publish(DelegateExecution execution, String step, Map<? extends Number, String> loginByRow) {
        org.eclipse.dirigible.components.engine.bpm.flowable.config.TaskRows.publish(execution, step, loginByRow);
    }

    /**
     * The ids of the rows a task is about, empty when they have all been deleted.
     *
     * @param task the task
     * @param step the step, as its variables are named
     * @return the row ids
     */
    public static List<Long> keys(DelegateTask task, String step) {
        return org.eclipse.dirigible.components.engine.bpm.flowable.config.TaskRows.keys(task, step);
    }

    /**
     * Whether the task is ending without an answer, because its rows were deleted.
     *
     * @param task the task
     * @return true when nothing may be written for it
     */
    public static boolean isWithdrawn(DelegateTask task) {
        return org.eclipse.dirigible.components.engine.bpm.flowable.config.TaskRows.isWithdrawn(task);
    }

    /**
     * Marks a completing task that found none of its rows any more, so it counts as not answered.
     *
     * @param task the task
     */
    public static void markWithdrawn(DelegateTask task) {
        org.eclipse.dirigible.components.engine.bpm.flowable.config.TaskRows.markWithdrawn(task);
    }

    /**
     * Withdraws a deleted row from the step: the task asked for that row alone ends, and counts as not
     * answered.
     *
     * @param processInstanceId the process instance id
     * @param step the user task's id in the process
     * @param rowId the deleted row's id
     * @return true when a task ended
     * @throws IllegalArgumentException if the instance is not running in the current tenant
     */
    public static boolean withdraw(String processInstanceId, String step, Object rowId) {
        return BpmFacade.withdrawTaskRow(processInstanceId, step, rowId);
    }
}
