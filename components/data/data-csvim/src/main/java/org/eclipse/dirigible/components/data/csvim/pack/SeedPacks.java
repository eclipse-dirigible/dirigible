/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.pack;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.dirigible.components.data.csvim.domain.CsvFile;
import org.eclipse.dirigible.components.data.csvim.processor.CsvimProcessor;
import org.eclipse.dirigible.components.data.csvim.repository.CsvFileRepository;
import org.eclipse.dirigible.repository.api.IEntityInformation;
import org.eclipse.dirigible.repository.api.IResource;
import org.springframework.stereotype.Component;

/**
 * The optional seed packs of the installed projects, read from the synchronized csvim files: the
 * files marked {@code "optional": true}, grouped by the {@code "pack"} they name.
 */
@Component
class SeedPacks {

    private final CsvFileRepository csvFiles;
    private final CsvimProcessor csvimProcessor;
    private final Map<String, Counted> counted = new ConcurrentHashMap<>();

    SeedPacks(CsvFileRepository csvFiles, CsvimProcessor csvimProcessor) {
        this.csvFiles = csvFiles;
        this.csvimProcessor = csvimProcessor;
    }

    /**
     * The packs, in the order their first file was registered.
     *
     * @return the packs
     */
    List<SeedPack> list() {
        Map<String, List<CsvFile>> byPack = new LinkedHashMap<>();
        for (CsvFile file : csvFiles.findByOptionalTrueOrderByIdAsc()) {
            byPack.computeIfAbsent(file.getPack(), pack -> new ArrayList<>())
                  .add(file);
        }
        List<SeedPack> packs = new ArrayList<>(byPack.size());
        byPack.forEach((id, files) -> packs.add(new SeedPack(id, label(id, files), List.copyOf(files))));
        return packs;
    }

    /**
     * One pack.
     *
     * @param id the pack's id
     * @return the pack, empty when no installed project ships it
     */
    Optional<SeedPack> find(String id) {
        return list().stream()
                     .filter(pack -> pack.id()
                                         .equals(id))
                     .findFirst();
    }

    /**
     * The records of a pack's files, counted the way the import reads them.
     *
     * @param pack the pack
     * @return the records
     * @throws Exception when a file is missing or cannot be parsed
     */
    long countRecords(SeedPack pack) throws Exception {
        long records = 0;
        for (CsvFile file : pack.files()) {
            records += countRecords(file);
        }
        return records;
    }

    /**
     * The records of one file, counted once per version of the file: the settings page re-reads the
     * list while an import runs, and a pack may hold a hundred thousand rows.
     */
    private long countRecords(CsvFile file) throws Exception {
        IResource resource = resource(file);
        IEntityInformation information = resource.getInformation();
        Counted cached = counted.get(file.getKey());
        if (cached != null && cached.matches(information)) {
            return cached.records();
        }
        long records = csvimProcessor.countRecords(file, csvimProcessor.getCsvContent(resource));
        counted.put(file.getKey(), new Counted(information.getModifiedAt(), information.getSize(), records));
        return records;
    }

    /**
     * A file's content, as the registry holds it.
     *
     * @param file the file
     * @return its content
     * @throws Exception when the file is missing or cannot be read
     */
    byte[] content(CsvFile file) throws Exception {
        return csvimProcessor.getCsvContent(resource(file));
    }

    private static IResource resource(CsvFile file) {
        IResource resource = CsvimProcessor.getCsvResource(file);
        if (!resource.exists()) {
            throw new IllegalStateException("The CSV file [" + file.getFile() + "] of seed pack [" + file.getPack() + "] does not exist");
        }
        return resource;
    }

    /**
     * A file's record count, with the version of the file it was counted in.
     *
     * @param modifiedAt when the file was last written
     * @param size its size
     * @param records its records
     */
    private record Counted(Date modifiedAt, Long size, long records) {

        boolean matches(IEntityInformation information) {
            return Objects.equals(modifiedAt, information.getModifiedAt()) && Objects.equals(size, information.getSize());
        }
    }

    /** The first label a file of the pack declares, else the pack's id. */
    private static String label(String id, List<CsvFile> files) {
        return files.stream()
                    .map(CsvFile::getLabel)
                    .filter(label -> label != null && !label.isBlank())
                    .findFirst()
                    .orElse(id);
    }
}
