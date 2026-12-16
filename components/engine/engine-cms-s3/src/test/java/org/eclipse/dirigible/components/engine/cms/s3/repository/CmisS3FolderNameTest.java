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

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * A folder is listed by its name, as the internal provider does, while its id keeps the trailing
 * slash.
 */
class CmisS3FolderNameTest {

    @Test
    void folderNameHasNoTrailingSlash() {
        CmisS3Folder folder = new CmisS3Folder("/Customers/", "Customers/", false);

        assertThat(folder.getName()).isEqualTo("Customers");
        assertThat(folder.getId()).isEqualTo("/Customers/");
    }

    @Test
    void rootKeepsItsSlash() {
        assertThat(new CmisS3Folder("/", "/", true).getName()).isEqualTo("/");
    }

    @Test
    void documentNameIsUntouched() {
        assertThat(new CmisS3Document("/a/b.txt", "b.txt").getName()).isEqualTo("b.txt");
    }
}
