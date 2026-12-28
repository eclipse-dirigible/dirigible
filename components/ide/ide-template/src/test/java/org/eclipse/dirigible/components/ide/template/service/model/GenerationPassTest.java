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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.junit.jupiter.api.Test;

/** A further template clears its own generation folders, never one the pass wrote into (#9892). */
class GenerationPassTest {

    private final GenerationPass pass = new GenerationPass();

    @Test
    void aFolderThePassWroteIntoIsKeptWhateverItsCase() {
        pass.wrote(Set.of("orders", "events"));

        assertThat(pass.clearable(Set.of("Orders", "own"))).containsExactly("own");
    }

    @Test
    void nothingIsClearedOnceAGenerationFailed() {
        pass.failed();

        assertThat(pass.clearable(Set.of("own"))).isEmpty();
    }
}
