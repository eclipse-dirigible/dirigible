/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.export.service;

import static java.text.MessageFormat.format;

import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.data.export.domain.Export;
import org.eclipse.dirigible.components.data.export.domain.ExportStatus;
import org.eclipse.dirigible.components.data.management.service.DatabaseMetadataService;
import org.eclipse.dirigible.components.engine.cms.CmisDocument;
import org.eclipse.dirigible.components.engine.cms.CmisFolder;
import org.eclipse.dirigible.components.engine.cms.CmisObject;
import org.eclipse.dirigible.components.engine.cms.service.CmsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.server.ResponseStatusException;

import com.google.gson.JsonElement;

@Service
public class DataAsyncExportService {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(DataAsyncExportService.class);

    /** The length of the export record's message column. */
    private static final int MESSAGE_MAX_LENGTH = 2000;

    public static final String EXPORTS_FOLDER_NAME = "__EXPORTS";

    /** The database export service. */
    private final DatabaseExportService databaseExportService;

    /** The database metadata service. */
    private final DatabaseMetadataService databaseMetadataService;

    private final ExportService exportService;

    private final CmsService cmsService;

    @Autowired
    public DataAsyncExportService(DatabaseExportService databaseExportService, DatabaseMetadataService databaseMetadataService,
            ExportService exportService, CmsService cmsService) {
        this.databaseExportService = databaseExportService;
        this.databaseMetadataService = databaseMetadataService;
        this.exportService = exportService;
        this.cmsService = cmsService;
    }

    /**
     * Gets the database export service.
     *
     * @return the database export service
     */
    public DatabaseExportService getDatabaseExportService() {
        return databaseExportService;
    }

    /**
     * Gets the database metadata service.
     *
     * @return the database metadata service
     */
    public DatabaseMetadataService getDatabaseMetadataService() {
        return databaseMetadataService;
    }

    public ExportService getExportService() {
        return exportService;
    }

    public CmsService getCmsService() {
        return cmsService;
    }

    public void exportStatement(String datasource, String statement) throws SQLException {
        exportStatement(datasource, statement, Optional.empty(), Optional.empty());
    }

    public void exportStatement(String datasource, String statement, Optional<JsonElement> parameters) throws SQLException {
        exportStatement(datasource, statement, parameters, Optional.empty());
    }

    public void exportStatement(String datasource, String statement, Optional<JsonElement> parameters, Optional<String> name)
            throws SQLException {

        if (!databaseMetadataService.existsDataSourceMetadata(datasource)) {
            String error = format("Datasource {0} does not exist.", datasource);
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, error);
        }

