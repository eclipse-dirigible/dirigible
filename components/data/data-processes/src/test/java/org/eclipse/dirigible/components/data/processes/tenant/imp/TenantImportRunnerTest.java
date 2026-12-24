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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.tenant.TenantDataReplacedListener;
import org.eclipse.dirigible.components.engine.cms.documents.DocumentZipService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

/**
 * What an import refuses before it touches the tenant: an archive that is not the named tenant's,
 * of another format, profile, version or shape. A refused import is failed at once, and neither a
 * table nor a document was asked to change.
 */
class TenantImportRunnerTest {

    private static final long ID = 7;
    private static final String ARCHIVE = "/__EXPORTS/tenant-exports/3/archive.zip";
    private static final TenantImportDatabase.Target TARGET = new TenantImportDatabase.Target("DefaultDB", "TENANT_ACME");

    private TenantImportService service;
    private TenantImportFiles files;
    private TenantImportDatabase database;
    private DocumentZipService documents;
    private TenantDataReplacedListener grants;
    private TenantDataReplacedListener settings;
    private TenantImportRunner runner;
    private TenantImport tenantImport;

    @BeforeEach
    void setUp() throws IOException, SQLException {
        service = mock(TenantImportService.class);
        files = mock(TenantImportFiles.class);
        database = mock(TenantImportDatabase.class);
        documents = mock(DocumentZipService.class);
        tenantImport = new TenantImport("acme", "provisioner", Instant.parse("2026-12-18T10:00:00Z"), "source", "hash", null, ARCHIVE);
        tenantImport.setId(ID);
        when(service.markRunning(ID)).thenReturn(tenantImport);
        when(files.copyTo(eq(ARCHIVE), any(File.class))).thenReturn(true);
        when(files.tables(ID)).thenReturn(List.of("CUSTOMER", "INVOICE"));
        when(files.table(ID, "CUSTOMER")).thenAnswer(invocation -> csv("\"CUSTOMER_ID\",\"CUSTOMER_NAME\"\r\n"));
        when(files.table(ID, "INVOICE")).thenAnswer(invocation -> csv("\"INVOICE_ID\",\"INVOICE_CUSTOMER\"\r\n"));
        when(database.target()).thenReturn(TARGET);
        when(database.hasCounters(TARGET)).thenReturn(true);
        when(database.tables(TARGET)).thenReturn(new LinkedHashSet<>(List.of("CUSTOMER", "INVOICE", "ONLY_HERE")));
        when(database.columns(TARGET, "CUSTOMER")).thenReturn(Set.of("CUSTOMER_ID", "CUSTOMER_NAME", "ADDED_HERE"));
        when(database.columns(TARGET, "INVOICE")).thenReturn(Set.of("INVOICE_ID", "INVOICE_CUSTOMER"));
        grants = mock(TenantDataReplacedListener.class);
        settings = mock(TenantDataReplacedListener.class);
        runner = new TenantImportRunner(service, files, database, documents, List.of(grants, settings));
    }

    @Test
    void everyStepThatWritesTheTenantsTablesTellsWhoeverKeepsThemInMemory() throws IOException, SQLException {
        archiveIsUnpacked();

        runner.empty(ID);
        verify(grants).tenantDataReplaced("acme");
        verify(settings).tenantDataReplaced("acme");

        runner.load(ID, "CUSTOMER");
        verify(grants, times(2)).tenantDataReplaced("acme");

        runner.complete(ID);
        verify(grants, times(3)).tenantDataReplaced("acme");
        verify(settings, times(3)).tenantDataReplaced("acme");
        InOrder order = inOrder(grants, service);
        order.verify(grants, times(3))
             .tenantDataReplaced("acme");
        order.verify(service)
             .complete(ID);
    }

    @Test
    void aStepThatFailsAfterWritingAPartTellsThemToo() throws IOException, SQLException {
        archiveIsUnpacked();
        when(database.load(eq(TARGET), eq("INVOICE"), any())).thenThrow(new SQLException("a row was refused", "23505"));

        assertThrows(IllegalStateException.class, () -> runner.load(ID, "INVOICE"));

        verify(grants).tenantDataReplaced("acme");
        verify(settings).tenantDataReplaced("acme");
    }

    @Test
    void oneThatFailsToHearItKeepsNeitherTheOthersFromHearingItNorTheImportFromCompleting() throws IOException, SQLException {
        archiveIsUnpacked();
        doThrow(new IllegalStateException("its own trouble")).when(grants)
                                                             .tenantDataReplaced("acme");

        runner.complete(ID);

        verify(settings).tenantDataReplaced("acme");
        verify(service).complete(ID);
    }

    @Test
    void anImportRefusedBeforeItTouchesTheTenantTellsNobody() throws IOException, SQLException {
        archiveSays(manifest(2, "COMPLETE", "somebody-else", thisPlatform(), thisApplication()));

        assertRefused("not of the tenant the import names");

        verifyNoInteractions(grants, settings);
    }

    private void archiveIsUnpacked() throws IOException {
        when(service.at(eq(ID), any(), any())).thenReturn(tenantImport);
        when(files.manifest(ID)).thenReturn(Optional.of(manifest(2, "COMPLETE", "source", thisPlatform(), thisApplication())));
    }

