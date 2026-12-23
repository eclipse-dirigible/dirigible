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

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.apache.commons.io.FilenameUtils;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.base.artefact.ArtefactPhase;
import org.eclipse.dirigible.components.base.artefact.ArtefactService;
import org.eclipse.dirigible.components.base.artefact.topology.TopologyWrapper;
import org.eclipse.dirigible.components.base.helpers.JsonHelper;
import org.eclipse.dirigible.components.base.synchronizer.MultitenantBaseSynchronizer;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizerCallback;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizersOrder;
import org.eclipse.dirigible.components.data.csvim.domain.CsvFile;
import org.eclipse.dirigible.components.data.csvim.domain.Csvim;
import org.eclipse.dirigible.components.data.csvim.guard.CsvimChecksum;
import org.eclipse.dirigible.components.data.csvim.guard.CsvimImportGuard;
import org.eclipse.dirigible.components.data.csvim.pack.SeedPackImportService;
import org.eclipse.dirigible.components.data.csvim.processor.CsvRecordsRefusedException;
import org.eclipse.dirigible.components.data.csvim.processor.CsvimProcessor;
import org.eclipse.dirigible.components.data.csvim.service.CsvFileService;
import org.eclipse.dirigible.components.data.csvim.service.CsvimService;
import org.eclipse.dirigible.components.data.sources.config.SystemDataSourceName;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.repository.api.IResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * The Class CSVIM Synchronizer.
 */
@Component
@Order(SynchronizersOrder.CSVIM)
public class CsvimSynchronizer extends MultitenantBaseSynchronizer<Csvim, Long> {

