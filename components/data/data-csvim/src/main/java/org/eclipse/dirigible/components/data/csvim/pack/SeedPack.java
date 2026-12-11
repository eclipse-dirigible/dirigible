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

import java.util.List;

import org.eclipse.dirigible.components.data.csvim.domain.CsvFile;

/**
 * An optional seed pack of the installed projects: the csvim files that name the same pack, in the
 * order they are imported.
 *
 * @param id the pack's id
 * @param label how the pack reads to a tenant's Owner
 * @param files its files
 */
record SeedPack(String id, String label, List<CsvFile> files) {
}
