/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.git.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import org.apache.commons.io.FileUtils;
import org.eclipse.dirigible.components.workspace.domain.InvalidWorkspacePathException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class GitFileUtilsTest {

    /** Two users, the name of one the beginning of the other's. */
    private static final String USER = "git-names-ann";
    private static final String OTHER = "git-names-anna";
    private static final String WORKSPACE = "workspace";
    private static final String URL = "https://github.com/dirigiblelabs/";

    @BeforeEach
    void aRepositoryOfEachUser() throws IOException {
        GitFileUtils.createGitDirectory(USER, WORKSPACE, URL + "mine.git");
        GitFileUtils.createGitDirectory(OTHER, WORKSPACE, URL + "theirs.git");
    }

    @AfterEach
    void removeThem() throws IOException {
        FileUtils.deleteDirectory(new File(GitFileUtils.getGitRootFolder(), USER));
        FileUtils.deleteDirectory(new File(GitFileUtils.getGitRootFolder(), OTHER));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", ".", "..", "../" + WORKSPACE + "/mine", "../../" + OTHER + "/" + WORKSPACE + "/theirs",
            "..\\..\\" + OTHER + "\\" + WORKSPACE + "\\theirs", "mine/..", "mine/", "/mine", "mine\0"})
    void aNameThatIsNotASingleFolderNameIsRefused(String name) {
        assertRefused(() -> GitFileUtils.getGitDirectoryByRepositoryName(USER, WORKSPACE, name));
        assertRefused(() -> GitFileUtils.getGitRepositoryProjects(WORKSPACE, name));
        assertRefused(() -> GitFileUtils.getGitRepositoryProjectsFiles(WORKSPACE, name));
        assertRefused(() -> GitFileUtils.importProject(WORKSPACE, name));
        assertRefused(() -> GitFileUtils.checkRepositoryNames(Arrays.asList("mine", name)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "..", "../../" + OTHER + "/" + WORKSPACE})
    void aWorkspaceThatIsNotASingleFolderNameIsRefused(String workspace) {
        assertRefused(() -> GitFileUtils.getGitDirectory(USER, workspace));
        assertRefused(() -> GitFileUtils.getGitDirectory(USER, workspace, "theirs"));
        assertRefused(() -> GitFileUtils.getGitDirectoryByRepositoryName(USER, workspace, "theirs"));
        assertRefused(() -> GitFileUtils.createGitDirectory(USER, workspace, "theirs"));
        assertRefused(() -> GitFileUtils.deleteGitDirectory(USER, workspace, "theirs"));
    }

    @ParameterizedTest
    @ValueSource(strings = {URL, URL + ".git", URL + "..", URL + "...git", URL + "..git", "...git",
            URL + "..\\..\\" + OTHER + "\\" + WORKSPACE + "\\theirs.git"})
    void anAddressThatNamesNoFolderIsRefused(String address) {
        assertRefused(() -> GitFileUtils.generateGitRepositoryName(address));
        assertRefused(() -> GitFileUtils.createGitDirectory(USER, WORKSPACE, address));
        assertRefused(() -> GitFileUtils.getGitDirectory(USER, WORKSPACE, address));
        assertRefused(() -> GitFileUtils.deleteGitDirectory(USER, WORKSPACE, address));
        assertTrue(new File(GitFileUtils.getGitRootFolder(), USER + "/" + WORKSPACE + "/mine").isDirectory());
        assertTrue(new File(GitFileUtils.getGitRootFolder(), OTHER + "/" + WORKSPACE + "/theirs").isDirectory());
    }

    @ParameterizedTest
    @CsvSource({"https://github.com/dirigiblelabs/sample.git,sample", "https://github.com/dirigiblelabs/sample,sample",
            "https://github.com/dirigiblelabs/sample.v1.2.git,sample.v1.2", "https://github.com/dirigiblelabs/..sample.git,..sample",
            "git@github.com:dirigiblelabs/sample.git,sample", "https://example.com/a b.git,a b", "project1-repo,project1-repo"})
    void anAddressNamesTheFolderOfItsRepository(String address, String name) throws IOException {
        assertEquals(name, GitFileUtils.generateGitRepositoryName(address));

        File folder = GitFileUtils.createGitDirectory(USER, WORKSPACE, address);

        assertEquals(new File(GitFileUtils.getGitRootFolder(), USER + "/" + WORKSPACE + "/" + name), folder);
        assertTrue(folder.isDirectory());
        assertEquals(folder, GitFileUtils.getGitDirectoryByRepositoryName(USER, WORKSPACE, name));
        assertEquals(folder, GitFileUtils.getGitDirectory(USER, WORKSPACE, address));
        GitFileUtils.checkRepositoryNames(List.of(name));

        GitFileUtils.deleteGitDirectory(USER, WORKSPACE, address);
        assertFalse(folder.exists());
        assertNull(GitFileUtils.getGitDirectory(USER, WORKSPACE, address));
    }

    @Test
    void aNameMayUseAnyScript() {
        assertEquals("\u043f\u0440\u043e\u0435\u043a\u0442",
                GitFileUtils.generateGitRepositoryName(URL + "\u043f\u0440\u043e\u0435\u043a\u0442.git"));
    }

    @Test
    void theFolderOfAWorkspaceIsFound() {
        assertTrue(GitFileUtils.getGitDirectory(USER, WORKSPACE)
                               .isDirectory());
        assertNull(GitFileUtils.getGitDirectory(USER, "no-such-workspace"));
    }

    private static void assertRefused(Executable call) {
        assertThrows(InvalidWorkspacePathException.class, call);
    }
}
