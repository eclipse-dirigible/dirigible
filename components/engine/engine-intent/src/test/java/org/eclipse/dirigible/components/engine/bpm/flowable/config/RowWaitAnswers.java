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

import java.util.List;
import java.util.Map;

import org.flowable.engine.ProcessEngine;

/**
 * Counts an answer of a wait per row on an engine built by a test, as the platform does for the
 * generated listener.
 */
public final class RowWaitAnswers {

    private RowWaitAnswers() {}

    /**
     * Counts the answer for the given rows.
     *
     * @param engine the engine
     * @param processInstanceId the process instance id
     * @param step the step, as its variables are named
     * @param party what names the party, as published
     * @param rows the ids of the rows
     * @return true when it was counted
     */
    public static boolean deliver(ProcessEngine engine, String processInstanceId, String step, String party, List<String> rows) {
        return engine.getManagementService()
                     .executeCommand(context -> RowWaits.deliver(processInstanceId, step, party, rows, Map.of(), context));
    }
}
