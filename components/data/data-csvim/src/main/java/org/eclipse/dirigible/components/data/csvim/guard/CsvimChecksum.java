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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.data.csvim.domain.CsvFile;
import org.eclipse.dirigible.components.data.csvim.domain.Csvim;
import org.eclipse.dirigible.components.data.csvim.processor.CsvimProcessor;

/**
 * The checksum of what an import of a csvim would write (#9570): the csvim's data source and
 * version, and for each file every attribute the import reads and the CSV's bytes. It is taken from
 * the artefact the import runs on, not from the {@code .csvim} in the registry, which may have
 * changed since the artefact was parsed. The files count in any order, because the database returns
 * them in none.
 */
public final class CsvimChecksum {

    private CsvimChecksum() {}

    /**
     * Computes the checksum.
     *
     * @param csvim the csvim
     * @param csvimProcessor the processor that reads the referenced CSV files
     * @return the checksum, 64 hexadecimal characters
     * @throws IOException when a CSV cannot be read
     */
    public static String of(Csvim csvim, CsvimProcessor csvimProcessor) throws IOException {
        List<String> files = new ArrayList<>();
        for (CsvFile file : csvim.getFiles()) {
            files.add(checksum(file, csvimProcessor.contentOf(file)));
        }
        Collections.sort(files);

        MessageDigest digest = sha256();
        add(digest, csvim.getVersion());
        add(digest, csvim.getDatasource());
        files.forEach(file -> add(digest, file));
        return HexFormat.of()
                        .formatHex(digest.digest());
    }

    private static String checksum(CsvFile file, byte[] content) {
        MessageDigest digest = sha256();
        add(digest, file.getTable());
        add(digest, file.getSchema());
        add(digest, file.getFile());
        add(digest, file.getLocale());
        add(digest, file.getHeader());
        add(digest, file.getTrim());
        add(digest, file.getUseHeaderNames());
        add(digest, file.getDelimField());
        add(digest, file.getDelimEnclosing());
        add(digest, file.getSequence());
        add(digest, file.getDistinguishEmptyFromNull());
        add(digest, file.getUpsert());
        add(digest, keyColumns(file));
        add(digest, file.isOptional());
        add(digest, file.getPack());
        add(digest, content);
        return HexFormat.of()
                        .formatHex(digest.digest());
    }

    /**
     * The key columns as they are stored, trimmed: the parsed file and the retrieved one read alike.
     */
    private static String keyColumns(CsvFile file) {
        return file.getKeyColumns() == null ? null
                : Arrays.stream(file.getKeyColumns())
                        .map(String::trim)
                        .collect(Collectors.joining(","));
    }

    private static void add(MessageDigest digest, Object value) {
        add(digest, value == null ? null
                : value.toString()
                       .getBytes(StandardCharsets.UTF_8));
    }

    /** Adds a value with its length, so that no two sequences of values read the same. */
    private static void add(MessageDigest digest, byte[] value) {
        digest.update(ByteBuffer.allocate(Integer.BYTES)
                                .putInt(value == null ? -1 : value.length)
                                .array());
        if (value != null) {
            digest.update(value);
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
