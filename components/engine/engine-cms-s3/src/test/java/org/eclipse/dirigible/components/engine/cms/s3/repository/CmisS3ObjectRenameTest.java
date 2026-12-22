/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.s3.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class CmisS3ObjectRenameTest {

    @Test
    void aFileKeepsItsParentFolder() {
        assertEquals("/Customers/photo-2.png", CmisS3Object.renamedId("/Customers/photo.png", false, "photo-2.png"));
    }

    @Test
    void aRootFileIsRenamedInTheRoot() {
        assertEquals("b.txt", CmisS3Object.renamedId("a.txt", false, "b.txt"));
    }

    @Test
    void aFolderKeepsItsParentAndItsTrailingSlash() {
        assertEquals("/Customers/Archive/", CmisS3Object.renamedId("/Customers/Old/", true, "Archive"));
    }

    @Test
    void aRootFolderIsRenamedInTheRoot() {
        assertEquals("New/", CmisS3Object.renamedId("Old/", true, "New"));
    }

}
