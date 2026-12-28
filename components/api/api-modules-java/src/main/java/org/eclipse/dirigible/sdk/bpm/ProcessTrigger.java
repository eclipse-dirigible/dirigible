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

/**
 * A listener that starts a process for a record - the shape of every generated
 * {@code <Process>Trigger}, and the surface an operator repairs a record through.
 *
 * <p>
 * A trigger stamps the instance it started on the record ({@code ProcessIds}, {@code ProcessId})
 * and reads that stamp to start each process at most once. When the stamped instance no longer
 * exists - cancelled, lost with a deployment, gone with an ephemeral database - the record has no
 * task, the stamp still says "started", and the two system-owned columns are preserved over every
 * user write. {@link #restart(String)} is the way out that needs no SQL: the platform's
 * {@code POST /services/bpm/bpm-processes/restart?process=...&id=...} locates the trigger of the
 * process by {@link #process()} and re-runs it for the record, with the same variables and the same
 * stamping the create path uses. {@link #repair(String, String)} is the way back for an instance
 * that lost its stamp: {@code POST /services/bpm/bpm-processes/repair} hands it every running
 * instance of the process, with the record key it was started with.
 */
public interface ProcessTrigger {

    /**
     * The process definition key this trigger starts.
     *
     * @return the process name
     */
    String process();

    /**
     * The entity whose records this trigger starts the process for.
     *
     * @return the entity name
     */
    String entity();

    /**
     * The URL of the controller the trigger's instances are started with ({@code __entityUrl}) - what
     * tells its instances apart from those of a same-named process of another application, or one
     * started from custom code. {@link #repair(String, String)} is handed only the instances that carry
     * it.
     *
     * @return the controller URL, or {@code null} when the trigger does not say
     */
    default String entityUrl() {
        return null;
    }

    /**
     * Starts the process for the record regardless of its stamp, and stamps the new instance on it.
     *
     * @param id the record's primary key, as text
     * @return the started process-instance id
     * @throws IllegalArgumentException when no such record exists
     * @throws org.eclipse.dirigible.sdk.db.ConflictException when the stamped instance is still running
     *         or has completed (a restart would run the flow again over a record it already finished),
     *         or when the trigger's condition does not hold for the record - a refusal from the
     *         catalog, in the request's language
     * @throws IllegalStateException when the start fails
     */
    String restart(String id);

    /**
     * Whether the record still exists. Asked before a task of the process is completed: a task whose
     * record has been deleted is refused and its process retired, instead of driving the flow's steps
     * over a row that no longer exists (issue #8108). A trigger that cannot tell answers true, which
     * leaves its tasks to be completed as before.
     *
     * @param id the record's primary key, as text
     * @return false only when the record is confirmed gone
     */
    default boolean recordExists(String id) {
        return true;
    }

    /**
     * Puts a running instance of the process back on its record, found by the record key the instance
     * was started with ({@code __entityId}) - the repair for an instance nothing on the record points
     * at, which a delete, an abort or a wait then miss (issue #9909). The record is read under its row
     * lock: it gets the instance stamped when it carries no running instance of the process, and the
     * instance is cancelled when the record is gone or carries another running instance of it. A record
     * with only the legacy single {@code ProcessId} is left as it is.
     *
     * @param id the record's primary key, as text
     * @param processInstanceId the running instance
     * @return what was done; {@link ProcessRepair#UNSUPPORTED} for a trigger that does not repair
     */
    default ProcessRepair repair(String id, String processInstanceId) {
        return ProcessRepair.UNSUPPORTED;
    }
}
