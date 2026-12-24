/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class CmisPathsTest {

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"..", "/..", "../a", "/a/..", "/a/../b", "//a//..//b", "a\\..\\b", "..\\a", "/a\\../b"})
    void aPathWithAParentSegmentOrNoneAtAllIsRefused(String path) {
        Refusal refusal = assertThrows(Refusal.class, () -> CmisPaths.requireInsideRoot(path));

        assertEquals("application-core:refusals.cms.pathInvalid", refusal.getMessageKey());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/", "/a/b.txt", "a/b/", "/report..pdf", "/...", "/..hidden/a", "/a../b", "/./a", "/%2e%2e/a"})
    void anyOtherPathIsKeptAsItIs(String path) {
        assertEquals(path, CmisPaths.requireInsideRoot(path));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/", "//", ".", "/./", "\\"})
    void theRootIsRefusedHoweverItIsWritten(String path) {
        Refusal refusal = assertThrows(Refusal.class, () -> CmisPaths.requireNotRoot(path));

        assertEquals("application-core:refusals.cms.rootUnchangeable", refusal.getMessageKey());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/a", "a/", "/...", "/.env"})
    void anythingUnderTheRootIsNotTheRoot(String path) {
        assertDoesNotThrow(() -> CmisPaths.requireNotRoot(path));
    }
}
