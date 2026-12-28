/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer;

import java.util.Date;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.dirigible.components.base.artefact.Artefact;

/**
 * Tells the artefacts of this instance from those of another one. During a rolling deployment the
 * instances share the artefact tables while each has its own files: what only the newer instance
 * declares must not be dropped by the older one.
 */
final class InstanceArtefacts {

    private final Date startedAt = new Date();

    /** The keys of the artefacts whose files this instance parsed. */
    private final Set<String> parsedKeys = ConcurrentHashMap.newKeySet();

    void parsed(Artefact artefact) {
        parsedKeys.add(artefact.getKey());
    }

    /**
     * Whether another instance created the artefact after this one started, from a file this one never
     * had.
     */
    boolean isAnothers(Artefact artefact) {
        return artefact.getCreatedAt() != null && artefact.getCreatedAt()
                                                          .after(startedAt)
                && !parsedKeys.contains(artefact.getKey());
    }

}
