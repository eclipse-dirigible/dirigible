/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.pack;

/**
 * Where a tenant's import of an optional seed pack stands.
 */
public enum SeedPackImportStatus {

    /** The import runs. */
    RUNNING,

    /**
     * The pack is imported: the tenant has chosen it, and every later synchronization keeps it current.
     */
    COMPLETED,

    /** The import stopped before the end; the Owner may start it again. */
    FAILED
}
