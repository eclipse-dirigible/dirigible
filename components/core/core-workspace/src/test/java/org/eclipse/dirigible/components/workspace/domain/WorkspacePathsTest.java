/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.workspace.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class WorkspacePathsTest {

    @ParameterizedTest
    @ValueSource(strings = {"workspace", "my-project", "QA.1", "..a", "a.."})
    void acceptsSingleFolderNames(String name) {
        assertEquals(name, WorkspacePaths.name("Workspace", name));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", ".", "..", "../admin/workspace", "/../admin", "a/b", "a\\b", "..\\admin", "a\0b"})
    void refusesAnythingButASingleFolderName(String name) {
        InvalidWorkspacePathException refused =
                assertThrows(InvalidWorkspacePathException.class, () -> WorkspacePaths.name("Workspace", name));
        assertEquals("Workspace name [" + name.replace('\0', '_') + "] must be a single folder name, without path separators",
                refused.getMessage());
    }

    @Test
    void repeatsARefusedNameWithoutItsControlCharacters() {
        InvalidWorkspacePathException refused =
                assertThrows(InvalidWorkspacePathException.class, () -> WorkspacePaths.name("Workspace", "../x\r\nINFO forged\tline"));
        assertEquals("Workspace name [../x__INFO forged_line] must be a single folder name, without path separators", refused.getMessage());
    }

    @Test
    void makesAValuePrintable() {
        assertEquals("a_b_c_d", WorkspacePaths.printable("a\nb\rc\u0007d"));
        assertEquals("plain-name.1", WorkspacePaths.printable("plain-name.1"));
    }

    @Test
    void refusesAMissingName() {
        assertThrows(InvalidWorkspacePathException.class, () -> WorkspacePaths.name("Project", null));
    }

    @ParameterizedTest
    @CsvSource(value = {"app.intent|app.intent", "/sub/app.intent|sub/app.intent", "sub/../app.intent|app.intent", "./a//b/|a/b", "/|''",
            "''|''", "a\\b|a/b"}, delimiter = '|')
    void normalizesPathsThatStayInside(String path, String expected) {
        assertEquals(expected, WorkspacePaths.relative(path));
    }

    @Test
    void readsAMissingPathAsTheFolderItself() {
        assertEquals("", WorkspacePaths.relative(null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"..", "../x", "../../../admin/workspace/p/app.intent", "a/../../b", "/../x", "..\\..\\x", "a\0b"})
    void refusesPathsThatLeave(String path) {
        InvalidWorkspacePathException refused = assertThrows(InvalidWorkspacePathException.class, () -> WorkspacePaths.relative(path));
        assertEquals("Path [" + path.replace('\0', '_') + "] points outside its project or folder", refused.getMessage());
    }
}
