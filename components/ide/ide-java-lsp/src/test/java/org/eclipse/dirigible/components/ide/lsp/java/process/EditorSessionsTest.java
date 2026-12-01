/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.lsp.java.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/** A close reason is cut to what a WebSocket close frame carries. */
class EditorSessionsTest {

    @Test
    void keepsAShortReason() {
        assertThat(EditorSessions.fit("Workspace [x] does not exist")).isEqualTo("Workspace [x] does not exist");
    }

    @Test
    void cutsALongReasonToTheFrameLimit() {
        String fitted = EditorSessions.fit("x".repeat(10_000));

        assertThat(fitted).hasSize(EditorSessions.MAX_REASON_BYTES);
    }

    @Test
    void cutsAtACharacterBoundary() {
        String fitted = EditorSessions.fit("ä".repeat(100) + "😀".repeat(100));

        assertThat(fitted.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(EditorSessions.MAX_REASON_BYTES);
        assertThat(new String(fitted.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)).isEqualTo(fitted);
    }
}