    /**
     * The Constant FILE_EXTENSION_CSVIM.
     */
    public static final String FILE_EXTENSION_CSVIM = ".csvim";
    /** What an optional seed pack's id may be. */
    private static final Pattern SEED_PACK_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,99}");

    /**
     * The Constant logger.
     */
    private static final Logger logger = LoggerFactory.getLogger(CsvimSynchronizer.class);

    /** The csvim service. */
    private final CsvimService csvimService;

    private final CsvFileService csvFileService;

    /** The datasources manager. */
    private final DataSourcesManager datasourcesManager;

    /** The csvim processor. */
    private final CsvimProcessor csvimProcessor;

    /** The system data source name. */
    private final String systemDataSourceName;

    /** The tenants' choices of optional seed packs. */
    private final SeedPackImportService seedPacks;

    /** The guard of the csvim files that reach only a tenant with empty tables. */
    private final CsvimImportGuard importGuard;

    /** The callback. */
    private SynchronizerCallback callback;

    /**
     * Instantiates a new csvim synchronizer.
     *
     * @param csvimService the csvimsyncrhonizer service
     * @param datasourcesManager the datasources manager
     * @param csvimProcessor the csvim processor
     * @param systemDataSourceName the system data source name
     * @param csvFileService the csv file service
     * @param seedPacks the tenants' choices of optional seed packs
     * @param importGuard the guard of the csvim files that reach only a tenant with empty tables
     */
    @Autowired
    public CsvimSynchronizer(CsvimService csvimService, DataSourcesManager datasourcesManager, CsvimProcessor csvimProcessor,
            @SystemDataSourceName String systemDataSourceName, CsvFileService csvFileService, SeedPackImportService seedPacks,
            CsvimImportGuard importGuard) {
        this.importGuard = importGuard;
        this.seedPacks = seedPacks;
        this.csvimService = csvimService;
        this.csvFileService = csvFileService;
        this.datasourcesManager = datasourcesManager;
        this.csvimProcessor = csvimProcessor;
        this.systemDataSourceName = systemDataSourceName;
    }

    /**
     * Checks if is accepted.
     *
     * @param type the type
     * @return true, if is accepted
     */
    @Override
    public boolean isAccepted(String type) {
        return Csvim.ARTEFACT_TYPE.equals(type);
    }

    /**
     * Load.
     *
     * @param location the location
     * @param content the content
     * @return the csvim
     * @throws ParseException the parse exception
     */
    @Override
    protected List<Csvim> parseImpl(String location, byte[] content) throws ParseException {
        Csvim csvim = JsonHelper.fromJson(new String(content, StandardCharsets.UTF_8), Csvim.class);
        validateImportInto(csvim);
        validateCSVFiles(csvim);
        Configuration.configureObject(csvim);
        csvim.setLocation(location);
        csvim.setName(FilenameUtils.getBaseName(location));
        csvim.setType(Csvim.ARTEFACT_TYPE);
        csvim.updateKey();
        if (csvim.getFiles() != null) {
            csvim.getFiles()
                 .forEach(csvFile -> {
                     csvFile.setImported(false);
                     csvFile.setCsvim(csvim);
                     csvFile.setLocation(csvim.getLocation() + "/" + csvFile.getFile());
                     csvFile.setType(CsvFile.ARTEFACT_TYPE);
                     csvFile.setName(csvFile.getFile());
                     csvFile.updateKey();
                 });
        }

        try {
            Csvim maybe = getService().findByKey(csvim.getKey());
            List<CsvFile> dropped = List.of();
            if (maybe != null) {
                csvim.setId(maybe.getId());
                csvim.getFiles()
                     .forEach(cf -> {
                         Optional<CsvFile> foundFile = maybe.getFileByKey(cf.getKey());
                         if (foundFile.isPresent()) {
                             cf.setId(foundFile.get()
                                               .getId());
                         }
                     });
                dropped = droppedFiles(maybe, csvim);
            }
            Csvim result = getService().save(csvim);
            if (!dropped.isEmpty()) {
                // the stored definition is what a tenant created later is initialized from: a file the
                // definition no longer names must not stay in it, or that tenant's import asks for a CSV
                // that is gone and fails
                csvFileService.deleteByIds(dropped.stream()
                                                  .map(CsvFile::getId)
                                                  .toList());
                logger.info("CSVIM [{}] no longer names [{}]: removed from its stored definition", csvim.getLocation(), dropped.stream()
                                                                                                                               .map(CsvFile::getFile)
                                                                                                                               .toList());
            }
            return List.of(result);
        } catch (Exception e) {
            logger.error("Failed to save CSVIM [{}], content: [{}]", csvim, new String(content), e);
            throw new ParseException(e.getMessage(), 0);
        }
    }

    /**
     * The files a stored definition holds that the definition as it now reads no longer names.
     *
     * @param stored the definition as stored
     * @param parsed the definition as it now reads
     * @return the stored files to remove
     */
    static List<CsvFile> droppedFiles(Csvim stored, Csvim parsed) {
        if (stored.getFiles() == null) {
            return List.of();
        }
        return stored.getFiles()
                     .stream()
                     .filter(file -> file.getId() != null && parsed.getFileByKey(file.getKey())
                                                                   .isEmpty())
                     .toList();
    }

    /**
     * The referenced CSV files are read at import time but their bytes are part of what a CSVIM import
     * produces, so they must take part in the change detection as well - otherwise editing only a CSV
     * re-imports nothing, silently. Appends each referenced CSV's content to the CSVIM's own bytes. A
     * CSV that does not exist (yet) contributes nothing, so its later appearance changes the checksum
     * and triggers the import.
     *
     * @param location the definition location
     * @param content the CSVIM definition content
     * @return the content extended with the referenced CSV files' content
     */
    @Override
    public byte[] checksumContent(String location, byte[] content) {
        try {
            Csvim csvim = JsonHelper.fromJson(new String(content, StandardCharsets.UTF_8), Csvim.class);
            if (csvim == null || csvim.getFiles() == null || csvim.getFiles()
                                                                  .isEmpty()) {
                return content;
            }
            ByteArrayOutputStream extended = new ByteArrayOutputStream();
            extended.write(content);
            for (CsvFile csvFile : csvim.getFiles()) {
                IResource resource = CsvimProcessor.getCsvResource(csvFile);
                if (resource.exists()) {
                    extended.write(resource.getContent());
                }
            }
            return extended.toByteArray();
        } catch (Exception e) {
            logger.warn("Failed to extend the checksum of CSVIM [{}] with its referenced CSV files", location, e);
            return content;
        }
    }

    private static void validateImportInto(Csvim csvim) throws ParseException {
        String importInto = csvim.getImportInto();
        if (importInto != null && !CsvimImportGuard.EMPTY_TABLES.equals(importInto)) {
            throw new ParseException(
                    "CSVIM importInto [" + importInto + "] is not known - the only value is \"" + CsvimImportGuard.EMPTY_TABLES + "\"", 0);
        }
        String[] alsoEmpty = csvim.getAlsoEmpty();
        if (alsoEmpty != null && alsoEmpty.length > 0) {
            if (!CsvimImportGuard.EMPTY_TABLES.equals(importInto)) {
                throw new ParseException("CSVIM alsoEmpty is read only with \"importInto\": \"" + CsvimImportGuard.EMPTY_TABLES + "\"", 0);
            }
            for (String table : alsoEmpty) {
                if (table == null || table.isBlank()) {
                    throw new ParseException("CSVIM alsoEmpty lists a blank table name", 0);
                }
            }
        }
    }

    private void validateCSVFiles(Csvim csvim) throws ParseException {
        List<CsvFile> csvFiles = csvim.getFiles();
        for (CsvFile csvFile : csvFiles) {
            if (csvFile.hasConfiguredLocale() && !csvFile.hasValidLocaleConfigured()) {
                throw new ParseException("CSV file " + csvFile + " in CSVIM " + csvim + " has invalid locale: " + csvFile.getLocale(), 0);
            }
            validateSeedPack(csvim, csvFile);
        }
    }

    /**
     * An optional file names the pack a tenant chooses it by, and only an optional file names one: a
     * pack on a file that is imported anyway would read as a choice that changes nothing.
     */
    private static void validateSeedPack(Csvim csvim, CsvFile csvFile) throws ParseException {
        String pack = csvFile.getPack();
        if (csvFile.isOptional() && (pack == null || !SEED_PACK_ID.matcher(pack)
                                                                  .matches())) {
            throw new ParseException("CSV file " + csvFile.getFile() + " in CSVIM " + csvim.getLocation()
                    + " is optional and must name its pack: letters, digits, '.', '_' or '-', up to 100 characters - it names [" + pack
                    + "]", 0);
        }
        if (!csvFile.isOptional() && (pack != null || csvFile.getLabel() != null)) {
            throw new ParseException("CSV file " + csvFile.getFile() + " in CSVIM " + csvim.getLocation()
                    + " names a pack or a label but is not optional - add \"optional\": true, or remove them", 0);
        }
    }

    /**
     * Gets the service.
     *
     * @return the service
     */
    @Override
    public ArtefactService<Csvim, Long> getService() {
        return csvimService;
    }

    /**
     * Retrieve.
     *
     * @param location the location
     * @return the csvim
     */
    @Override
    public List<Csvim> retrieve(String location) {
        return getService().findByLocation(location);
    }

    /**
     * Sets the status.
     *
     * @param artefact the artefact
     * @param lifecycle the lifecycle
     * @param error the error
     */
    @Override
    public void setStatus(Csvim artefact, ArtefactLifecycle lifecycle, String error) {
        artefact.setLifecycle(lifecycle);
        artefact.setError(error);
        getService().save(artefact);
    }

    /**
     * Complete.
     *
     * @param wrapper the wrapper
     * @param flow the flow
     * @return true, if successful
     */
    @Override
    protected boolean completeImpl(TopologyWrapper<Csvim> wrapper, ArtefactPhase flow) {
        Csvim csvim = wrapper.getArtefact();
        ArtefactLifecycle lifecycle = csvim.getLifecycle();
        try {
            switch (flow) {
                case CREATE:
                    switch (lifecycle) {
                        case FAILED:
                        case CREATED:
                        case NEW: {
                            importCsvim(csvim);
                            callback.registerState(this, wrapper, ArtefactLifecycle.CREATED);
                            return true;
                        }
                        case UPDATED: {
                            if (importGuard.guards(csvim)) {
                                // the row is shared by the tenants and reads UPDATED once the first of them is
                                // done: a tenant an interrupted update did not reach is completed here (#9570)
                                importCsvim(csvim);
                            }
                            return true;
                        }
                    }
                    break;
                case UPDATE:
                    switch (lifecycle) {
                        case MODIFIED:
                        case FAILED: {
                            importCsvim(csvim);
                            callback.registerState(this, wrapper, ArtefactLifecycle.UPDATED);
                            return true;
                        }
                    }
                    break;
                case DELETE:
                    if (csvim.getLifecycle()
                             .equals(ArtefactLifecycle.CREATED)
                            || csvim.getLifecycle()
                                    .equals(ArtefactLifecycle.UPDATED)
                            || csvim.getLifecycle()
                                    .equals(ArtefactLifecycle.FAILED)) {
                        callback.registerState(this, wrapper, ArtefactLifecycle.DELETED);
                        return true;
                    }
                    break;
                case START:
                case STOP:
            }

            return true;
        } catch (Exception e) {
            callback.addError(e.getMessage());
            callback.registerState(this, wrapper, ArtefactLifecycle.FAILED, e);
            return false;
        }
    }

    /**
     * Import csvim.
     *
     * @param csvim the csvim
     * @throws Exception the exception
     */
    private void importCsvim(Csvim csvim) throws Exception {
        List<CsvFile> csvFiles = csvim.getFiles();

        if (csvFiles == null) {
            logger.warn("There are no files in [{}]. Nothing will be imported.", csvim);
            return;
        }
        if (!importGuard.admits(csvim)) {
            // a demo seed reaches only a tenant with empty tables (#9323); the decision is logged once
            return;
        }
        if (!importGuard.guards(csvim)) {
            importFiles(csvim, csvFiles);
            return;
        }
        // taken before the files are read: a change that lands meanwhile differs from it and is imported
        String checksum = CsvimChecksum.of(csvim, csvimProcessor);
        if (importGuard.hasImported(csvim, checksum)) {
            logger.debug("Skipping [{}]: the tenant has imported this content already", csvim.getKey());
            return;
        }
        importFiles(csvim, csvFiles);
        importGuard.recordImported(csvim, checksum);
    }

    /**
     * Imports the files of a csvim that reach the current tenant.
     *
     * @param csvim the csvim
     * @param csvFiles its files
     * @throws Exception when a file is not imported in full
     */
    private void importFiles(Csvim csvim, List<CsvFile> csvFiles) throws Exception {
        List<Exception> errors = new ArrayList<>();
        for (CsvFile csvFile : csvFiles) {
            if (csvFile.isOptional() && !seedPacks.isChosenByCurrentTenant(csvFile.getPack())) {
                // an optional seed pack reaches only the tenants that chose it (#9275)
                logger.debug("Skipping [{}] of [{}]: the tenant has not chosen seed pack [{}]", csvFile.getFile(), csvim.getKey(),
                        csvFile.getPack());
                continue;
            }
            try {
                byte[] content = csvimProcessor.contentOf(csvFile);
                if (content == null) {
                    throw new Exception("CSV does not exist: " + csvFile.getFile());
                }

                csvimProcessor.process(csvFile, content, csvim.getDatasource());

                csvFile.setImported(true);
                csvFileService.save(csvFile);

            } catch (RuntimeException | CsvRecordsRefusedException ex) {
                // a file the database refused a record of fails the artefact, with that cause, and is
                // retried; the csvim's other files are still imported (#9098)
                errors.add(ex);
            }
        }
        if (!errors.isEmpty()) {
            // the reasons are in the message: the artefact's error is the message, and it does not read
            // the suppressed exceptions
            String reasons = errors.stream()
                                   .map(error -> error.getMessage() == null ? error.toString() : error.getMessage())
                                   .collect(Collectors.joining("; "));
            CsvimProcessingException ex = new CsvimProcessingException("Failed to import csvim " + csvim.getKey() + ": " + reasons);
            errors.forEach(ex::addSuppressed);
            throw ex;
        }
    }

    /**
     * Cleanup.
     *
     * @param csvim the csvim
     */
    @Override
    public void cleanupImpl(Csvim csvim) {
        try (Connection connection = datasourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            csvimService.delete(csvim);
        } catch (Exception e) {
            callback.addError(e.getMessage());
            callback.registerState(this, csvim, ArtefactLifecycle.DELETED, "Failed to cleanup csvim: " + csvim, e);
        }
    }

    /**
     * Sets the callback.
     *
     * @param callback the new callback
     */
    @Override
    public void setCallback(SynchronizerCallback callback) {
        this.callback = callback;
    }

    /**
     * Gets the file extension.
     *
     * @return the file extension
     */
    @Override
    public String getFileExtension() {
        return FILE_EXTENSION_CSVIM;
    }

    /**
     * Gets the artefact type.
     *
     * @return the artefact type
     */
    @Override
    public String getArtefactType() {
        return Csvim.ARTEFACT_TYPE;
    }

    /**
     * Checks if is multitenant artefact.
     *
     * @param csvim the csvim
     * @return true, if is multitenant artefact
     */
    @Override
    protected boolean isMultitenantArtefact(Csvim csvim) {
        return !Objects.equals(systemDataSourceName, csvim.getDatasource());
    }
}
