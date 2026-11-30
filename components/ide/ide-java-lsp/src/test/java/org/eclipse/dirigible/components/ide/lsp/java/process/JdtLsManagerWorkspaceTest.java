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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.stream.Stream;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.workspace.domain.InvalidWorkspacePathException;
import org.eclipse.dirigible.engine.java.runtime.ClassPathIndex;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A language server is only looked up or started over one of the user's own existing workspaces;
 * any other name is refused before anything is created on disk.
 */
class JdtLsManagerWorkspaceTest {

    private static final String ROOT_FOLDER = "DIRIGIBLE_REPOSITORY_LOCAL_ROOT_FOLDER";

    @TempDir
    Path root;

    private JdtLsManager manager;

    @BeforeEach
    void manager() throws Exception {
        Configuration.set(ROOT_FOLDER, root.toString());
        Files.createDirectories(users().resolve("admin")
                                       .resolve("workspace"));
        manager = new JdtLsManager(mock(ClassPathIndex.class), Optional.empty());
    }

    @AfterEach
    void restoreRootFolder() {
        Configuration.remove(ROOT_FOLDER);
    }

    @Test
    void refusesAWorkspaceNameThatLeavesTheUsersFolder() throws Exception {
        assertThatThrownBy(() -> manager.getOrStart("admin", "../../../../escaped")).isInstanceOf(InvalidWorkspacePathException.class)
                                                                                    .hasMessageContaining(
                                                                                            "Workspace name [../../../../escaped]");
        assertThatThrownBy(() -> manager.getOrStart("admin", "..")).isInstanceOf(InvalidWorkspacePathException.class);
        assertThatThrownBy(() -> manager.getOrStart("admin", "")).isInstanceOf(InvalidWorkspacePathException.class);
        assertNothingCreated();
    }

    @Test
    void refusesAWorkspaceTheUserDoesNotHave() throws Exception {
        assertThatThrownBy(() -> manager.getOrStart("admin", "missing")).isInstanceOf(UnknownWorkspaceException.class)
                                                                        .hasMessage("Workspace [missing] does not exist");
        assertThatThrownBy(() -> manager.getOrStart("developer", "workspace")).isInstanceOf(UnknownWorkspaceException.class);
        assertNothingCreated();
    }

    @Test
    void repeatsARefusedWorkspaceNameWithoutItsControlCharacters() {
        assertThatThrownBy(() -> manager.getOrStart("admin", "missing\r\nINFO forged")).isInstanceOf(UnknownWorkspaceException.class)
                                                                                       .hasMessage(
                                                                                               "Workspace [missing__INFO forged] does not exist");
        assertThatThrownBy(() -> manager.getOrStart("admin", "../x\nINFO forged")).isInstanceOf(InvalidWorkspacePathException.class)
                                                                                  .hasMessageContaining(
                                                                                          "Workspace name [../x_INFO forged]");
    }

    @Test
    void passesTheUsersOwnWorkspaceOnToTheServerStart() {
        // the distribution is not installed in this test, so the start itself is what refuses
        assertThatThrownBy(() -> manager.getOrStart("admin", "workspace")).isInstanceOf(IllegalStateException.class)
                                                                          .hasMessageContaining("not yet available");
    }

    private Path users() {
        return root.resolve("dirigible")
                   .resolve("repository")
                   .resolve("root")
                   .resolve("users");
    }

    private void assertNothingCreated() throws Exception {
        try (Stream<Path> paths = Files.walk(root)) {
            assertThat(paths.map(root::relativize)
                            .map(path -> path.toString()
                                             .replace('\\', '/'))).containsExactlyInAnyOrder("", "dirigible", "dirigible/repository",
                                                     "dirigible/repository/root", "dirigible/repository/root/users",
                                                     "dirigible/repository/root/users/admin",
                                                     "dirigible/repository/root/users/admin/workspace");
        }
    }
}
