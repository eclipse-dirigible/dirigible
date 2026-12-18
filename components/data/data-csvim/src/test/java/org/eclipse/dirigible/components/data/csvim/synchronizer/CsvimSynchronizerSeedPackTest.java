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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.util.HashMap;
import java.util.List;

import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.base.artefact.ArtefactPhase;
import org.eclipse.dirigible.components.base.artefact.topology.TopologyWrapper;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizerCallback;
import org.eclipse.dirigible.components.data.csvim.domain.CsvFile;
import org.eclipse.dirigible.components.data.csvim.domain.Csvim;
import org.eclipse.dirigible.components.data.csvim.guard.CsvimImportGuard;
import org.eclipse.dirigible.components.data.csvim.pack.SeedPackImportService;
import org.eclipse.dirigible.components.data.csvim.processor.CsvimProcessor;
import org.eclipse.dirigible.components.data.csvim.service.CsvFileService;
import org.eclipse.dirigible.components.data.csvim.service.CsvimService;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A csvim file marked optional is a seed pack (#9275): it is read with its pack and label, refused
 * without a pack, and imported on synchronization only for a tenant that chose it.
 */
class CsvimSynchronizerSeedPackTest {

    private final CsvimService csvimService = mock(CsvimService.class);
    private final CsvimProcessor processor = mock(CsvimProcessor.class);
    private final SeedPackImportService seedPacks = mock(SeedPackImportService.class);
    private final CsvimImportGuard importGuard = mock(CsvimImportGuard.class);
    private CsvimSynchronizer synchronizer;

    @BeforeEach
    void setUp() throws Exception {
        when(importGuard.admits(any(Csvim.class))).thenReturn(true);
        when(csvimService.save(any(Csvim.class))).thenAnswer(invocation -> invocation.getArgument(0));
        synchronizer = new CsvimSynchronizer(csvimService, mock(DataSourcesManager.class), processor, "SystemDB",
                mock(CsvFileService.class), seedPacks, importGuard);
        SynchronizerCallback callback = mock(SynchronizerCallback.class);
        doAnswer(invocation -> {
            TopologyWrapper<?> wrapper = invocation.getArgument(1);
            wrapper.getArtefact()
                   .setLifecycle(invocation.getArgument(2));
            return null;
        }).when(callback)
          .registerState(any(), any(TopologyWrapper.class), any(ArtefactLifecycle.class));
        synchronizer.setCallback(callback);
    }

    @Test
    void anOptionalFileIsReadWithItsPackAndLabel() throws ParseException {
        List<Csvim> parsed = synchronizer.parseImpl("/project/cities.csvim", csvim("""
                "optional": true, "pack": "cities-de", "label": "Germany - municipalities"
                """));

        CsvFile file = parsed.get(0)
                             .getFiles()
                             .get(0);
        assertTrue(file.isOptional());
        assertEquals("cities-de", file.getPack());
        assertEquals("Germany - municipalities", file.getLabel());
    }

    @Test
    void aFileWithoutTheKeyIsNotOptional() throws ParseException {
        CsvFile file = synchronizer.parseImpl("/project/cities.csvim", csvim("\"upsert\": false"))
                                   .get(0)
                                   .getFiles()
                                   .get(0);

        assertEquals(false, file.isOptional());
    }

    @Test
    void anOptionalFileWithoutAPackIsRefused() {
        assertThrows(ParseException.class, () -> synchronizer.parseImpl("/project/cities.csvim", csvim("\"optional\": true")));
        assertThrows(ParseException.class,
                () -> synchronizer.parseImpl("/project/cities.csvim", csvim("\"optional\": true, \"pack\": \"../cities\"")));
    }

    @Test
    void aPackOnAFileThatIsNotOptionalIsRefused() {
        assertThrows(ParseException.class, () -> synchronizer.parseImpl("/project/cities.csvim", csvim("\"pack\": \"cities-de\"")));
        assertThrows(ParseException.class, () -> synchronizer.parseImpl("/project/cities.csvim", csvim("\"label\": \"Cities\"")));
    }

    @Test
    void anOptionalFileTheTenantHasNotChosenIsNotImported() throws Exception {
        when(seedPacks.isChosenByCurrentTenant("cities-de")).thenReturn(false);
        Csvim csvim = synchronizer.parseImpl("/project/cities.csvim", csvim("\"optional\": true, \"pack\": \"cities-de\""))
                                  .get(0);
        csvim.setLifecycle(ArtefactLifecycle.NEW);
        TopologyWrapper<Csvim> wrapper = new TopologyWrapper<>(csvim, new HashMap<>(), synchronizer);

        assertTrue(synchronizer.completeImpl(wrapper, ArtefactPhase.CREATE));

        verify(seedPacks).isChosenByCurrentTenant("cities-de");
        verify(processor, never()).process(any(CsvFile.class), any(byte[].class), anyString());
        assertEquals(ArtefactLifecycle.CREATED, csvim.getLifecycle());
    }

    @Test
    void aCsvimNamesTheTenantsItReaches() throws ParseException {
        Csvim csvim = synchronizer.parseImpl("/project/demo.csvim", csvimInto("\"importInto\": \"emptyTables\","))
                                  .get(0);

        assertEquals("emptyTables", csvim.getImportInto());
    }

    @Test
    void aCsvimReachesEveryTenantByDefault() throws ParseException {
        assertEquals(null, synchronizer.parseImpl("/project/demo.csvim", csvim("\"upsert\": false"))
                                       .get(0)
                                       .getImportInto());
    }

    @Test
    void anUnknownImportIntoIsRefused() {
        assertThrows(ParseException.class, () -> synchronizer.parseImpl("/project/demo.csvim", csvimInto("\"importInto\": \"never\",")));
    }

    @Test
    void aCsvimNamesTheFurtherTablesThatMustBeEmpty() throws ParseException {
        Csvim csvim = synchronizer
                                  .parseImpl("/project/demo.csvim", csvimInto(
                                          "\"importInto\": \"emptyTables\", \"alsoEmpty\": [\"CUSTOMERS_CUSTOMER\", \"STORES_STORE\"],"))
                                  .get(0);

        assertArrayEquals(new String[] {"CUSTOMERS_CUSTOMER", "STORES_STORE"}, csvim.getAlsoEmpty());
    }

    @Test
    void alsoEmptyWithoutImportIntoIsRefused() {
        assertThrows(ParseException.class,
                () -> synchronizer.parseImpl("/project/demo.csvim", csvimInto("\"alsoEmpty\": [\"CUSTOMERS_CUSTOMER\"],")));
    }

    @Test
    void aBlankAlsoEmptyTableIsRefused() {
        assertThrows(ParseException.class,
                () -> synchronizer.parseImpl("/project/demo.csvim", csvimInto("\"importInto\": \"emptyTables\", \"alsoEmpty\": [\" \"],")));
    }

    @Test
    void aCsvimTheGuardSkipsImportsNothing() throws Exception {
        when(importGuard.admits(any(Csvim.class))).thenReturn(false);
        Csvim csvim = synchronizer.parseImpl("/project/demo.csvim", csvimInto("\"importInto\": \"emptyTables\","))
                                  .get(0);
        csvim.setLifecycle(ArtefactLifecycle.NEW);
        TopologyWrapper<Csvim> wrapper = new TopologyWrapper<>(csvim, new HashMap<>(), synchronizer);

        assertTrue(synchronizer.completeImpl(wrapper, ArtefactPhase.CREATE));

        verify(processor, never()).process(any(CsvFile.class), any(byte[].class), anyString());
        assertEquals(ArtefactLifecycle.CREATED, csvim.getLifecycle());
    }

    private static byte[] csvimInto(String csvimAttributes) {
        return new String(csvim("\"upsert\": false"), StandardCharsets.UTF_8).replaceFirst("\\{", "{ " + csvimAttributes)
                                                                             .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] csvim(String fileAttributes) {
        return ("""
                {
                    "files": [
                        {
                            "table": "COUNTRIES_CITY",
                            "schema": "PUBLIC",
                            "file": "/project/data/cities-de.csv",
                            "header": true,
                            "useHeaderNames": true,
                            "delimField": ",",
                            "delimEnclosing": "\\"",
                            %s
                        }
                    ]
                }
                """.formatted(fileAttributes)).getBytes(StandardCharsets.UTF_8);
    }
}
