/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.publicfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What a project's {@code public-files.json} makes public, and what it cannot (#9266).
 */
class PublicFoldersTest {

    private final IRepository repository = mock(IRepository.class);

    private final PublicFolders folders = new PublicFolders(repository);

    /**
     * Gives a project a declaration.
     *
     * @param repository the repository the declaration is read from
     * @param project the project
     * @param json the content of its {@code public-files.json}, null for none
     */
    static void declare(IRepository repository, String project, String json) {
        IResource resource = mock(IResource.class);
        when(resource.exists()).thenReturn(json != null);
        when(resource.getContent()).thenReturn(json == null ? null : json.getBytes(StandardCharsets.UTF_8));
        when(repository.getResource("/registry/public/" + project + "/public-files.json")).thenReturn(resource);
    }

    /**
     * Answers a resource that does not exist for every path not declared afterwards, as the repository
     * does.
     *
     * @param repository the repository
     */
    static void declareNothingElse(IRepository repository) {
        IResource absent = mock(IResource.class);
        when(repository.getResource(anyString())).thenReturn(absent);
    }

    @BeforeEach
    void nothingIsDeclaredUnlessATestDeclaresIt() {
        declareNothingElse(repository);
    }

    @Test
    void aProjectWithoutADeclarationServesNothing() {
        declare(repository, "shop", null);

        assertEquals(List.of(), folders.of("shop"));
        assertFalse(folders.covers("shop", "/shop/images/logo.png"));
    }

    @Test
    void aDocumentUnderADeclaredFolderIsCoveredAndNothingBesideIt() {
        declare(repository, "shop", "{\"folders\": [\"/shop/images/\", \"/shop/leaflets\"]}");

        assertEquals(List.of("/shop/images", "/shop/leaflets"), folders.of("shop"));
        assertTrue(folders.covers("shop", "/shop/images/logo.png"));
        assertTrue(folders.covers("shop", "/shop/leaflets/2026/spring.pdf"));
        assertFalse(folders.covers("shop", "/shop/images"), "the folder itself is no file");
        assertFalse(folders.covers("shop", "/shop/images-private/logo.png"), "a sibling sharing the prefix is not under it");
        assertFalse(folders.covers("shop", "/shop/invoices/1.pdf"));
        assertFalse(folders.covers("other", "/shop/images/logo.png"), "the declaration is the project's own");
    }

    @Test
    void theRootAndTheStoresOwnFoldersCannotBeDeclared() {
        declare(repository, "shop",
                "{\"folders\": [\"/\", \"/__internal\", \"/shop/__EXPORTS\", \"shop/images\", \"/shop/../secret\", 7, \"/shop/ok\"]}");

        assertEquals(List.of("/shop/ok"), folders.of("shop"));
    }

    @Test
    void aDeclarationThatIsNotJsonOrHasNoListServesNothing() {
        declare(repository, "broken", "{folders: [");
        declare(repository, "empty", "{\"folder\": \"/shop/images\"}");

        assertEquals(List.of(), folders.of("broken"));
        assertEquals(List.of(), folders.of("empty"));
    }

    @Test
    void aPathIsReadPlainlyOrNotAtAll() {
        assertEquals(Optional.of("/shop/images/logo.png"), PublicPaths.canonical("/shop/images/logo.png"));
        assertEquals(Optional.of("/shop/images"), PublicPaths.canonical("/shop/images/"));
        assertEquals(Optional.empty(), PublicPaths.canonical("/"));
        assertEquals(Optional.empty(), PublicPaths.canonical(""));
        assertEquals(Optional.empty(), PublicPaths.canonical("shop/a.png"));
        assertEquals(Optional.empty(), PublicPaths.canonical("/shop/images/../../secret.pdf"));
        assertEquals(Optional.empty(), PublicPaths.canonical("/shop/./images/a.png"));
        assertEquals(Optional.empty(), PublicPaths.canonical("/shop//images/a.png"));
        assertEquals(Optional.empty(), PublicPaths.canonical("/shop/images\\..\\a.png"));
        assertEquals(Optional.empty(), PublicPaths.canonical("/shop/images/a\u0000.png"));
        assertFalse(PublicPaths.isPlainSegment(".."));
        assertTrue(PublicPaths.isPlainSegment("shop"));
    }
}
