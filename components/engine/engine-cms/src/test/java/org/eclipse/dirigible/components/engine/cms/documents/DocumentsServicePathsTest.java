/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.documents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * Path handling of the Documents service: child paths must not double the root separator, and the
 * hidden-folder test must key on the first SEGMENT rather than a prefix, so a folder merely named
 * like the internal one stays visible.
 */
class DocumentsServicePathsTest {

    @Test
    void childOfTheRootDoesNotDoubleTheSeparator() {
        assertEquals("/notes.txt", DocumentsService.childPath("/", "notes.txt"));
    }

    @Test
    void childOfAFolderIsSeparated() {
        assertEquals("/reports/q1.pdf", DocumentsService.childPath("/reports", "q1.pdf"));
    }

    @Test
    void theInternalFolderAndItsContentAreHidden() {
        assertTrue(DocumentsService.isHidden("/__internal"));
        assertTrue(DocumentsService.isHidden("__internal"));
        assertTrue(DocumentsService.isHidden("/__internal/roles-access.json"));
        // the files of a tenant import: an archive of the whole tenant is nobody's document
        assertTrue(DocumentsService.isHidden("/__IMPORTS"));
        assertTrue(DocumentsService.isHidden("/__IMPORTS/tenant-imports/7/archive.zip"));
        assertFalse(DocumentsService.isHidden("/__IMPORTSofLastYear"));
    }

    @Test
    void aFolderMerelyStartingWithTheInternalNameIsVisible() {
        assertFalse(DocumentsService.isHidden("/__internalReports"));
    }

    @Test
    void ordinaryPathsAreVisible() {
        assertFalse(DocumentsService.isHidden("/"));
        assertFalse(DocumentsService.isHidden("/reports/q1.pdf"));
    }

    @Test
    void anOrdinaryPathPassesTheCharacterCheck() {
        assertEquals("/reports/q1.pdf", DocumentsService.requireCleanPath("/reports/q1.pdf"));
        assertEquals(null, DocumentsService.requireCleanPath(null));
    }

    @Test
    void aPathCarryingControlCharactersIsRejected() {
        // Such a path reaches logging and the CMIS query layer, where a newline could forge a log
        // record; no document or folder name can contain one, so rejecting is safe.
        assertThrows(Refusal.class, () -> DocumentsService.requireCleanPath("/reports\nINFO forged entry"));
        assertThrows(Refusal.class, () -> DocumentsService.requireCleanPath("/reports\r\nq1.pdf"));
        Refusal refusal = assertThrows(Refusal.class, () -> DocumentsService.requireCleanPath("/reports" + (char) 0 + "q1.pdf"));
        assertEquals("application-core:refusals.cms.pathInvalid", refusal.getMessageKey());
        assertEquals(HttpStatus.BAD_REQUEST, refusal.getStatus());
    }

    @Test
    void aNameThatIsNotOneSegmentIsRefusedAboutTheNameInput() {
        Refusal blank = assertThrows(Refusal.class, () -> DocumentsService.requireCleanName(" "));
        assertEquals("application-core:refusals.cms.nameRequired", blank.getMessageKey());
        assertEquals("name", blank.getField());
        Refusal separator = assertThrows(Refusal.class, () -> DocumentsService.requireCleanName("a\\b"));
        assertEquals("application-core:refusals.cms.nameHasSeparator", separator.getMessageKey());
        assertEquals("A name cannot contain / or \\.", separator.getMessage());
        Refusal dots = assertThrows(Refusal.class, () -> DocumentsService.requireCleanName(".."));
        assertEquals("application-core:refusals.cms.nameNotAllowed", dots.getMessageKey());
        assertEquals("q1.pdf", DocumentsService.requireCleanName("q1.pdf"));
    }
}
