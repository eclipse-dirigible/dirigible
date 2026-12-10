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

import java.time.Instant;

/**
 * An optional seed pack as the tenant settings show it: what it is, and where the tenant's import
 * of it stands.
 *
 * @param pack the pack's id
 * @param label how the pack reads
 * @param rows the records the pack holds now; null when a file of it cannot be read
 * @param status where the tenant's import stands; null while the tenant has not chosen the pack
 * @param rowsDone the records the import has gone through
 * @param rowsTotal the records the import goes through; null until it has counted them
 * @param requestedAt when the import was started; null while the tenant has not chosen the pack
 * @param completedAt when it ended
 */
record SeedPackView(String pack, String label, Long rows, SeedPackImportStatus status, long rowsDone, Long rowsTotal, Instant requestedAt,
        Instant completedAt) {
}
