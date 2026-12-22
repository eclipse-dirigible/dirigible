/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.guard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;

import org.eclipse.dirigible.components.data.csvim.domain.CsvFile;
import org.eclipse.dirigible.components.data.csvim.domain.Csvim;
import org.eclipse.dirigible.components.data.csvim.processor.CsvimProcessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The checksum of an imported csvim changes with everything an import writes, and only with that.
 */
class CsvimChecksumTest {

    private final CsvimProcessor processor = mock(CsvimProcessor.class);

    @BeforeEach
    void setUp() throws IOException {
        when(processor.contentOf(any(CsvFile.class))).thenAnswer(call -> ("rows of " + call.getArgument(0, CsvFile.class)
                                                                                           .getFile()).getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void everyAttributeAnImportReadsChangesIt() throws IOException {
        List<Consumer<CsvFile>> changes = List.of(file -> file.setTable("OTHER"), file -> file.setSchema("OTHER"),
                file -> file.setLocale("bg-BG"), file -> file.setHeader(false), file -> file.setTrim(true),
                file -> file.setUseHeaderNames(false), file -> file.setDelimField(";"), file -> file.setDelimEnclosing("'"),
                file -> file.setSequence("SEQ"), file -> file.setDistinguishEmptyFromNull(true), file -> file.setUpsert(true),
                file -> file.setKeyColumns(new String[] {"CODE"}), file -> file.setFile("/project/other.csv"));
        String unchanged = CsvimChecksum.of(csvim(file("a")), processor);
        for (int i = 0; i < changes.size(); i++) {
            CsvFile file = file("a");
            changes.get(i)
                   .accept(file);
            assertNotEquals(unchanged, CsvimChecksum.of(csvim(file), processor), "change " + i);
        }
    }

    @Test
    void theContentAndAMissingCsvChangeIt() throws IOException {
        String unchanged = CsvimChecksum.of(csvim(file("a")), processor);
        when(processor.contentOf(any(CsvFile.class))).thenReturn(new byte[0]);
        String empty = CsvimChecksum.of(csvim(file("a")), processor);
        when(processor.contentOf(any(CsvFile.class))).thenReturn(null);
        String missing = CsvimChecksum.of(csvim(file("a")), processor);

        assertNotEquals(unchanged, empty);
        assertNotEquals(empty, missing);
    }

    @Test
    void theOrderTheFilesAreRetrievedInDoesNotChangeIt() throws IOException {
        assertEquals(CsvimChecksum.of(csvim(file("a"), file("b")), processor), CsvimChecksum.of(csvim(file("b"), file("a")), processor));
    }

    @Test
    void keyColumnsReadAlikeParsedAndRetrieved() throws IOException {
        CsvFile parsed = file("a");
        parsed.setKeyColumns(new String[] {"CODE", " LANGUAGE"});
        CsvFile retrieved = file("a");
        retrieved.setKeyColumns(new String[] {"CODE", "LANGUAGE"});

        assertEquals(CsvimChecksum.of(csvim(parsed), processor), CsvimChecksum.of(csvim(retrieved), processor));
    }

    private static CsvFile file(String name) {
        CsvFile file = new CsvFile();
        file.setTable("DEMO");
        file.setSchema("PUBLIC");
        file.setFile("/project/" + name + ".csv");
        file.setHeader(true);
        file.setUseHeaderNames(true);
        file.setDelimField(",");
        file.setDelimEnclosing("\"");
        file.setDistinguishEmptyFromNull(false);
        return file;
    }

    private static Csvim csvim(CsvFile... files) {
        Csvim csvim = new Csvim();
        csvim.setFiles(List.of(files));
        return csvim;
    }
}