        launchExportJob(datasource, statement, parameters, name);
    }

    public List<Export> get() throws IOException {
        List<Export> exports = getExportService().findAll();

        CmisFolder root = getCmsService().getRootFolder();
        CmisFolder exportsFolder = getOrCreate(root);
        if (exportsFolder == null) {
            exportsFolder = getCmsService().createFolder(root, EXPORTS_FOLDER_NAME);
        }
        List<? extends CmisObject> exportObjects = exportsFolder.getChildren();
        for (Export export : exports) {
            if (!exportObjects.stream()
                              .anyMatch(obj -> obj.getName()
                                                  .equals(export.getName()))) {
                if (ExportStatus.FINISHED.equals(export.getStatus())) {
                    export.setStatus(ExportStatus.FAILED);
                    export.setMessage(export.getName() + " file has been deleted from the storage.");
                    getExportService().save(export);
                }
            }
        }

        return exports;
    }

    public void delete(@PathVariable("id") Long id) throws IOException {
        Export export = getExportService().findById(id);

        CmisFolder root = getCmsService().getRootFolder();
        CmisFolder exportsFolder = getOrCreate(root);
        if (exportsFolder == null) {
            exportsFolder = getCmsService().createFolder(root, EXPORTS_FOLDER_NAME);
        }
        CmisDocument document = getCmsService().getChildDocumentByName(exportsFolder, export.getName());

        if (document != null) {
            document.delete();
        }
        getExportService().delete(export.getId());
    }

    public void deleteAll() throws IOException {
        getExportService().deleteAll();

        CmisFolder root = getCmsService().getRootFolder();
        CmisFolder exportsFolder = getOrCreate(root);
        if (exportsFolder != null) {
            exportsFolder.delete();
        }
    }



    // -----------------------------------------------------------------------------------------------------



    private final ExecutorService executorService = Executors.newFixedThreadPool(2);

    private void launchExportJob(String datasource, String statement, Optional<JsonElement> parameters, Optional<String> pattern) {
        executorService.submit(() -> {
            CmisFolder root;
            try {
                root = getCmsService().getRootFolder();
                final CmisFolder exportsFolder = getOrCreate(root);
                String name = new SimpleDateFormat("yyyyMMddhhmmss").format(new Date()) + "-" + getName(statement, pattern) + ".csv";
                PipedOutputStream pos = new PipedOutputStream();
                PipedInputStream pis = new PipedInputStream(pos, 1024);
                Timestamp from = Timestamp.from(Instant.now());
                Export export = new Export(name, ExportStatus.TRIGGRED, from, null, null);
                export.setId(exportService.save(export));
                // The producer only reports its failure: this thread alone decides the outcome, after
                // the producer ended - a refused statement closes the pipe, and the document of the
                // empty stream it leaves would otherwise be recorded as a finished export.
                AtomicReference<Exception> producerFailure = new AtomicReference<>();
                Thread producer = new Thread(() -> {
                    try (PipedOutputStream producerPos = pos) {
                        databaseExportService.exportStatement(datasource, statement, parameters, producerPos);
                    } catch (Exception e) {
                        producerFailure.set(e);
                    }
                });
                producer.start();

                try (PipedInputStream consumerPis = pis) {
                    cmsService.createDocument(exportsFolder, name, "text/csv", -1, consumerPis);
                } catch (Exception e) {
                    logger.error("Failed to store the export [{}]", LogSanitizer.sanitize(name), e);
                    failed(export, from, reason(e));
                    return;
                }
                producer.join();
                Exception failure = producerFailure.get();
                if (failure != null) {
                    logger.error("Failed to export [{}]", LogSanitizer.sanitize(name), failure);
                    failed(export, from, reason(failure));
                    return;
                }
                export.setStatus(ExportStatus.FINISHED);
                Timestamp to = Timestamp.from(Instant.now());
                export.setFinishedAt(to);
                exportService.save(export);
                logger.info("Export of [{}] finished in {} ms.", name, (to.getTime() - from.getTime()));
            } catch (InterruptedException e) {
                Thread.currentThread()
                      .interrupt();
                logger.error("Interrupted while exporting a statement's result from data source [{}]", LogSanitizer.sanitize(datasource),
                        e);
            } catch (IOException e) {
                logger.error("Failed to start the export of a statement's result from data source [{}]", LogSanitizer.sanitize(datasource),
                        e);
            }
        });

    }

    private void failed(Export export, Timestamp finishedAt, String reason) {
        export.setStatus(ExportStatus.FAILED);
        export.setFinishedAt(finishedAt);
        export.setMessage(reason);
        exportService.save(export);
    }

    /**
     * Why the export failed, for the developer who reads the IDE's export list: of a refused statement,
     * the database's own words without the sentence around them; of any other failure, its message. Cut
     * to what the record holds - a longer text failed the save itself.
     *
     * @param failure the failure of the export
     * @return the reason, or {@code null} when the failure has no message
     */
    private static String reason(Exception failure) {
        String reason = failure.getMessage();
        if (failure instanceof Refusal refusal && refusal.getMessageParams()
                                                         .get("reason") instanceof String refused) {
            reason = refused;
        }
        if (reason == null) {
            return null;
        }
        return reason.length() <= MESSAGE_MAX_LENGTH ? reason : reason.substring(0, MESSAGE_MAX_LENGTH);
    }

    public String getName(String statement, Optional<String> pattern) {
        if (pattern.isPresent())
            return sanitize(pattern.get());
        return sanitize(statement);
    }

    public CmisFolder getOrCreate(CmisFolder root) throws IOException {
        CmisFolder exportsFolder = getCmsService().getChildFolderByName(root, EXPORTS_FOLDER_NAME);
        if (exportsFolder == null) {
            exportsFolder = getCmsService().createFolder(root, EXPORTS_FOLDER_NAME);
        }
        return exportsFolder;
    }

    public static String sanitize(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        int end = Math.min(input.length(), 20);
        String truncatedString = input.substring(0, end);
        String finalString = truncatedString.replaceAll("[^a-zA-Z]", "_");
        return finalString;
    }

    public void shutdown() {
        executorService.shutdown();
    }

}
