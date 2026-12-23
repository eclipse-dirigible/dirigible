/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.synchronizer;

import org.eclipse.dirigible.components.data.csvim.domain.CsvFile;
import org.eclipse.dirigible.components.data.csvim.domain.Csvim;
import org.eclipse.dirigible.components.data.csvim.service.CsvimService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.ComponentScan;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A definition that changes is stored again, and the stored definition is what a tenant created
 * later is initialized from. So a file the definition no longer names must leave the stored
 * definition with the change: left there, that tenant's import asks for a CSV that is gone with the
 * version that named it, and its initialization fails.
 *
 * <p>
 * On a real database, and without a transaction around a case: the definition is stored as the
 * synchronization stores it, and read as the synchronization reads it for a tenant.
 */
@SpringBootTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ComponentScan(basePackages = {"org.eclipse.dirigible.components"})
@EntityScan("org.eclipse.dirigible.components")
class CsvimSynchronizerDroppedFilesTest {

    /** The definition the cases store. */
    private static final String LOCATION = "/seed/seed.csvim";

    /** The synchronizer under test. */
    @Autowired
    private CsvimSynchronizer synchronizer;

    /** The stored definitions. */
    @Autowired
    private CsvimService csvimService;

    /**
     * Removes what a case stored.
     */
    @AfterEach
    void cleanup() {
        csvimService.findByLocation(LOCATION)
                    .forEach(csvimService::delete);
    }

    /**
     * A version that names other files: the files it dropped are gone from the stored definition, the
     * file it kept is the row it was, and the files it added are there.
     *
     * @throws Exception the exception
     */
    @Test
    void aFileTheDefinitionNoLongerNamesLeavesTheStoredDefinition() throws Exception {
        synchronizer.parse(LOCATION, definition("/seed/countries.csv", "/seed/cities.csv", "/seed/cities-lang-bg.csv"));
        assertEquals(List.of("/seed/cities-lang-bg.csv", "/seed/cities.csv", "/seed/countries.csv"), storedFiles());
        Long countries = stored("/seed/countries.csv").getId();

        synchronizer.parse(LOCATION, definition("/seed/countries.csv", "/seed/world/cities.csv", "/seed/world/cities-lang-bg.csv"));

        assertEquals(List.of("/seed/countries.csv", "/seed/world/cities-lang-bg.csv", "/seed/world/cities.csv"), storedFiles(),
                "what a tenant created after the change is initialized from");
        assertEquals(countries, stored("/seed/countries.csv").getId(), "a file the definition still names keeps its row");
    }

    /**
     * A version that names no file any more leaves none stored.
     *
     * @throws Exception the exception
     */
    @Test
    void aDefinitionThatNamesNoFileAnyMoreStoresNone() throws Exception {
        synchronizer.parse(LOCATION, definition("/seed/countries.csv", "/seed/cities.csv"));

        synchronizer.parse(LOCATION, definition());

        assertEquals(List.of(), storedFiles());
    }

    /**
     * The same definition stored again keeps its files, each in its row.
     *
     * @throws Exception the exception
     */
    @Test
    void theSameDefinitionAgainKeepsItsFiles() throws Exception {
        synchronizer.parse(LOCATION, definition("/seed/countries.csv", "/seed/cities.csv"));
        Long countries = stored("/seed/countries.csv").getId();
        Long cities = stored("/seed/cities.csv").getId();

        synchronizer.parse(LOCATION, definition("/seed/countries.csv", "/seed/cities.csv"));

        assertEquals(List.of("/seed/cities.csv", "/seed/countries.csv"), storedFiles());
        assertEquals(countries, stored("/seed/countries.csv").getId());
        assertEquals(cities, stored("/seed/cities.csv").getId());
    }

    /**
     * The files of the stored definition, as the synchronization reads it, sorted.
     *
     * @return the files' paths
     */
    private List<String> storedFiles() {
        return storedDefinition().getFiles()
                                 .stream()
                                 .map(CsvFile::getFile)
                                 .sorted()
                                 .toList();
    }

    /**
     * One file of the stored definition.
     *
     * @param file the file's path
     * @return the stored file
     */
    private CsvFile stored(String file) {
        return storedDefinition().getFiles()
                                 .stream()
                                 .filter(stored -> file.equals(stored.getFile()))
                                 .findFirst()
                                 .orElseThrow();
    }

    /**
     * The stored definition, read as the synchronization reads it for a tenant.
     *
     * @return the definition
     */
    private Csvim storedDefinition() {
        List<Csvim> stored = synchronizer.retrieve(LOCATION);
        assertEquals(1, stored.size(), "the definition is stored once");
        return stored.get(0);
    }

    /**
     * A definition that names the given files.
     *
     * @param files the files' paths
     * @return the definition's content
     */
    private static byte[] definition(String... files) {
        return ("{\"files\": [" + Arrays.stream(files)
                                        .map(file -> "{\"table\": \"SEED\", \"schema\": \"PUBLIC\", \"file\": \"" + file
                                                + "\", \"header\": true, \"useHeaderNames\": true, \"delimField\": \",\","
                                                + " \"delimEnclosing\": \"\\\"\", \"distinguishEmptyFromNull\": true, \"version\": \"1.0\"}")
                                        .collect(Collectors.joining(", "))
                + "]}").getBytes(StandardCharsets.UTF_8);
    }

    /**
     * The Class TestConfiguration.
     */
    @SpringBootApplication
    static class TestConfiguration {
    }
}
