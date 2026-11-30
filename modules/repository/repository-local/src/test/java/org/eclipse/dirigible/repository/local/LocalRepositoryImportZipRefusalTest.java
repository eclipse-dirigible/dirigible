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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.eclipse.dirigible.repository.api.RepositoryArchiveRefusedException;
import org.junit.Before;
import org.junit.Test;

/**
 * An archive whose entries would land outside the import folder, or a file that is no archive, is
 * refused before anything is written.
 */
public class LocalRepositoryImportZipRefusalTest {

    private LocalRepository repository;

    @Before
    public void setUp() {
        repository = new LocalRepository("target/test-import-refusal");
        if (repository.hasCollection("/refusal")) {
            repository.removeCollection("/refusal");
        }
    }

    @Test
    public void refusesAnEscapingEntryBeforeWritingTheOthers() throws IOException {
        byte[] archive = zip("first.txt", "nested/../../escaped.txt", "last.txt");

        RepositoryArchiveRefusedException refused =
                assertThrows(RepositoryArchiveRefusedException.class, () -> repository.importZip(archive, "/refusal/target"));

        assertEquals("The archive entry [nested/../../escaped.txt] points outside the folder it is imported into", refused.getMessage());
        assertFalse(repository.hasResource("/refusal/target/first.txt"));
        assertFalse(repository.hasResource("/refusal/escaped.txt"));
        assertFalse(repository.hasResource("/refusal/target/last.txt"));
    }

    @Test
    public void refusesAnAbsoluteEscapeWrittenWithBackslashes() throws IOException {
        byte[] archive = zip("..\\..\\escaped.txt");

        assertThrows(RepositoryArchiveRefusedException.class, () -> repository.importZip(archive, "/refusal/target"));
        assertFalse(repository.hasResource("/escaped.txt"));
    }

    @Test
    public void refusesAFileThatIsNotAZipArchive() {
        byte[] text = "not an archive".getBytes(StandardCharsets.UTF_8);

        RepositoryArchiveRefusedException refused =
                assertThrows(RepositoryArchiveRefusedException.class, () -> repository.importZip(text, "/refusal/target"));

        assertEquals("The file is not a zip archive, or the archive has no entries", refused.getMessage());
    }

    @Test
    public void importsEntriesThatStayInsideNormalized() throws IOException {
        repository.importZip(zip("a/./b.txt", "a/c/../d.txt"), "/refusal/target");

        assertTrue(repository.hasResource("/refusal/target/a/b.txt"));
        assertTrue(repository.hasResource("/refusal/target/a/d.txt"));
    }

    private static byte[] zip(String... entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (String entry : entries) {
                zip.putNextEntry(new ZipEntry(entry));
                zip.write(entry.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
