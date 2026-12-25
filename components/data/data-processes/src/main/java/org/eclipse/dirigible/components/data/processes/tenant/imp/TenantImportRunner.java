/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.imp;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.tenant.TenantDataReplacedListener;
import org.eclipse.dirigible.components.data.processes.tenant.export.TenantExportArchives;
import org.eclipse.dirigible.components.data.processes.tenant.export.TenantExportEnabledCondition;
import org.eclipse.dirigible.components.data.processes.tenant.export.TenantExportProfile;
import org.eclipse.dirigible.components.database.format.CsvTableLoader;
import org.eclipse.dirigible.components.engine.cms.documents.DocumentZipService;
import org.eclipse.dirigible.components.tenants.provisioning.external.TenantProvisioningApiEnabledCondition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * The steps of an import, each one safe to run again.
 * <p>
 * <b>Nothing of the tenant is touched before the archive is accepted.</b> The first step fetches
 * the archive and compares it with the tenant; what it refuses ends the import {@code FAILED} with
 * the tenant as it was. From the next step on the tenant is between two copies until the import
 * completes: its documents are replaced, the archive's tables are emptied, loaded one by one in the
 * order of their dependencies, the counters are set, and every table is written again and compared
 * with the archive before this tenant's id is put where the copy names its tenant.
 * <p>
 * The import writes the tenant's tables itself, past the components that own some of them and keep
 * in memory what they read - the access grants of its documents, its settings. Every step that
 * writes a table therefore tells the {@link TenantDataReplacedListener}s when it ends, completed or
 * not, so nothing read before or during the import outlives it.
 * <p>
 * A failure names its step, its table and, at most, a column - never a value: an archive is a
 * customer's data, and an import's error is read by the system that provisions the tenant.
 */
@Component
@Conditional({TenantProvisioningApiEnabledCondition.class, TenantExportEnabledCondition.class})
class TenantImportRunner {

    private static final Logger LOGGER = LoggerFactory.getLogger(TenantImportRunner.class);

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(30);

    private static final Duration ANSWER_TIMEOUT = Duration.ofMinutes(5);

    private final TenantImportService service;
    private final TenantImportFiles files;
    private final TenantImportDatabase database;
    private final DocumentZipService documents;
    private final List<TenantDataReplacedListener> replacedListeners;

    TenantImportRunner(TenantImportService service, TenantImportFiles files, TenantImportDatabase database, DocumentZipService documents,
            List<TenantDataReplacedListener> replacedListeners) {
        this.service = service;
        this.files = files;
        this.database = database;
        this.documents = documents;
        this.replacedListeners = List.copyOf(replacedListeners);
    }