    @Test
    void anArchiveOfTheNamedTenantThisVersionAndThisShapeIsTaken() throws IOException, SQLException {
        archiveSays(manifest(2, "COMPLETE", "source", thisPlatform(), thisApplication()));

        Optional<List<String>> tables = runner.prepare(ID);

        assertEquals(Optional.of(List.of("CUSTOMER", "INVOICE")), tables, "the tables in the order they are loaded");
        verify(service).at(ID, TenantImportStep.CHECK, null);
        verify(service).archived(ID, ARCHIVE);
        verify(service, never()).fail(anyLong(), anyString());
    }

    @Test
    void anArchiveOfAnotherTenantThanTheNamedOneIsRefused() throws IOException, SQLException {
        archiveSays(manifest(2, "COMPLETE", "somebody-else", thisPlatform(), thisApplication()));

        assertRefused("not of the tenant the import names");
    }

    @Test
    void anArchiveOfAnotherFormatOrProfileIsRefused() throws IOException, SQLException {
        archiveSays(manifest(1, "COMPLETE", "source", thisPlatform(), thisApplication()));
        assertRefused("format [1]");

        archiveSays(manifest(2, "APPLICATION", "source", thisPlatform(), thisApplication()));
        assertRefused("profile [APPLICATION]");
    }

    @Test
    void anArchiveOfAnotherVersionIsRefused() throws IOException, SQLException {
        archiveSays(manifest(2, "COMPLETE", "source", "another-platform", thisApplication()));
        assertRefused("platform version [another-platform]");

        archiveSays(manifest(2, "COMPLETE", "source", thisPlatform(), "another-application"));
        assertRefused("application version [another-application]");
    }

    @Test
    void anArchiveOfAnotherShapeIsRefused() throws IOException, SQLException {
        archiveSays(manifest(2, "COMPLETE", "source", thisPlatform(), thisApplication()));

        when(database.tables(TARGET)).thenReturn(new LinkedHashSet<>(List.of("CUSTOMER")));
        assertRefused("The tenant has no table [INVOICE]");

        when(database.tables(TARGET)).thenReturn(new LinkedHashSet<>(List.of("CUSTOMER", "INVOICE")));
        when(database.columns(TARGET, "INVOICE")).thenReturn(Set.of("INVOICE_ID"));
        assertRefused("has no column [INVOICE_CUSTOMER]");

        when(files.tables(ID)).thenReturn(List.of("CUSTOMER"));
        assertRefused("names the table [INVOICE] and has no file for it");
    }

    @Test
    void aDatabaseWhoseCountersCannotBeSetIsNotImportedInto() throws IOException, SQLException {
        archiveSays(manifest(2, "COMPLETE", "source", thisPlatform(), thisApplication()));
        when(database.hasCounters(TARGET)).thenReturn(false);

        assertRefused("counters");
    }

    @Test
    void whatIsNotAnArchiveIsRefused() throws IOException, SQLException {
        when(files.unpack(eq(ID), any(File.class))).thenReturn(Optional.empty());
        assertRefused("no manifest");

        when(files.unpack(eq(ID), any(File.class))).thenReturn(Optional.of("not a manifest"));
        assertRefused("manifest cannot be read");

        when(files.copyTo(eq(ARCHIVE), any(File.class))).thenReturn(false);
        assertRefused("There is no archive at");
    }

    @Test
    void anArchiveThatCannotBeReadIsRefusedWithoutTheCausesText() throws IOException, SQLException {
        when(files.unpack(eq(ID), any(File.class))).thenThrow(new IOException("secret detail of the storage"));

        String reason = assertRefused("could not be read");

        assertTrue(!reason.contains("secret detail"), reason);
    }

    private String assertRefused(String expected) throws IOException, SQLException {
        org.mockito.Mockito.clearInvocations(service);

        assertEquals(Optional.empty(), runner.prepare(ID));

        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(service).fail(eq(ID), reason.capture());
        assertTrue(reason.getValue()
                         .contains(expected),
                reason.getValue());
        // refused before anything is touched
        verify(database, never()).empty(any(), any());
        verify(database, never()).load(any(), anyString(), any());
        verify(database, never()).setCounters(any(), any());
        verifyNoInteractions(documents);
        return reason.getValue();
    }

    private void archiveSays(String manifest) throws IOException {
        when(files.unpack(eq(ID), any(File.class))).thenReturn(Optional.of(manifest));
    }

    private static String thisPlatform() {
        return DirigibleConfig.PRODUCT_VERSION.getStringValue();
    }

    private static String thisApplication() {
        return DirigibleConfig.APPLICATION_VERSION.getStringValue();
    }

    private static String manifest(int format, String profile, String tenantId, String platformVersion, String applicationVersion) {
        return "{" + (format > 1 ? "\"format\": " + format + "," : "") + "\"profile\": \"" + profile + "\", \"tenantId\": \"" + tenantId
                + "\"," + (platformVersion == null ? "" : "\"platformVersion\": \"" + platformVersion + "\",")
                + (applicationVersion == null ? "" : "\"applicationVersion\": \"" + applicationVersion + "\",")
                + "\"tables\": [{\"name\": \"INVOICE\", \"rows\": 2, \"checksum\": \"aa\", \"counters\": []},"
                + "{\"name\": \"CUSTOMER\", \"rows\": 1, \"checksum\": \"bb\", \"counters\": []}],"
                + "\"tableOrder\": [\"CUSTOMER\", \"INVOICE\"], \"sequences\": [], \"files\": {\"count\": 0, \"bytes\": 0}}";
    }

    private static ByteArrayInputStream csv(String content) {
        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    }

}
