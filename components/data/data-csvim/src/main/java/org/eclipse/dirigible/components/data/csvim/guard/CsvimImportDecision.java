/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.guard;

/**
 * What a tenant's first synchronization of a guarded csvim decided (#9323). The decision is final:
 * it is never made again for the tenant, whatever later happens to the csvim or the tables.
 */
public enum CsvimImportDecision {

    /** The target tables were empty: the csvim is the tenant's own data from then on. */
    IMPORTED,
    /** A target table already held rows: the csvim never reaches the tenant. */
    SKIPPED
}