    /** An archive that is not imported, said in a sentence for the import's error. */
    static final class Refused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        Refused(String message) {
            super(message);
        }
    }

    /**
     * What a step answers about the documents.
     *
     * @param restored how many documents were written
     * @param bytes their size together
     */
    record Documents(int restored, long bytes) {
    }

    /**
     * Fetches the archive, unpacks its tables and compares it with the tenant.
     *
     * @param importId the import
     * @return the archive's tables in the order they are loaded; empty when the archive is refused -
     *         the import is {@code FAILED} then, and the tenant is as it was
     */
    Optional<List<String>> prepare(long importId) {
        TenantImport tenantImport = service.markRunning(importId);
        File archive = null;
        try {
            archive = Files.createTempFile("tenant-import-" + importId + "-", ".zip")
                           .toFile();
            obtain(tenantImport, archive);
            service.at(importId, TenantImportStep.CHECK, null);
            TenantImportManifest manifest = TenantImportManifest.parse(files.unpack(importId, archive)
                                                                            .orElseThrow(() -> new Refused("The archive has no manifest")));
            check(tenantImport, manifest);
            return Optional.of(manifest.loadOrder());
        } catch (Refused refused) {
            refuse(tenantImport, refused.getMessage());
        } catch (IllegalArgumentException ex) {
            // the manifest or a table's header: said by this code, without a value
            refuse(tenantImport, ex.getMessage());
        } catch (IOException | SQLException ex) {
            LOGGER.error("Import [{}] of tenant [{}] could not read its archive or the tenant's schema", importId,
                    LogSanitizer.sanitize(tenantImport.getTenantId()), ex);
            refuse(tenantImport, "The archive or the tenant's schema could not be read");
        } finally {
            if (archive != null && !archive.delete()) {
                LOGGER.warn("The fetched archive of import [{}] is still in the temporary folder", importId);
            }
        }
        return Optional.empty();
    }

    private void refuse(TenantImport tenantImport, String reason) {
        service.fail(tenantImport.getId(), reason);
        LOGGER.warn("Import [{}] of tenant [{}] is refused: {}", tenantImport.getId(), LogSanitizer.sanitize(tenantImport.getTenantId()),
                LogSanitizer.sanitize(reason));
    }

    /**
     * Puts the archive into the local file: from the tenant's documents if it is there, else through
     * the link.
     */
    private void obtain(TenantImport tenantImport, File archive) throws IOException {
        long importId = tenantImport.getId();
        if (tenantImport.getArchivePath() != null && files.copyTo(tenantImport.getArchivePath(), archive)) {
            return;
        }
        if (tenantImport.getSourcePath() != null) {
            if (!files.copyTo(tenantImport.getSourcePath(), archive)) {
                throw new Refused("There is no archive at [" + tenantImport.getSourcePath() + "] in the tenant's documents");
            }
            service.archived(importId, tenantImport.getSourcePath());
            return;
        }
        if (tenantImport.getLink() == null) {
            throw new Refused("The archive is not in the tenant's documents any more, and its link is used up - ask with a new link");
        }
        fetch(tenantImport.getLink(), archive);
        service.archived(importId, files.storeArchive(importId, archive));
    }

    private static void fetch(String link, File archive) {
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(link))
                                 .timeout(ANSWER_TIMEOUT)
                                 .GET()
                                 .build();
        } catch (IllegalArgumentException ex) {
            // without its message, which quotes the link
            throw new Refused("The archive could not be fetched: its link is not an address");
        }
        // a redirect is not followed: the archive comes from where the request says, or not at all
        try (HttpClient client = HttpClient.newBuilder()
                                           .followRedirects(HttpClient.Redirect.NEVER)
                                           .connectTimeout(CONNECT_TIMEOUT)
                                           .build()) {
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                if (response.statusCode() != 200) {
                    throw new Refused("The archive could not be fetched: its link answered [" + response.statusCode() + "]");
                }
                Files.copy(body, archive.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread()
                  .interrupt();
            throw new Refused("The archive could not be fetched: the fetch was interrupted");
        } catch (IOException ex) {
            // neither logged nor answered with its message: an HTTP client's error can quote the
            // link, and the link is the way to a tenant's whole data
            throw new Refused("The archive could not be fetched: [" + ex.getClass()
                                                                        .getSimpleName()
                    + "]");
        }
    }

    private void check(TenantImport tenantImport, TenantImportManifest manifest) throws SQLException, IOException {
        long importId = tenantImport.getId();
        if (manifest.format() != TenantExportArchives.FORMAT) {
            throw new Refused("The archive is of format [" + manifest.format() + "]; a tenant is imported from format ["
                    + TenantExportArchives.FORMAT + "]");
        }
        if (!TenantExportProfile.COMPLETE.name()
                                         .equals(manifest.profile())) {
            throw new Refused("The archive was exported in the profile [" + manifest.profile() + "]; a tenant is imported from ["
                    + TenantExportProfile.COMPLETE + "]");
        }
        if (!tenantImport.getSourceTenantId()
                         .equals(manifest.tenantId())) {
            throw new Refused("The archive is not of the tenant the import names");
        }
        String platformVersion = DirigibleConfig.PRODUCT_VERSION.getStringValue();
        if (!Objects.equals(platformVersion, manifest.platformVersion())) {
            throw new Refused("The archive was made on the platform version [" + manifest.platformVersion() + "], and this is ["
                    + platformVersion + "]");
        }
        String applicationVersion = DirigibleConfig.APPLICATION_VERSION.getStringValue();
        if (!Objects.equals(applicationVersion, manifest.applicationVersion())) {
            throw new Refused("The archive was made on the application version [" + manifest.applicationVersion() + "], and this is ["
                    + applicationVersion + "]");
        }
        TenantImportDatabase.Target target = database.target();
        if (!database.hasCounters(target)) {
            throw new Refused("The counters of this tenant's database system cannot be set, so its data cannot be replaced by a copy");
        }
        database.ensurePlatformTables(target, manifest.tables()
                                                      .stream()
                                                      .map(TenantImportManifest.Table::name)
                                                      .toList());
        Set<String> tenantTables = database.tables(target);
        Set<String> unpacked = Set.copyOf(files.tables(importId));
        for (TenantImportManifest.Table table : manifest.tables()) {
            if (!unpacked.contains(table.name())) {
                throw new Refused("The archive names the table [" + table.name() + "] and has no file for it");
            }
            if (!tenantTables.contains(table.name())) {
                throw new Refused("The tenant has no table [" + table.name() + "], which the archive has");
            }
            Set<String> tenantColumns = database.columns(target, table.name());
            for (String column : header(importId, table.name())) {
                if (!tenantColumns.contains(column)) {
                    throw new Refused("Table [" + table.name() + "] of the tenant has no column [" + column + "], which the archive has");
                }
            }
        }
    }

    private List<String> header(long importId, String table) throws IOException {
        try (InputStream csv = files.table(importId, table)) {
            return CsvTableLoader.header(csv);
        }
    }

    /**
     * Replaces the tenant's documents by the archive's. The first step that changes the tenant.
     *
     * @param importId the import
     * @return what was written
     */
    Documents replaceDocuments(long importId) {
        TenantImport tenantImport = service.at(importId, TenantImportStep.DOCUMENTS, null);
        try (InputStream archive = files.open(tenantImport.getArchivePath())
                                        .orElseThrow(() -> new IOException("The archive is not in the tenant's documents any more"))) {
            DocumentZipService.Restored restored =
                    documents.replaceTree(TenantExportArchives.FILES_PREFIX, TenantExportArchives::isExportsPath, archive);
            return new Documents(restored.documents(), restored.bytes());
        } catch (IOException ex) {
            throw failed(tenantImport, TenantImportStep.DOCUMENTS, null, ex);
        }
    }

    /**
     * Empties the archive's tables in the tenant, a table that references another before it.
     *
     * @param importId the import
     */
    void empty(long importId) {
        TenantImport tenantImport = service.at(importId, TenantImportStep.EMPTY, null);
        try {
            List<String> tables = new ArrayList<>(manifest(importId).loadOrder());
            database.empty(database.target(), tables.reversed());
        } catch (IOException | SQLException ex) {
            throw failed(tenantImport, TenantImportStep.EMPTY, null, ex);
        } finally {
            tablesWritten(tenantImport);
        }
    }

    /**
     * Loads one table.
     *
     * @param importId the import
     * @param table the table
     */
    void load(long importId, String table) {
        TenantImport tenantImport = service.at(importId, TenantImportStep.LOAD, table);
        try (InputStream csv = files.table(importId, table)) {
            long rows = database.load(database.target(), table, csv);
            LOGGER.info("Import [{}] loaded [{}] row(s) into table [{}]", importId, rows, LogSanitizer.sanitize(table));
        } catch (IllegalArgumentException ex) {
            // said by the loader, by column and record number
            throw new IllegalStateException("Loading table [" + table + "] failed: " + ex.getMessage());
        } catch (IOException | SQLException ex) {
            throw failed(tenantImport, TenantImportStep.LOAD, table, ex);
        } finally {
            tablesWritten(tenantImport);
        }
    }

    /**
     * Sets the counters to the archive's values.
     *
     * @param importId the import
     */
    void setCounters(long importId) {
        TenantImport tenantImport = service.at(importId, TenantImportStep.COUNTERS, null);
        try {
            database.setCounters(database.target(), manifest(importId));
        } catch (IOException | SQLException ex) {
            throw failed(tenantImport, TenantImportStep.COUNTERS, null, ex);
        }
    }

    /**
     * Compares the tenant with the archive and keeps the report.
     *
     * @param importId the import
     * @param documentsRestored what the documents' step wrote
     * @return whether everything matches; when not, the import is {@code FAILED} and says what differs
     */
    boolean verify(long importId, Documents documentsRestored) {
        TenantImport tenantImport = service.at(importId, TenantImportStep.VERIFY, null);
        try {
            TenantImportManifest manifest = manifest(importId);
            TenantImportDatabase.Target target = database.target();
            List<TenantImportReport.Table> tables = new ArrayList<>();
            int counters = manifest.sequences()
                                   .size();
            for (String name : manifest.loadOrder()) {
                TenantImportManifest.Table expected = manifest.table(name)
                                                              .orElseThrow();
                service.at(importId, TenantImportStep.VERIFY, name);
                TenantImportDatabase.Written written = database.write(target, name, header(importId, name));
                tables.add(new TenantImportReport.Table(name, expected.rows(), written.rows(), written.checksum()
                                                                                                      .equalsIgnoreCase(
                                                                                                              expected.checksum())));
                counters += expected.counters()
                                    .size();
            }
            Set<String> leftAsTheyWere = new TreeSet<>(database.tables(target));
            leftAsTheyWere.removeAll(manifest.loadOrder());
            TenantImportReport report =
                    new TenantImportReport(tables, List.copyOf(leftAsTheyWere), counters, database.counterDifferences(target, manifest),
                            manifest.documents(), documentsRestored.restored(), documentsRestored.bytes());
            files.writeReport(importId, report.toJson());
            Optional<String> difference = report.firstDifference();
            if (difference.isPresent()) {
                service.fail(importId, "The tenant does not hold what the archive holds: " + difference.get());
                LOGGER.error("Import [{}] of tenant [{}] does not match its archive: {}", importId,
                        LogSanitizer.sanitize(tenantImport.getTenantId()), LogSanitizer.sanitize(difference.get()));
                return false;
            }
            return true;
        } catch (IOException | SQLException ex) {
            throw failed(tenantImport, TenantImportStep.VERIFY, null, ex);
        }
    }

    /**
     * Puts this tenant's id where the copy names its tenant, and completes the import.
     *
     * @param importId the import
     */
    void complete(long importId) {
        TenantImport tenantImport = service.at(importId, TenantImportStep.COMPLETE, null);
        try {
            int renamed = database.nameThisTenant(database.target(), manifest(importId).loadOrder(), tenantImport.getSourceTenantId(),
                    tenantImport.getTenantId());
            LOGGER.info("Import [{}] wrote tenant [{}] into [{}] row(s) that named the tenant the archive is of", importId,
                    LogSanitizer.sanitize(tenantImport.getTenantId()), renamed);
            files.deleteWork(importId);
        } catch (IOException | SQLException ex) {
            throw failed(tenantImport, TenantImportStep.COMPLETE, null, ex);
        } finally {
            tablesWritten(tenantImport);
        }
        service.complete(importId);
    }

    /**
     * Tells every component that keeps a tenant's rows in memory that the tenant's tables were written
     * - also by a step that failed, which may have written a part. One that fails to hear it is logged
     * and does not keep the others from hearing it, nor does it replace the step's own outcome.
     */
    private void tablesWritten(TenantImport tenantImport) {
        for (TenantDataReplacedListener listener : replacedListeners) {
            try {
                listener.tenantDataReplaced(tenantImport.getTenantId());
            } catch (RuntimeException ex) {
                LOGGER.error("Import [{}] of tenant [{}] replaced the tenant's tables, and [{}] may still answer from what it read before",
                        tenantImport.getId(), LogSanitizer.sanitize(tenantImport.getTenantId()), listener.getClass()
                                                                                                         .getName(),
                        ex);
            }
        }
    }

    private TenantImportManifest manifest(long importId) throws IOException {
        return TenantImportManifest.parse(files.manifest(importId)
                                               .orElseThrow(() -> new IOException(
                                                       "The manifest of import [" + importId + "] is not in its work folder")));
    }

    /**
     * The failure of a step as the import keeps it: the step, the table and the kind of error. What the
     * database or the document store said is logged here, on this instance, and goes nowhere else - a
     * database's message quotes values.
     */
    private static IllegalStateException failed(TenantImport tenantImport, TenantImportStep step, String table, Exception cause) {
        LOGGER.error("Import [{}] of tenant [{}] failed at [{}]{}", tenantImport.getId(), LogSanitizer.sanitize(tenantImport.getTenantId()),
                step, table == null ? "" : " of table [" + LogSanitizer.sanitize(table) + "]", cause);
        String what = cause instanceof SQLException sql ? "the database refused it (SQL state [" + sql.getSQLState() + "])"
                : "[" + cause.getClass()
                             .getSimpleName()
                        + "]";
        return new IllegalStateException(
                "The import failed at [" + step + "]" + (table == null ? "" : " of table [" + table + "]") + ": " + what);
    }

}
