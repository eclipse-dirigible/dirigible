/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.git.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.commons.io.FileUtils;
import org.eclipse.dirigible.components.git.utils.GitFileUtils;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitConnectorFactoryTest {

    private static final String USER = "git-connector-user";

    @TempDir
    Path tempDir;

    @AfterEach
    void removeTheUsersFolder() throws Exception {
        FileUtils.deleteDirectory(new File(GitFileUtils.getGitRootFolder(), USER));
    }

    /**
     * Without the ceiling this finds the checkout the build itself runs in, wherever there is one: the
     * git root folder is under {@code target}.
     */
    @Test
    void aFolderWithoutARepositoryIsNotServedByOneAroundTheGitRootFolder() throws Exception {
        File folder = GitFileUtils.createGitDirectory(USER, "workspace", "empty");

        assertThrows(GitConnectorException.class, () -> GitConnectorFactory.getConnector(folder.getCanonicalPath()));
    }

    @Test
    void aFolderInsideARepositoryIsServedByIt() throws Exception {
        File folder = GitFileUtils.createGitDirectory(USER, "workspace", "repository");
        assertBranchFromProjectFolder(folder.toPath());
        assertBranchFromProjectFolder(tempDir);
    }

    private static void assertBranchFromProjectFolder(Path folder) throws Exception {
        Git.init()
           .setDirectory(folder.toFile())
           .setInitialBranch("served")
           .call()
           .close();
        Path project = Files.createDirectories(folder.resolve("folder/project"));

        assertEquals("served", GitConnectorFactory.getConnector(project.toFile()
                                                                       .getCanonicalPath())
                                                  .getBranch());
    }
}
