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
 * A wait of a process that waits once per row of a related entity - an intent's {@code forEach} on
 * a {@code kind: wait} step: a request to several parties, whose answers are counted together until
 * enough have arrived. The code generated for such a step calls these methods; the step's outcome
 * is read from its {@code <step>Result} variable ({@code complete} or {@code exhausted}). A deleted
 * row is withdrawn with {@link RowFlows#withdraw}.
 */
public final class RowWaits {

    private RowWaits() {}

    /**
     * Publishes the parties the step waits for, right before the step is entered. Rows naming the same
     * party are one party, which answers once.
     *
     * @param execution the execution of the delegate before the step
     * @param step the step, as its variables are named
     * @param partyByRow what names the party of each row, by the row's id in order; null for a row that
     *        names none, whose answer cannot arrive
     * @throws IllegalStateException when there are more rows than the configured
     *         {@code DIRIGIBLE_BPM_FOR_EACH_MAX_ROWS}
     */
    public static void publish(DelegateExecution execution, String step, Map<? extends Number, String> partyByRow) {
        org.eclipse.dirigible.components.engine.bpm.flowable.config.RowWaits.publish(execution, step, partyByRow);
    }

    /**
     * Counts the answer of a party. A second one of the same party changes nothing, nor does one that
     * arrives once the step is over; one that reaches a running instance before the step does is kept
     * for it, until a person completes a task.
     *
     * @param processInstanceId the process instance id
     * @param step the step, as its variables are named
     * @param party what names the party, as in {@link #publish}
     * @param rowIds the ids of the rows naming it, empty when none does
     * @return true when the answer was counted now
     * @throws IllegalArgumentException if the instance is not running in the current tenant
     */
    public static boolean deliver(String processInstanceId, String step, String party, Collection<?> rowIds) {
        return BpmFacade.deliverRowAnswer(processInstanceId, step, party, rowIds);
    }
}
