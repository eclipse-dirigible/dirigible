/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.template.service.model;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * What one pass over a project - the generation of all its model files - has written so far, so
 * that a further template of the pass adds to the output of the ones before it instead of clearing
 * it (#9892).
 */
public final class GenerationPass {

    /**
     * The generation subfolders written into. Case-insensitive, as a filesystem may be: there clearing
     * {@code gen/Orders} removes {@code gen/orders}.
     */
    private final Set<String> written = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

    private boolean failed;

    /**
     * Records that a generation of the pass failed. What it wrote the last time is then still in the
     * project, in folders nobody named, so no further template clears anything.
     */
    public void failed() {
        failed = true;
    }

    void wrote(Collection<String> subfolders) {
        written.addAll(subfolders);
    }

    Set<String> clearable(Collection<String> subfolders) {
        Set<String> clearable = new LinkedHashSet<>();
        if (!failed) {
            subfolders.stream()
                      .filter(subfolder -> !written.contains(subfolder))
                      .forEach(clearable::add);
        }
        return clearable;
    }
}
