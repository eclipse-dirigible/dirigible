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
 * What {@link ProcessTrigger#repair(String, String)} did with one running instance of the trigger's
 * process.
 */
public enum ProcessRepair {

    /** The record already carries the instance in its stamp: nothing to repair. */
    KEPT,

    /**
     * The record carried no running instance of the process, so the instance is stamped on it again: a
     * delete, an abort and a wait on the record reach it from now on.
     */
    STAMPED,

    /**
     * The instance is cancelled: its record no longer exists, or the record carries another running
     * instance of the same process.
     */
    CANCELLED,

    /**
     * The record carries only the single {@code ProcessId} of a release before the per-process stamps,
     * which the trigger reads as "every process handled": stamping one process would start the others
     * again, so the record is left as it is.
     */
    LEGACY,

    /** The trigger does not repair its instances - generated before the repair existed (#9909). */
    UNSUPPORTED
}
