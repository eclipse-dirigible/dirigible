/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.repository.local;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeNoException;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.dirigible.repository.api.RepositoryPathRefusedException;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * A repository path names a file under the repository's root, whichever way it is written.
 */
public class LocalWorkspaceMapperTest {

    private static final byte[] CONTENT = "content".getBytes(StandardCharsets.UTF_8);

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private LocalRepository repository;
    private String root;

    @Before
    public void setUp() {
        repository = new LocalRepository(folder.getRoot()
                                               .getAbsolutePath(),
                true);
        root = repository.getRepositoryPath();
    }

    @Test
    public void mapsAPathUnderTheRoot() {
        assertEquals(under("registry", "public", "a.txt"), map("/registry/public/a.txt"));
        assertEquals(root + File.separator, map("/"));
        assertEquals(root, map(""));
        assertNull(map(null));
    }

    @Test
    public void takesAnAbsoluteNameUnderTheRootAsItIs() {
        assertEquals(root, map(root));
        assertEquals(under("a", "b.txt"), map(under("a", "b.txt")));
    }

    @Test
    public void aFolderWhoseNameOnlyBeginsLikeTheRootIsNotTheRoot() throws IOException {
        Path sibling = Files.createDirectory(Path.of(root + "-other"));
        Files.write(sibling.resolve("a.txt"), CONTENT);

        assertTrue(map(sibling + "/a.txt").startsWith(root + File.separator));
        assertFalse(repository.hasResource(sibling + "/a.txt"));
    }

    @Test
    public void aPathWithoutALeadingSeparatorIsUnderTheRootToo() {
        assertEquals(under("a.txt"), map("a.txt"));
        assertEquals(under("-other", "a.txt"), map("-other/a.txt"));
    }

    @Test
    public void resolvesParentSegmentsThatStayInside() {
        assertEquals(under("a", "c.txt"), map("/a/b/../c.txt"));
        assertEquals(under("c.txt"), map("/a/../c.txt"));
        assertEquals(under("a", "c.txt"), map(root + "/a/b/../c.txt"));
        assertEquals(root + File.separator, map("/a/.."));
    }

    @Test
    public void leavesNamesWithDotsAsTheyAre() {
        for (String name : new String[] {"report..pdf", "...", "..hidden", "trailing..", "a...b"}) {
            assertEquals(under("docs", name), map("/docs/" + name));
        }
    }

    @Test
    public void refusesAPathThatLeadsOutside() {
        for (String path : new String[] {"/..", "..", "/../a.txt", "../a.txt", "/a/../../b.txt", "/a/./../../b.txt", "/a//../../b.txt",
                "/..\\a.txt", "\\..\\a.txt", "/../root-other/a.txt", root + "/../a.txt", root + "/a/../../a.txt", "/a.txt\0.pdf"}) {
            RepositoryPathRefusedException refused = assertThrows(path, RepositoryPathRefusedException.class, () -> map(path));
            assertFalse(refused.getMessage(), refused.getMessage()
                                                     .contains(root));
        }
    }

    @Test
    public void noOperationReachesAFileOutsideTheRoot() throws IOException {
        Path outside = Path.of(root)
                           .resolveSibling("outside.txt");
        Files.write(outside, CONTENT);
        repository.createResource("/inside.txt", CONTENT);

        assertThrows(RepositoryPathRefusedException.class, () -> repository.getResource("/../outside.txt")
                                                                           .getContent());
        assertThrows(RepositoryPathRefusedException.class, () -> repository.hasResource("/../outside.txt"));
        assertThrows(RepositoryPathRefusedException.class, () -> repository.getCollection("/..")
                                                                           .getResourcesNames());
        assertThrows(RepositoryPathRefusedException.class, () -> repository.createResource("/../created.txt", CONTENT));
        assertThrows(RepositoryPathRefusedException.class, () -> repository.createCollection("/../created"));
        assertThrows(RepositoryPathRefusedException.class, () -> repository.removeResource("/../outside.txt"));
        assertThrows(RepositoryPathRefusedException.class, () -> repository.getResource("/inside.txt")
                                                                           .moveTo("/../moved.txt"));
        assertThrows(RepositoryPathRefusedException.class, () -> repository.getResource("/inside.txt")
                                                                           .copyTo("/../copied.txt"));
        assertThrows(RepositoryPathRefusedException.class, () -> repository.searchName("/..", "outside", false));

        assertArrayEquals(CONTENT, Files.readAllBytes(outside));
        for (String name : new String[] {"created.txt", "created", "moved.txt", "copied.txt"}) {
            assertFalse(name, Files.exists(outside.resolveSibling(name)));
        }
        assertTrue(repository.hasResource("/inside.txt"));
    }

    @Test
    public void aLinkedFolderStaysReachableAndItsParentIsTheOneInTheRepository() throws IOException {
        Path project = Files.createDirectories(folder.getRoot()
                                                     .toPath()
                                                     .resolve("git/project"));
        Files.write(project.resolve("a.txt"), CONTENT);
        Files.write(project.resolveSibling("beside.txt"), CONTENT);
        repository.createCollection("/workspace");
        try {
            repository.linkPath("/workspace/project", project.toString());
        } catch (IOException e) {
            assumeNoException("Symbolic links are not available here", e);
        }

        assertArrayEquals(CONTENT, repository.getResource("/workspace/project/a.txt")
                                             .getContent());
        assertEquals(1, repository.getCollection("/workspace/project")
                                  .getResources()
                                  .size());
        assertFalse(repository.hasResource("/workspace/project/../beside.txt"));
    }

    private String map(String path) {
        return LocalWorkspaceMapper.getMappedName(repository, path);
    }

    private String under(String... segments) {
        return root + File.separator + String.join(File.separator, segments);
    }
}
