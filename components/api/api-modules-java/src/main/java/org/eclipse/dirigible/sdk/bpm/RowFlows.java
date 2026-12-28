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

import java.util.Collection;
import java.util.Map;

import org.eclipse.dirigible.components.api.bpm.BpmFacade;
import org.flowable.engine.delegate.DelegateExecution;

/**
 * The flows a process runs once per row of a related entity - an intent's {@code kind: forEach}
 * step. The code generated for such a step calls these methods; a delegate in a row's flow reads
 * the row through the process variables it reads the document through elsewhere - the key, the
 * locators - because the flow carries its own. The step's outcome is read from its
 * {@code <step>Result} variable: {@code complete} when at least one row went through its flow,
 * {@code exhausted} when none did.
 */
public final class RowFlows {

    private RowFlows() {}

    /**
     * Publishes the rows the step runs its flow for, right before the step is entered.
     *
     * @param execution the execution of the delegate before the step
     * @param step the step, as its variables are named
     * @param rows the ids of the rows, in order
     * @throws IllegalStateException when there are more rows than the configured
     *         {@code DIRIGIBLE_BPM_FOR_EACH_MAX_ROWS}
     */
    public static void publish(DelegateExecution execution, String step, Collection<? extends Number> rows) {
        org.eclipse.dirigible.components.engine.bpm.flowable.config.RowFlows.publish(execution, step, rows);
    }

    /**
     * The id of the row whose flow the execution belongs to.
     *
     * @param execution an execution inside the step
     * @param step the step, as its variables are named
     * @return the row id
     */
    public static Long rowOf(DelegateExecution execution, String step) {
        return org.eclipse.dirigible.components.engine.bpm.flowable.config.RowFlows.rowOf(execution, step);
    }

    /**
     * Makes a row's flow work on the row, as its first step: the flow gets variables of its own, so
     * what its steps write is not shared with the other rows.
     *
     * @param execution the execution of the first delegate of the row's flow
     * @param record the variables naming the row, over the document's of the same name; null hides one
     * @param written the names of the further variables the flow's steps write
     */
    public static void enter(DelegateExecution execution, Map<String, ?> record, Collection<String> written) {
        org.eclipse.dirigible.components.engine.bpm.flowable.config.RowFlows.enter(execution, record, written);
    }

    /**
     * Ends the flow of a deleted row, wherever it stands; the row counts as not answered.
     *
     * @param processInstanceId the process instance id
     * @param step the step, as its variables are named
     * @param rowId the deleted row's id
     * @return true when the row has a flow to end
     * @throws IllegalArgumentException if the instance is not running in the current tenant
     */
    public static boolean withdraw(String processInstanceId, String step, Object rowId) {
        return BpmFacade.withdrawRowFlow(processInstanceId, step, rowId);
    }
}
